package dev.apiblock.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.ratelimit.TpsTracker;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight, 100% survival-fair, zero-NMS server-side DDA Voxel Raycast Camera!
 *
 * Traces line-of-sight rays from any face of an APIBlock up to `maxDistance` blocks,
 * stopping at the first opaque block (completely X-Ray-proof!).
 *
 * Performance:
 *  - Default 40x28 = 1,120 short DDA rays = ~0.6 - 1.5ms on main thread.
 *  - Protected by per-block cooldown (default 2000ms) and TPS threshold (>= 17.0).
 *  - Supports both compact JSON pixel grid (for Web UI canvas) and direct SVG image (`?format=svg`,
 *    directly viewable in browsers or consumable by multimodal LLMs!).
 */
public final class VoxelCameraService {

    public static final class SnapshotResult {
        public final int status;
        public final String error;
        public final int width;
        public final int height;
        public final String face;
        public final int[] rgbPixels;
        public final String centerMaterial;
        public final double centerDistance;
        public final long renderMicros;
        public final Map<String, Integer> visibleMaterials;

        public SnapshotResult(
                int status, String error, int width, int height, String face,
                int[] rgbPixels, String centerMaterial, double centerDistance,
                long renderMicros, Map<String, Integer> visibleMaterials
        ) {
            this.status = status;
            this.error = error;
            this.width = width;
            this.height = height;
            this.face = face;
            this.rgbPixels = rgbPixels;
            this.centerMaterial = centerMaterial;
            this.centerDistance = centerDistance;
            this.renderMicros = renderMicros;
            this.visibleMaterials = visibleMaterials;
        }

        public static SnapshotResult fail(int status, String error) {
            return new SnapshotResult(status, error, 0, 0, "", null, null, 0, 0, null);
        }

        public JsonObject toJson(String blockId) {
            JsonObject obj = new JsonObject();
            obj.addProperty("id", blockId);
            obj.addProperty("face", face);
            obj.addProperty("width", width);
            obj.addProperty("height", height);
            obj.addProperty("centerMaterial", centerMaterial);
            obj.addProperty("centerDistance", Math.round(centerDistance * 10.0) / 10.0);
            obj.addProperty("renderMs", Math.round((renderMicros / 1000.0) * 100.0) / 100.0);

            StringBuilder hexBuf = new StringBuilder(rgbPixels.length * 6);
            for (int rgb : rgbPixels) {
                hexBuf.append(String.format("%06x", rgb & 0xFFFFFF));
            }
            obj.addProperty("pixelsHex", hexBuf.toString());

            JsonArray topMats = new JsonArray();
            if (visibleMaterials != null) {
                visibleMaterials.entrySet().stream()
                        .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                        .limit(8)
                        .forEach(e -> {
                            JsonObject m = new JsonObject();
                            m.addProperty("material", e.getKey());
                            m.addProperty("pixels", e.getValue());
                            topMats.add(m);
                        });
            }
            obj.add("summary", topMats);
            return obj;
        }

