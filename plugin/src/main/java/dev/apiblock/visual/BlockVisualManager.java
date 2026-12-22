package dev.apiblock.visual;

import dev.apiblock.compat.MaterialCompat;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import dev.apiblock.storage.BlockRepository;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * High-craft in-game 3D appearance manager (1.16.5 - 26.x+, zero NMS, zero resource pack required):
 *  - On MC 1.19.4+ (including 1.20.x, 1.21.x, 26.x+): renders a precision architectural tech cube:
 *      * 3-axis beveled metallic/obsidian chassis trim bands wrapping the base block
 *      * 6 flush recessed face LED emitter cores scaling smoothly in size, material, and brightness (0-15)
 *      * Close-range translucent floating TextDisplay HUD badge showing Tier, Name & Durability
 *    All entities are strictly non-persistent and cleaned up automatically on unload/break/shutdown.
 *  - On MC 1.16.5 - 1.19.3: gracefully falls back to color-coded redstone dust particles.
 */
public final class BlockVisualManager {

    private final ServerVersion version;
    private final BlockRepository repository;
    private final Logger logger;

    private volatile boolean useDisplayEntities;
    private volatile boolean showFloatingLabel;
    private volatile boolean particlesEnabled;

    private boolean displayApiReady = false;
    private EntityType blockDisplayType;
    private EntityType textDisplayType;
    private Class<?> vector3fClass;
    private Constructor<?> vector3fCtor;
    private Class<?> axisAngle4fClass;
    private Constructor<?> axisAngle4fCtor;
    private Class<?> transformationClass;
    private Constructor<?> transformationCtor;
    private Class<?> brightnessClass;
    private Constructor<?> brightnessCtor;
    private Method setBlockMethod;
    private Method setTransformationMethod;
    private Method setBrightnessMethod;
    private Method setViewRangeMethod;
    private Method setTextMethod;
    private Method setBillboardMethod;
    private Object billboardCenter;
    private Method setBackgroundColorMethod;
    private Method setSeeThroughMethod;

    private Particle dustParticle;

    private static final class VisualBundle {
        final UUID[] trimBands = new UUID[3];
        final UUID[] faceDisplays = new UUID[6];
        UUID labelDisplay;
    }

    private final ConcurrentHashMap<String, VisualBundle> bundles = new ConcurrentHashMap<>();

    public BlockVisualManager(
            ServerVersion version,
            BlockRepository repository,
            Logger logger,
            boolean useDisplayEntities,
            boolean showFloatingLabel,
            boolean particlesEnabled
    ) {
        this.version = version;
        this.repository = repository;
        this.logger = logger;
        this.useDisplayEntities = useDisplayEntities;
        this.showFloatingLabel = showFloatingLabel;
        this.particlesEnabled = particlesEnabled;
        this.dustParticle = resolveDustParticle();
        initDisplayReflection();
    }

    public void updateSettings(boolean useDisplayEntities, boolean showFloatingLabel, boolean particlesEnabled) {
        this.useDisplayEntities = useDisplayEntities;
        this.showFloatingLabel = showFloatingLabel;
        this.particlesEnabled = particlesEnabled;
    }

    public boolean isDisplayApiReady() {
        return displayApiReady && useDisplayEntities;
    }

