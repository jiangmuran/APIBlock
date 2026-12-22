package dev.apiblock.world;

import dev.apiblock.model.ApiBlockData;
import dev.apiblock.ratelimit.TpsTracker;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Budgeted, TPS-aware on-demand chunk loader for APIBlocks.
 *
 * Allows API reads/writes to wake unloaded chunks temporarily (e.g. remote farm control,
 * flying machines, large technical contraptions) while strictly capping global and per-player
 * force-loaded chunks and auto-releasing leases on expiry or TPS drop.
 */
public final class ChunkLeaseManager {

    private static final class Lease {
        final String worldName;
        final int chunkX;
        final int chunkZ;
        final UUID ownerUuid;
        final String blockId;
        volatile long expiresAtMs;

        Lease(String worldName, int chunkX, int chunkZ, UUID ownerUuid, String blockId, long expiresAtMs) {
            this.worldName = worldName;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.ownerUuid = ownerUuid;
            this.blockId = blockId;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final Plugin plugin;
    private final TpsTracker tpsTracker;
    private final Logger logger;

    private volatile boolean enabled = true;
    private volatile boolean autoLoadOnApi = true;
    private volatile int defaultLeaseSec = 30;
    private volatile int maxLeaseSec = 300;
    private volatile int maxGlobalChunks = 16;
    private volatile int maxPerPlayerChunks = 2;
    private volatile double minTpsToLoad = 17.0;

    // Keyed by "world:chunkX:chunkZ"
    private final ConcurrentHashMap<String, Lease> leases = new ConcurrentHashMap<>();

    public ChunkLeaseManager(Plugin plugin, TpsTracker tpsTracker, Logger logger) {
        this.plugin = plugin;
        this.tpsTracker = tpsTracker;
        this.logger = logger;
    }

    public void updateConfig(
            boolean enabled,
            boolean autoLoadOnApi,
            int defaultLeaseSec,
            int maxLeaseSec,
            int maxGlobalChunks,
            int maxPerPlayerChunks,
            double minTpsToLoad
    ) {
        this.enabled = enabled;
        this.autoLoadOnApi = autoLoadOnApi;
        this.defaultLeaseSec = Math.max(5, defaultLeaseSec);
        this.maxLeaseSec = Math.max(this.defaultLeaseSec, maxLeaseSec);
        this.maxGlobalChunks = Math.max(1, maxGlobalChunks);
        this.maxPerPlayerChunks = Math.max(1, maxPerPlayerChunks);
        this.minTpsToLoad = minTpsToLoad;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isAutoLoadOnApi() {
        return enabled && autoLoadOnApi;
    }

    public int getActiveLeaseCount() {
        return leases.size();
    }

    public long getLeaseExpiry(ApiBlockData data) {
        Lease l = leases.get(chunkKey(data.getWorld(), data.getChunkX(), data.getChunkZ()));
        return l != null ? l.expiresAtMs : 0L;
    }

    /**
     * Ensures the block's chunk is loaded and optionally grants a force-load TTL lease.
     * Safe to call from async HTTP/WebSocket threads; marshals the Bukkit call onto the main thread.
     */
    public boolean ensureLoaded(ApiBlockData data, int requestedSeconds) {
        if (data == null || plugin == null || Bukkit.getServer() == null) return false;
        if (!enabled) return data.isChunkLoaded();

        int leaseSec = requestedSeconds > 0
                ? Math.min(requestedSeconds, maxLeaseSec)
                : defaultLeaseSec;

        if (Bukkit.isPrimaryThread()) {
            return ensureLoadedOnMainThread(data, leaseSec);
        }

        CompletableFuture<Boolean> future = new CompletableFuture<>();
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                future.complete(ensureLoadedOnMainThread(data, leaseSec));
            } catch (Throwable t) {
                future.complete(false);
            }
        });
        try {
            return future.get(2500, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return data.isChunkLoaded();
        }
    }

    private boolean ensureLoadedOnMainThread(ApiBlockData data, int leaseSec) {
        World world = Bukkit.getWorld(data.getWorld());
        if (world == null) {
            data.setChunkLoaded(false);
            return false;
        }

        int cx = data.getChunkX();
        int cz = data.getChunkZ();
        String key = chunkKey(data.getWorld(), cx, cz);

        // If already loaded and we didn't ask for an explicit extension beyond default, still check lease
        boolean alreadyLoaded = world.isChunkLoaded(cx, cz);
        Lease existing = leases.get(key);
        long newExpiry = System.currentTimeMillis() + leaseSec * 1000L;

        if (existing != null) {
            existing.expiresAtMs = Math.max(existing.expiresAtMs, newExpiry);
            data.setChunkLeaseUntil(existing.expiresAtMs);
            if (!alreadyLoaded) {
                world.getChunkAt(cx, cz).setForceLoaded(true);
            }
            data.setChunkLoaded(true);
            return true;
        }

        // TPS protection: refuse to force-load NEW chunks when server is struggling
        if (tpsTracker.getTps() < minTpsToLoad) {
            data.setChunkLoaded(alreadyLoaded);
            return alreadyLoaded;
        }

        // Enforce global and per-player chunk lease quotas
        if (leases.size() >= maxGlobalChunks) {
            data.setChunkLoaded(alreadyLoaded);
            return alreadyLoaded;
        }
        int ownerCount = 0;
        for (Lease l : leases.values()) {
            if (l.ownerUuid.equals(data.getOwnerUuid())) ownerCount++;
        }
        if (ownerCount >= maxPerPlayerChunks) {
            data.setChunkLoaded(alreadyLoaded);
            return alreadyLoaded;
        }

        Chunk chunk = world.getChunkAt(cx, cz);
        chunk.setForceLoaded(true);
        Lease lease = new Lease(data.getWorld(), cx, cz, data.getOwnerUuid(), data.getId(), newExpiry);
        leases.put(key, lease);
        data.setChunkLoaded(true);
        data.setChunkLeaseUntil(newExpiry);
        return true;
    }

    /**
     * Called periodically (e.g. every 20 ticks) on the main thread to expire old leases
     * and emergency-release force-loaded chunks if TPS drops.
     */
    public void tickCleanup() {
        if (leases.isEmpty()) return;
        long now = System.currentTimeMillis();
        boolean emergency = tpsTracker.getTps() < (minTpsToLoad - 1.0);

        Iterator<Map.Entry<String, Lease>> it = leases.entrySet().iterator();
        while (it.hasNext()) {
            Lease lease = it.next().getValue();
            if (emergency || now >= lease.expiresAtMs) {
                releaseChunkOnMain(lease);
                it.remove();
            }
        }
        if (emergency && logger != null) {
            logger.warning("TPS dropped below safety threshold; released temporary APIBlock chunk leases.");
        }
    }

    public void releaseForBlock(String blockId) {
        Iterator<Map.Entry<String, Lease>> it = leases.entrySet().iterator();
        while (it.hasNext()) {
            Lease l = it.next().getValue();
            if (l.blockId.equals(blockId)) {
                releaseChunkOnMain(l);
                it.remove();
            }
        }
    }

    public void shutdown() {
        for (Lease lease : leases.values()) {
            try {
                releaseChunkOnMain(lease);
            } catch (Throwable ignored) {
            }
        }
        leases.clear();
    }

    private void releaseChunkOnMain(Lease lease) {
        World world = Bukkit.getWorld(lease.worldName);
        if (world != null) {
            world.setChunkForceLoaded(lease.chunkX, lease.chunkZ, false);
        }
    }

    private static String chunkKey(String world, int cx, int cz) {
        return world + ":" + cx + ":" + cz;
    }
}
