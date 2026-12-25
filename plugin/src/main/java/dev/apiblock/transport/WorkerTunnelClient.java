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

import java.net.URI;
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
import java.util.logging.Logger;

/**
 * Cloudflare Worker Mode: persistent outbound reverse WebSocket client initiated FROM
 * the Minecraft server TO the Cloudflare Worker Durable Object (`/_mc/tunnel`).
 *
 * No inbound firewall ports are needed on the Minecraft server.
 */
public final class WorkerTunnelClient implements EventHub.Listener {

    private static final int DISPATCH_THREADS = 16;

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
    private volatile boolean connected = false;
    private volatile WebSocketClient activeClient;
    private int currentBackoffSec;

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
        return connected;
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
        scheduler.scheduleAtFixedRate(this::sendHeartbeat, 15, 15, TimeUnit.SECONDS);
        scheduler.execute(this::connectNow);
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        eventHub.removeGlobalListener(this);
        connected = false;
        WebSocketClient client = activeClient;
        activeClient = null;
        if (client != null) {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
        if (scheduler != null) scheduler.shutdownNow();
        if (dispatchPool != null) dispatchPool.shutdownNow();
    }

    private void connectNow() {
        if (!running.get()) return;
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("Authorization", "Bearer " + secret);

            WebSocketClient client = new WebSocketClient(tunnelUri, headers) {
                @Override
                public void onOpen(ServerHandshake handshake) {
                    connected = true;
                    currentBackoffSec = initialReconnectSec;
                    logger.info("Connected reverse tunnel to Cloudflare Worker: " + tunnelUri);
                    sendHello();
                }

                @Override
                public void onMessage(String message) {
                    handleIncomingMessage(message);
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    boolean wasConnected = connected;
                    connected = false;
                    if (running.get()) {
                        if (wasConnected) {
                            logger.warning("Cloudflare Worker tunnel closed (" + code + ": " + reason + "). Reconnecting in " + currentBackoffSec + "s...");
                        }
                        scheduleReconnect();
                    }
                }

                @Override
                public void onError(Exception ex) {
                    connected = false;
                    if (running.get()) {
                        logger.warning("Cloudflare Worker tunnel error: " + ex.getMessage());
                    }
                }
            };
            client.setConnectionLostTimeout(30);
            activeClient = client;
            client.connect();
        } catch (Exception e) {
            logger.warning("Failed to initiate Cloudflare Worker tunnel: " + e.getMessage());
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        if (!running.get() || scheduler == null || scheduler.isShutdown()) return;
        int delay = currentBackoffSec;
        currentBackoffSec = Math.min(maxReconnectSec, currentBackoffSec * 2);
        scheduler.schedule(this::connectNow, delay, TimeUnit.SECONDS);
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
        if (!connected) return;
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
        if (!connected) return;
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
        WebSocketClient client = activeClient;
        if (client != null && client.isOpen()) {
            try {
                client.send(obj.toString());
            } catch (Exception ignored) {
            }
        }
    }
}
