package dev.apiblock.transport;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;

/**
 * Direct-Port Mode: hardened, low-overhead embedded HTTP/1.1 + SSE + Web UI server.
 *
 * Optimizations:
 *  - Pre-compressed Gzip Web UI + ETag/304 conditional caching (zero per-request compression CPU)
 *  - Bounded ThreadPoolExecutor + SSE concurrency cap (prevents slowloris / thread exhaustion)
 *  - Strict Referrer-Policy: no-referrer (prevents capability URL token leakage)
 */
public final class DirectHttpServer {

    private static final int MAX_SSE_STREAMS = 128;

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
    private ExecutorService workerPool;
    private ScheduledExecutorService sseKeepalivePool;
    private final AtomicInteger activeSseCount = new AtomicInteger(0);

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
        server = HttpServer.create(new InetSocketAddress(bindHost, port), 128);
        int maxPool = Math.max(64, threads + MAX_SSE_STREAMS + 16);
        workerPool = new ThreadPoolExecutor(
                threads,
                maxPool,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(512),
                r -> {
                    Thread t = new Thread(r, "APIBlock-HTTP");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
        sseKeepalivePool = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "APIBlock-SSE-Keepalive");
            t.setDaemon(true);
            return t;
        });

        server.createContext("/", this::handleExchange);
        server.setExecutor(workerPool);
        server.start();
        logger.info("Direct HTTP/SSE server listening on http://" + bindHost + ":" + port
                + " (Web UI gzip: " + (webUiGzipBytes.length / 1024) + " KB)");
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (sseKeepalivePool != null) {
            sseKeepalivePool.shutdownNow();
            sseKeepalivePool = null;
        }
        if (workerPool != null) {
            workerPool.shutdownNow();
            workerPool = null;
        }
    }

    private void handleExchange(HttpExchange ex) throws IOException {
        try {
            applySecurityAndCors(ex.getResponseHeaders());
            String method = ex.getRequestMethod().toUpperCase();
            if ("OPTIONS".equals(method)) {
                ex.sendResponseHeaders(204, -1);
                ex.close();
                return;
            }

            URI uri = ex.getRequestURI();
            String path = uri.getPath() == null ? "/" : uri.getPath();
            String rawQuery = uri.getRawQuery() == null ? "" : uri.getRawQuery();

            // 1. Real-time SSE streams
            if ("GET".equals(method) && path.startsWith("/api/v1/blocks/") && path.endsWith("/stream")) {
                String blockId = path.substring("/api/v1/blocks/".length(), path.length() - "/stream".length());
                handleSseStream(ex, blockId, false, rawQuery);
                return;
            }
            if ("GET".equals(method) && "/api/v1/admin/stream".equals(path)) {
                handleSseStream(ex, null, true, rawQuery);
                return;
            }

            // 2. REST API routes
            if (path.startsWith("/api/")) {
                Map<String, String> headers = flattenHeaders(ex.getRequestHeaders());
                String body = readBodyLimited(ex.getRequestBody(), 65536);
                ApiRouter.HttpResponse res = router.handle(
                        new ApiRouter.HttpRequest(method, path, rawQuery, headers, body, "direct")
                );
                for (Map.Entry<String, String> h : res.headers.entrySet()) {
                    ex.getResponseHeaders().set(h.getKey(), h.getValue());
                }
                ex.getResponseHeaders().set("X-APIBlock-Transport", "direct");
                byte[] out = res.body.getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(res.status, out.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(out);
                }
                return;
            }

            // 3. Embedded Web UI SPA routes (/, /demo, /b/*, /admin) with ETag + pre-gzipped payload
            if ("GET".equals(method) && ("/".equals(path) || "/demo".equals(path) || "/admin".equals(path) || path.startsWith("/b/"))) {
                String ifNoneMatch = ex.getRequestHeaders().getFirst("If-None-Match");
                ex.getResponseHeaders().set("ETag", webUiEtag);
                ex.getResponseHeaders().set("Cache-Control", "public, max-age=60, must-revalidate");
                ex.getResponseHeaders().set("Vary", "Accept-Encoding");

                if (webUiEtag.equals(ifNoneMatch)) {
                    ex.sendResponseHeaders(304, -1);
                    return;
                }

                String acceptEnc = ex.getRequestHeaders().getFirst("Accept-Encoding");
                boolean wantsGzip = acceptEnc != null && acceptEnc.toLowerCase().contains("gzip") && webUiGzipBytes.length > 0;
                ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                byte[] payload = wantsGzip ? webUiGzipBytes : webUiHtmlBytes;
                if (wantsGzip) {
                    ex.getResponseHeaders().set("Content-Encoding", "gzip");
                }
                ex.sendResponseHeaders(200, payload.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(payload);
                }
                return;
            }

            byte[] notFound = "{\"error\":\"Not Found\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(notFound);
            }
        } catch (IOException ignored) {
            // Client closed connection
        } finally {
            ex.close();
        }
    }

    private void handleSseStream(HttpExchange ex, String blockId, boolean isAdmin, String rawQuery) throws IOException {
        if (activeSseCount.get() >= MAX_SSE_STREAMS) {
            byte[] err = "{\"error\":\"Too many concurrent SSE streams\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(503, err.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(err);
            }
            return;
        }

        Map<String, String> headers = flattenHeaders(ex.getRequestHeaders());
        Map<String, String> query = ApiRouter.parseQuery(rawQuery);
        String token = ApiRouter.extractToken(headers, query);

        boolean ok = isAdmin
                ? router.verifyAdminStreamAuth(token)
                : router.verifyBlockStreamAuth(blockId, token);

        if (!ok) {
            byte[] err = "{\"error\":\"Unauthorized SSE stream\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(401, err.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(err);
            }
            return;
        }

        activeSseCount.incrementAndGet();
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache, no-transform");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.getResponseHeaders().set("X-APIBlock-Transport", "direct");
        ex.sendResponseHeaders(200, 0);

        final OutputStream os = ex.getResponseBody();
        final Object writeLock = new Object();
        final CountDownLatch closed = new CountDownLatch(1);

        EventHub.Listener listener = (eventType, bId, jsonPayload) -> {
            String frame = "event: " + eventType + "\ndata: " + jsonPayload + "\n\n";
            synchronized (writeLock) {
                try {
                    os.write(frame.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } catch (IOException e) {
                    closed.countDown();
                }
            }
        };

        if (isAdmin) {
            eventHub.addGlobalListener(listener);
        } else {
            eventHub.addBlockListener(blockId, listener);
        }

        synchronized (writeLock) {
            try {
                if (!isAdmin) {
                    String initial = router.getBlockStateJson(blockId, "direct");
                    if (initial != null) {
                        os.write(("event: state\ndata: " + initial + "\n\n").getBytes(StandardCharsets.UTF_8));
                    }
                } else {
                    os.write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
                }
                os.flush();
            } catch (IOException e) {
                closed.countDown();
            }
        }

        ScheduledFuture<?> keepalive = sseKeepalivePool.scheduleAtFixedRate(() -> {
            synchronized (writeLock) {
                try {
                    os.write(": keepalive\n\n".getBytes(StandardCharsets.UTF_8));
                    os.flush();
                } catch (IOException e) {
                    closed.countDown();
                }
            }
        }, 20, 20, TimeUnit.SECONDS);

        try {
            closed.await();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            keepalive.cancel(false);
            activeSseCount.decrementAndGet();
            if (isAdmin) {
                eventHub.removeGlobalListener(listener);
            } else {
                eventHub.removeBlockListener(blockId, listener);
            }
        }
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

    private static String readBodyLimited(InputStream is, int maxBytes) throws IOException {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        int total = 0;
        int n;
        while ((n = is.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("Request body exceeded limit");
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