    private Particle resolveDustParticle() {
        try {
            return Particle.valueOf("DUST");
        } catch (IllegalArgumentException ignored) {
            try {
                return Particle.valueOf("REDSTONE");
            } catch (IllegalArgumentException ignored2) {
                return null;
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void initDisplayReflection() {
        if (!version.supportsDisplayEntities()) {
            return;
        }
        try {
            blockDisplayType = EntityType.valueOf("BLOCK_DISPLAY");
            textDisplayType = EntityType.valueOf("TEXT_DISPLAY");

            Class<?> displayClass = Class.forName("org.bukkit.entity.Display");
            Class<?> blockDisplayClass = Class.forName("org.bukkit.entity.BlockDisplay");
            Class<?> textDisplayClass = Class.forName("org.bukkit.entity.TextDisplay");
            Class<?> billboardClass = Class.forName("org.bukkit.entity.Display$Billboard");
            brightnessClass = Class.forName("org.bukkit.entity.Display$Brightness");
            transformationClass = Class.forName("org.bukkit.util.Transformation");
            vector3fClass = Class.forName("org.joml.Vector3f");
            axisAngle4fClass = Class.forName("org.joml.AxisAngle4f");

            vector3fCtor = vector3fClass.getConstructor(float.class, float.class, float.class);
            axisAngle4fCtor = axisAngle4fClass.getConstructor(float.class, float.class, float.class, float.class);
            transformationCtor = transformationClass.getConstructor(
                    vector3fClass, axisAngle4fClass, vector3fClass, axisAngle4fClass
            );
            brightnessCtor = brightnessClass.getConstructor(int.class, int.class);

            setBlockMethod = blockDisplayClass.getMethod("setBlock", BlockData.class);
            setTransformationMethod = displayClass.getMethod("setTransformation", transformationClass);
            setBrightnessMethod = displayClass.getMethod("setBrightness", brightnessClass);
            setViewRangeMethod = displayClass.getMethod("setViewRange", float.class);
            setTextMethod = textDisplayClass.getMethod("setText", String.class);
            setBillboardMethod = displayClass.getMethod("setBillboard", billboardClass);
            billboardCenter = Enum.valueOf((Class<Enum>) billboardClass, "CENTER");
            setBackgroundColorMethod = textDisplayClass.getMethod("setBackgroundColor", Color.class);
            setSeeThroughMethod = textDisplayClass.getMethod("setSeeThrough", boolean.class);

            displayApiReady = true;
            logger.info("Enabled 3D architectural BlockDisplay chassis & LED visuals (MC " + version.getShortDisplay() + ").");
        } catch (Throwable t) {
            displayApiReady = false;
            logger.info("Display Entity visuals unavailable (" + t.getClass().getSimpleName() + "); using particle fallback.");
        }
    }

    public void ensureVisual(ApiBlockData data) {
        if (!isDisplayApiReady() || data == null) return;
        World world = Bukkit.getWorld(data.getWorld());
        if (world == null || !world.isChunkLoaded(data.getChunkX(), data.getChunkZ())) return;

        VisualBundle bundle = bundles.get(data.getId());
        if (bundle != null && isBundleAlive(bundle)) {
            updateVisual(data);
            return;
        }
        removeVisual(data.getId());

        bundle = new VisualBundle();
        Location baseLoc = new Location(world, data.getX(), data.getY(), data.getZ());

        try {
            // 1. Spawn 3-axis architectural chassis trim bands wrapping the block cleanly
            Material trimMat = selectTrimMaterial(data.getTier());
            float[][] bandSpecs = new float[][]{
                    // {tx, ty, tz, sx, sy, sz}
                    {-0.008f, 0.455f, -0.008f, 1.016f, 0.09f, 1.016f}, // horizontal equator band
                    {0.455f, -0.008f, -0.008f, 0.09f, 1.016f, 1.016f}, // YZ vertical band
                    {-0.008f, -0.008f, 0.455f, 1.016f, 1.016f, 0.09f}, // XY vertical band
            };
            int trimLight = data.getTier() == BlockTier.ETERNAL ? 12 : 5;
            for (int i = 0; i < 3; i++) {
                Entity band = world.spawnEntity(baseLoc, blockDisplayType);
                band.setPersistent(false);
                band.setInvulnerable(true);
                band.addScoreboardTag("apiblock_visual");
                setViewRangeMethod.invoke(band, 0.45f);
                setBlockMethod.invoke(band, trimMat.createBlockData());
                setBrightnessMethod.invoke(band, brightnessCtor.newInstance(trimLight, trimLight));
                float[] s = bandSpecs[i];
                setTransformationMethod.invoke(band, createTransformation(s[0], s[1], s[2], s[3], s[4], s[5]));
                bundle.trimBands[i] = band.getUniqueId();
            }

            // 2. Spawn 6 flush dynamic face LED emitter cores
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                Entity entity = world.spawnEntity(baseLoc, blockDisplayType);
                entity.setPersistent(false);
                entity.setInvulnerable(true);
                entity.addScoreboardTag("apiblock_visual");
                setViewRangeMethod.invoke(entity, 0.55f);
                applyFaceDisplayState(entity, data, dir);
                bundle.faceDisplays[dir.getIndex()] = entity.getUniqueId();
            }

            // 3. Close-range minimal floating TextDisplay badge
            if (showFloatingLabel) {
                Location labelLoc = baseLoc.clone().add(0.5, 1.22, 0.5);
                Entity labelEntity = world.spawnEntity(labelLoc, textDisplayType);
                labelEntity.setPersistent(false);
                labelEntity.setInvulnerable(true);
                labelEntity.addScoreboardTag("apiblock_visual");
                setBillboardMethod.invoke(labelEntity, billboardCenter);
                setViewRangeMethod.invoke(labelEntity, 0.18f);
                setSeeThroughMethod.invoke(labelEntity, false);
                setBackgroundColorMethod.invoke(labelEntity, createTranslucentBgColor());
                setTextMethod.invoke(labelEntity, formatLabelText(data));
                setTransformationMethod.invoke(labelEntity, createTransformation(0f, 0f, 0f, 0.52f, 0.52f, 0.52f));
                bundle.labelDisplay = labelEntity.getUniqueId();
            }

            bundles.put(data.getId(), bundle);
        } catch (Throwable t) {
            removeVisual(data.getId());
        }
    }

    public void updateVisual(ApiBlockData data) {
        if (!isDisplayApiReady() || data == null) return;
        VisualBundle bundle = bundles.get(data.getId());
        if (bundle == null) {
            ensureVisual(data);
            return;
        }
        try {
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                UUID uid = bundle.faceDisplays[dir.getIndex()];
                Entity ent = uid != null ? Bukkit.getEntity(uid) : null;
                if (ent != null && ent.isValid()) {
                    applyFaceDisplayState(ent, data, dir);
                }
            }
            if (bundle.labelDisplay != null) {
                Entity labelEnt = Bukkit.getEntity(bundle.labelDisplay);
                if (labelEnt != null && labelEnt.isValid()) {
                    setTextMethod.invoke(labelEnt, formatLabelText(data));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public void removeVisual(String blockId) {
        VisualBundle bundle = bundles.remove(blockId);
        if (bundle == null) return;
        for (UUID uid : bundle.trimBands) {
            if (uid != null) {
                Entity ent = Bukkit.getEntity(uid);
                if (ent != null) ent.remove();
            }
        }
        for (UUID uid : bundle.faceDisplays) {
            if (uid != null) {
                Entity ent = Bukkit.getEntity(uid);
                if (ent != null) ent.remove();
            }
        }
        if (bundle.labelDisplay != null) {
            Entity ent = Bukkit.getEntity(bundle.labelDisplay);
            if (ent != null) ent.remove();
        }
    }

    public void removeAllVisuals() {
        List<String> keys = new ArrayList<>(bundles.keySet());
        for (String id : keys) {
            removeVisual(id);
        }
    }

    /**
     * Teleports existing 3D Display Entities smoothly when a piston or flying machine moves an APIBlock,
     * avoiding entity destroy/respawn churn and keeping flying-machine telemetry flicker-free.
     */
    public void moveVisual(ApiBlockData data) {
        if (!isDisplayApiReady() || data == null) return;
        World world = Bukkit.getWorld(data.getWorld());
        if (world == null || !world.isChunkLoaded(data.getChunkX(), data.getChunkZ())) {
            removeVisual(data.getId());
            return;
        }
        VisualBundle bundle = bundles.get(data.getId());
        if (bundle == null || !isBundleAlive(bundle)) {
            ensureVisual(data);
            return;
        }

        Location baseLoc = new Location(world, data.getX(), data.getY(), data.getZ());
        for (UUID uid : bundle.trimBands) {
            if (uid != null) {
                Entity ent = Bukkit.getEntity(uid);
                if (ent != null && ent.isValid()) ent.teleport(baseLoc);
            }
        }
        for (UUID uid : bundle.faceDisplays) {
            if (uid != null) {
                Entity ent = Bukkit.getEntity(uid);
                if (ent != null && ent.isValid()) ent.teleport(baseLoc);
            }
        }
        if (bundle.labelDisplay != null) {
            Entity labelEnt = Bukkit.getEntity(bundle.labelDisplay);
            if (labelEnt != null && labelEnt.isValid()) {
                labelEnt.teleport(baseLoc.clone().add(0.5, 1.22, 0.5));
            }
        }
        updateVisual(data);
    }

    /**
     * Sweeps any stale visual entities left in loaded worlds after an ungraceful crash (e.g. kill -9).
     */
    public int purgeOrphanVisuals() {
        int removed = 0;
        for (World w : Bukkit.getWorlds()) {
            for (Entity e : w.getEntities()) {
                if (e.getScoreboardTags().contains("apiblock_visual")) {
                    e.remove();
                    removed++;
                }
            }
        }
        return removed;
    }

    public void tickParticles() {
        if (!particlesEnabled || dustParticle == null) return;
        for (ApiBlockData data : repository.listAll()) {
            if (!data.isChunkLoaded() || !data.isEnabled() || data.isDepleted()) continue;
            World world = Bukkit.getWorld(data.getWorld());
            if (world == null || world.getPlayers().isEmpty()) continue;

            // Distance culling: skip spawning particles when no player is within 24 blocks
            boolean playerNear = false;
            double bx = data.getX() + 0.5, by = data.getY() + 0.5, bz = data.getZ() + 0.5;
            for (org.bukkit.entity.Player p : world.getPlayers()) {
                Location pl = p.getLocation();
                double dx = pl.getX() - bx, dy = pl.getY() - by, dz = pl.getZ() - bz;
                if (dx * dx + dy * dy + dz * dz <= 576.0) { // 24^2
                    playerNear = true;
                    break;
                }
            }
            if (!playerNear) continue;

            int[] powers = data.snapshotPowers();
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                int power = powers[dir.getIndex()];
                if (power <= 0) continue;

                double px = data.getX() + 0.5 + dir.getModX() * 0.55;
                double py = data.getY() + 0.5 + dir.getModY() * 0.55;
                double pz = data.getZ() + 0.5 + dir.getModZ() * 0.55;

                Color color;
                if (data.getTier() == BlockTier.ETERNAL) {
                    color = Color.fromRGB(220, 120, 255);
                } else if (data.getMode() == BlockMode.OUTPUT) {
                    color = Color.fromRGB(255, Math.min(255, 55 + power * 8), 48);
                } else {
                    color = Color.fromRGB(20, Math.min(255, 140 + power * 7), 255);
                }
                float size = 0.5f + (power / 15.0f) * 0.5f;
                world.spawnParticle(dustParticle, px, py, pz, 1, 0.03, 0.03, 0.03, 0, new Particle.DustOptions(color, size));
            }
        }
    }

    private boolean isBundleAlive(VisualBundle bundle) {
        UUID first = bundle.faceDisplays[0];
        if (first == null) return false;
        Entity ent = Bukkit.getEntity(first);
        return ent != null && ent.isValid();
    }

    private Material selectTrimMaterial(BlockTier tier) {
        switch (tier) {
            case WOOD:
                return MaterialCompat.firstAvailable("DARK_OAK_LOG", "POLISHED_BLACKSTONE", "OAK_LOG");
            case STONE:
                return MaterialCompat.firstAvailable("POLISHED_BASALT", "POLISHED_BLACKSTONE", "STONE_BRICKS");
            case IRON:
                return MaterialCompat.firstAvailable("POLISHED_BLACKSTONE", "GRAY_CONCRETE", "OBSIDIAN");
            case DIAMOND:
                return MaterialCompat.firstAvailable("DARK_PRISMARINE", "OBSIDIAN", "CYAN_CONCRETE");
            case NETHERITE:
                return MaterialCompat.firstAvailable("CRYING_OBSIDIAN", "OBSIDIAN", "BLACK_CONCRETE");
            case ETERNAL:
                return MaterialCompat.firstAvailable("GOLD_BLOCK", "GILDED_BLACKSTONE", "GLOWSTONE");
            default:
                return Material.GRAY_CONCRETE;
        }
    }

    private void applyFaceDisplayState(Entity entity, ApiBlockData data, BlockFaceDir dir) throws Exception {
        boolean active = data.isEnabled() && !data.isDepleted();
        int effPower = active ? data.getFacePower(dir) : 0;

        Material mat;
        if (!active) {
            mat = Material.COAL_BLOCK;
        } else if (effPower <= 0) {
            mat = Material.BLACK_CONCRETE;
        } else if (data.getTier() == BlockTier.ETERNAL) {
            mat = effPower >= 10
                    ? MaterialCompat.firstAvailable("AMETHYST_BLOCK", "PURPUR_BLOCK", "MAGENTA_CONCRETE")
                    : Material.MAGENTA_STAINED_GLASS;
        } else if (data.getMode() == BlockMode.OUTPUT) {
            if (effPower >= 10) mat = Material.REDSTONE_BLOCK;
            else if (effPower >= 5) mat = Material.RED_STAINED_GLASS;
            else mat = Material.ORANGE_STAINED_GLASS;
        } else {
            if (effPower >= 11) mat = Material.DIAMOND_BLOCK;
            else if (effPower >= 6) mat = Material.CYAN_STAINED_GLASS;
            else mat = Material.LIGHT_BLUE_STAINED_GLASS;
        }

        setBlockMethod.invoke(entity, mat.createBlockData());
        int lightLevel = effPower > 0 ? Math.min(15, 7 + (effPower * 8) / 15) : 3;
        setBrightnessMethod.invoke(entity, brightnessCtor.newInstance(lightLevel, lightLevel));

        // Sleek glowing center socket pad protruding 0.018 blocks beyond the block face
        float padSize = effPower > 0 ? (0.28f + (effPower / 15.0f) * 0.22f) : 0.24f;
        float thick = 0.024f;
        float halfPad = padSize / 2.0f;

        float tx, ty, tz, sx, sy, sz;
        switch (dir) {
            case NORTH:
                tx = 0.5f - halfPad; ty = 0.5f - halfPad; tz = -thick + 0.006f;
                sx = padSize; sy = padSize; sz = thick;
                break;
            case SOUTH:
                tx = 0.5f - halfPad; ty = 0.5f - halfPad; tz = 1.0f - 0.006f;
                sx = padSize; sy = padSize; sz = thick;
                break;
            case WEST:
                tx = -thick + 0.006f; ty = 0.5f - halfPad; tz = 0.5f - halfPad;
                sx = thick; sy = padSize; sz = padSize;
                break;
            case EAST:
                tx = 1.0f - 0.006f; ty = 0.5f - halfPad; tz = 0.5f - halfPad;
                sx = thick; sy = padSize; sz = padSize;
                break;
            case UP:
                tx = 0.5f - halfPad; ty = 1.0f - 0.006f; tz = 0.5f - halfPad;
                sx = padSize; sy = thick; sz = padSize;
                break;
            case DOWN:
            default:
                tx = 0.5f - halfPad; ty = -thick + 0.006f; tz = 0.5f - halfPad;
                sx = padSize; sy = thick; sz = padSize;
                break;
        }

        setTransformationMethod.invoke(entity, createTransformation(tx, ty, tz, sx, sy, sz));
    }

    private Color createTranslucentBgColor() {
        try {
            Method fromArgb = Color.class.getMethod("fromARGB", int.class, int.class, int.class, int.class);
            return (Color) fromArgb.invoke(null, 175, 10, 12, 18);
        } catch (Throwable ignored) {
            return Color.fromRGB(10, 12, 18);
        }
    }

    private Object createTransformation(float tx, float ty, float tz, float sx, float sy, float sz) throws Exception {
        Object translation = vector3fCtor.newInstance(tx, ty, tz);
        Object zeroRot = axisAngle4fCtor.newInstance(0f, 0f, 0f, 1f);
        Object scale = vector3fCtor.newInstance(sx, sy, sz);
        return transformationCtor.newInstance(translation, zeroRot, scale, zeroRot);
    }

    private String formatLabelText(ApiBlockData data) {
        String glyph = data.getMode() == BlockMode.OUTPUT
                ? ChatColor.RED + "◆"
                : ChatColor.AQUA + "◈";
        if (!data.isEnabled()) {
            glyph = ChatColor.DARK_RED + "×";
        } else if (data.isDepleted()) {
            glyph = ChatColor.GOLD + "!";
        }
        String tierPrefix = data.getTier().getColor() + "[" + data.getTier().getZhName() + "] ";
        String durText;
        if (data.isInfiniteDurability()) {
            durText = ChatColor.LIGHT_PURPLE + "∞";
        } else {
            int pct = (int) Math.round(data.getDurabilityRatio() * 100.0);
            ChatColor dc = pct > 50 ? ChatColor.GREEN : (pct > 20 ? ChatColor.YELLOW : ChatColor.RED);
            durText = dc + "" + pct + "%";
        }
        String name = data.getLabel() != null && !data.getLabel().isEmpty() ? data.getLabel() : data.getId();
        if (name.length() > 14) name = name.substring(0, 14) + "…";
        return glyph + " " + tierPrefix + ChatColor.WHITE + name + ChatColor.GRAY + " " + durText;
    }
}
