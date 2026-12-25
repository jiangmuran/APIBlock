package dev.apiblock.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.apiblock.api.ApiException;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Fairness-guarded world sensor & bounded local block scanner for APIBlocks.
 *
 * Provides:
 *  - Coordinates, biome, time of day, weather
 *  - Light levels (total / sky / block) on block & all 6 faces
 *  - Adjacent 6-face block info (material, blockData, container comparator fill ratio)
 *  - Nearby entities proximity radar (bounded radius, respects invisibility/spectator)
 *  - Bounded 3D block scan (radius <= maxScanRadius, anti-X-Ray ore masking enabled by default!)
 */
public final class WorldSensorService {

    private final Plugin plugin;
    private volatile boolean sensorsEnabled = true;
    private volatile boolean containerSummaryEnabled = true;
    private volatile boolean entityRadarEnabled = true;
    private volatile double maxEntityRadius = 8.0;
    private volatile boolean exposePlayerNames = false;
    private volatile boolean scanEnabled = true;
    private volatile int maxScanRadius = 3;
    private volatile boolean hideOresInScan = true;

    public WorldSensorService(Plugin plugin) {
        this.plugin = plugin;
    }

    public void updateConfig(
            boolean sensorsEnabled,
            boolean containerSummaryEnabled,
            boolean entityRadarEnabled,
            double maxEntityRadius,
            boolean exposePlayerNames,
            boolean scanEnabled,
            int maxScanRadius,
            boolean hideOresInScan
    ) {
        this.sensorsEnabled = sensorsEnabled;
        this.containerSummaryEnabled = containerSummaryEnabled;
        this.entityRadarEnabled = entityRadarEnabled;
        this.maxEntityRadius = Math.max(1.0, Math.min(16.0, maxEntityRadius));
        this.exposePlayerNames = exposePlayerNames;
        this.scanEnabled = scanEnabled;
        this.maxScanRadius = Math.max(1, Math.min(5, maxScanRadius));
        this.hideOresInScan = hideOresInScan;
    }

    public boolean isSensorsEnabled() { return sensorsEnabled; }
    public boolean isScanEnabled() { return scanEnabled; }

    public JsonObject readSensors(ApiBlockData data) {
        return runOnMain(() -> collectSensorsOnMain(data));
    }

    public JsonObject scanNearby(ApiBlockData data, int requestedRadius) {
        int radius = Math.max(1, Math.min(maxScanRadius, requestedRadius));
        return runOnMain(() -> collectScanOnMain(data, radius));
    }

