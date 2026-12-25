package dev.apiblock.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.lifecycle.BlockLifecycle;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.ratelimit.RateLimiter;
import dev.apiblock.ratelimit.TpsTracker;
import dev.apiblock.redstone.RedstoneEngine;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.transport.TransportManager;
import dev.apiblock.world.ChunkLeaseManager;
import dev.apiblock.world.VoxelCameraService;
import dev.apiblock.world.WorldSensorService;
import org.bukkit.plugin.Plugin;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Transport-agnostic entry point of the JSON API. DirectHttpServer and WorkerTunnelClient both dispatch here;
 * {@link BlockRoutes} and {@link AdminRoutes} implement the endpoints.
 */
public final class ApiRouter {

    private static final Logger LOGGER = Logger.getLogger("APIBlock");
    private static final String BLOCKS_PREFIX = "/api/v1/blocks/";

    public static final class HttpRequest {
        public final String method;
        public final String path;
        public final String query;
        public final Map<String, String> headers;
        public final String body;
        public final String transportName;

        /** @param path raw (still percent-encoded) request path */
        public HttpRequest(String method, String path, String query, Map<String, String> headers, String body, String transportName) {
            this.method = method == null ? "GET" : method.toUpperCase();
            this.path = path == null ? "/" : path;
            this.query = query == null ? "" : query;
            this.headers = headers == null ? Collections.emptyMap() : headers;
            this.body = body == null ? "" : body;
            this.transportName = transportName == null ? "direct" : transportName;
        }

        boolean is(String expected) {
            return expected.equals(method);
        }
    }

    public static final class HttpResponse {
        public final int status;
        public final Map<String, String> headers;
        public final String body;

        public HttpResponse(int status, String contentType, String body) {
            this.status = status;
            this.headers = new LinkedHashMap<>();
            this.headers.put("Content-Type", contentType);
            // Every API response carries live state or a secret; never let a proxy or browser keep it.
            this.headers.put("Cache-Control", "no-store");
            this.body = body;
        }

        public static HttpResponse json(int status, JsonElement element) {
            return new HttpResponse(status, "application/json; charset=utf-8", element.toString());
        }

        public static HttpResponse error(int status, String message) {
            JsonObject obj = new JsonObject();
            obj.addProperty("error", message);
            return json(status, obj);
        }
    }

    private final Plugin plugin;
    private final ServerVersion serverVersion;
    private final BlockRepository repository;
    private final TpsTracker tpsTracker;
    private final AdminSessionManager adminSessions;
    private final BlockRoutes blockRoutes;
    private final AdminRoutes adminRoutes;

    public ApiRouter(
            Plugin plugin,
            ServerVersion serverVersion,
            BlockRepository repository,
            BlockLifecycle lifecycle,
            RedstoneEngine redstoneEngine,
            RateLimiter rateLimiter,
            TpsTracker tpsTracker,
            AdminSessionManager adminSessions,
            EventHub eventHub
    ) {
        this.plugin = plugin;
        this.serverVersion = serverVersion;
        this.repository = repository;
        this.tpsTracker = tpsTracker;
        this.adminSessions = adminSessions;
        this.blockRoutes = new BlockRoutes(repository, lifecycle, redstoneEngine, rateLimiter, tpsTracker, eventHub);
        this.adminRoutes = new AdminRoutes(this, repository, lifecycle, redstoneEngine, rateLimiter, tpsTracker, eventHub);
    }

    public void setTransportManager(TransportManager transportManager) {
        adminRoutes.setTransportManager(transportManager);
    }

    public void setWorldServices(
            ChunkLeaseManager chunkLeaseManager,
            WorldSensorService sensorService,
            VoxelCameraService cameraService
    ) {
        blockRoutes.setWorldServices(chunkLeaseManager, sensorService, cameraService);
    }

