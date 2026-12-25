package dev.apiblock.model;

import com.google.gson.JsonObject;

import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe domain model representing a placed APIBlock in the Minecraft world,
 * including its progression tier, durability, and live 6-face signal state.
 */
public final class ApiBlockData {

    private static final int MAX_LABEL_LENGTH = 48;

    private final String id;
    private volatile String token;
    private final BlockMode mode;
    private final BlockTier tier;
    private final String world;
    private volatile int x;
    private volatile int y;
    private volatile int z;
    private final UUID ownerUuid;
    private volatile String ownerName;
    private volatile String label;
    private volatile boolean enabled;
    private volatile boolean chunkLoaded;
    private volatile long chunkLeaseUntil;
    private long durability; // -1 for infinite (ETERNAL tier)
    private final int[] facePowers = new int[6];
    private final long createdAt;
    private volatile long lastApiCallAt;
    private final AtomicLong totalCalls;

    public ApiBlockData(
            String id,
            String token,
            BlockMode mode,
            String world,
            int x,
            int y,
            int z,
            UUID ownerUuid,
            String ownerName,
            String label,
            boolean enabled,
            int[] initialPowers,
            long createdAt,
            long lastApiCallAt,
            long totalCalls
    ) {
        this(id, token, mode, BlockTier.IRON, BlockTier.IRON.getMaxDurability(),
                world, x, y, z, ownerUuid, ownerName, label, enabled, initialPowers,
                createdAt, lastApiCallAt, totalCalls);
    }

    public ApiBlockData(
            String id,
            String token,
            BlockMode mode,
            BlockTier tier,
            long durability,
            String world,
            int x,
            int y,
            int z,
            UUID ownerUuid,
            String ownerName,
            String label,
            boolean enabled,
            int[] initialPowers,
            long createdAt,
            long lastApiCallAt,
            long totalCalls
    ) {
        this.id = id;
        this.token = token;
        this.mode = mode;
        this.tier = tier != null ? tier : BlockTier.IRON;
        this.durability = this.tier.isInfiniteDurability()
                ? -1L
                : Math.max(0L, Math.min(this.tier.getMaxDurability(), durability));
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.ownerUuid = ownerUuid;
        this.ownerName = ownerName;
        this.label = label != null ? label : id;
        this.enabled = enabled;
        this.createdAt = createdAt;
        this.lastApiCallAt = lastApiCallAt;
        this.totalCalls = new AtomicLong(totalCalls);
        if (initialPowers != null && initialPowers.length == 6) {
            synchronized (facePowers) {
                for (int i = 0; i < 6; i++) {
                    facePowers[i] = clampPower(initialPowers[i]);
                }
            }
        }
    }

    public static int clampPower(int power) {
        return Math.max(0, Math.min(15, power));
    }

    /**
     * Labels are shown in chat, holograms and action bars, so formatting codes and line breaks
     * are stripped: a label must not be able to forge other text.
     */
    public static String sanitizeLabel(String raw, String fallback) {
        String clean = raw == null ? "" : raw.replaceAll("\u00a7.?", "").replaceAll("\\p{Cntrl}+", " ").trim();
        if (clean.length() > MAX_LABEL_LENGTH) clean = clean.substring(0, MAX_LABEL_LENGTH).trim();
        return clean.isEmpty() ? fallback : clean;
    }

    public String getId() { return id; }
    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public BlockMode getMode() { return mode; }
    public BlockTier getTier() { return tier; }
    public String getWorld() { return world; }
    public int getX() { return x; }
    public int getY() { return y; }
    public int getZ() { return z; }
    public int getChunkX() { return x >> 4; }
    public int getChunkZ() { return z >> 4; }
    public UUID getOwnerUuid() { return ownerUuid; }
    public String getOwnerName() { return ownerName; }
    public void setOwnerName(String ownerName) { this.ownerName = ownerName; }
    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = label; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isChunkLoaded() { return chunkLoaded; }
    public void setChunkLoaded(boolean chunkLoaded) { this.chunkLoaded = chunkLoaded; }
    public long getChunkLeaseUntil() { return chunkLeaseUntil; }
    public void setChunkLeaseUntil(long chunkLeaseUntil) { this.chunkLeaseUntil = chunkLeaseUntil; }
    public long getCreatedAt() { return createdAt; }
    public long getLastApiCallAt() { return lastApiCallAt; }
    public long getTotalCalls() { return totalCalls.get(); }

    public synchronized long getDurability() {
        return durability;
    }

