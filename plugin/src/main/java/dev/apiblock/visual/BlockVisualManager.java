package dev.apiblock.visual;

import dev.apiblock.compat.ServerVersion;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Manages the in-game appearance of APIBlocks across all versions (1.16.5 - 26.x+):
 *  - On MC 1.19.4+ (including 1.20.x, 1.21.x, 26.x+): spawns non-persistent 3D BlockDisplay
 *    glowing LED indicator strips on all 6 faces + a sleek floating TextDisplay badge, using
 *    reflection so the plugin compiles cleanly against Spigot 1.16.5 with zero NMS.
 *  - On MC 1.16.5 - 1.19.3 (or when display entities are disabled): gracefully falls back
 *    to lightweight color-coded redstone dust particles on active faces.
 */
public final class BlockVisualManager {

    private final ServerVersion version;
    private final BlockRepository repository;
    private final Logger logger;

    private volatile boolean useDisplayEntities;
    private volatile boolean showFloatingLabel;
    private volatile boolean particlesEnabled;

    // Reflection handles for 1.19.4+ Display Entities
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

    // Dust particle resolved safely across 1.16.5 (REDSTONE) and 1.20.5+/26.x (DUST)
    private Particle dustParticle;

    // Tracked visual entities per blockId: 6 face BlockDisplays + optional TextDisplay
    private static final class VisualBundle {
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
            logger.info("Enabled 3D Display Entity LED visuals (MC " + version.getShortDisplay() + ").");
        } catch (Throwable t) {
            displayApiReady = false;
            logger.info("Display Entity visuals unavailable (" + t.getClass().getSimpleName() + "); using particle fallback.");
        }
    }

    /**
     * Must be called on the main server thread.
     */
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
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                Entity entity = world.spawnEntity(baseLoc, blockDisplayType);
                entity.setPersistent(false);
                entity.setInvulnerable(true);
                entity.addScoreboardTag("apiblock_visual");
                setViewRangeMethod.invoke(entity, 0.55f);
                applyFaceDisplayState(entity, data.getMode(), dir, data.getFacePower(dir), data.isEnabled() && !data.isDepleted());
                bundle.faceDisplays[dir.getIndex()] = entity.getUniqueId();
            }

            if (showFloatingLabel) {
                Location labelLoc = baseLoc.clone().add(0.5, 1.24, 0.5);
                Entity labelEntity = world.spawnEntity(labelLoc, textDisplayType);
                labelEntity.setPersistent(false);
                labelEntity.setInvulnerable(true);
                labelEntity.addScoreboardTag("apiblock_visual");
                setBillboardMethod.invoke(labelEntity, billboardCenter);
                setViewRangeMethod.invoke(labelEntity, 0.25f);
                setSeeThroughMethod.invoke(labelEntity, false);
                setBackgroundColorMethod.invoke(labelEntity, createTranslucentBgColor());
                setTextMethod.invoke(labelEntity, formatLabelText(data));
                // Compact sleek text scale (0.55x)
                Object trans = createTransformation(0f, 0f, 0f, 0.55f, 0.55f, 0.55f);
                setTransformationMethod.invoke(labelEntity, trans);
                bundle.labelDisplay = labelEntity.getUniqueId();
            }

            bundles.put(data.getId(), bundle);
        } catch (Throwable t) {
            removeVisual(data.getId());
        }
    }

    /**
     * Must be called on the main server thread.
     */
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
                    applyFaceDisplayState(ent, data.getMode(), dir, data.getFacePower(dir), data.isEnabled() && !data.isDepleted());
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

    /**
     * Must be called on the main server thread.
     */
    public void removeVisual(String blockId) {
        VisualBundle bundle = bundles.remove(blockId);
        if (bundle == null) return;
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
     * Periodic subtle particle feedback (runs every 10 ticks on main thread).
     * Provides crisp visual feedback on 1.16.5-1.19.3 and soft glow particles on newer versions.
     */
    public void tickParticles() {
        if (!particlesEnabled || dustParticle == null) return;
        for (ApiBlockData data : repository.listAll()) {
            if (!data.isChunkLoaded() || !data.isEnabled()) continue;
            World world = Bukkit.getWorld(data.getWorld());
            if (world == null || world.getPlayers().isEmpty()) continue;

            int[] powers = data.snapshotPowers();
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                int power = powers[dir.getIndex()];
                if (power <= 0) continue;

                double px = data.getX() + 0.5 + dir.getModX() * 0.54;
                double py = data.getY() + 0.5 + dir.getModY() * 0.54;
                double pz = data.getZ() + 0.5 + dir.getModZ() * 0.54;

                Color color = data.getMode() == BlockMode.OUTPUT
                        ? Color.fromRGB(255, Math.min(255, 45 + power * 9), 38)
                        : Color.fromRGB(24, Math.min(255, 145 + power * 7), 255);
                float size = 0.55f + (power / 15.0f) * 0.55f;
                world.spawnParticle(dustParticle, px, py, pz, 1, 0.04, 0.04, 0.04, 0, new Particle.DustOptions(color, size));
            }
        }
    }

    private boolean isBundleAlive(VisualBundle bundle) {
        UUID first = bundle.faceDisplays[0];
        if (first == null) return false;
        Entity ent = Bukkit.getEntity(first);
        return ent != null && ent.isValid();
    }

    private void applyFaceDisplayState(Entity entity, BlockMode mode, BlockFaceDir dir, int power, boolean enabled) throws Exception {
        int effPower = enabled ? power : 0;
        Material mat;
        if (!enabled) {
            mat = Material.BLACK_CONCRETE;
        } else if (effPower <= 0) {
            mat = Material.GRAY_CONCRETE;
        } else if (mode == BlockMode.OUTPUT) {
            mat = effPower >= 10 ? Material.REDSTONE_BLOCK : Material.RED_STAINED_GLASS;
        } else {
            mat = effPower >= 10 ? Material.DIAMOND_BLOCK : Material.CYAN_STAINED_GLASS;
        }

        setBlockMethod.invoke(entity, mat.createBlockData());
        int lightLevel = effPower > 0 ? Math.min(15, 6 + (effPower * 9) / 15) : 2;
        setBrightnessMethod.invoke(entity, brightnessCtor.newInstance(lightLevel, lightLevel));

        // Slim glowing LED pad centered on each face, slightly protruding by 0.015 blocks
        float padSize = effPower > 0 ? (0.28f + (effPower / 15.0f) * 0.30f) : 0.24f;
        float thick = 0.025f;
        float halfPad = padSize / 2.0f;

        float tx, ty, tz, sx, sy, sz;
        switch (dir) {
            case NORTH: // -Z face (z = 0)
                tx = 0.5f - halfPad; ty = 0.5f - halfPad; tz = -thick + 0.005f;
                sx = padSize; sy = padSize; sz = thick;
                break;
            case SOUTH: // +Z face (z = 1)
                tx = 0.5f - halfPad; ty = 0.5f - halfPad; tz = 1.0f - 0.005f;
                sx = padSize; sy = padSize; sz = thick;
                break;
            case WEST: // -X face (x = 0)
                tx = -thick + 0.005f; ty = 0.5f - halfPad; tz = 0.5f - halfPad;
                sx = thick; sy = padSize; sz = padSize;
                break;
            case EAST: // +X face (x = 1)
                tx = 1.0f - 0.005f; ty = 0.5f - halfPad; tz = 0.5f - halfPad;
                sx = thick; sy = padSize; sz = padSize;
                break;
            case UP: // +Y face (y = 1)
                tx = 0.5f - halfPad; ty = 1.0f - 0.005f; tz = 0.5f - halfPad;
                sx = padSize; sy = thick; sz = padSize;
                break;
            case DOWN: // -Y face (y = 0)
            default:
                tx = 0.5f - halfPad; ty = -thick + 0.005f; tz = 0.5f - halfPad;
                sx = padSize; sy = thick; sz = padSize;
                break;
        }

        setTransformationMethod.invoke(entity, createTransformation(tx, ty, tz, sx, sy, sz));
    }

    private Color createTranslucentBgColor() {
        try {
            Method fromArgb = Color.class.getMethod("fromARGB", int.class, int.class, int.class, int.class);
            return (Color) fromArgb.invoke(null, 165, 12, 16, 26);
        } catch (Throwable ignored) {
            return Color.fromRGB(12, 16, 26);
        }
    }

    private Object createTransformation(float tx, float ty, float tz, float sx, float sy, float sz) throws Exception {
        Object translation = vector3fCtor.newInstance(tx, ty, tz);
        Object zeroRot = axisAngle4fCtor.newInstance(0f, 0f, 0f, 1f);
        Object scale = vector3fCtor.newInstance(sx, sy, sz);
        return transformationCtor.newInstance(translation, zeroRot, scale, zeroRot);
    }

    private String formatLabelText(ApiBlockData data) {
        String badge = data.getMode() == BlockMode.OUTPUT
                ? ChatColor.RED + "⚡"
                : ChatColor.AQUA + "📡";
        if (!data.isEnabled()) {
            badge = ChatColor.DARK_RED + "✖";
        } else if (data.isDepleted()) {
            badge = ChatColor.RED + "⚠";
        }
        String tierPrefix = data.getTier().getColor() + "[" + data.getTier().getZhName() + "] ";
        String durText;
        if (data.isInfiniteDurability()) {
            durText = ChatColor.LIGHT_PURPLE + "♾";
        } else {
            int pct = (int) Math.round(data.getDurabilityRatio() * 100.0);
            ChatColor dc = pct > 50 ? ChatColor.GREEN : (pct > 20 ? ChatColor.YELLOW : ChatColor.RED);
            durText = dc + "" + pct + "%";
        }
        String name = data.getLabel() != null && !data.getLabel().isEmpty() ? data.getLabel() : data.getId();
        if (name.length() > 14) name = name.substring(0, 14) + "…";
        return badge + " " + tierPrefix + ChatColor.WHITE + name + ChatColor.GRAY + " " + durText;
    }
}