    public HttpResponse handle(HttpRequest req) {
        try {
            return dispatch(req);
        } catch (ApiException e) {
            return HttpResponse.error(e.getStatus(), e.getMessage());
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "Unhandled error in " + req.method + " " + req.path, e);
            return HttpResponse.error(500, "Internal server error");
        }
    }

    private HttpResponse dispatch(HttpRequest req) {
        String path = trimTrailingSlash(req.path);
        Map<String, String> query = parseQuery(req.query);
        String token = extractToken(req.headers, query);

        if ("/api/v1/health".equals(path)) {
            if (!req.is("GET")) throw new ApiException(405, "Method not allowed");
            return health(req);
        }
        if (path.startsWith("/api/v1/admin/")) {
            AdminSessionManager.Session session = adminSessions.validate(token);
            if (session == null) {
                throw new ApiException(401, "管理员链接无效或已过期，请在游戏内执行 /apiblock admin 重新生成。");
            }
            return adminRoutes.handle(req, segments(path, "/api/v1/admin/"), session);
        }
        if (path.startsWith(BLOCKS_PREFIX)) {
            String[] segments = segments(path, BLOCKS_PREFIX);
            ApiBlockData block = repository.getById(segments[0]);
            if (block == null) throw new ApiException(404, "APIBlock not found");
            if (!isAuthorized(block, token)) throw new ApiException(401, "Invalid or missing block token");
            return blockRoutes.handle(req, segments, query, block);
        }
        throw new ApiException(404, "Endpoint not found");
    }

    private HttpResponse health(HttpRequest req) {
        JsonObject obj = new JsonObject();
        obj.addProperty("ok", true);
        obj.addProperty("transport", req.transportName);
        obj.addProperty("mcVersion", serverVersion.getShortDisplay());
        obj.addProperty("pluginVersion", pluginVersion());
        obj.addProperty("tps", round1(tpsTracker.getTps()));
        obj.addProperty("totalBlocks", repository.size());
        return HttpResponse.json(200, obj);
    }

    private boolean isAuthorized(ApiBlockData block, String token) {
        return BlockRepository.constantTimeEquals(token, block.getToken()) || adminSessions.validate(token) != null;
    }

    public boolean verifyBlockStreamAuth(String blockId, String token) {
        ApiBlockData block = repository.getById(blockId);
        return block != null && isAuthorized(block, token);
    }

    public boolean verifyAdminStreamAuth(String token) {
        return adminSessions.validate(token) != null;
    }

    public String getBlockStateJson(String blockId, String transportName) {
        ApiBlockData block = repository.getById(blockId);
        return block == null ? null : block.toApiJson(false, tpsTracker.getTps(), transportName).toString();
    }

    String mcVersion() {
        return serverVersion.getShortDisplay();
    }

    String pluginVersion() {
        return plugin != null ? plugin.getDescription().getVersion() : "dev";
    }

    private static String[] segments(String path, String prefix) {
        String[] parts = path.substring(prefix.length()).split("/");
        if (parts.length == 0 || parts[0].isEmpty()) throw new ApiException(404, "Endpoint not found");
        for (int i = 0; i < parts.length; i++) {
            parts[i] = urlDecode(parts[i]);
        }
        return parts;
    }

    public static Map<String, String> parseQuery(String query) {
        if (query == null || query.isEmpty()) return Collections.emptyMap();
        Map<String, String> out = new HashMap<>();
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(urlDecode(pair.substring(0, eq)), urlDecode(pair.substring(eq + 1)));
            } else if (eq < 0 && !pair.isEmpty()) {
                out.put(urlDecode(pair), "");
            }
        }
        return out;
    }

    public static String extractToken(Map<String, String> headers, Map<String, String> query) {
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getValue() == null) continue;
                String value = e.getValue().trim();
                if ("authorization".equalsIgnoreCase(e.getKey()) && value.regionMatches(true, 0, "Bearer ", 0, 7)) {
                    return value.substring(7).trim();
                }
                if ("x-api-token".equalsIgnoreCase(e.getKey())) {
                    return value;
                }
            }
        }
        return query != null ? query.getOrDefault("token", "") : "";
    }

    private static String trimTrailingSlash(String path) {
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (IllegalArgumentException | UnsupportedEncodingException e) {
            throw new ApiException(400, "Malformed percent-encoding in URL");
        }
    }

    static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }
}
