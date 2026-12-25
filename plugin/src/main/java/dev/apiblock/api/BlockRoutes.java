package dev.apiblock.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.apiblock.api.ApiRouter.HttpRequest;
import dev.apiblock.api.ApiRouter.HttpResponse;
import dev.apiblock.lifecycle.BlockLifecycle;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import dev.apiblock.ratelimit.RateLimiter;
import dev.apiblock.ratelimit.TpsTracker;
import dev.apiblock.redstone.RedstoneEngine;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.world.ChunkLeaseManager;
import dev.apiblock.world.VoxelCameraService;
import dev.apiblock.world.WorldSensorService;

import java.util.EnumMap;
import java.util.Map;

/**
 * {@code /api/v1/blocks/{id}/...}: everything a block's own key unlocks.
 *
 * Durability is only charged once an operation has actually succeeded.
 */
final class BlockRoutes {

    private static final int COST_READ = 1;
    private static final int COST_SCAN = 3;
    private static final int COST_SNAPSHOT = 5;
    private static final int COST_CHUNK = 10;
    private static final int AUTO_LOAD_SECONDS = 30;

    private final BlockRepository repository;
    private final BlockLifecycle lifecycle;
    private final RedstoneEngine redstoneEngine;
    private final RateLimiter rateLimiter;
    private final TpsTracker tpsTracker;
    private final EventHub eventHub;
    private volatile ChunkLeaseManager chunkLeases;
    private volatile WorldSensorService sensors;
    private volatile VoxelCameraService camera;

    BlockRoutes(
            BlockRepository repository,
            BlockLifecycle lifecycle,
            RedstoneEngine redstoneEngine,
            RateLimiter rateLimiter,
            TpsTracker tpsTracker,
            EventHub eventHub
    ) {
        this.repository = repository;
        this.lifecycle = lifecycle;
        this.redstoneEngine = redstoneEngine;
        this.rateLimiter = rateLimiter;
        this.tpsTracker = tpsTracker;
        this.eventHub = eventHub;
    }

    void setWorldServices(ChunkLeaseManager chunkLeases, WorldSensorService sensors, VoxelCameraService camera) {
        this.chunkLeases = chunkLeases;
        this.sensors = sensors;
        this.camera = camera;
    }

    HttpResponse handle(HttpRequest req, String[] segments, Map<String, String> query, ApiBlockData block) {
        BlockTier tier = block.getTier();
        RateLimiter.Decision decision = rateLimiter.check(
                block.getId(), block.getOwnerUuid(), !req.is("GET"), tier.getRps(), tier.getBurst());

        HttpResponse res;
        if (!decision.allowed) {
            res = HttpResponse.error(429, decision.reason);
            res.headers.put("Retry-After", String.valueOf(decision.retryAfterSec));
        } else {
            block.recordApiCall();
            try {
                res = route(req, segments, query, block);
            } catch (ApiException e) {
                // Keep rate-limit headers on client errors too
                res = HttpResponse.error(e.getStatus(), e.getMessage());
            }
        }
        res.headers.put("X-RateLimit-Remaining", String.valueOf(decision.remaining));
        res.headers.put("X-Server-TPS", String.valueOf(ApiRouter.round1(tpsTracker.getTps())));
        return res;
    }

    private HttpResponse route(HttpRequest req, String[] segments, Map<String, String> query, ApiBlockData block) {
        wakeChunkIfNeeded(block);

        if (segments.length == 1) {
            // Status never fails on depletion, so the Web UI can still show repair instructions
            if (req.is("GET")) return state(req, block);
            if (req.is("PATCH")) return rename(req, block);
            throw new ApiException(405, "Method not allowed");
        }

        boolean write = req.is("POST") || req.is("PUT");
        if (segments.length == 2) {
            switch (segments[1]) {
                case "sensors":
                    expect(req.is("GET"));
                    return readSensors(block);
                case "scan":
                    expect(req.is("GET"));
                    return scan(query, block);
                case "snapshot":
                    expect(req.is("GET"));
                    return snapshot(query, block);
                case "chunk":
                    expect(req.is("POST"));
                    return leaseChunk(req, block);
                case "faces":
                    expect(write);
                    return writeFaces(req, block);
                default:
                    break;
            }
        }
        if (segments.length == 3 && "faces".equals(segments[1])) {
            BlockFaceDir face = parseFace(segments[2]);
            if (req.is("GET")) return readFace(query, block, face);
            expect(write || req.is("PATCH"));
            return writeFace(req, block, face);
        }
        throw new ApiException(404, "Unknown block endpoint");
    }