    private JsonObject collectSensorsOnMain(ApiBlockData data) {
        JsonObject root = new JsonObject();
        root.addProperty("id", data.getId());
        root.addProperty("world", data.getWorld());

        JsonObject coords = new JsonObject();
        coords.addProperty("x", data.getX());
        coords.addProperty("y", data.getY());
        coords.addProperty("z", data.getZ());
        coords.addProperty("chunkX", data.getChunkX());
        coords.addProperty("chunkZ", data.getChunkZ());
        root.add("coords", coords);

        World world = Bukkit.getWorld(data.getWorld());
        boolean loaded = world != null && world.isChunkLoaded(data.getChunkX(), data.getChunkZ());
        data.setChunkLoaded(loaded);
        root.addProperty("chunkLoaded", loaded);
        root.addProperty("chunkLeaseUntil", data.getChunkLeaseUntil());
        if (!loaded) {
            return root;
        }

        Block core = world.getBlockAt(data.getX(), data.getY(), data.getZ());

        // World environment
        JsonObject env = new JsonObject();
        env.addProperty("environment", world.getEnvironment().name());
        env.addProperty("biome", core.getBiome().name());
        long time = world.getTime();
        env.addProperty("time", time);
        env.addProperty("isDay", time < 12300 || time > 23850);
        String weather = world.isThundering() ? "THUNDER" : (world.hasStorm() ? "RAIN" : "CLEAR");
        env.addProperty("weather", weather);
        env.addProperty("temperature", Math.round(core.getTemperature() * 100.0) / 100.0);
        root.add("environment", env);

        // Light summary (max of 6 faces since solid block itself reports 0 internally)
        int maxTotal = 0, maxSky = 0, maxBlock = 0;
        JsonObject neighbors = new JsonObject();

        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            if (!isLoaded(world, core.getX() + dir.getModX(), core.getZ() + dir.getModZ())) continue;
            Block n = core.getRelative(dir.getBukkitFace());
            int lt = n.getLightLevel();
            int ls = n.getLightFromSky();
            int lb = n.getLightFromBlocks();
            if (lt > maxTotal) maxTotal = lt;
            if (ls > maxSky) maxSky = ls;
            if (lb > maxBlock) maxBlock = lb;

            JsonObject nObj = new JsonObject();
            nObj.addProperty("material", n.getType().name());
            nObj.addProperty("blockData", n.getBlockData().getAsString());
            nObj.addProperty("solid", n.getType().isSolid());
            nObj.addProperty("liquid", n.isLiquid());
            nObj.addProperty("light", lt);
            nObj.addProperty("skyLight", ls);
            nObj.addProperty("blockLight", lb);
            nObj.addProperty("power", core.getBlockPower(dir.getBukkitFace()));

            // Fair container fill level (same information a vanilla Comparator reads, plus slot count)
            if (containerSummaryEnabled) {
                BlockState state = n.getState();
                if (state instanceof InventoryHolder) {
                    Inventory inv = ((InventoryHolder) state).getInventory();
                    ItemStack[] contents = inv.getContents();
                    int totalSlots = contents.length;
                    int occupied = 0;
                    double fillSum = 0.0;
                    for (ItemStack item : contents) {
                        if (item != null && item.getType() != Material.AIR) {
                            occupied++;
                            int maxStack = Math.max(1, item.getMaxStackSize());
                            fillSum += Math.min(1.0, (double) item.getAmount() / maxStack);
                        }
                    }
                    double ratio = totalSlots > 0 ? fillSum / totalSlots : 0.0;
                    int compSignal = occupied == 0 ? 0 : (int) Math.floor(1 + ratio * 14.0);
                    JsonObject cont = new JsonObject();
                    cont.addProperty("occupiedSlots", occupied);
                    cont.addProperty("totalSlots", totalSlots);
                    cont.addProperty("fillRatio", Math.round(ratio * 1000.0) / 1000.0);
                    cont.addProperty("comparatorSignal", Math.min(15, compSignal));
                    nObj.add("container", cont);
                }
            }
            neighbors.add(dir.getApiName(), nObj);
        }

        JsonObject light = new JsonObject();
        light.addProperty("level", maxTotal);
        light.addProperty("sky", maxSky);
        light.addProperty("block", maxBlock);
        root.add("light", light);
        if (data.getTier().supportsNeighborSensors()) {
            root.add("neighbors", neighbors);
        }

        // Nearby Entities proximity radar (fairness-guarded + DIAMOND+ tier required)
        if (entityRadarEnabled && data.getTier().supportsEntityRadar()) {
            Location center = core.getLocation().add(0.5, 0.5, 0.5);
            Collection<Entity> nearby = world.getNearbyEntities(center, maxEntityRadius, maxEntityRadius, maxEntityRadius);
            JsonArray entArr = new JsonArray();
            int playerCount = 0;
            int mobCount = 0;
            int otherCount = 0;
            for (Entity e : nearby) {
                if (e.getScoreboardTags().contains("apiblock_visual")) continue;
                if (e instanceof Player) {
                    Player p = (Player) e;
                    if (p.getGameMode().name().equals("SPECTATOR")) continue;
                    if (p.hasPotionEffect(PotionEffectType.INVISIBILITY)) continue;
                    playerCount++;
                } else if (e instanceof LivingEntity) {
                    if (((LivingEntity) e).hasPotionEffect(PotionEffectType.INVISIBILITY)) continue;
                    mobCount++;
                } else {
                    otherCount++;
                }
                if (entArr.size() < 24) {
                    JsonObject eo = new JsonObject();
                    eo.addProperty("type", e.getType().name());
                    if (e instanceof Player && exposePlayerNames) {
                        eo.addProperty("name", e.getName());
                    }
                    double dist = e.getLocation().distance(center);
                    eo.addProperty("distance", Math.round(dist * 10.0) / 10.0);
                    eo.addProperty("dx", Math.round((e.getLocation().getX() - center.getX()) * 10.0) / 10.0);
                    eo.addProperty("dy", Math.round((e.getLocation().getY() - center.getY()) * 10.0) / 10.0);
                    eo.addProperty("dz", Math.round((e.getLocation().getZ() - center.getZ()) * 10.0) / 10.0);
                    entArr.add(eo);
                }
            }
            JsonObject radar = new JsonObject();
            radar.addProperty("radius", maxEntityRadius);
            radar.addProperty("players", playerCount);
            radar.addProperty("mobs", mobCount);
            radar.addProperty("others", otherCount);
            radar.add("entities", entArr);
            root.add("radar", radar);
        }

