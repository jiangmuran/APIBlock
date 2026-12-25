package dev.apiblock.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.apiblock.api.ApiRouter.HttpRequest;
import dev.apiblock.api.ApiRouter.HttpResponse;
import dev.apiblock.lifecycle.BlockLifecycle;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockMode;
import dev.apiblock.ratelimit.RateLimiter;
import dev.apiblock.ratelimit.TpsTracker;
import dev.apiblock.redstone.RedstoneEngine;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.transport.TransportManager;

/** {@code /api/v1/admin/...}: fleet overview and per-block administration. */
final class AdminRoutes {

    private final ApiRouter router;
    private final BlockRepository repository;
    private final BlockLifecycle lifecycle;
    private final RedstoneEngine redstoneEngine;
    private final RateLimiter rateLimiter;
    private final TpsTracker tpsTracker;
    private final EventHub eventHub;
    private final long startedAtMs = System.currentTimeMillis();
    private volatile TransportManager transportManager;

    AdminRoutes(
            ApiRouter router,
            BlockRepository repository,
            BlockLifecycle lifecycle,
            RedstoneEngine redstoneEngine,
            RateLimiter rateLimiter,
            TpsTracker tpsTracker,
            EventHub eventHub
    ) {
        this.router = router;
        this.repository = repository;
        this.lifecycle = lifecycle;
        this.redstoneEngine = redstoneEngine;
        this.rateLimiter = rateLimiter;
        this.tpsTracker = tpsTracker;
        this.eventHub = eventHub;
    }

    void setTransportManager(TransportManager transportManager) {
        this.transportManager = transportManager;
    }

    HttpResponse handle(HttpRequest req, String[] segments, AdminSessionManager.Session session) {
        if (segments.length == 1 && "verify".equals(segments[0]) && req.is("GET")) {
            JsonObject ok = new JsonObject();
            ok.addProperty("ok", true);
            ok.addProperty("expiresAt", session.expiresAt);
            return HttpResponse.json(200, ok);
        }
        if ("blocks".equals(segments[0])) {
            if (segments.length == 1 && req.is("GET")) return overview(req, session);
            if (segments.length == 2 && req.is("DELETE")) return delete(find(segments[1]));
            if (segments.length == 3 && req.is("POST")) return act(req, find(segments[1]), segments[2]);
        }
        throw new ApiException(404, "Unknown admin endpoint");
    }

    private ApiBlockData find(String id) {
        ApiBlockData block = repository.getById(id);
        if (block == null) throw new ApiException(404, "APIBlock not found");
        return block;
    }

    private HttpResponse delete(ApiBlockData block) {
        lifecycle.unregister(block);
        JsonObject out = new JsonObject();
        out.addProperty("deleted", block.getId());
        return HttpResponse.json(200, out);
    }

    private HttpResponse act(HttpRequest req, ApiBlockData block, String action) {
        switch (action) {
            case "toggle":
                block.setEnabled(!block.isEnabled());
                break;
            case "zero":
                block.zeroAllFaces();
                break;
            case "repair":
                block.repairFull();
                break;
            case "regen":
                lifecycle.rotateToken(block);
                break;
            default:
                throw new ApiException(404, "Unknown admin action");
        }
        if (!"regen".equals(action)) {
            repository.markDirty();
            if (redstoneEngine != null && block.getMode() == BlockMode.OUTPUT) {
                redstoneEngine.queueAllOutputFaces(block);
            }
            lifecycle.announce(block);
        }
        return HttpResponse.json(200, block.toApiJson(true, tpsTracker.getTps(), req.transportName));
    }

    private HttpResponse overview(HttpRequest req, AdminSessionManager.Session session) {
        int outputs = 0;
        int inputs = 0;
        int loaded = 0;
        double tps = tpsTracker.getTps();
        JsonArray blocks = new JsonArray();
        for (ApiBlockData b : repository.listAll()) {
            if (b.getMode() == BlockMode.OUTPUT) outputs++;
            else inputs++;
            if (b.isChunkLoaded()) loaded++;
            blocks.add(b.toApiJson(true, tps, req.transportName));
        }

        TransportManager tm = this.transportManager;
        JsonObject metrics = new JsonObject();
        metrics.addProperty("tps", ApiRouter.round1(tps));
        metrics.addProperty("totalBlocks", outputs + inputs);
        metrics.addProperty("outputBlocks", outputs);
        metrics.addProperty("inputBlocks", inputs);
        metrics.addProperty("loadedBlocks", loaded);
        metrics.addProperty("requestsLastMinute", rateLimiter.getRequestsLastMinute());
        metrics.addProperty("throttledLastMinute", rateLimiter.getThrottledLastMinute());
        metrics.addProperty("activeStreams", eventHub.countActiveStreams());
        metrics.addProperty("directEnabled", tm != null && tm.isDirectEnabled());
        metrics.addProperty("directPort", tm != null ? tm.getDirectPort() : 0);
        metrics.addProperty("workerEnabled", tm != null && tm.isWorkerEnabled());
        metrics.addProperty("workerConnected", tm != null && tm.isWorkerConnected());
        metrics.addProperty("mcVersion", router.mcVersion());
        metrics.addProperty("pluginVersion", router.pluginVersion());
        metrics.addProperty("uptimeSeconds", (System.currentTimeMillis() - startedAtMs) / 1000L);

        JsonObject out = new JsonObject();
        out.add("metrics", metrics);
        out.add("blocks", blocks);
        out.addProperty("sessionExpiresAt", session.expiresAt);
        return HttpResponse.json(200, out);
    }
}
