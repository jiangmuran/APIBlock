package dev.apiblock.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import dev.apiblock.ratelimit.RateLimiter;
import dev.apiblock.ratelimit.TpsTracker;
import dev.apiblock.redstone.RedstoneEngine;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.transport.TransportManager;
import dev.apiblock.visual.BlockVisualManager;
import dev.apiblock.world.ChunkLeaseManager;
import dev.apiblock.world.VoxelCameraService;
import dev.apiblock.world.WorldSensorService;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Unified, transport-agnostic JSON API router.
 * Both DirectHttpServer and WorkerTunnelClient dispatch API requests directly here.
 */
public final class ApiRouter {

    public static final class HttpRequest {
        public final String method;
        public final String path;
        public final String query;
        public final Map<String, String> headers;
        public final String body;
        public final String transportName;

        public HttpRequest(String method, String path, String query, Map<String, String> headers, String body, String transportName) {
            this.method = method == null ? "GET" : method.toUpperCase();
            this.path = path == null ? "/" : path;
            this.query = query == null ? "" : query;
            this.headers = headers == null ? Collections.emptyMap() : headers;
            this.body = body == null ? "" : body;
            this.transportName = transportName == null ? "direct" : transportName;
        }
    }

    public static final class HttpResponse {
        public final int status;
        public final Map<String, String> headers;
        public final String body;

        public HttpResponse(int status, Map<String, String> headers, String body) {
            this.status = status;
            this.headers = headers;
            this.body = body;
        }

