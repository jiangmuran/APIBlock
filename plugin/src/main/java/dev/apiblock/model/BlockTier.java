package dev.apiblock.model;

import com.google.gson.JsonObject;
import dev.apiblock.compat.MaterialCompat;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.Tag;

/**
 * 6-tier survival progression from mass-producible Wood to infinite-durability Nether Star (Eternal).
 * Balances early accessibility, mid-game factory mass production, and late-game power.
 */
public enum BlockTier {

    WOOD(
            0, "木制", ChatColor.GOLD,
            1_500L, 2.0, 4.0,
            false, false, false,
            false, false, false,
            false, 0, false,
            false, 0, 0, 0,
            "STRIPPED_DARK_OAK_WOOD", "STRIPPED_SPRUCE_WOOD",
            "任意木板", 2, 41100
    ),
    STONE(
            1, "石制", ChatColor.GRAY,
            8_000L, 5.0, 10.0,
            true, true, false,
            true, false, false,
            false, 0, false,
            false, 0, 0, 0,
            "POLISHED_ANDESITE", "CHISELED_STONE_BRICKS",
            "圆石 / 石头", 2, 41200
    ),
    IRON(
            2, "铁制", ChatColor.WHITE,
            30_000L, 12.0, 24.0,
            true, true, true,
            true, true, true,
            false, 0, false,
            false, 0, 0, 0,
            "IRON_BLOCK", "CHISELED_POLISHED_BLACKSTONE",
            "铁锭", 2, 41300
    ),
    DIAMOND(
            3, "钻石", ChatColor.AQUA,
            150_000L, 20.0, 40.0,
            true, true, true,
            true, true, true,
            true, 2, true,
            true, 32, 22, 30,
            "DIAMOND_BLOCK", "DARK_PRISMARINE",
            "钻石", 2, 41400
    ),
    NETHERITE(
            4, "下界合金", ChatColor.DARK_PURPLE,
            1_000_000L, 30.0, 60.0,
            true, true, true,
            true, true, true,
            true, 3, true,
            true, 40, 28, 120,
            "ANCIENT_DEBRIS", "NETHERITE_BLOCK",
            "下界合金锭", 2, 41500
    ),
    ETERNAL(
            5, "星辰合金", ChatColor.LIGHT_PURPLE,
            -1L, 45.0, 90.0,
            true, true, true,
            true, true, true,
            true, 3, true,
            true, 48, 32, 300,
            "GILDED_BLACKSTONE", "SEA_LANTERN",
            "无需修复 (无限耐久)", 2, 41600
    );

    public static final BlockTier[] ALL = values();

    private final int level;
    private final String zhName;
    private final ChatColor color;
    private final long maxDurability; // -1 = infinite
    private final double rps;
    private final double burst;
    private final boolean analogSignal;     // 0-15 precision (false = ON/OFF 0 or 15 only)
    private final boolean pulseSupport;     // durationMs auto-off pulse
    private final boolean batchFaces;       // POST /faces batch update
    private final boolean basicSensors;     // light, time, weather, biome
    private final boolean neighborSensors;  // 6 adjacent blocks + container fullness
    private final boolean pistonMovable;    // flying machine / piston move
    private final boolean localScan;        // /scan 3D block scan
    private final int maxScanRadius;
    private final boolean entityRadar;      // nearby entities radar
    private final boolean voxelCamera;      // /snapshot raycast camera
    private final int maxCamWidth;
    private final int maxCamHeight;
    private final int chunkLeaseMaxSec;     // 0 = disabled
    private final String outputMaterialName;
    private final String inputMaterialName;
    private final String repairLabel;
    private final int craftYield;
    private final int customModelBase;

    BlockTier(
            int level, String zhName, ChatColor color,
            long maxDurability, double rps, double burst,
            boolean analogSignal, boolean pulseSupport, boolean batchFaces,
            boolean basicSensors, boolean neighborSensors, boolean pistonMovable,
            boolean localScan, int maxScanRadius, boolean entityRadar,
            boolean voxelCamera, int maxCamWidth, int maxCamHeight, int chunkLeaseMaxSec,
            String outputMaterialName, String inputMaterialName,
            String repairLabel, int craftYield, int customModelBase
    ) {
        this.level = level;
        this.zhName = zhName;
        this.color = color;
        this.maxDurability = maxDurability;
        this.rps = rps;
        this.burst = burst;
        this.analogSignal = analogSignal;
        this.pulseSupport = pulseSupport;
        this.batchFaces = batchFaces;
        this.basicSensors = basicSensors;
        this.neighborSensors = neighborSensors;
        this.pistonMovable = pistonMovable;
        this.localScan = localScan;
        this.maxScanRadius = maxScanRadius;
        this.entityRadar = entityRadar;
        this.voxelCamera = voxelCamera;
        this.maxCamWidth = maxCamWidth;
        this.maxCamHeight = maxCamHeight;
        this.chunkLeaseMaxSec = chunkLeaseMaxSec;
        this.outputMaterialName = outputMaterialName;
        this.inputMaterialName = inputMaterialName;
        this.repairLabel = repairLabel;
        this.craftYield = craftYield;
        this.customModelBase = customModelBase;
    }

