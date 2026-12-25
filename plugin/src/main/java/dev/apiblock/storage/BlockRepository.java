package dev.apiblock.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * High-performance thread-safe spatial repository with atomic debounced async JSON persistence.
 */
public final class BlockRepository {

    private static final SecureRandom RNG = new SecureRandom();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final File storageFile;
    private final Logger logger;

    private final ConcurrentHashMap<String, ApiBlockData> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ApiBlockData> byBlockKey = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ConcurrentHashMap<Long, Set<ApiBlockData>>> byWorldChunk = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<String>> byOwner = new ConcurrentHashMap<>();

    /** False once a damaged file could not be backed up: overwriting it would destroy the only copy. */
    private volatile boolean writable = true;
    private final AtomicBoolean dirty = new AtomicBoolean(false);
    private final ScheduledExecutorService ioExecutor;

    public BlockRepository(File dataFolder, Logger logger) {
        this.storageFile = new File(dataFolder, "blocks.json");
        this.logger = logger;
        this.ioExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "APIBlock-Storage");
            t.setDaemon(true);
            return t;
        });
        this.ioExecutor.scheduleAtFixedRate(this::flushIfDirty, 5, 5, TimeUnit.SECONDS);
    }

    public static long packChunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) | (chunkZ & 0xffffffffL);
    }

    public static String generateBlockId(BlockMode mode) {
        byte[] bytes = new byte[6];
        RNG.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(mode == BlockMode.OUTPUT ? "out_" : "in_");
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public static String generateSecretToken() {
        byte[] bytes = new byte[24];
        RNG.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        int maxLen = Math.max(a.length(), b.length());
        int diff = a.length() ^ b.length();
        for (int i = 0; i < maxLen; i++) {
            char ca = i < a.length() ? a.charAt(i) : 0;
            char cb = i < b.length() ? b.charAt(i) : 0;
            diff |= ca ^ cb;
        }
        return diff == 0;
    }

    public synchronized void register(ApiBlockData data) {
        byId.put(data.getId(), data);
        byBlockKey.put(data.getBlockKey(), data);
        byWorldChunk
                .computeIfAbsent(data.getWorld(), w -> new ConcurrentHashMap<>())
                .computeIfAbsent(packChunkKey(data.getChunkX(), data.getChunkZ()), k -> ConcurrentHashMap.newKeySet())
                .add(data);
        byOwner.computeIfAbsent(data.getOwnerUuid(), u -> ConcurrentHashMap.newKeySet()).add(data.getId());
        markDirty();
    }

    public synchronized ApiBlockData removeById(String id) {
        ApiBlockData removed = byId.remove(id);
        if (removed == null) return null;
        byBlockKey.remove(removed.getBlockKey(), removed);

        ConcurrentHashMap<Long, Set<ApiBlockData>> chunkMap = byWorldChunk.get(removed.getWorld());
        if (chunkMap != null) {
            long ck = packChunkKey(removed.getChunkX(), removed.getChunkZ());
            Set<ApiBlockData> set = chunkMap.get(ck);
            if (set != null) {
                set.remove(removed);
                if (set.isEmpty()) chunkMap.remove(ck);
            }
        }

        Set<String> owned = byOwner.get(removed.getOwnerUuid());
        if (owned != null) {
            owned.remove(id);
            if (owned.isEmpty()) byOwner.remove(removed.getOwnerUuid());
        }
        markDirty();
        return removed;
    }

    /**
     * Atomically updates spatial indexes when a piston pushes or pulls an APIBlock.
     */
    public synchronized void moveBlock(ApiBlockData data, int newX, int newY, int newZ) {
        if (data == null) return;
        byBlockKey.remove(data.getBlockKey(), data);

        ConcurrentHashMap<Long, Set<ApiBlockData>> chunkMap = byWorldChunk.get(data.getWorld());
        long oldChunkKey = packChunkKey(data.getChunkX(), data.getChunkZ());
        if (chunkMap != null) {
            Set<ApiBlockData> oldSet = chunkMap.get(oldChunkKey);
            if (oldSet != null) {
                oldSet.remove(data);
                if (oldSet.isEmpty()) chunkMap.remove(oldChunkKey);
            }
        }

        data.moveTo(newX, newY, newZ);
        byBlockKey.put(data.getBlockKey(), data);
        byWorldChunk
                .computeIfAbsent(data.getWorld(), w -> new ConcurrentHashMap<>())
                .computeIfAbsent(packChunkKey(data.getChunkX(), data.getChunkZ()), k -> ConcurrentHashMap.newKeySet())
                .add(data);
        markDirty();
    }

    public ApiBlockData getById(String id) {
        return id == null ? null : byId.get(id);
    }

    public ApiBlockData getAt(String world, int x, int y, int z) {
        return byBlockKey.get(ApiBlockData.blockKey(world, x, y, z));
    }

    public Set<ApiBlockData> getInChunk(String world, int chunkX, int chunkZ) {
        ConcurrentHashMap<Long, Set<ApiBlockData>> chunkMap = byWorldChunk.get(world);
        if (chunkMap == null) return Collections.emptySet();
        Set<ApiBlockData> set = chunkMap.get(packChunkKey(chunkX, chunkZ));
        return set != null ? set : Collections.emptySet();
    }

    /**
     * Ultra-fast O(1) check used in BlockPhysicsEvent/BlockRedstoneEvent to skip untouched chunks.
     */
    public boolean hasBlocksNearChunk(String world, int chunkX, int chunkZ) {
        ConcurrentHashMap<Long, Set<ApiBlockData>> chunkMap = byWorldChunk.get(world);
        if (chunkMap == null || chunkMap.isEmpty()) return false;
        if (chunkMap.containsKey(packChunkKey(chunkX, chunkZ))) return true;
        // A redstone component on a chunk border may neighbor an APIBlock in an adjacent chunk.
        return chunkMap.containsKey(packChunkKey(chunkX + 1, chunkZ))
                || chunkMap.containsKey(packChunkKey(chunkX - 1, chunkZ))
                || chunkMap.containsKey(packChunkKey(chunkX, chunkZ + 1))
                || chunkMap.containsKey(packChunkKey(chunkX, chunkZ - 1));
    }

    public int countByOwner(UUID ownerUuid) {
        Set<String> set = byOwner.get(ownerUuid);
        return set == null ? 0 : set.size();
    }

    public List<ApiBlockData> listByOwner(UUID ownerUuid) {
        Set<String> ids = byOwner.get(ownerUuid);
        if (ids == null || ids.isEmpty()) return Collections.emptyList();
        List<ApiBlockData> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            ApiBlockData data = byId.get(id);
            if (data != null) out.add(data);
        }
        return out;
    }

    public Collection<ApiBlockData> listAll() {
        return Collections.unmodifiableCollection(byId.values());
    }

    public int size() {
        return byId.size();
    }

    public void markDirty() {
        dirty.set(true);
    }

    /**
     * Restores all blocks. One unreadable entry never costs the others, and whenever anything could not
     * be read the original file is copied aside first, because the next save replaces it.
     */
    public void load() {
        if (!storageFile.exists()) return;
        int loaded = 0;
        int failed = 0;
        try {
            String raw = new String(Files.readAllBytes(storageFile.toPath()), StandardCharsets.UTF_8);
            for (JsonElement el : new JsonParser().parse(raw).getAsJsonArray()) {
                try {
                    register(parseBlock(el.getAsJsonObject()));
                    loaded++;
                } catch (RuntimeException e) {
                    failed++;
                    logger.warning("Skipped an unreadable entry in blocks.json: " + e);
                }
            }
        } catch (IOException | RuntimeException e) {
            failed++;
            logger.severe("blocks.json is not readable: " + e);
        }
        if (failed > 0) backupDamagedFile();
        dirty.set(false);
        logger.info("Loaded " + loaded + " APIBlock(s) from blocks.json.");
    }

    private void backupDamagedFile() {
        File backup = new File(storageFile.getParentFile(), "blocks.damaged-" + System.currentTimeMillis() + ".json");
        try {
            Files.copy(storageFile.toPath(), backup.toPath());
            logger.severe("The original blocks.json was kept as " + backup.getName() + " for manual recovery.");
        } catch (IOException e) {
            writable = false;
            throw new IllegalStateException("blocks.json is damaged and could not be backed up; refusing to overwrite it", e);
        }
    }

    private static ApiBlockData parseBlock(JsonObject obj) {
        String id = obj.get("id").getAsString();
        String token = obj.get("token").getAsString();
        BlockMode mode = BlockMode.fromString(obj.get("mode").getAsString());
        if (mode == null) throw new IllegalArgumentException("unknown mode");
        BlockTier tier = obj.has("tier") ? BlockTier.fromString(obj.get("tier").getAsString()) : BlockTier.IRON;
        long durability = obj.has("durability") ? obj.get("durability").getAsLong() : tier.getMaxDurability();
        String world = obj.get("world").getAsString();
        int x = obj.get("x").getAsInt();
        int y = obj.get("y").getAsInt();
        int z = obj.get("z").getAsInt();
        UUID ownerUuid = UUID.fromString(obj.get("ownerUuid").getAsString());
        String ownerName = obj.has("ownerName") ? obj.get("ownerName").getAsString() : "Unknown";
        String label = obj.has("label") ? obj.get("label").getAsString() : id;
        boolean enabled = !obj.has("enabled") || obj.get("enabled").getAsBoolean();
        long createdAt = obj.has("createdAt") ? obj.get("createdAt").getAsLong() : System.currentTimeMillis();
        long lastApiCallAt = obj.has("lastApiCallAt") ? obj.get("lastApiCallAt").getAsLong() : 0L;
        long totalCalls = obj.has("totalCalls") ? obj.get("totalCalls").getAsLong() : 0L;

        int[] powers = new int[6];
        if (obj.has("faces") && obj.get("faces").isJsonObject()) {
            JsonObject fObj = obj.getAsJsonObject("faces");
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                if (fObj.has(dir.getApiName())) {
                    powers[dir.getIndex()] = fObj.get(dir.getApiName()).getAsInt();
                }
            }
        }

        return new ApiBlockData(
                id, token, mode, tier, durability, world, x, y, z,
                ownerUuid, ownerName, label, enabled, powers,
                createdAt, lastApiCallAt, totalCalls
        );
    }

    public void flushIfDirty() {
        if (!dirty.compareAndSet(true, false)) return;
        saveNow();
    }

    public synchronized void saveNow() {
        if (!writable) return;
        try {
            File parent = storageFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            JsonArray arr = new JsonArray();
            for (ApiBlockData b : byId.values()) {
                arr.add(b.toApiJson(true, 20.0, null));
            }
            File tmp = new File(storageFile.getAbsolutePath() + ".tmp");
            Files.write(tmp.toPath(), GSON.toJson(arr).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), storageFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            logger.severe("Failed to save blocks.json: " + e.getMessage());
            dirty.set(true);
        }
    }

    public void shutdown() {
        ioExecutor.shutdown();
        saveNow();
    }
}