        public static HttpResponse json(int status, JsonElement element) {
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Content-Type", "application/json; charset=utf-8");
            return new HttpResponse(status, h, element.toString());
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
    private final RedstoneEngine redstoneEngine;
    private final RateLimiter rateLimiter;
    private final TpsTracker tpsTracker;
    private final AdminSessionManager adminSessions;
    private final EventHub eventHub;
    private volatile BlockVisualManager visualManager;
    private volatile TransportManager transportManager;
    private volatile ChunkLeaseManager chunkLeaseManager;
    private volatile WorldSensorService sensorService;
    private volatile VoxelCameraService cameraService;
    private final long startedAtMs = System.currentTimeMillis();

    public ApiRouter(
            Plugin plugin,
            ServerVersion serverVersion,
            BlockRepository repository,
            RedstoneEngine redstoneEngine,
            RateLimiter rateLimiter,
            TpsTracker tpsTracker,
            AdminSessionManager adminSessions,
            EventHub eventHub
    ) {
        this.plugin = plugin;
        this.serverVersion = serverVersion;
        this.repository = repository;
        this.redstoneEngine = redstoneEngine;
        this.rateLimiter = rateLimiter;
        this.tpsTracker = tpsTracker;
        this.adminSessions = adminSessions;
        this.eventHub = eventHub;
    }

    public void setVisualManager(BlockVisualManager visualManager) {
        this.visualManager = visualManager;
    }

    public void setTransportManager(TransportManager transportManager) {
        this.transportManager = transportManager;
    }

    public void setWorldServices(
            ChunkLeaseManager chunkLeaseManager,
            WorldSensorService sensorService,
            VoxelCameraService cameraService
    ) {
        this.chunkLeaseManager = chunkLeaseManager;
        this.sensorService = sensorService;
        this.cameraService = cameraService;
    }

    public HttpResponse handle(HttpRequest req) {
        try {
            String path = trimTrailingSlash(req.path);
            Map<String, String> query = parseQuery(req.query);
            String token = extractToken(req.headers, query);

            // 1. Public health endpoint
            if ("/api/v1/health".equals(path) && "GET".equals(req.method)) {
                JsonObject obj = new JsonObject();
                obj.addProperty("ok", true);
                obj.addProperty("transport", req.transportName);
                obj.addProperty("mcVersion", serverVersion.getShortDisplay());
                obj.addProperty("pluginVersion", plugin != null ? plugin.getDescription().getVersion() : "1.0.0");
                obj.addProperty("tps", round1(tpsTracker.getTps()));
                obj.addProperty("totalBlocks", repository.size());
                return HttpResponse.json(200, obj);
            }

            // 2. Admin routes
            if (path.startsWith("/api/v1/admin")) {
                return handleAdminRoute(req, path, token);
            }

            // 3. Block routes: /api/v1/blocks/{id}...
            if (path.startsWith("/api/v1/blocks/")) {
                return handleBlockRoute(req, path, query, token);
            }

            return HttpResponse.error(404, "Endpoint not found");
        } catch (Exception e) {
            return HttpResponse.error(500, "Internal error: " + e.getMessage());
        }
    }

    private HttpResponse handleBlockRoute(HttpRequest req, String path, Map<String, String> query, String token) {
        String remainder = path.substring("/api/v1/blocks/".length());
        String[] parts = remainder.split("/");
        if (parts.length == 0 || parts[0].isEmpty()) {
            return HttpResponse.error(400, "Missing block ID");
        }

        String blockId = urlDecode(parts[0]);
        ApiBlockData block = repository.getById(blockId);
        if (block == null) {
            return HttpResponse.error(404, "APIBlock not found");
        }

        // Authenticate with either the block's secret token OR an active admin token
        boolean authed = BlockRepository.constantTimeEquals(token, block.getToken())
                || adminSessions.validate(token) != null;
        if (!authed) {
            return HttpResponse.error(401, "Invalid or missing block token");
        }

        boolean isWrite = !"GET".equals(req.method) && !"HEAD".equals(req.method);
        BlockTier tier = block.getTier();
        RateLimiter.Decision decision = rateLimiter.check(
                block.getId(), block.getOwnerUuid(), isWrite,
                tier.getRps(), tier.getBurst()
        );
        if (!decision.allowed) {
            HttpResponse res = HttpResponse.error(429, decision.reason);
            res.headers.put("Retry-After", String.valueOf(decision.retryAfterSec));
            res.headers.put("X-RateLimit-Remaining", "0");
            res.headers.put("X-Server-TPS", String.valueOf(round1(tpsTracker.getTps())));
            return res;
        }

        block.recordApiCall();

        // Auto-load unloaded chunk on API read/write when enabled & unlocked by block tier (DIAMOND+)
        ChunkLeaseManager clm = this.chunkLeaseManager;
        if (clm != null && clm.isAutoLoadOnApi() && tier.getChunkLeaseMaxSec() > 0 && !block.isChunkLoaded() && !block.isDepleted()) {
            clm.ensureLoaded(block, Math.min(30, tier.getChunkLeaseMaxSec()));
        }

        HttpResponse res;

        // GET /api/v1/blocks/{id} (status inspection never fails on depletion so Web UI can show repair instructions)
        if (parts.length == 1 && "GET".equals(req.method)) {
            res = HttpResponse.json(200, block.toApiJson(false, tpsTracker.getTps(), req.transportName));
        }
        // GET /api/v1/blocks/{id}/sensors -> fair environmental & 6-face neighbor telemetry (STONE+)
        else if (parts.length == 2 && "sensors".equals(parts[1]) && "GET".equals(req.method)) {
            WorldSensorService ss = this.sensorService;
            if (!tier.supportsBasicSensors()) {
                res = HttpResponse.error(403, tier.getZhName() + "等级不支持环境传感器。请升级至石制 (STONE) 解锁光照/天气，铁制 (IRON) 解锁邻接方块与箱子，钻石 (DIAMOND) 解锁实体雷达。");
            } else if (block.isDepleted()) {
                res = depletedError(block);
            } else if (ss == null || !ss.isSensorsEnabled()) {
                res = HttpResponse.error(403, "World sensors are disabled on this server");
            } else {
                consumeDurabilityAndSync(block, 1);
                res = HttpResponse.json(200, ss.readSensors(block));
            }
        }
        // GET /api/v1/blocks/{id}/scan?radius=2 -> bounded anti-X-Ray local 3D block scan (DIAMOND+)
        else if (parts.length == 2 && "scan".equals(parts[1]) && "GET".equals(req.method)) {
            WorldSensorService ss = this.sensorService;
            if (!tier.supportsLocalScan()) {
                res = HttpResponse.error(403, tier.getZhName() + "等级不支持三维方块扫描，需要钻石 (DIAMOND) 或更高等级。");
            } else if (block.isDepleted()) {
                res = depletedError(block);
            } else if (ss == null || !ss.isScanEnabled()) {
                res = HttpResponse.error(403, "Local block scanning is disabled on this server");
            } else {
                int radius = Math.min(tier.getMaxScanRadius(), parseIntOrDefault(query.get("radius"), 2));
                consumeDurabilityAndSync(block, 3);
                res = HttpResponse.json(200, ss.scanNearby(block, radius));
            }
        }
        // GET /api/v1/blocks/{id}/snapshot?face=north&width=40&height=28[&format=svg] (DIAMOND+)
        else if (parts.length == 2 && "snapshot".equals(parts[1]) && "GET".equals(req.method)) {
            VoxelCameraService vcs = this.cameraService;
            if (!tier.supportsVoxelCamera()) {
                res = HttpResponse.error(403, tier.getZhName() + "等级不支持体素射线摄像头，需要钻石 (DIAMOND) 或更高等级。");
            } else if (block.isDepleted()) {
                res = depletedError(block);
            } else if (vcs == null || !vcs.isEnabled()) {
                res = HttpResponse.error(403, "Voxel camera snapshot is disabled on this server");
            } else {
                BlockFaceDir face = BlockFaceDir.fromApiName(query.getOrDefault("face", "north"));
                if (face == null) face = BlockFaceDir.NORTH;
                int w = Math.min(tier.getMaxCamWidth(), parseIntOrDefault(query.get("width"), tier.getMaxCamWidth()));
                int h = Math.min(tier.getMaxCamHeight(), parseIntOrDefault(query.get("height"), tier.getMaxCamHeight()));
                int dist = parseIntOrDefault(query.get("distance"), 16);
                VoxelCameraService.SnapshotResult snap = vcs.capture(block, face, w, h, dist);
                if (snap.status != 200) {
                    res = HttpResponse.error(snap.status, snap.error);
                } else {
                    consumeDurabilityAndSync(block, 5);
                    if ("svg".equalsIgnoreCase(query.get("format"))) {
                        Map<String, String> hMap = new LinkedHashMap<>();
                        hMap.put("Content-Type", "image/svg+xml; charset=utf-8");
                        hMap.put("Cache-Control", "no-store");
                        res = new HttpResponse(200, hMap, snap.toSvg());
                    } else {
                        res = HttpResponse.json(200, snap.toJson(block.getId()));
                    }
                }
            }
        }
        // POST /api/v1/blocks/{id}/chunk -> explicitly wake / renew temporary chunk lease (DIAMOND+)
        else if (parts.length == 2 && "chunk".equals(parts[1]) && "POST".equals(req.method)) {
            if (tier.getChunkLeaseMaxSec() <= 0) {
                res = HttpResponse.error(403, tier.getZhName() + "等级不支持按需区块强加载，需要钻石 (DIAMOND) 或更高等级。");
            } else if (block.isDepleted()) {
                res = depletedError(block);
            } else if (clm == null || !clm.isEnabled()) {
                res = HttpResponse.error(403, "On-demand chunk loading is disabled on this server");
            } else {
                JsonObject body = parseJsonObject(req.body);
                int reqSec = (body != null && body.has("keepLoadedSeconds"))
                        ? body.get("keepLoadedSeconds").getAsInt()
                        : 30;
                int boundedSec = Math.max(5, Math.min(tier.getChunkLeaseMaxSec(), reqSec));
                consumeDurabilityAndSync(block, 10);
                boolean loaded = clm.ensureLoaded(block, boundedSec);
                JsonObject out = new JsonObject();
                out.addProperty("id", block.getId());
                out.addProperty("chunkLoaded", loaded);
                out.addProperty("chunkLeaseUntil", block.getChunkLeaseUntil());
                out.addProperty("activeGlobalLeases", clm.getActiveLeaseCount());
                out.addProperty("tierMaxLeaseSec", tier.getChunkLeaseMaxSec());
                res = HttpResponse.json(200, out);
            }
        }
        // PATCH /api/v1/blocks/{id} -> update label
        else if (parts.length == 1 && "PATCH".equals(req.method)) {
            JsonObject body = parseJsonObject(req.body);
            if (body == null || !body.has("label")) {
                res = HttpResponse.error(400, "Expected JSON body with 'label'");
            } else {
                String label = body.get("label").getAsString().trim();
                if (label.length() > 48) label = label.substring(0, 48);
                if (label.isEmpty()) label = block.getId();
                block.setLabel(label);
                repository.markDirty();
                eventHub.publishState(block);
                runSync(() -> {
                    BlockVisualManager vm = this.visualManager;
                    if (vm != null) vm.updateVisual(block);
                });
                res = HttpResponse.json(200, block.toApiJson(false, tpsTracker.getTps(), req.transportName));
            }
        }
        // POST/PUT /api/v1/blocks/{id}/faces -> batch set faces (IRON+)
        else if (parts.length == 2 && "faces".equals(parts[1]) && ("POST".equals(req.method) || "PUT".equals(req.method))) {
            if (block.getMode() != BlockMode.OUTPUT) {
                res = HttpResponse.error(400, "Cannot write redstone output on an INPUT mode block");
            } else if (!block.isEnabled()) {
                res = HttpResponse.error(403, "This APIBlock is currently disabled by an administrator");
            } else if (!tier.supportsBatchFaces()) {
                res = HttpResponse.error(403, tier.getZhName() + "等级不支持批量设置多面，请升级至铁制 (IRON) 或更高等级。");
            } else if (block.isDepleted()) {
                res = depletedError(block);
            } else {
                res = handleBatchFaces(block, req);
            }
        }
        // /api/v1/blocks/{id}/faces/{face}
        else if (parts.length == 3 && "faces".equals(parts[1])) {
            BlockFaceDir dir = BlockFaceDir.fromApiName(parts[2]);
            if (dir == null) {
                res = HttpResponse.error(400, "Invalid face. Use north, south, east, west, up, or down.");
            } else if ("GET".equals(req.method)) {
                if (block.isDepleted()) {
                    res = depletedError(block);
                } else {
                    consumeDurabilityAndSync(block, 1);
                    int rawPower = block.getFacePower(dir);
                    int power = tier.supportsAnalogSignal() ? rawPower : (rawPower > 0 ? 15 : 0);
                    if ("raw".equalsIgnoreCase(query.get("format"))) {
                        Map<String, String> h = new LinkedHashMap<>();
                        h.put("Content-Type", "text/plain; charset=utf-8");
                        res = new HttpResponse(200, h, String.valueOf(power));
                    } else {
                        JsonObject obj = new JsonObject();
                        obj.addProperty("id", block.getId());
                        obj.addProperty("mode", block.getMode().name());
                        obj.addProperty("tier", tier.name());
                        obj.addProperty("face", dir.getApiName());
                        obj.addProperty("power", power);
                        obj.addProperty("on", power > 0);
                        obj.addProperty("chunkLoaded", block.isChunkLoaded());
                        obj.addProperty("durability", block.getDurability());
                        res = HttpResponse.json(200, obj);
                    }
                }
            } else if ("POST".equals(req.method) || "PUT".equals(req.method) || "PATCH".equals(req.method)) {
                if (block.getMode() != BlockMode.OUTPUT) {
                    res = HttpResponse.error(400, "Cannot write redstone output on an INPUT mode block");
                } else if (!block.isEnabled()) {
                    res = HttpResponse.error(403, "This APIBlock is currently disabled by an administrator");
                } else if (block.isDepleted()) {
                    res = depletedError(block);
                } else {
                    res = handleSingleFaceWrite(block, dir, req);
                }
            } else {
                res = HttpResponse.error(405, "Method not allowed");
            }
        } else {
            res = HttpResponse.error(404, "Unknown block endpoint");
        }

        res.headers.put("X-RateLimit-Remaining", String.valueOf(decision.remaining));
        res.headers.put("X-Server-TPS", String.valueOf(round1(tpsTracker.getTps())));
        return res;
    }

    private HttpResponse handleSingleFaceWrite(ApiBlockData block, BlockFaceDir dir, HttpRequest req) {
        JsonObject body = parseJsonObject(req.body);
        if (body == null) {
            return HttpResponse.error(400, "Expected JSON body, e.g. {\"power\": 15} or {\"on\": true}");
        }

        Integer targetPower = null;
        if (body.has("power") && !body.get("power").isJsonNull()) {
            targetPower = ApiBlockData.clampPower(body.get("power").getAsInt());
        } else if (body.has("on") && !body.get("on").isJsonNull()) {
            targetPower = body.get("on").getAsBoolean() ? 15 : 0;
        }

        if (targetPower == null) {
            return HttpResponse.error(400, "Specify 'power' (0-15) or 'on' (boolean)");
        }

        BlockTier tier = block.getTier();
        if (!tier.supportsAnalogSignal() && targetPower != 0 && targetPower != 15) {
            return HttpResponse.error(403, tier.getZhName() + "等级仅支持开关信号 (0 或 15)，请升级至石制 (STONE) 解锁 0-15 精确模拟强度。");
        }

        long durationMs = 0L;
        if (body.has("durationMs") && !body.get("durationMs").isJsonNull()) {
            durationMs = Math.max(0L, body.get("durationMs").getAsLong());
            if (durationMs > 0 && !tier.supportsPulse()) {
                return HttpResponse.error(403, tier.getZhName() + "等级不支持脉冲输出 (durationMs)，请升级至石制 (STONE) 或更高等级。");
            }
        }

        consumeDurabilityAndSync(block, 1);
        if (redstoneEngine != null) {
            redstoneEngine.setOutputPower(block, dir, targetPower, durationMs);
        } else {
            block.setFacePower(dir, targetPower);
        }
        return HttpResponse.json(200, block.toApiJson(false, tpsTracker.getTps(), req.transportName));
    }

    private HttpResponse handleBatchFaces(ApiBlockData block, HttpRequest req) {
        JsonObject body = parseJsonObject(req.body);
        if (body == null) {
            return HttpResponse.error(400, "Expected JSON body with 'faces' object");
        }
        JsonObject facesObj = body.has("faces") && body.get("faces").isJsonObject()
                ? body.getAsJsonObject("faces")
                : body;

        long durationMs = body.has("durationMs") && !body.get("durationMs").isJsonNull()
                ? Math.max(0L, body.get("durationMs").getAsLong())
                : 0L;

        int applied = 0;
        for (Map.Entry<String, JsonElement> entry : facesObj.entrySet()) {
            BlockFaceDir dir = BlockFaceDir.fromApiName(entry.getKey());
            if (dir == null || entry.getValue().isJsonNull()) continue;
            int p;
            if (entry.getValue().isJsonPrimitive() && entry.getValue().getAsJsonPrimitive().isBoolean()) {
                p = entry.getValue().getAsBoolean() ? 15 : 0;
            } else {
                p = ApiBlockData.clampPower(entry.getValue().getAsInt());
            }
            if (redstoneEngine != null) {
                redstoneEngine.setOutputPower(block, dir, p, durationMs);
            } else {
                block.setFacePower(dir, p);
            }
            applied++;
        }

        if (applied == 0) {
            return HttpResponse.error(400, "No valid faces specified in payload");
        }
        consumeDurabilityAndSync(block, applied);
        return HttpResponse.json(200, block.toApiJson(false, tpsTracker.getTps(), req.transportName));
    }

    private void consumeDurabilityAndSync(ApiBlockData block, int cost) {
        boolean wasDepleted = block.isDepleted();
        block.consumeDurability(cost);
        repository.markDirty();
        if (!wasDepleted && block.isDepleted()) {
            if (redstoneEngine != null && block.getMode() == BlockMode.OUTPUT) {
                redstoneEngine.queueAllOutputFaces(block);
            }
            runSync(() -> {
                BlockVisualManager vm = this.visualManager;
                if (vm != null) vm.updateVisual(block);
            });
            eventHub.publishState(block);
        }
    }

    private static HttpResponse depletedError(ApiBlockData block) {
        return HttpResponse.error(409,
                "APIBlock 耐久已耗尽 (0/" + block.getTier().getMaxDurability()
                        + ")！请在游戏内手持 " + block.getTier().getRepairLabel() + " 潜行右键方块即可修复。");
    }

    private HttpResponse handleAdminRoute(HttpRequest req, String path, String token) {
        AdminSessionManager.Session session = adminSessions.validate(token);
        if (session == null) {
            return HttpResponse.error(401, "Invalid or expired admin login token. Run /apiblock admin in-game.");
        }

        if ("/api/v1/admin/verify".equals(path) && "GET".equals(req.method)) {
            JsonObject ok = new JsonObject();
            ok.addProperty("ok", true);
            ok.addProperty("expiresAt", session.expiresAt);
            return HttpResponse.json(200, ok);
        }

        if ("/api/v1/admin/blocks".equals(path) && "GET".equals(req.method)) {
            return HttpResponse.json(200, buildAdminOverview(session, req.transportName));
        }

        if (path.startsWith("/api/v1/admin/blocks/")) {
            String rem = path.substring("/api/v1/admin/blocks/".length());
            String[] parts = rem.split("/");
            if (parts.length == 0 || parts[0].isEmpty()) {
                return HttpResponse.error(400, "Missing block ID");
            }
            String blockId = urlDecode(parts[0]);
            ApiBlockData block = repository.getById(blockId);
            if (block == null) {
                return HttpResponse.error(404, "Block not found");
            }

            if (parts.length == 1 && "DELETE".equals(req.method)) {
                repository.removeById(blockId);
                rateLimiter.evictBlock(blockId);
                runSync(() -> {
                    if (redstoneEngine != null) redstoneEngine.zeroAndDisconnectBlock(block);
                    BlockVisualManager vm = this.visualManager;
                    if (vm != null) vm.removeVisual(blockId);
                });
                eventHub.publishDeleted(blockId);
                JsonObject res = new JsonObject();
                res.addProperty("deleted", blockId);
                return HttpResponse.json(200, res);
            }

            if (parts.length == 2 && "POST".equals(req.method)) {
                String action = parts[1];
                if ("toggle".equals(action)) {
                    boolean next = !block.isEnabled();
                    block.setEnabled(next);
                    repository.markDirty();
                    if (!next && block.getMode() == BlockMode.OUTPUT && redstoneEngine != null) {
                        redstoneEngine.queueAllOutputFaces(block);
                    } else if (next && block.getMode() == BlockMode.OUTPUT && redstoneEngine != null) {
                        redstoneEngine.queueAllOutputFaces(block);
                    }
                    runSync(() -> {
                        BlockVisualManager vm = this.visualManager;
                        if (vm != null) vm.updateVisual(block);
                    });
                    eventHub.publishState(block);
                    return HttpResponse.json(200, block.toApiJson(true, tpsTracker.getTps(), req.transportName));
                }
                if ("zero".equals(action)) {
                    block.zeroAllFaces();
                    repository.markDirty();
                    if (redstoneEngine != null && block.getMode() == BlockMode.OUTPUT) {
                        redstoneEngine.queueAllOutputFaces(block);
                    }
                    eventHub.publishState(block);
                    return HttpResponse.json(200, block.toApiJson(true, tpsTracker.getTps(), req.transportName));
                }
                if ("regen".equals(action)) {
                    block.setToken(BlockRepository.generateSecretToken());
                    repository.markDirty();
                    return HttpResponse.json(200, block.toApiJson(true, tpsTracker.getTps(), req.transportName));
                }
                if ("repair".equals(action)) {
                    block.repairFull();
                    repository.markDirty();
                    if (redstoneEngine != null && block.getMode() == BlockMode.OUTPUT) {
                        redstoneEngine.queueAllOutputFaces(block);
                    }
                    runSync(() -> {
                        BlockVisualManager vm = this.visualManager;
                        if (vm != null) vm.updateVisual(block);
                    });
                    eventHub.publishState(block);
                    return HttpResponse.json(200, block.toApiJson(true, tpsTracker.getTps(), req.transportName));
                }
            }
        }

        return HttpResponse.error(404, "Unknown admin endpoint");
    }

    private JsonObject buildAdminOverview(AdminSessionManager.Session session, String transportName) {
        int total = 0, outCount = 0, inCount = 0, loaded = 0;
        JsonArray arr = new JsonArray();
        double tps = tpsTracker.getTps();

        for (ApiBlockData b : repository.listAll()) {
            total++;
            if (b.getMode() == BlockMode.OUTPUT) outCount++;
            else inCount++;
            if (b.isChunkLoaded()) loaded++;
            arr.add(b.toApiJson(true, tps, transportName));
        }

        TransportManager tm = this.transportManager;
        JsonObject metrics = new JsonObject();
        metrics.addProperty("tps", round1(tps));
        metrics.addProperty("totalBlocks", total);
        metrics.addProperty("outputBlocks", outCount);
        metrics.addProperty("inputBlocks", inCount);
        metrics.addProperty("loadedBlocks", loaded);
        metrics.addProperty("requestsLastMinute", rateLimiter.getRequestsLastMinute());
        metrics.addProperty("throttledLastMinute", rateLimiter.getThrottledLastMinute());
        metrics.addProperty("activeStreams", eventHub.countActiveStreams());
        metrics.addProperty("directEnabled", tm != null && tm.isDirectEnabled());
        metrics.addProperty("directPort", tm != null ? tm.getDirectPort() : 0);
        metrics.addProperty("workerEnabled", tm != null && tm.isWorkerEnabled());
        metrics.addProperty("workerConnected", tm != null && tm.isWorkerConnected());
        metrics.addProperty("mcVersion", serverVersion.getShortDisplay());
        metrics.addProperty("pluginVersion", plugin != null ? plugin.getDescription().getVersion() : "1.0.0");
        metrics.addProperty("uptimeSeconds", (System.currentTimeMillis() - startedAtMs) / 1000L);

        JsonObject out = new JsonObject();
        out.add("metrics", metrics);
        out.add("blocks", arr);
        out.addProperty("sessionExpiresAt", session.expiresAt);
        return out;
    }

    public boolean verifyBlockStreamAuth(String blockId, String token) {
        ApiBlockData block = repository.getById(blockId);
        if (block == null) return false;
        return BlockRepository.constantTimeEquals(token, block.getToken())
                || adminSessions.validate(token) != null;
    }

    public boolean verifyAdminStreamAuth(String token) {
        return adminSessions.validate(token) != null;
    }

    public String getBlockStateJson(String blockId, String transportName) {
        ApiBlockData block = repository.getById(blockId);
        if (block == null) return null;
        return block.toApiJson(false, tpsTracker.getTps(), transportName).toString();
    }

    private void runSync(Runnable task) {
        if (plugin != null && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    public static Map<String, String> parseQuery(String query) {
        if (query == null || query.isEmpty()) return Collections.emptyMap();
        Map<String, String> out = new HashMap<>();
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(urlDecode(pair.substring(0, eq)), urlDecode(pair.substring(eq + 1)));
            } else if (!pair.isEmpty()) {
                out.put(urlDecode(pair), "");
            }
        }
        return out;
    }

    public static String extractToken(Map<String, String> headers, Map<String, String> query) {
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if ("authorization".equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                    String v = e.getValue().trim();
                    if (v.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        return v.substring(7).trim();
                    }
                }
                if ("x-api-token".equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                    return e.getValue().trim();
                }
            }
        }
        return query != null ? query.getOrDefault("token", "") : "";
    }

    private static JsonObject parseJsonObject(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            JsonElement el = new JsonParser().parse(raw);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String trimTrailingSlash(String path) {
        if (path == null || path.isEmpty()) return "/";
        while (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return path;
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static int parseIntOrDefault(String val, int def) {
        if (val == null || val.isEmpty()) return def;
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
