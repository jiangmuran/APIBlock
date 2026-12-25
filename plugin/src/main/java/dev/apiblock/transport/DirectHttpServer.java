package dev.apiblock.transport;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.apiblock.api.ApiException;
import dev.apiblock.api.ApiRouter;
import dev.apiblock.api.EventHub;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

/**
 * Direct-Port Mode: hardened, low-overhead embedded HTTP/1.1 + SSE + Web UI server.
 *
 * Optimizations:
 *  - Pre-compressed Gzip Web UI + ETag/304 conditional caching (zero per-request compression CPU)
 *  - Requests and SSE streams use separate bounded pools, so open streams never starve the API
 *  - Strict Referrer-Policy: no-referrer (prevents capability URL token leakage)
 */
public final class DirectHttpServer {

    private static final int MAX_SSE_STREAMS = 128;
    private static final int MAX_STREAMS_PER_BLOCK = 16;
    private static final int MAX_BODY_BYTES = 65536;
    private static final String BLOCKS_PREFIX = "/api/v1/blocks/";
    private static final String STREAM_SUFFIX = "/stream";

    private final String bindHost;
    private final int port;
    private final int threads;
    private final ApiRouter router;
    private final EventHub eventHub;
    private final byte[] webUiHtmlBytes;
    private final byte[] webUiGzipBytes;
    private final String webUiEtag;
    private final Logger logger;

    private HttpServer server;
    private ExecutorService requestPool;
    private ExecutorService streamPool;
    private final Semaphore streamSlots = new Semaphore(MAX_SSE_STREAMS);
    private final ConcurrentHashMap<String, Integer> streamsPerKey = new ConcurrentHashMap<>();
    private final Set<SseStream> openStreams = ConcurrentHashMap.newKeySet();

    public DirectHttpServer(
            String bindHost,
            int port,
            int threads,
            ApiRouter router,
            EventHub eventHub,
            byte[] webUiHtmlBytes,
            Logger logger
    ) {
        this.bindHost = bindHost;
        this.port = port;
        this.threads = Math.max(4, threads);
        this.router = router;
        this.eventHub = eventHub;
        this.webUiHtmlBytes = webUiHtmlBytes;
        this.webUiGzipBytes = gzipOnce(webUiHtmlBytes);
        this.webUiEtag = computeWeakEtag(webUiHtmlBytes);
        this.logger = logger;
    }

    public void start() throws IOException {
        // JVM-wide defaults of the JDK server, read once at class load; an operator's own -D flags win.
        setDefaultProperty("sun.net.httpserver.nodelay", "true");   // no 40 ms Nagle delay on small frames
        setDefaultProperty("sun.net.httpserver.maxReqTime", "30");  // drop slowloris-style half requests

        server = HttpServer.create(new InetSocketAddress(bindHost, port), 128);
        // core == max: a ThreadPoolExecutor only grows past its core size once the queue is full
        ThreadPoolExecutor requests = new ThreadPoolExecutor(
                threads, threads, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(512), daemon("APIBlock-HTTP"));
        requests.allowCoreThreadTimeOut(true);
        requestPool = requests;
        streamPool = Executors.newCachedThreadPool(daemon("APIBlock-SSE")); // bounded by streamSlots

        server.createContext("/", this::handleExchange);
        server.setExecutor(requestPool);
        server.start();
        logger.info("Direct HTTP/SSE server listening on http://" + bindHost + ":" + port
                + " (Web UI gzip: " + (webUiGzipBytes.length / 1024) + " KB)");
    }