        return root;
    }

    private JsonObject collectScanOnMain(ApiBlockData data, int radius) {
        JsonObject root = new JsonObject();
        root.addProperty("id", data.getId());
        root.addProperty("radius", radius);
        root.addProperty("oresMasked", hideOresInScan);

        World world = Bukkit.getWorld(data.getWorld());
        boolean loaded = world != null && world.isChunkLoaded(data.getChunkX(), data.getChunkZ());
        data.setChunkLoaded(loaded);
        root.addProperty("chunkLoaded", loaded);
        if (!loaded) {
            root.add("palette", new JsonArray());
            root.add("blocks", new JsonArray());
            return root;
        }

        int ox = data.getX();
        int oy = data.getY();
        int oz = data.getZ();

        Map<String, Integer> palette = new LinkedHashMap<>();
        JsonArray nonAir = new JsonArray();

        for (int dy = -radius; dy <= radius; dy++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    if (!isLoaded(world, ox + dx, oz + dz)) continue;
                    Block b = world.getBlockAt(ox + dx, oy + dy, oz + dz);
                    Material mat = b.getType();
                    if (mat == Material.AIR || mat.name().equals("CAVE_AIR") || mat.name().equals("VOID_AIR")) {
                        continue;
                    }
                    String name = (hideOresInScan && isSensitiveOre(mat, b)) ? "MASKED_STONE" : mat.name();
                    Integer pid = palette.get(name);
                    if (pid == null) {
                        pid = palette.size();
                        palette.put(name, pid);
                    }
                    JsonArray entry = new JsonArray();
                    entry.add(dx);
                    entry.add(dy);
                    entry.add(dz);
                    entry.add(pid);
                    nonAir.add(entry);
                }
            }
        }

        JsonArray paletteArr = new JsonArray();
        for (String key : palette.keySet()) {
            paletteArr.add(key);
        }
        root.add("palette", paletteArr);
        root.add("blocks", nonAir); // [dx, dy, dz, paletteIndex]
        return root;
    }

    /**
     * Fairness guard: masks buried ores/spawners so players cannot exploit scan as an X-Ray radar.
     */
    private static boolean isSensitiveOre(Material mat, Block block) {
        String n = mat.name();
        boolean sensitive = n.endsWith("_ORE")
                || n.equals("ANCIENT_DEBRIS")
                || n.equals("SPAWNER")
                || n.equals("TRIAL_SPAWNER")
                || (n.startsWith("RAW_") && n.endsWith("_BLOCK"));
        if (!sensitive) return false;

        // If exposed to air on any face, it's legitimately visible anyway!
        for (BlockFaceDir d : BlockFaceDir.ALL) {
            if (!isLoaded(block.getWorld(), block.getX() + d.getModX(), block.getZ() + d.getModZ())) continue;
            Material adj = block.getRelative(d.getBukkitFace()).getType();
            if (!adj.isOccluding()) {
                return false;
            }
        }
        return true;
    }

    /** Touching an unloaded chunk would load it synchronously on the main thread. */
    private static boolean isLoaded(World world, int x, int z) {
        return world.isChunkLoaded(x >> 4, z >> 4);
    }

    private JsonObject runOnMain(java.util.function.Supplier<JsonObject> supplier) {
        if (plugin == null || Bukkit.getServer() == null) {
            JsonObject fallback = new JsonObject();
            fallback.addProperty("chunkLoaded", false);
            return fallback;
        }
        if (Bukkit.isPrimaryThread()) {
            return supplier.get();
        }
        CompletableFuture<JsonObject> fut = new CompletableFuture<>();
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                fut.complete(supplier.get());
            } catch (Throwable t) {
                fut.completeExceptionally(t);
            }
        });
        try {
            return fut.get(2500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "Server is shutting down");
        } catch (TimeoutException e) {
            throw new ApiException(504, "Server main thread did not respond in time");
        } catch (ExecutionException e) {
            throw new IllegalStateException("World read failed", e.getCause());
        }
    }
}
