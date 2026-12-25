package dev.apiblock.lifecycle;

import dev.apiblock.api.EventHub;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.ratelimit.RateLimiter;
import dev.apiblock.redstone.RedstoneEngine;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.visual.BlockVisualManager;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Single owner of "this APIBlock stops existing" and "this APIBlock's key changes".
 *
 * Commands, world listeners and the admin API all go through here, so registry, redstone,
 * visuals, rate-limit buckets and live streams can never drift apart.
 */
public final class BlockLifecycle {

    /** Consecutive one-second sweeps a block must be missing before its registration is dropped. */
    private static final int GHOST_STRIKES = 3;

    private final Plugin plugin;
    private final BlockRepository repository;
    private final RateLimiter rateLimiter;
    private final RedstoneEngine redstoneEngine;
    private final EventHub eventHub;
    private final Logger logger;
    private volatile BlockVisualManager visualManager;

    // Main thread only
    private final Map<String, Integer> ghostStrikes = new HashMap<>();

    public BlockLifecycle(
            Plugin plugin,
            BlockRepository repository,
            RateLimiter rateLimiter,
            RedstoneEngine redstoneEngine,
            EventHub eventHub,
            Logger logger
    ) {
        this.plugin = plugin;
        this.repository = repository;
        this.rateLimiter = rateLimiter;
        this.redstoneEngine = redstoneEngine;
        this.eventHub = eventHub;
        this.logger = logger;
    }

    public void setVisualManager(BlockVisualManager visualManager) {
        this.visualManager = visualManager;
    }

    /**
     * Unregisters a block and revokes its link. Safe from any thread; world changes run on the main thread.
     * Returns false when another caller already removed it, so items are never dropped twice.
     */
    public boolean unregister(ApiBlockData data) {
        if (repository.removeById(data.getId()) == null) return false;
        rateLimiter.evictBlock(data.getId());
        runSync(() -> {
            if (redstoneEngine != null) redstoneEngine.zeroAndDisconnectBlock(data);
            BlockVisualManager vm = this.visualManager;
            if (vm != null) vm.removeVisual(data.getId());
        });
        eventHub.publishDeleted(data.getId());
        return true;
    }

    /** Issues a fresh key and disconnects every live stream that was opened with the old one. */
    public void rotateToken(ApiBlockData data) {
        data.setToken(BlockRepository.generateSecretToken());
        repository.markDirty();
        eventHub.publishRevoked(data.getId());
    }

    /** Refreshes in-world visuals and pushes the current state to live streams. */
    public void announce(ApiBlockData data) {
        runSync(() -> {
            BlockVisualManager vm = this.visualManager;
            if (vm != null) vm.updateVisual(data);
        });
        eventHub.publishState(data);
    }

    /**
     * Drops registrations whose block vanished without an event (/setblock, WorldEdit, other plugins).
     * Deliberately conservative: only air or liquid counts as "gone", and only after several sweeps.
     */
    public void sweepGhosts() {
        List<ApiBlockData> ghosts = new ArrayList<>();
        for (ApiBlockData data : repository.listAll()) {
            World world = Bukkit.getWorld(data.getWorld());
            if (world == null || !world.isChunkLoaded(data.getChunkX(), data.getChunkZ())) continue;
            Material type = world.getBlockAt(data.getX(), data.getY(), data.getZ()).getType();
            if (!type.isAir() && type != Material.WATER && type != Material.LAVA) {
                ghostStrikes.remove(data.getId());
            } else if (ghostStrikes.merge(data.getId(), 1, Integer::sum) >= GHOST_STRIKES) {
                ghosts.add(data);
            }
        }
        for (ApiBlockData ghost : ghosts) {
            ghostStrikes.remove(ghost.getId());
            if (unregister(ghost)) {
                logger.info("Unregistered " + ghost.getId() + ": no block left at "
                        + ghost.getWorld() + " (" + ghost.getX() + ", " + ghost.getY() + ", " + ghost.getZ() + ").");
            }
        }
        ghostStrikes.keySet().removeIf(id -> repository.getById(id) == null);
    }

    private void runSync(Runnable task) {
        if (plugin == null || Bukkit.getServer() == null) return;
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