    public int getLevel() { return level; }
    public String getZhName() { return zhName; }
    public ChatColor getColor() { return color; }
    public long getMaxDurability() { return maxDurability; }
    public boolean isInfiniteDurability() { return maxDurability < 0; }
    public double getRps() { return rps; }
    public double getBurst() { return burst; }
    public boolean supportsAnalogSignal() { return analogSignal; }
    public boolean supportsPulse() { return pulseSupport; }
    public boolean supportsBatchFaces() { return batchFaces; }
    public boolean supportsBasicSensors() { return basicSensors; }
    public boolean supportsNeighborSensors() { return neighborSensors; }
    public boolean supportsPistonMove() { return pistonMovable; }
    public boolean supportsLocalScan() { return localScan; }
    public int getMaxScanRadius() { return maxScanRadius; }
    public boolean supportsEntityRadar() { return entityRadar; }
    public boolean supportsVoxelCamera() { return voxelCamera; }
    public int getMaxCamWidth() { return maxCamWidth; }
    public int getMaxCamHeight() { return maxCamHeight; }
    public int getChunkLeaseMaxSec() { return chunkLeaseMaxSec; }
    public String getRepairLabel() { return repairLabel; }
    public int getCraftYield() { return craftYield; }
    public int getCustomModelData(BlockMode mode) { return customModelBase + (mode == BlockMode.OUTPUT ? 1 : 2); }

    public Material getBaseMaterial(BlockMode mode) {
        String name = mode == BlockMode.OUTPUT ? outputMaterialName : inputMaterialName;
        return MaterialCompat.matchOrDefault(name, Material.IRON_BLOCK);
    }

    public boolean isRepairItem(Material mat) {
        if (mat == null || isInfiniteDurability()) return false;
        switch (this) {
            case WOOD:
                return Tag.PLANKS.isTagged(mat);
            case STONE:
                return mat == Material.COBBLESTONE || mat == Material.STONE || mat == Material.SMOOTH_STONE;
            case IRON:
                return mat == Material.IRON_INGOT;
            case DIAMOND:
                return mat == Material.DIAMOND;
            case NETHERITE:
                return mat == Material.NETHERITE_INGOT;
            default:
                return false;
        }
    }

    public JsonObject toCapabilitiesJson() {
        JsonObject c = new JsonObject();
        c.addProperty("rps", rps);
        c.addProperty("burst", burst);
        c.addProperty("analogSignal", analogSignal);
        c.addProperty("pulse", pulseSupport);
        c.addProperty("batchFaces", batchFaces);
        c.addProperty("basicSensors", basicSensors);
        c.addProperty("neighborSensors", neighborSensors);
        c.addProperty("pistonMovable", pistonMovable);
        c.addProperty("localScan", localScan);
        c.addProperty("maxScanRadius", maxScanRadius);
        c.addProperty("entityRadar", entityRadar);
        c.addProperty("voxelCamera", voxelCamera);
        c.addProperty("maxCamWidth", maxCamWidth);
        c.addProperty("maxCamHeight", maxCamHeight);
        c.addProperty("chunkLeaseMaxSec", chunkLeaseMaxSec);
        c.addProperty("repairLabel", repairLabel);
        return c;
    }

    /** Lenient lookup for stored data: anything unknown is treated as IRON. */
    public static BlockTier fromString(String raw) {
        return fromString(raw, IRON);
    }

    public static BlockTier fromString(String raw, BlockTier fallback) {
        if (raw == null || raw.trim().isEmpty()) return fallback;
        String u = raw.trim().toUpperCase();
        if ("STAR".equals(u) || "NETHER_STAR".equals(u) || "NETHERSTAR".equals(u)) return ETERNAL;
        for (BlockTier t : ALL) {
            if (t.name().equals(u)) return t;
        }
        return fallback;
    }
}