    public boolean isInfiniteDurability() {
        return tier.isInfiniteDurability();
    }

    public synchronized boolean isDepleted() {
        return !tier.isInfiniteDurability() && durability <= 0L;
    }

    public synchronized double getDurabilityRatio() {
        if (tier.isInfiniteDurability()) return 1.0;
        long max = Math.max(1L, tier.getMaxDurability());
        return Math.max(0.0, Math.min(1.0, (double) durability / max));
    }

    /**
     * Attempts to consume durability for an API operation.
     * Returns true if allowed (or infinite), false if block is already depleted.
     */
    public synchronized boolean consumeDurability(int cost) {
        if (tier.isInfiniteDurability()) return true;
        if (durability <= 0L) return false;
        durability = Math.max(0L, durability - Math.max(1, cost));
        return true;
    }

    public synchronized long repairPercent(double fraction) {
        if (tier.isInfiniteDurability()) return -1L;
        long max = tier.getMaxDurability();
        long add = Math.max(1L, Math.round(max * fraction));
        durability = Math.min(max, durability + add);
        return durability;
    }

    public synchronized void repairFull() {
        if (!tier.isInfiniteDurability()) {
            durability = tier.getMaxDurability();
        }
    }

    public synchronized void moveTo(int nx, int ny, int nz) {
        this.x = nx;
        this.y = ny;
        this.z = nz;
    }

    public void recordApiCall() {
        this.lastApiCallAt = System.currentTimeMillis();
        this.totalCalls.incrementAndGet();
    }

    public int getFacePower(BlockFaceDir dir) {
        synchronized (facePowers) {
            return facePowers[dir.getIndex()];
        }
    }

    public boolean setFacePower(BlockFaceDir dir, int power) {
        int clamped = clampPower(power);
        synchronized (facePowers) {
            int idx = dir.getIndex();
            if (facePowers[idx] == clamped) {
                return false;
            }
            facePowers[idx] = clamped;
            return true;
        }
    }

    public int[] snapshotPowers() {
        synchronized (facePowers) {
            return Arrays.copyOf(facePowers, 6);
        }
    }

    public boolean zeroAllFaces() {
        boolean changed = false;
        synchronized (facePowers) {
            for (int i = 0; i < 6; i++) {
                if (facePowers[i] != 0) {
                    facePowers[i] = 0;
                    changed = true;
                }
            }
        }
        return changed;
    }

    public String getBlockKey() {
        return blockKey(world, x, y, z);
    }

    public static String blockKey(String world, int x, int y, int z) {
        return world + ":" + x + ":" + y + ":" + z;
    }

    public JsonObject toApiJson(boolean includeToken, double serverTps, String transport) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", id);
        if (includeToken) {
            obj.addProperty("token", token);
        }
        obj.addProperty("mode", mode.name());
        obj.addProperty("tier", tier.name());
        obj.addProperty("tierName", tier.getZhName());
        obj.addProperty("durability", getDurability());
        obj.addProperty("maxDurability", tier.getMaxDurability());
        obj.addProperty("infiniteDurability", isInfiniteDurability());
        obj.addProperty("depleted", isDepleted());
        obj.add("capabilities", tier.toCapabilitiesJson());

        obj.addProperty("label", label);
        obj.addProperty("world", world);
        obj.addProperty("x", x);
        obj.addProperty("y", y);
        obj.addProperty("z", z);
        obj.addProperty("ownerUuid", ownerUuid.toString());
        obj.addProperty("ownerName", ownerName);
        obj.addProperty("enabled", enabled);
        obj.addProperty("chunkLoaded", chunkLoaded);
        obj.addProperty("chunkLeaseUntil", chunkLeaseUntil);

        int[] snap = snapshotPowers();
        JsonObject faces = new JsonObject();
        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            int val = snap[dir.getIndex()];
            // Wood tier reports binary ON/OFF (0 or 15) only
            if (!tier.supportsAnalogSignal()) {
                val = val > 0 ? 15 : 0;
            }
            faces.addProperty(dir.getApiName(), val);
        }
        obj.add("faces", faces);
        obj.addProperty("createdAt", createdAt);
        obj.addProperty("lastApiCallAt", lastApiCallAt);
        obj.addProperty("totalCalls", totalCalls.get());
        obj.addProperty("serverTps", Math.round(serverTps * 10.0) / 10.0);
        if (transport != null) {
            obj.addProperty("transport", transport);
        }
        return obj;
    }
}