    // ------------------------------------------------------------------ reads

    private HttpResponse state(HttpRequest req, ApiBlockData block) {
        return HttpResponse.json(200, block.toApiJson(false, tpsTracker.getTps(), req.transportName));
    }

    private HttpResponse readFace(Map<String, String> query, ApiBlockData block, BlockFaceDir face) {
        requireDurability(block);
        BlockTier tier = block.getTier();
        int raw = block.getFacePower(face);
        int power = tier.supportsAnalogSignal() ? raw : (raw > 0 ? 15 : 0);
        charge(block, COST_READ);
        if ("raw".equalsIgnoreCase(query.get("format"))) {
            return new HttpResponse(200, "text/plain; charset=utf-8", String.valueOf(power));
        }
        JsonObject obj = new JsonObject();
        obj.addProperty("id", block.getId());
        obj.addProperty("mode", block.getMode().name());
        obj.addProperty("tier", tier.name());
        obj.addProperty("face", face.getApiName());
        obj.addProperty("power", power);
        obj.addProperty("on", power > 0);
        obj.addProperty("chunkLoaded", block.isChunkLoaded());
        obj.addProperty("durability", block.getDurability());
        return HttpResponse.json(200, obj);
    }

    private HttpResponse readSensors(ApiBlockData block) {
        requireTier(block, block.getTier().supportsBasicSensors(),
                "等级不支持环境传感器。请升级至石制 (STONE) 解锁光照/天气，铁制 (IRON) 解锁邻接方块与箱子，钻石 (DIAMOND) 解锁实体雷达。");
        requireDurability(block);
        WorldSensorService service = this.sensors;
        if (service == null || !service.isSensorsEnabled()) {
            throw new ApiException(403, "World sensors are disabled on this server");
        }
        return chargeIfLoaded(block, COST_READ, service.readSensors(block));
    }

    private HttpResponse scan(Map<String, String> query, ApiBlockData block) {
        BlockTier tier = block.getTier();
        requireTier(block, tier.supportsLocalScan(), "等级不支持三维方块扫描，需要钻石 (DIAMOND) 或更高等级。");
        requireDurability(block);
        WorldSensorService service = this.sensors;
        if (service == null || !service.isScanEnabled()) {
            throw new ApiException(403, "Local block scanning is disabled on this server");
        }
        int radius = Math.min(tier.getMaxScanRadius(), intParam(query, "radius", 2));
        return chargeIfLoaded(block, COST_SCAN, service.scanNearby(block, radius));
    }

    private HttpResponse snapshot(Map<String, String> query, ApiBlockData block) {
        BlockTier tier = block.getTier();
        requireTier(block, tier.supportsVoxelCamera(), "等级不支持体素射线摄像头，需要钻石 (DIAMOND) 或更高等级。");
        requireDurability(block);
        VoxelCameraService service = this.camera;
        if (service == null || !service.isEnabled()) {
            throw new ApiException(403, "Voxel camera snapshot is disabled on this server");
        }
        BlockFaceDir face = parseFace(query.getOrDefault("face", "north"));
        int width = Math.min(tier.getMaxCamWidth(), intParam(query, "width", tier.getMaxCamWidth()));
        int height = Math.min(tier.getMaxCamHeight(), intParam(query, "height", tier.getMaxCamHeight()));
        VoxelCameraService.SnapshotResult snap =
                service.capture(block, face, width, height, intParam(query, "distance", 16));
        if (snap.status != 200) throw new ApiException(snap.status, snap.error);
        charge(block, COST_SNAPSHOT);
        return "svg".equalsIgnoreCase(query.get("format"))
                ? new HttpResponse(200, "image/svg+xml; charset=utf-8", snap.toSvg())
                : HttpResponse.json(200, snap.toJson(block.getId()));
    }

