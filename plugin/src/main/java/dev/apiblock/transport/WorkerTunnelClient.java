package dev.apiblock.transport;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.apiblock.api.ApiRouter;
import dev.apiblock.api.EventHub;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.ratelimit.TpsTracker;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Cloudflare Worker Mode: persistent outbound reverse WebSocket client initiated FROM
 * the Minecraft server TO the Cloudflare Worker Durable Object (`/_mc/tunnel`).
 *
 * No inbound firewall ports are needed on the Minecraft server.
 *
 * <p>Connection upkeep does not rely on library callbacks: {@link #supervise()} runs every second
 * and, whenever there is no healthy connection, either abandons the stuck attempt or starts a new
 * one. A peer that accepts TCP but never finishes the handshake therefore costs one timeout
 * instead of silently ending reconnection.
 */
public final class WorkerTunnelClient implements EventHub.Listener {

    private static final int DISPATCH_THREADS = 16;
    /** Budget for DNS + TCP + TLS + WebSocket upgrade together. */
    private static final long DEFAULT_CONNECT_TIMEOUT_MS = 20_000L;
    private static final long SUPERVISE_INTERVAL_MS = 1_000L;
    /** After this many consecutive failures only every Nth one is logged. */
    private static final int LOG_ALL_FAILURES_UP_TO = 5;
    private static final int LOG_EVERY_NTH_FAILURE = 20;

    private final URI tunnelUri;
    private final String secret;
    private final int initialReconnectSec;
    private final int maxReconnectSec;
    private final ApiRouter router;
    private final EventHub eventHub;
    private final ServerVersion serverVersion;
    private final String pluginVersion;
    private final TpsTracker tpsTracker;
    private final Logger logger;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final long connectTimeoutMs;

    private final Object stateLock = new Object();
    /** The only connection whose callbacks count; written under {@link #stateLock}. */
    private volatile Connection active;
    private long nextAttemptNanos;   // guarded by stateLock
    private int currentBackoffSec;   // guarded by stateLock
    private int failedAttempts;      // guarded by stateLock

    private ScheduledExecutorService scheduler;
    private ExecutorService dispatchPool;

    public WorkerTunnelClient(
            String tunnelUrl,
            String secret,
            int initialReconnectSec,
            int maxReconnectSec,
            ApiRouter router,
            EventHub eventHub,
            ServerVersion serverVersion,
            String pluginVersion,
            TpsTracker tpsTracker,
            Logger logger
    ) {
        this(tunnelUrl, secret, initialReconnectSec, maxReconnectSec, router, eventHub, serverVersion,
                pluginVersion, tpsTracker, logger, DEFAULT_CONNECT_TIMEOUT_MS);
    }

    WorkerTunnelClient(
            String tunnelUrl,
            String secret,
            int initialReconnectSec,
            int maxReconnectSec,
            ApiRouter router,
            EventHub eventHub,
            ServerVersion serverVersion,
            String pluginVersion,
            TpsTracker tpsTracker,
            Logger logger,
            long connectTimeoutMs
    ) {
        this.connectTimeoutMs = connectTimeoutMs;
        this.tunnelUri = URI.create(tunnelUrl);
        this.secret = secret;
        this.initialReconnectSec = Math.max(1, initialReconnectSec);
        this.maxReconnectSec = Math.max(this.initialReconnectSec, maxReconnectSec);
        this.currentBackoffSec = this.initialReconnectSec;
        this.router = router;
        this.eventHub = eventHub;
        this.serverVersion = serverVersion;
        this.pluginVersion = pluginVersion;
        this.tpsTracker = tpsTracker;
        this.logger = logger;
    }

    public boolean isConnected() {
        Connection c = active;
        return c != null && c.opened && c.isOpen();
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "APIBlock-WorkerTunnel");
            t.setDaemon(true);
            return t;
        });
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                DISPATCH_THREADS, DISPATCH_THREADS, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(256), r -> {
            Thread t = new Thread(r, "APIBlock-WorkerDispatch");
            t.setDaemon(true);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
        dispatchPool = pool;
        eventHub.addGlobalListener(this);
        nextAttemptNanos = System.nanoTime();
        scheduler.scheduleWithFixedDelay(guarded(this::supervise), 0, SUPERVISE_INTERVAL_MS, TimeUnit.MILLISECONDS);
        scheduler.scheduleAtFixedRate(guarded(this::sendHeartbeat), 15, 15, TimeUnit.SECONDS);
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        eventHub.removeGlobalListener(this);
        Connection c;
        synchronized (stateLock) {
            c = active;
            active = null;
        }
        if (c != null) {
            if (c.isOpen()) {
                c.close();
            } else {
                c.abandon();
            }
        }
        if (scheduler != null) scheduler.shutdownNow();
        if (dispatchPool != null) dispatchPool.shutdownNow();
    }

    /** A periodic task that throws is never run again, which would end reconnection for good. */
    private Runnable guarded(Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Exception e) {
                logger.log(Level.WARNING, "Cloudflare Worker tunnel maintenance failed", e);
            }
        };
    }

    private void supervise() {
        Connection c = active;
        if (c != null) {
            String problem = c.findProblem();
            if (problem != null) connectionEnded(c, problem);
            return;
        }

        Connection next;
        synchronized (stateLock) {
            if (!running.get() || active != null || System.nanoTime() - nextAttemptNanos < 0) return;
            next = new Connection();
            active = next;
        }
        try {
            next.connect();
        } catch (RuntimeException e) {
            connectionEnded(next, String.valueOf(e));
        }
    }

    /** Retires {@code c} and books the next attempt. Later calls for the same connection do nothing. */
    private void connectionEnded(Connection c, String reason) {
        synchronized (stateLock) {
            if (active != c) return;
            active = null;
            int delay = currentBackoffSec;
            currentBackoffSec = Math.min(maxReconnectSec, currentBackoffSec * 2);
            nextAttemptNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(delay);

            if (c.opened) {
                logger.warning("Cloudflare Worker tunnel closed (" + reason + "). Reconnecting in " + delay + "s...");
            } else {
                failedAttempts++;
                if (failedAttempts <= LOG_ALL_FAILURES_UP_TO || failedAttempts % LOG_EVERY_NTH_FAILURE == 0) {
                    logger.warning("Cloudflare Worker tunnel connect attempt " + failedAttempts + " failed ("
                            + reason + "). Retrying in " + delay + "s...");
                }
            }
        }
        c.abandon();
    }

    /** One connection attempt and, if it succeeds, the tunnel it became. */
    private final class Connection extends WebSocketClient {
        private final long startedNanos = System.nanoTime();
        private final Object socketLock = new Object();
        private Socket rawSocket;  // guarded by socketLock
        private boolean abandoned; // guarded by socketLock
        private volatile boolean opened;
        private volatile String lastError;
        private long notOpenSinceNanos; // supervisor thread only; 0 = was open at the last check

        Connection() {
            super(tunnelUri);
            addHeader("Authorization", "Bearer " + secret);
            setConnectionLostTimeout(30);
            // The resolver runs after the library created its plain socket and before it adds TLS, the
            // only point where that socket is reachable. (A custom SocketFactory would disable TLS.)
            setDnsResolver(uri -> {
                captureRawSocket();
                return InetAddress.getByName(uri.getHost());
            });
        }

        private void captureRawSocket() throws UnknownHostException {
            synchronized (socketLock) {
                if (abandoned) throw new UnknownHostException("connection attempt abandoned");
                rawSocket = getSocket();
            }
        }

        /** @return why this connection must be given up, or null while it is healthy or still in time. */
        String findProblem() {
            long now = System.nanoTime();
            if (!opened) {
                return now - startedNanos > TimeUnit.MILLISECONDS.toNanos(connectTimeoutMs)
                        ? "no handshake response within " + connectTimeoutMs / 1000 + "s" : null;
            }
            if (isOpen()) {
                notOpenSinceNanos = 0;
                return null;
            }
            if (notOpenSinceNanos == 0) {
                notOpenSinceNanos = now;
                return null;
            }
            return now - notOpenSinceNanos > TimeUnit.MILLISECONDS.toNanos(connectTimeoutMs)
                    ? "connection never finished closing" : null;
        }

        /**
         * Closes the plain TCP socket, which unblocks the library's threads at any stage. Closing the
         * TLS socket instead may itself wait for the handshake that is stuck.
         */
        void abandon() {
            synchronized (socketLock) {
                abandoned = true;
                if (rawSocket == null) return;
                try {
                    rawSocket.close();
                } catch (IOException ignored) {
                }
            }
        }

        @Override
        public void onOpen(ServerHandshake handshake) {
            synchronized (stateLock) {
                if (active != this) {
                    abandon();
                    return;
                }
                opened = true;
                currentBackoffSec = initialReconnectSec;
                failedAttempts = 0;
            }
            logger.info("Connected reverse tunnel to Cloudflare Worker: " + tunnelUri);
            sendHello();
        }

        @Override
        public void onMessage(String message) {
            if (active == this) handleIncomingMessage(message);
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            String detail = reason == null || reason.isEmpty() ? lastError : reason;
            connectionEnded(this, detail == null ? String.valueOf(code) : code + ": " + detail);
        }

        @Override
        public void onError(Exception ex) {
            // onClose (or the supervisor) follows and reports this.
            lastError = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
        }
    }

    private void sendHello() {
        JsonObject hello = new JsonObject();
        hello.addProperty("type", "hello");
        hello.addProperty("mcVersion", serverVersion.getShortDisplay());
        hello.addProperty("pluginVersion", pluginVersion);
        hello.addProperty("tps", Math.round(tpsTracker.getTps() * 10.0) / 10.0);
        sendJson(hello);
    }

    private void sendHeartbeat() {
        if (!isConnected()) return;
        JsonObject ping = new JsonObject();
        ping.addProperty("type", "ping");
        ping.addProperty("ts", System.currentTimeMillis());
        ping.addProperty("tps", Math.round(tpsTracker.getTps() * 10.0) / 10.0);
        sendJson(ping);
    }

    private void handleIncomingMessage(String raw) {
        JsonObject msg;
        try {
            JsonElement parsed = new JsonParser().parse(raw);
            if (!parsed.isJsonObject()) return;
            msg = parsed.getAsJsonObject();
        } catch (Exception e) {
            return;
        }

        String type = msg.has("type") ? msg.get("type").getAsString() : "";
        if ("ping".equals(type)) {
            JsonObject pong = new JsonObject();
            pong.addProperty("type", "pong");
            pong.addProperty("ts", msg.has("ts") ? msg.get("ts").getAsLong() : System.currentTimeMillis());
            sendJson(pong);
            return;
        }

        if ("http_req".equals(type)) {
            try {
                dispatchPool.execute(() -> processProxiedHttp(msg));
            } catch (RejectedExecutionException e) {
                respond(msg, ApiRouter.HttpResponse.error(503, "Server is busy, please retry"));
            }
        }
    }

    private void processProxiedHttp(JsonObject reqObj) {
        String method = reqObj.has("method") ? reqObj.get("method").getAsString() : "GET";
        String path = reqObj.has("path") ? reqObj.get("path").getAsString() : "/";
        String query = reqObj.has("query") ? reqObj.get("query").getAsString() : "";
        String body = reqObj.has("body") ? reqObj.get("body").getAsString() : "";

        Map<String, String> headers = new HashMap<>();
        if (reqObj.has("headers") && reqObj.get("headers").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : reqObj.getAsJsonObject("headers").entrySet()) {
                if (!e.getValue().isJsonNull()) {
                    headers.put(e.getKey().toLowerCase(), e.getValue().getAsString());
                }
            }
        }

        ApiRouter.HttpResponse res = router.handle(
                new ApiRouter.HttpRequest(method, path, query, headers, body, "cloudflare-worker")
        );
        respond(reqObj, res);
    }

    private void respond(JsonObject reqObj, ApiRouter.HttpResponse res) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "http_res");
        out.addProperty("reqId", reqObj.has("reqId") ? reqObj.get("reqId").getAsString() : "");
        out.addProperty("status", res.status);
        JsonObject resHeaders = new JsonObject();
        for (Map.Entry<String, String> h : res.headers.entrySet()) {
            resHeaders.addProperty(h.getKey(), h.getValue());
        }
        out.add("headers", resHeaders);
        out.addProperty("body", res.body);
        sendJson(out);
    }

    @Override
    public boolean isLiveStream() {
        return false;
    }

    @Override
    public void onBlockEvent(String eventType, String blockId, String jsonPayload) {
        if (!isConnected()) return;
        try {
            JsonObject ev = new JsonObject();
            ev.addProperty("type", "event");
            ev.addProperty("event", eventType);
            ev.addProperty("blockId", blockId);
            ev.add("payload", new JsonParser().parse(jsonPayload));
            sendJson(ev);
        } catch (Exception ignored) {
        }
    }

    private void sendJson(JsonObject obj) {
        WebSocketClient client = active;
        if (client != null && client.isOpen()) {
            try {
                client.send(obj.toString());
            } catch (Exception ignored) {
            }
        }
    }
}
