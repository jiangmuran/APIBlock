package dev.apiblock;

import dev.apiblock.api.AdminSessionManager;
import dev.apiblock.api.ApiRouter;
import dev.apiblock.api.EventHub;
import dev.apiblock.command.ApiBlockCommand;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.crafting.CraftingGuard;
import dev.apiblock.crafting.ItemFactory;
import dev.apiblock.crafting.RecipeManager;
import dev.apiblock.lifecycle.BlockLifecycle;
import dev.apiblock.listener.BlockListener;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockMode;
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
import org.bukkit.ChatColor;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class APIBlockPlugin extends JavaPlugin {

    private ServerVersion serverVersion;
    private TpsTracker tpsTracker;
    private BlockRepository repository;
    private EventHub eventHub;
    private RateLimiter rateLimiter;
    private AdminSessionManager adminSessions;
    private RedstoneEngine redstoneEngine;
    private BlockVisualManager visualManager;
    private ItemFactory itemFactory;
    private RecipeManager recipeManager;
    private BlockLifecycle lifecycle;
    private ApiRouter apiRouter;
    private TransportManager transportManager;
    private BlockListener blockListener;
    private ChunkLeaseManager chunkLeaseManager;
    private WorldSensorService worldSensorService;
    private VoxelCameraService voxelCameraService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        FileConfiguration cfg = getConfig();

        serverVersion = ServerVersion.detect();
        getLogger().info("Starting APIBlock v" + getDescription().getVersion() + " on MC " + serverVersion);

        tpsTracker = new TpsTracker();
        repository = new BlockRepository(getDataFolder(), getLogger());
        repository.load();

        eventHub = new EventHub(tpsTracker);
        rateLimiter = new RateLimiter(
                tpsTracker,
                cfg.getDouble("limits.per-block-rps", 15.0),
                cfg.getDouble("limits.per-block-burst", 30.0),
                cfg.getDouble("limits.per-player-rps", 40.0),
                cfg.getDouble("limits.per-player-burst", 80.0),
                cfg.getDouble("limits.global-rps", 200.0),
                cfg.getDouble("limits.global-burst", 400.0),
                cfg.getBoolean("limits.tps-protection.enabled", true),
                cfg.getDouble("limits.tps-protection.soft-threshold", 18.5),
                cfg.getDouble("limits.tps-protection.hard-threshold", 16.0)
        );
        adminSessions = new AdminSessionManager(cfg.getInt("admin.session-ttl-minutes", 60));

        redstoneEngine = new RedstoneEngine(this, repository, eventHub);
        redstoneEngine.updateLimits(
                cfg.getInt("limits.max-redstone-updates-per-tick", 64),
                cfg.getLong("limits.max-pulse-duration-ms", 60_000L)
        );

        visualManager = new BlockVisualManager(
                serverVersion,
                repository,
                getLogger(),
                cfg.getBoolean("visuals.use-display-entities", true),
                cfg.getBoolean("visuals.show-floating-label", true),
                cfg.getBoolean("visuals.particles", true)
        );
        redstoneEngine.setVisualManager(visualManager);

        itemFactory = new ItemFactory(this);
        recipeManager = new RecipeManager(this, itemFactory);
        recipeManager.reload(
                cfg.getBoolean("recipes.enabled", true),
                cfg.getBoolean("recipes.allow-mode-conversion", true)
        );

        lifecycle = new BlockLifecycle(this, repository, rateLimiter, redstoneEngine, eventHub, getLogger());
        lifecycle.setVisualManager(visualManager);
        new CraftingGuard(this, itemFactory, recipeManager).register();

        apiRouter = new ApiRouter(
                this, serverVersion, repository, lifecycle, redstoneEngine,
                rateLimiter, tpsTracker, adminSessions, eventHub
        );

        chunkLeaseManager = new ChunkLeaseManager(this, tpsTracker, getLogger());
        worldSensorService = new WorldSensorService(this);
        voxelCameraService = new VoxelCameraService(this, tpsTracker);
        applyWorldFeatureConfig(cfg);
        apiRouter.setWorldServices(chunkLeaseManager, worldSensorService, voxelCameraService);

        transportManager = new TransportManager(
                apiRouter,
                eventHub,
                serverVersion,
                getDescription().getVersion(),
                tpsTracker,
                getResource("web/index.html"),
                getLogger()
        );
        apiRouter.setTransportManager(transportManager);
        transportManager.reload(cfg);

        blockListener = new BlockListener(
                this, repository, redstoneEngine, itemFactory, visualManager,
                transportManager, lifecycle, eventHub,
                cfg.getInt("limits.max-blocks-per-player", 16)
        );
        blockListener.setAllowPistonMove(cfg.getBoolean("physics.allow-piston-move", true));
        Bukkit.getPluginManager().registerEvents(blockListener, this);

        ApiBlockCommand cmd = new ApiBlockCommand(
                this, repository, itemFactory, adminSessions, transportManager,
                tpsTracker, rateLimiter, eventHub, visualManager, lifecycle
        );
        PluginCommand pluginCmd = getCommand("apiblock");
        if (pluginCmd != null) {
            pluginCmd.setExecutor(cmd);
            pluginCmd.setTabCompleter(cmd);
        }

        // Main-thread 1-tick heartbeat: updates TPS tracker + flushes coalesced Redstone I/O
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            tpsTracker.tick();
            redstoneEngine.tick();
        }, 1L, 1L);

        // Low-overhead particle tick & Crosshair Durability ActionBar HUD every 10 ticks (0.5s)
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            visualManager.tickParticles();
            tickDurabilityHud();
        }, 20L, 10L);
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            chunkLeaseManager.tickCleanup();
            lifecycle.sweepGhosts();
        }, 40L, 20L);
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, () -> rateLimiter.pruneIdleBuckets(), 6000L, 6000L);

        // Initialize already-loaded chunks after worlds finish booting
        Bukkit.getScheduler().runTaskLater(this, this::bootstrapLoadedBlocks, 5L);
    }

    private void bootstrapLoadedBlocks() {
        int purged = visualManager.purgeOrphanVisuals();
        if (purged > 0) {
            getLogger().info("Cleaned up " + purged + " orphaned APIBlock visual entities from previous session.");
        }
        for (ApiBlockData data : repository.listAll()) {
            World world = Bukkit.getWorld(data.getWorld());
            boolean loaded = world != null && world.isChunkLoaded(data.getChunkX(), data.getChunkZ());
            data.setChunkLoaded(loaded);
            if (!loaded) continue;
            visualManager.ensureVisual(data);
            if (data.getMode() == BlockMode.OUTPUT) {
                redstoneEngine.queueAllOutputFaces(data);
            } else {
                redstoneEngine.markInputDirty(data.getId());
            }
        }
    }

    /**
     * Fast crosshair durability HUD: looking at any APIBlock within 6 blocks instantly displays
     * its Tier, colored durability bar, and live max redstone signal on the ActionBar!
     */
    private void tickDurabilityHud() {
        if (repository.size() == 0) return;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Block target = p.getTargetBlockExact(6);
            if (target == null) continue;
            ApiBlockData data = repository.getAt(target.getWorld().getName(), target.getX(), target.getY(), target.getZ());
            if (data == null) continue;

            int maxP = 0;
            for (int v : data.snapshotPowers()) {
                if (v > maxP) maxP = v;
            }
            String icon = data.getMode() == BlockMode.OUTPUT ? ChatColor.RED + "◆" : ChatColor.AQUA + "◈";
            String durPart;
            if (data.isInfiniteDurability()) {
                durPart = ChatColor.LIGHT_PURPLE + "∞ 无限耐久";
            } else {
                int pct = (int) Math.round(data.getDurabilityRatio() * 100.0);
                durPart = ItemFactory.formatDurabilityBar(data.getDurability(), data.getTier().getMaxDurability())
                        + ChatColor.WHITE + " " + pct + "% "
                        + ChatColor.GRAY + "(" + data.getDurability() + "/" + data.getTier().getMaxDurability() + ")";
            }
            BlockListener.sendActionBar(p,
                    icon + " " + data.getTier().getColor() + "[" + data.getTier().getZhName() + "] "
                            + ChatColor.WHITE + data.getLabel()
                            + ChatColor.DARK_GRAY + " | " + durPart
                            + ChatColor.DARK_GRAY + " | " + ChatColor.YELLOW + "信号:" + maxP);
        }
    }

    public void reloadPluginConfig() {
        reloadConfig();
        FileConfiguration cfg = getConfig();
        rateLimiter.updateConfig(
                cfg.getDouble("limits.per-block-rps", 15.0),
                cfg.getDouble("limits.per-block-burst", 30.0),
                cfg.getDouble("limits.per-player-rps", 40.0),
                cfg.getDouble("limits.per-player-burst", 80.0),
                cfg.getDouble("limits.global-rps", 200.0),
                cfg.getDouble("limits.global-burst", 400.0),
                cfg.getBoolean("limits.tps-protection.enabled", true),
                cfg.getDouble("limits.tps-protection.soft-threshold", 18.5),
                cfg.getDouble("limits.tps-protection.hard-threshold", 16.0)
        );
        adminSessions.setTtlMinutes(cfg.getInt("admin.session-ttl-minutes", 60));
        redstoneEngine.updateLimits(
                cfg.getInt("limits.max-redstone-updates-per-tick", 64),
                cfg.getLong("limits.max-pulse-duration-ms", 60_000L)
        );
        blockListener.setMaxBlocksPerPlayer(cfg.getInt("limits.max-blocks-per-player", 16));
        blockListener.setAllowPistonMove(cfg.getBoolean("physics.allow-piston-move", true));
        applyWorldFeatureConfig(cfg);
        recipeManager.reload(
                cfg.getBoolean("recipes.enabled", true),
                cfg.getBoolean("recipes.allow-mode-conversion", true)
        );
        // Rebuild visuals from scratch so toggled options also apply to blocks that are already placed
        visualManager.removeAllVisuals();
        visualManager.updateSettings(
                cfg.getBoolean("visuals.use-display-entities", true),
                cfg.getBoolean("visuals.show-floating-label", true),
                cfg.getBoolean("visuals.particles", true)
        );
        bootstrapLoadedBlocks();
        transportManager.reload(cfg);
    }

    private void applyWorldFeatureConfig(FileConfiguration cfg) {
        chunkLeaseManager.updateConfig(
                cfg.getBoolean("chunk-loading.enabled", true),
                cfg.getBoolean("chunk-loading.auto-load-on-api", true),
                cfg.getInt("chunk-loading.default-lease-seconds", 30),
                cfg.getInt("chunk-loading.max-lease-seconds", 300),
                cfg.getInt("chunk-loading.max-global-chunks", 16),
                cfg.getInt("chunk-loading.max-per-player-chunks", 2),
                cfg.getDouble("chunk-loading.min-tps", 17.0)
        );
        worldSensorService.updateConfig(
                cfg.getBoolean("sensors.enabled", true),
                cfg.getBoolean("sensors.container-summary", true),
                cfg.getBoolean("sensors.entity-radar.enabled", true),
                cfg.getDouble("sensors.entity-radar.max-radius", 8.0),
                cfg.getBoolean("sensors.entity-radar.expose-player-names", false),
                cfg.getBoolean("sensors.local-scan.enabled", true),
                cfg.getInt("sensors.local-scan.max-radius", 3),
                cfg.getBoolean("sensors.local-scan.hide-buried-ores", true)
        );
        voxelCameraService.updateConfig(
                cfg.getBoolean("camera.enabled", true),
                cfg.getInt("camera.max-width", 48),
                cfg.getInt("camera.max-height", 32),
                cfg.getInt("camera.max-distance", 18),
                cfg.getLong("camera.cooldown-ms", 1500L),
                cfg.getDouble("camera.min-tps", 17.0)
        );
    }

    @Override
    public void onDisable() {
        if (chunkLeaseManager != null) {
            chunkLeaseManager.shutdown();
        }
        if (transportManager != null) {
            transportManager.stopAll();
        }
        if (visualManager != null) {
            visualManager.removeAllVisuals();
        }
        if (recipeManager != null) {
            recipeManager.unregisterAll();
        }
        if (redstoneEngine != null) {
            redstoneEngine.settlePulses();
        }
        if (repository != null) {
            repository.shutdown();
        }
    }

    public ServerVersion getServerVersion() {
        return serverVersion;
    }

    public BlockListener getBlockListener() {
        return blockListener;
    }
}