    // ----------------------------------------------------------------- writes

    private HttpResponse rename(HttpRequest req, ApiBlockData block) {
        String hint = "Expected JSON body with 'label'";
        JsonBody body = JsonBody.require(req.body, hint);
        if (!body.has("label")) throw new ApiException(400, hint);
        block.setLabel(ApiBlockData.sanitizeLabel(body.string("label"), block.getId()));
        repository.markDirty();
        lifecycle.announce(block);
        return state(req, block);
    }

    private HttpResponse writeFace(HttpRequest req, ApiBlockData block, BlockFaceDir face) {
        requireWritable(block);
        requireDurability(block);
        JsonBody body = JsonBody.require(req.body, "Expected JSON body, e.g. {\"power\": 15} or {\"on\": true}");
        int power;
        if (body.has("power")) {
            power = JsonBody.toPower("power", body.raw().get("power"));
        } else if (body.has("on")) {
            power = body.bool("on") ? 15 : 0;
        } else {
            throw new ApiException(400, "Specify 'power' (0-15) or 'on' (boolean)");
        }
        EnumMap<BlockFaceDir, Integer> powers = new EnumMap<>(BlockFaceDir.class);
        powers.put(face, power);
        return applyFaces(req, block, powers, body.integer("durationMs", 0L));
    }

    private HttpResponse writeFaces(HttpRequest req, ApiBlockData block) {
        requireWritable(block);
        requireTier(block, block.getTier().supportsBatchFaces(), "等级不支持批量设置多面，请升级至铁制 (IRON) 或更高等级。");
        requireDurability(block);
        JsonBody body = JsonBody.require(req.body, "Expected JSON body with 'faces' object");

        // Validate the whole payload before touching the world: a batch applies completely or not at all.
        JsonObject wrapped = body.objectOrNull("faces");
        JsonObject faces = wrapped != null ? wrapped : body.raw();
        EnumMap<BlockFaceDir, Integer> powers = new EnumMap<>(BlockFaceDir.class);
        for (Map.Entry<String, JsonElement> entry : faces.entrySet()) {
            BlockFaceDir face = BlockFaceDir.fromApiName(entry.getKey());
            if (face == null) {
                if (wrapped != null) throw new ApiException(400, "Unknown face '" + entry.getKey() + "'");
                continue;
            }
            if (!entry.getValue().isJsonNull()) {
                powers.put(face, JsonBody.toPower(entry.getKey(), entry.getValue()));
            }
        }
        if (powers.isEmpty()) throw new ApiException(400, "No valid faces specified in payload");
        return applyFaces(req, block, powers, body.integer("durationMs", 0L));
    }

    private HttpResponse applyFaces(HttpRequest req, ApiBlockData block, EnumMap<BlockFaceDir, Integer> powers, long durationMs) {
        BlockTier tier = block.getTier();
        for (int power : powers.values()) {
            requireTier(block, tier.supportsAnalogSignal() || power == 0 || power == 15,
                    "等级仅支持开关信号 (0 或 15)，请升级至石制 (STONE) 解锁 0-15 精确模拟强度。");
        }
        requireTier(block, durationMs <= 0 || tier.supportsPulse(),
                "等级不支持脉冲输出 (durationMs)，请升级至石制 (STONE) 或更高等级。");

        charge(block, powers.size());
        if (redstoneEngine != null) {
            redstoneEngine.setOutputPowers(block, powers, Math.max(0L, durationMs));
        } else {
            for (Map.Entry<BlockFaceDir, Integer> e : powers.entrySet()) {
                block.setFacePower(e.getKey(), e.getValue());
            }
            eventHub.publishState(block);
        }
        return state(req, block);
    }

