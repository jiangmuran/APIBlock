package dev.apiblock.transport;

import dev.apiblock.api.ApiRouter;
import dev.apiblock.api.EventHub;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.ratelimit.TpsTracker;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.logging.Logger;

/**
 * Coordinates both transport modes (Direct Port + Cloudflare Worker Reverse Tunnel).
 * Either mode or both modes can run simultaneously.
 */
public final class TransportManager {

    private final ApiRouter router;
    private final EventHub eventHub;
    private final ServerVersion serverVersion;
    private final String pluginVersion;
    private final TpsTracker tpsTracker;
    private final Logger logger;
    private final byte[] webUiBytes;

    private DirectHttpServer directServer;
    private WorkerTunnelClient workerClient;

    private String primaryLinkMode = "auto";
    private boolean directEnabled;
    private int directPort;
    private String directPublicUrl;
    private boolean workerEnabled;
    private String workerPublicUrl;

    public TransportManager(
            ApiRouter router,
            EventHub eventHub,
            ServerVersion serverVersion,
            String pluginVersion,
            TpsTracker tpsTracker,
            InputStream webUiResource,
            Logger logger
    ) {
        this.router = router;
        this.eventHub = eventHub;
        this.serverVersion = serverVersion;
        this.pluginVersion = pluginVersion;
        this.tpsTracker = tpsTracker;
        this.logger = logger;
        this.webUiBytes = loadWebUi(webUiResource);
    }

    private byte[] loadWebUi(InputStream is) {
        if (is == null) {
            return "<!doctype html><html><body><h1>APIBlock Web UI missing</h1></body></html>"
                    .getBytes(StandardCharsets.UTF_8);
        }
        try (InputStream in = is; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (IOException e) {
            return "<!doctype html><html><body><h1>Failed to load Web UI</h1></body></html>"
                    .getBytes(StandardCharsets.UTF_8);
        }
    }

    public synchronized void reload(FileConfiguration cfg) {
        stopAll();

        primaryLinkMode = cfg.getString("primary-link-mode", "auto").toLowerCase();

        // 1. Direct Port mode
        directEnabled = cfg.getBoolean("transport.direct.enabled", true);
        String bindHost = cfg.getString("transport.direct.bind-host", "0.0.0.0");
        directPort = cfg.getInt("transport.direct.port", 8765);
        int threads = cfg.getInt("transport.direct.threads", 8);
        directPublicUrl = stripTrailingSlash(cfg.getString("transport.direct.public-url", "http://127.0.0.1:" + directPort));

        if (directEnabled) {
            try {
                directServer = new DirectHttpServer(bindHost, directPort, threads, router, eventHub, webUiBytes, logger);
                directServer.start();
            } catch (IOException e) {
                logger.severe("Failed to bind Direct HTTP server on " + bindHost + ":" + directPort + " -> " + e.getMessage());
                directServer = null;
            }
        }

        // 2. Cloudflare Worker Reverse Tunnel mode
        workerEnabled = cfg.getBoolean("transport.worker.enabled", false);
        workerPublicUrl = stripTrailingSlash(cfg.getString("transport.worker.public-url", ""));
        String explicitTunnelUrl = cfg.getString("transport.worker.tunnel-url", "").trim();
        String secret = cfg.getString("transport.worker.secret", "");
        int initReconnect = cfg.getInt("transport.worker.reconnect-initial-seconds", 2);
        int maxReconnect = cfg.getInt("transport.worker.reconnect-max-seconds", 30);

        if (workerEnabled) {
            String wsUrl = explicitTunnelUrl.isEmpty() ? deriveWsUrl(workerPublicUrl) : explicitTunnelUrl;
            if (wsUrl == null || wsUrl.isEmpty()) {
                logger.warning("transport.worker.enabled is true, but public-url/tunnel-url is empty!");
            } else {
                if (secret.isEmpty() || secret.startsWith("change-me")) {
                    logger.warning("transport.worker.secret is still the default value; set your own long random secret.");
                }
                try {
                    workerClient = new WorkerTunnelClient(
                            wsUrl, secret, initReconnect, maxReconnect,
                            router, eventHub, serverVersion, pluginVersion, tpsTracker, logger
                    );
                    workerClient.start();
                } catch (IllegalArgumentException e) {
                    logger.severe("Invalid Cloudflare Worker URL '" + wsUrl + "': " + e.getMessage());
                }
            }
        }
    }

    public synchronized void stopAll() {
        if (directServer != null) {
            directServer.stop();
            directServer = null;
        }
        if (workerClient != null) {
            workerClient.stop();
            workerClient = null;
        }
    }

    public String getPrimaryBaseUrl() {
        if ("worker".equals(primaryLinkMode) && !workerPublicUrl.isEmpty()) {
            return workerPublicUrl;
        }
        if ("direct".equals(primaryLinkMode) && !directPublicUrl.isEmpty()) {
            return directPublicUrl;
        }
        if (workerEnabled && !workerPublicUrl.isEmpty()) {
            return workerPublicUrl;
        }
        return directPublicUrl;
    }

    public String buildBlockUrl(String blockId, String token) {
        return getPrimaryBaseUrl() + "/b/" + blockId + "?token=" + token;
    }

    public String buildAdminUrl(String adminToken) {
        return getPrimaryBaseUrl() + "/admin?token=" + adminToken;
    }

    public boolean isDirectEnabled() { return directEnabled && directServer != null; }
    public int getDirectPort() { return directPort; }
    public boolean isWorkerEnabled() { return workerEnabled; }
    public boolean isWorkerConnected() { return workerClient != null && workerClient.isConnected(); }

    private static String deriveWsUrl(String httpBase) {
        if (httpBase == null || httpBase.isEmpty()) return null;
        if (httpBase.startsWith("https://")) {
            return "wss://" + httpBase.substring("https://".length()) + "/_mc/tunnel";
        }
        if (httpBase.startsWith("http://")) {
            return "ws://" + httpBase.substring("http://".length()) + "/_mc/tunnel";
        }
        return httpBase;
    }

    private static String stripTrailingSlash(String s) {
        if (s == null) return "";
        String trimmed = s.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