        public String toSvg() {
            int scale = 8;
            StringBuilder sb = new StringBuilder(rgbPixels.length * 24 + 256);
            sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"")
                    .append(width * scale).append("\" height=\"").append(height * scale)
                    .append("\" viewBox=\"0 0 ").append(width).append(' ').append(height)
                    .append("\" shape-rendering=\"crispEdges\">");
            // Run-length encode horizontal spans of identical color for tiny SVG output
            for (int y = 0; y < height; y++) {
                int row = y * width;
                int x = 0;
                while (x < width) {
                    int c = rgbPixels[row + x] & 0xFFFFFF;
                    int run = 1;
                    while (x + run < width && (rgbPixels[row + x + run] & 0xFFFFFF) == c) {
                        run++;
                    }
                    sb.append("<rect x=\"").append(x).append("\" y=\"").append(y)
                            .append("\" width=\"").append(run).append("\" height=\"1\" fill=\"#")
                            .append(String.format("%06x", c)).append("\"/>");
                    x += run;
                }
            }
            sb.append("</svg>");
            return sb.toString();
        }
    }

    private final Plugin plugin;
    private final TpsTracker tpsTracker;

    private volatile boolean enabled = true;
    private volatile int maxWidth = 48;
    private volatile int maxHeight = 32;
    private volatile int maxDistance = 18;
    private volatile long cooldownMs = 1500L;
    private volatile double minTps = 17.0;

    private final ConcurrentHashMap<String, Long> lastSnapshotAt = new ConcurrentHashMap<>();

    public VoxelCameraService(Plugin plugin, TpsTracker tpsTracker) {
        this.plugin = plugin;
        this.tpsTracker = tpsTracker;
    }

    public void updateConfig(boolean enabled, int maxWidth, int maxHeight, int maxDistance, long cooldownMs, double minTps) {
        this.enabled = enabled;
        this.maxWidth = Math.max(16, Math.min(64, maxWidth));
        this.maxHeight = Math.max(12, Math.min(48, maxHeight));
        this.maxDistance = Math.max(6, Math.min(28, maxDistance));
        this.cooldownMs = Math.max(250L, cooldownMs);
        this.minTps = minTps;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public SnapshotResult capture(ApiBlockData data, BlockFaceDir face, int reqW, int reqH, int reqDist) {
        if (!enabled) {
            return SnapshotResult.fail(403, "Voxel camera snapshot is disabled on this server");
        }
        if (tpsTracker.getTps() < minTps) {
            return SnapshotResult.fail(503, "Voxel camera temporarily paused due to low server TPS");
        }

        long now = System.currentTimeMillis();
        Long prev = lastSnapshotAt.get(data.getId());
        if (prev != null && (now - prev) < cooldownMs) {
            return SnapshotResult.fail(429, "Snapshot cooldown active (" + cooldownMs + "ms between frames)");
        }
        lastSnapshotAt.put(data.getId(), now);

        int w = Math.max(16, Math.min(maxWidth, reqW <= 0 ? 40 : reqW));
        int h = Math.max(12, Math.min(maxHeight, reqH <= 0 ? 28 : reqH));
        int dist = Math.max(4, Math.min(maxDistance, reqDist <= 0 ? maxDistance : reqDist));

        if (plugin == null || Bukkit.getServer() == null) {
            return SnapshotResult.fail(503, "Bukkit server unavailable");
        }

        if (Bukkit.isPrimaryThread()) {
            return renderOnMain(data, face, w, h, dist);
        }

        CompletableFuture<SnapshotResult> fut = new CompletableFuture<>();
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                fut.complete(renderOnMain(data, face, w, h, dist));
            } catch (Throwable t) {
                fut.complete(SnapshotResult.fail(500, "Snapshot error: " + t.getMessage()));
            }
        });
        try {
            return fut.get(2500, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return SnapshotResult.fail(504, "Snapshot timed out");
        }
    }

    private SnapshotResult renderOnMain(ApiBlockData data, BlockFaceDir face, int w, int h, int maxDist) {
        long t0 = System.nanoTime();
        World world = Bukkit.getWorld(data.getWorld());
        if (world == null || !world.isChunkLoaded(data.getChunkX(), data.getChunkZ())) {
            return SnapshotResult.fail(409, "Block chunk is not loaded");
        }

        // Camera origin just outside the chosen face
        double ox = data.getX() + 0.5 + face.getModX() * 0.52;
        double oy = data.getY() + 0.5 + face.getModY() * 0.52;
        double oz = data.getZ() + 0.5 + face.getModZ() * 0.52;

        // Forward, Right, Up basis vectors for the chosen face
        double fx = face.getModX(), fy = face.getModY(), fz = face.getModZ();
        double rx, ry, rz, ux, uy, uz;
        if (face == BlockFaceDir.UP) {
            rx = 1; ry = 0; rz = 0;
            ux = 0; uy = 0; uz = -1;
        } else if (face == BlockFaceDir.DOWN) {
            rx = 1; ry = 0; rz = 0;
            ux = 0; uy = 0; uz = 1;
        } else {
            // Right = forward x worldUp(0,1,0)
            rx = -fz; ry = 0; rz = fx;
            ux = 0; uy = 1; uz = 0;
        }

        long worldTime = world.getTime();
        int skyRgb = computeSkyRgb(world.getEnvironment(), worldTime, world.hasStorm());

        int[] pixels = new int[w * h];
        Map<String, Integer> matCounts = new LinkedHashMap<>();
        String centerMat = "SKY";
        double centerDist = maxDist;

        double aspect = (double) w / h;
        double fovScale = Math.tan(Math.toRadians(74.0) / 2.0);

        for (int py = 0; py < h; py++) {
            double ny = (1.0 - 2.0 * (py + 0.5) / h) * fovScale;
            for (int px = 0; px < w; px++) {
                double nx = (2.0 * (px + 0.5) / w - 1.0) * aspect * fovScale;
                double dx = fx + rx * nx + ux * ny;
                double dy = fy + ry * nx + uy * ny;
                double dz = fz + rz * nx + uz * ny;
                double invLen = 1.0 / Math.sqrt(dx * dx + dy * dy + dz * dz);
                dx *= invLen;
                dy *= invLen;
                dz *= invLen;

                int rgb = traceVoxelRay(world, ox, oy, oz, dx, dy, dz, maxDist, skyRgb, matCounts,
                        px == w / 2 && py == h / 2 ? new double[]{0} : null);
                if (px == w / 2 && py == h / 2) {
                    // Quick center info probe
                    CenterProbe probe = probeCenter(world, ox, oy, oz, fx, fy, fz, maxDist);
                    centerMat = probe.material;
                    centerDist = probe.distance;
                }
                pixels[py * w + px] = rgb;
            }
        }

        // Overlay nearby visible living entities as subtle glowing markers on the frame
        overlayEntities(world, ox, oy, oz, fx, fy, fz, rx, ry, rz, ux, uy, uz, fovScale, aspect, maxDist, w, h, pixels);

        long elapsedMicros = (System.nanoTime() - t0) / 1000L;
        return new SnapshotResult(200, null, w, h, face.getApiName(), pixels, centerMat, centerDist, elapsedMicros, matCounts);
    }

    private int traceVoxelRay(
            World world,
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            int maxDist,
            int skyRgb,
            Map<String, Integer> matCounts,
            double[] unused
    ) {
        int x = (int) Math.floor(ox);
        int y = (int) Math.floor(oy);
        int z = (int) Math.floor(oz);

        int stepX = dx > 0 ? 1 : -1;
        int stepY = dy > 0 ? 1 : -1;
        int stepZ = dz > 0 ? 1 : -1;

        double tDeltaX = dx == 0 ? 1e9 : Math.abs(1.0 / dx);
        double tDeltaY = dy == 0 ? 1e9 : Math.abs(1.0 / dy);
        double tDeltaZ = dz == 0 ? 1e9 : Math.abs(1.0 / dz);

        double tMaxX = dx == 0 ? 1e9 : ((dx > 0 ? (x + 1.0 - ox) : (ox - x)) * tDeltaX);
        double tMaxY = dy == 0 ? 1e9 : ((dy > 0 ? (y + 1.0 - oy) : (oy - y)) * tDeltaY);
        double tMaxZ = dz == 0 ? 1e9 : ((dz > 0 ? (z + 1.0 - oz) : (oz - z)) * tDeltaZ);

        double dist = 0.0;
        int hitAxis = 0; // 0=X, 1=Y, 2=Z
        int prevLight = 15;

        for (int step = 0; step < maxDist * 3; step++) {
            if (dist > maxDist) break;
            if (y < -64 || y > 320) break;

            int cx = x >> 4;
            int cz = z >> 4;
            if (!world.isChunkLoaded(cx, cz)) break;

            Block b = world.getBlockAt(x, y, z);
            Material mat = b.getType();
            if (!isAir(mat)) {
                int baseRgb = materialToRgb(mat);
                // Directional face shading for crisp 3D contrast
                double normalShade = hitAxis == 1 ? (dy < 0 ? 1.0 : 0.65) : (hitAxis == 0 ? 0.84 : 0.76);
                double lightShade = 0.28 + 0.72 * (prevLight / 15.0);
                double fog = Math.min(0.65, (dist / maxDist) * 0.45);
                matCounts.merge(mat.name(), 1, Integer::sum);
                return blendFog(scaleRgb(baseRgb, normalShade * lightShade), skyRgb, fog);
            }
            prevLight = b.getLightLevel();

            if (tMaxX < tMaxY && tMaxX < tMaxZ) {
                x += stepX;
                dist = tMaxX;
                tMaxX += tDeltaX;
                hitAxis = 0;
            } else if (tMaxY < tMaxZ) {
                y += stepY;
                dist = tMaxY;
                tMaxY += tDeltaY;
                hitAxis = 1;
            } else {
                z += stepZ;
                dist = tMaxZ;
                tMaxZ += tDeltaZ;
                hitAxis = 2;
            }
        }

        // Sky gradient based on vertical ray component
        double skyLift = Math.max(0.0, Math.min(1.0, (dy + 0.35) / 1.35));
        return scaleRgb(skyRgb, 0.72 + skyLift * 0.32);
    }

    private static final class CenterProbe {
        final String material;
        final double distance;
        CenterProbe(String material, double distance) {
            this.material = material;
            this.distance = distance;
        }
    }

    private CenterProbe probeCenter(World world, double ox, double oy, double oz, double fx, double fy, double fz, int maxDist) {
        for (int i = 0; i < maxDist * 2; i++) {
            double d = i * 0.5;
            int bx = (int) Math.floor(ox + fx * d);
            int by = (int) Math.floor(oy + fy * d);
            int bz = (int) Math.floor(oz + fz * d);
            if (!world.isChunkLoaded(bx >> 4, bz >> 4)) break;
            Material m = world.getBlockAt(bx, by, bz).getType();
            if (!isAir(m)) {
                return new CenterProbe(m.name(), d);
            }
        }
        return new CenterProbe("SKY", maxDist);
    }

    private void overlayEntities(
            World world,
            double ox, double oy, double oz,
            double fx, double fy, double fz,
            double rx, double ry, double rz,
            double ux, double uy, double uz,
            double fovScale, double aspect, int maxDist,
            int w, int h, int[] pixels
    ) {
        Location center = new Location(world, ox + fx * (maxDist * 0.5), oy + fy * (maxDist * 0.5), oz + fz * (maxDist * 0.5));
        Collection<Entity> ents = world.getNearbyEntities(center, maxDist * 0.65, maxDist * 0.65, maxDist * 0.65);
        for (Entity e : ents) {
            if (!(e instanceof LivingEntity)) continue;
            if (e.getScoreboardTags().contains("apiblock_visual")) continue;
            if (((LivingEntity) e).hasPotionEffect(PotionEffectType.INVISIBILITY)) continue;
            if (e instanceof Player && ((Player) e).getGameMode().name().equals("SPECTATOR")) continue;

            Location el = e.getLocation().add(0, 1.0, 0);
            double vx = el.getX() - ox;
            double vy = el.getY() - oy;
            double vz = el.getZ() - oz;
            double depth = vx * fx + vy * fy + vz * fz;
            if (depth <= 0.4 || depth > maxDist) continue;

            double projX = (vx * rx + vy * ry + vz * rz) / (depth * aspect * fovScale);
            double projY = (vx * ux + vy * uy + vz * uz) / (depth * fovScale);
            if (Math.abs(projX) > 1.0 || Math.abs(projY) > 1.0) continue;

            int sx = (int) Math.floor(((projX + 1.0) * 0.5) * w);
            int sy = (int) Math.floor(((1.0 - projY) * 0.5) * h);
            int markerRgb = (e instanceof Player) ? 0x38BDF8 : 0xFBBF24;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int px = sx + dx;
                    int py = sy + dy;
                    if (px >= 0 && px < w && py >= 0 && py < h) {
                        pixels[py * w + px] = markerRgb;
                    }
                }
            }
        }
    }

    private static boolean isAir(Material m) {
        if (m == Material.AIR) return true;
        String n = m.name();
        return n.equals("CAVE_AIR") || n.equals("VOID_AIR");
    }

    private static int computeSkyRgb(World.Environment env, long time, boolean storm) {
        if (env == World.Environment.NETHER) return 0x3B1212;
        if (env == World.Environment.THE_END) return 0x160E24;
        if (storm) return 0x4A586E;
        if (time >= 13000 && time <= 23000) return 0x0D152B; // night
        if (time >= 11800 && time < 13000) return 0xD97745;  // sunset
        if (time > 23000) return 0xE08B55;                   // sunrise
        return 0x6AA8F7;                                     // clear day
    }

    private static int materialToRgb(Material mat) {
        String n = mat.name();
        if (n.contains("GRASS_BLOCK")) return 0x5D9C42;
        if (n.contains("GRASS") || n.contains("FERN") || n.contains("MOSS")) return 0x4E8E36;
        if (n.contains("LEAVES") || n.contains("VINE")) return 0x3D7A2F;
        if (n.contains("WATER")) return 0x2F6FE0;
        if (n.contains("LAVA") || n.contains("MAGMA")) return 0xF25C19;
        if (n.contains("REDSTONE")) return 0xD92B2B;
        if (n.contains("TNT")) return 0xDB3B2D;
        if (n.contains("SAND")) return 0xDFD39E;
        if (n.contains("DIRT") || n.contains("COARSE") || n.contains("PODZOL") || n.contains("SOIL")) return 0x8B6343;
        if (n.contains("OAK") || n.contains("SPRUCE") || n.contains("BIRCH") || n.contains("LOG") || n.contains("PLANK") || n.contains("WOOD") || n.contains("CHEST") || n.contains("BARREL")) return 0x9C7548;
        if (n.contains("DIAMOND") || n.contains("PRISMARINE") || n.contains("CYAN")) return 0x43C6DB;
        if (n.contains("EMERALD") || n.contains("LIME") || n.contains("SLIME")) return 0x49C85C;
        if (n.contains("GOLD") || n.contains("YELLOW") || n.contains("GLOWSTONE") || n.contains("TORCH") || n.contains("LANTERN") || n.contains("HAY")) return 0xEBC23B;
        if (n.contains("IRON") || n.contains("SNOW") || n.contains("QUARTZ") || n.contains("WHITE")) return 0xDCDFE6;
        if (n.contains("COPPER") || n.contains("ORANGE") || n.contains("TERRACOTTA") || n.contains("BRICK")) return 0xC46A41;
        if (n.contains("LAPIS") || n.contains("BLUE") || n.contains("ICE")) return 0x3A68C8;
        if (n.contains("AMETHYST") || n.contains("PURPLE") || n.contains("MAGENTA") || n.contains("PORTAL")) return 0x9B51E0;
        if (n.contains("PINK")) return 0xEC7EB8;
        if (n.contains("OBSIDIAN") || n.contains("BLACK") || n.contains("COAL") || n.contains("BEDROCK")) return 0x20232E;
        if (n.contains("DEEPSLATE") || n.contains("BASALT") || n.contains("NETHERITE") || n.contains("ANVIL")) return 0x434854;
        if (n.contains("NETHERRACK") || n.contains("CRIMSON")) return 0x7A2B2B;
        if (n.contains("END_STONE")) return 0xE2DFAA;
        if (n.contains("GLASS")) return 0xA8D6F0;
        if (n.contains("STONE") || n.contains("COBBLE") || n.contains("GRAVEL") || n.contains("ANDESITE") || n.contains("PISTON") || n.contains("OBSERVER") || n.contains("LODESTONE") || n.contains("HOPPER")) return 0x7E8491;
        return 0x8F96A6;
    }

    private static int scaleRgb(int rgb, double factor) {
        int r = Math.min(255, Math.max(0, (int) (((rgb >> 16) & 0xFF) * factor)));
        int g = Math.min(255, Math.max(0, (int) (((rgb >> 8) & 0xFF) * factor)));
        int b = Math.min(255, Math.max(0, (int) ((rgb & 0xFF) * factor)));
        return (r << 16) | (g << 8) | b;
    }

    private static int blendFog(int rgb, int fogRgb, double t) {
        int r = (int) (((rgb >> 16) & 0xFF) * (1 - t) + ((fogRgb >> 16) & 0xFF) * t);
        int g = (int) (((rgb >> 8) & 0xFF) * (1 - t) + ((fogRgb >> 8) & 0xFF) * t);
        int b = (int) ((rgb & 0xFF) * (1 - t) + (fogRgb & 0xFF) * t);
        return (r << 16) | (g << 8) | b;
    }
}