    private HttpResponse leaseChunk(HttpRequest req, ApiBlockData block) {
        int maxSeconds = block.getTier().getChunkLeaseMaxSec();
        requireTier(block, maxSeconds > 0, "等级不支持按需区块强加载，需要钻石 (DIAMOND) 或更高等级。");
        requireDurability(block);
        ChunkLeaseManager leases = this.chunkLeases;
        if (leases == null || !leases.isEnabled()) {
            throw new ApiException(403, "On-demand chunk loading is disabled on this server");
        }
        long requested = JsonBody.optional(req.body).integer("keepLoadedSeconds", 30L);
        int seconds = (int) Math.max(5L, Math.min(maxSeconds, requested));
        boolean loaded = leases.ensureLoaded(block, seconds);
        if (block.getChunkLeaseUntil() <= System.currentTimeMillis()) {
            throw new ApiException(503, "未能获得区块租约：服务器 TPS 过低，或区块加载名额已用完，请稍后重试。");
        }
        charge(block, COST_CHUNK);

        JsonObject out = new JsonObject();
        out.addProperty("id", block.getId());
        out.addProperty("chunkLoaded", loaded);
        out.addProperty("chunkLeaseUntil", block.getChunkLeaseUntil());
        out.addProperty("activeGlobalLeases", leases.getActiveLeaseCount());
        out.addProperty("tierMaxLeaseSec", maxSeconds);
        return HttpResponse.json(200, out);
    }

    private void wakeChunkIfNeeded(ApiBlockData block) {
        ChunkLeaseManager leases = this.chunkLeases;
        int maxSeconds = block.getTier().getChunkLeaseMaxSec();
        if (leases != null && leases.isAutoLoadOnApi() && maxSeconds > 0 && !block.isChunkLoaded() && !block.isDepleted()) {
            leases.ensureLoaded(block, Math.min(AUTO_LOAD_SECONDS, maxSeconds));
        }
    }

    // ----------------------------------------------------------------- guards

    private static void expect(boolean methodMatches) {
        if (!methodMatches) throw new ApiException(405, "Method not allowed");
    }

    private static void requireTier(ApiBlockData block, boolean supported, String message) {
        if (!supported) throw new ApiException(403, block.getTier().getZhName() + message);
    }

    private static void requireWritable(ApiBlockData block) {
        if (block.getMode() != BlockMode.OUTPUT) {
            throw new ApiException(400, "Cannot write redstone output on an INPUT mode block");
        }
        if (!block.isEnabled()) {
            throw new ApiException(403, "This APIBlock is currently disabled by an administrator");
        }
    }

    private static void requireDurability(ApiBlockData block) {
        if (block.isDepleted()) {
            throw new ApiException(409, "APIBlock 耐久已耗尽 (0/" + block.getTier().getMaxDurability()
                    + ")！请在游戏内手持 " + block.getTier().getRepairLabel() + " 潜行右键方块即可修复。");
        }
    }

    private HttpResponse chargeIfLoaded(ApiBlockData block, int cost, JsonObject reading) {
        if (reading.get("chunkLoaded").getAsBoolean()) charge(block, cost);
        return HttpResponse.json(200, reading);
    }

    private void charge(ApiBlockData block, int cost) {
        boolean wasDepleted = block.isDepleted();
        block.consumeDurability(cost);
        repository.markDirty();
        if (!wasDepleted && block.isDepleted()) {
            if (redstoneEngine != null) redstoneEngine.queueAllOutputFaces(block);
            lifecycle.announce(block);
        }
    }

    private static BlockFaceDir parseFace(String name) {
        BlockFaceDir face = BlockFaceDir.fromApiName(name);
        if (face == null) throw new ApiException(400, "Invalid face. Use north, south, east, west, up, or down.");
        return face;
    }

    private static int intParam(Map<String, String> query, String key, int fallback) {
        String raw = query.get(key);
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new ApiException(400, "'" + key + "' must be an integer");
        }
    }
}