    public void stop() {
        for (SseStream stream : openStreams) {
            stream.abort();
        }
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (streamPool != null) streamPool.shutdownNow();
        if (requestPool != null) requestPool.shutdownNow();
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    private static void setDefaultProperty(String key, String value) {
        if (System.getProperty(key) == null) System.setProperty(key, value);
    }

    private void handleExchange(HttpExchange ex) {
        try {
            route(ex);
        } catch (ApiException e) {
            try {
                sendError(ex, e.getStatus(), e.getMessage());
            } catch (IOException ignored) {
                ex.close();
            }
        } catch (IOException ignored) {
            ex.close(); // client closed the connection
        } catch (RuntimeException e) {
            logger.log(Level.WARNING, "HTTP request failed", e);
            ex.close();
        }
    }

    private void route(HttpExchange ex) throws IOException {
        applySecurityAndCors(ex.getResponseHeaders());
        String method = ex.getRequestMethod().toUpperCase();
        if ("OPTIONS".equals(method)) {
            send(ex, 204, new byte[0]);
            return;
        }

        URI uri = ex.getRequestURI();
        String path = uri.getRawPath() == null ? "/" : uri.getRawPath();
        String rawQuery = uri.getRawQuery() == null ? "" : uri.getRawQuery();

        if ("GET".equals(method)) {
            if ("/api/v1/admin/stream".equals(path)) {
                openStream(ex, null, rawQuery);
                return;
            }
            if (path.startsWith(BLOCKS_PREFIX) && path.endsWith(STREAM_SUFFIX)
                    && path.length() > BLOCKS_PREFIX.length() + STREAM_SUFFIX.length()) {
                openStream(ex, path.substring(BLOCKS_PREFIX.length(), path.length() - STREAM_SUFFIX.length()), rawQuery);
                return;
            }
        }

        if (path.startsWith("/api/")) {
            ApiRouter.HttpResponse res = router.handle(new ApiRouter.HttpRequest(
                    method, path, rawQuery, flattenHeaders(ex.getRequestHeaders()),
                    readBodyLimited(ex.getRequestBody()), "direct"));
            for (Map.Entry<String, String> h : res.headers.entrySet()) {
                ex.getResponseHeaders().set(h.getKey(), h.getValue());
            }
            ex.getResponseHeaders().set("X-APIBlock-Transport", "direct");
            send(ex, res.status, res.body.getBytes(StandardCharsets.UTF_8));
            return;
        }

        boolean isPage = "/".equals(path) || "/demo".equals(path) || "/admin".equals(path) || path.startsWith("/b/");
        if (isPage && ("GET".equals(method) || "HEAD".equals(method))) {
            serveWebUi(ex);
            return;
        }
        sendError(ex, 404, "Not Found");
    }

    private void serveWebUi(HttpExchange ex) throws IOException {
        Headers headers = ex.getResponseHeaders();
        headers.set("ETag", webUiEtag);
        headers.set("Cache-Control", "public, max-age=60, must-revalidate");
        headers.set("Vary", "Accept-Encoding");
        headers.set("X-Frame-Options", "DENY");
        if (webUiEtag.equals(ex.getRequestHeaders().getFirst("If-None-Match"))) {
            send(ex, 304, new byte[0]);
            return;
        }
        headers.set("Content-Type", "text/html; charset=utf-8");
        String accept = ex.getRequestHeaders().getFirst("Accept-Encoding");
        boolean gzip = accept != null && accept.toLowerCase().contains("gzip") && webUiGzipBytes.length > 0;
        if (gzip) headers.set("Content-Encoding", "gzip");
        send(ex, 200, gzip ? webUiGzipBytes : webUiHtmlBytes);
    }

    /**
     * Hands the exchange over to an {@link SseStream} and returns immediately, so open streams
     * never occupy request-handling threads.
     */
    private void openStream(HttpExchange ex, String blockId, String rawQuery) throws IOException {
        boolean isAdmin = blockId == null;
        String token = ApiRouter.extractToken(flattenHeaders(ex.getRequestHeaders()), ApiRouter.parseQuery(rawQuery));
        BooleanSupplier authorized = isAdmin
                ? () -> router.verifyAdminStreamAuth(token)
                : () -> router.verifyBlockStreamAuth(blockId, token);
        if (!authorized.getAsBoolean()) {
            sendError(ex, 401, "Unauthorized SSE stream");
            return;
        }

        String slotKey = isAdmin ? "admin" : blockId;
        if (!streamSlots.tryAcquire()) {
            sendError(ex, 503, "Too many concurrent SSE streams");
            return;
        }
        if (streamsPerKey.merge(slotKey, 1, Integer::sum) > MAX_STREAMS_PER_BLOCK) {
            releaseSlot(slotKey);
            sendError(ex, 429, "Too many concurrent SSE streams for this block");
            return;
        }

        final SseStream[] self = new SseStream[1];
        SseStream stream = new SseStream(ex, !isAdmin, authorized, () -> {
            if (isAdmin) eventHub.removeGlobalListener(self[0]);
            else eventHub.removeBlockListener(blockId, self[0]);
            openStreams.remove(self[0]);
            releaseSlot(slotKey);
        });
        self[0] = stream;

        try {
            Headers headers = ex.getResponseHeaders();
            headers.set("Content-Type", "text/event-stream; charset=utf-8");
            headers.set("Cache-Control", "no-cache, no-transform");
            headers.set("X-Accel-Buffering", "no");
            headers.set("X-APIBlock-Transport", "direct");
            ex.sendResponseHeaders(200, 0);
        } catch (IOException e) {
            releaseSlot(slotKey);
            throw e;
        }

        // Subscribe before taking the initial snapshot: a change in between is sent twice, never lost.
        openStreams.add(stream);
        if (isAdmin) {
            eventHub.addGlobalListener(stream);
            stream.sendComment("connected");
        } else {
            eventHub.addBlockListener(blockId, stream);
            String initial = router.getBlockStateJson(blockId, "direct");
            if (initial != null) stream.onBlockEvent(EventHub.STATE, blockId, initial);
        }
        streamPool.execute(stream);
    }

    private void releaseSlot(String key) {
        streamsPerKey.computeIfPresent(key, (k, n) -> n > 1 ? n - 1 : null);
        streamSlots.release();
    }

    private static void sendError(HttpExchange ex, int status, String message) throws IOException {
        ApiRouter.HttpResponse res = ApiRouter.HttpResponse.error(status, message);
        for (Map.Entry<String, String> h : res.headers.entrySet()) {
            ex.getResponseHeaders().set(h.getKey(), h.getValue());
        }
        send(ex, status, res.body.getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange ex, int status, byte[] body) throws IOException {
        boolean noBody = "HEAD".equals(ex.getRequestMethod()) || body.length == 0;
        ex.sendResponseHeaders(status, noBody ? -1 : body.length);
        if (!noBody) {
            try (OutputStream os = ex.getResponseBody()) {
                os.write(body);
            }
        }
        ex.close();
    }

    private static void applySecurityAndCors(Headers headers) {
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
        headers.set("Access-Control-Allow-Headers", "Authorization, Content-Type, X-API-Token");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
    }

    private static Map<String, String> flattenHeaders(Headers headers) {
        Map<String, String> map = new HashMap<>();
        for (Map.Entry<String, java.util.List<String>> e : headers.entrySet()) {
            if (e.getValue() != null && !e.getValue().isEmpty()) {
                map.put(e.getKey().toLowerCase(), e.getValue().get(0));
            }
        }
        return map;
    }

    private static String readBodyLimited(InputStream is) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > MAX_BODY_BYTES) {
                throw new ApiException(413, "Payload too large (max 64KB)");
            }
            bos.write(buf, 0, n);
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] gzipOnce(byte[] input) {
        try (ByteArrayOutputStream bos = new ByteArrayOutputStream();
             GZIPOutputStream gz = new GZIPOutputStream(bos)) {
            gz.write(input);
            gz.finish();
            return bos.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static String computeWeakEtag(byte[] input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input);
            StringBuilder sb = new StringBuilder("W/\"");
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            sb.append('"');
            return sb.toString();
        } catch (Exception e) {
            return "W/\"" + input.length + "\"";
        }
    }
}
