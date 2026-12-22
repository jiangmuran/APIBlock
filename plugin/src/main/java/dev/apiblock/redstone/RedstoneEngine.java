package dev.apiblock.redstone;

import dev.apiblock.api.EventHub;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.visual.BlockVisualManager;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.AnaloguePowerable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.type.NoteBlock;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tick-budgeted, coalescing Redstone I/O engine for Output and Input APIBlocks.
 *
 * Performance guarantees:
 *  - Rapid API writes to the same (block, face) within a single tick coalesce (last-write-wins).
 *  - Main-thread block updates are capped at `maxUpdatesPerTick` to prevent lag spikes.
 *  - Input scans are triggered by O(1) spatial chunk filtering and coalesced once per tick.
 */
public final class RedstoneEngine {

    private final Plugin plugin;
    private final BlockRepository repository;
    private final EventHub eventHub;
    private volatile BlockVisualManager visualManager;

    private volatile int maxUpdatesPerTick = 64;
    private volatile long maxPulseDurationMs = 60_000L;

    // Coalesced pending Output writes: blockId -> bitmask of dirty faces (bits 0..5)
    private final ConcurrentHashMap<String, Integer> pendingOutputFaces = new ConcurrentHashMap<>();

    // Coalesced pending Input scans: set of blockIds
    private final Set<String> pendingInputScans = ConcurrentHashMap.newKeySet();

    // Pulse cancellation tokens: "blockId:faceIdx" -> monotonic generation
    private final ConcurrentHashMap<String, Long> pulseGenerations = new ConcurrentHashMap<>();
    private final AtomicLong generationSeq = new AtomicLong();

    private long tickCounter = 0;

    public RedstoneEngine(Plugin plugin, BlockRepository repository, EventHub eventHub) {
        this.plugin = plugin;
        this.repository = repository;
        this.eventHub = eventHub;
    }

    public void setVisualManager(BlockVisualManager visualManager) {
        this.visualManager = visualManager;
    }

    public void updateLimits(int maxUpdatesPerTick, long maxPulseDurationMs) {
        this.maxUpdatesPerTick = Math.max(4, maxUpdatesPerTick);
        this.maxPulseDurationMs = Math.max(50L, maxPulseDurationMs);
    }

    /**
     * Queues an Output face change from any thread (async HTTP/WS or main thread).
     */
    public void queueOutputFace(ApiBlockData data, BlockFaceDir dir) {
        if (data == null || data.getMode() != BlockMode.OUTPUT) return;
        int bit = 1 << dir.getIndex();
        pendingOutputFaces.merge(data.getId(), bit, (a, b) -> a | b);
    }

    public void queueAllOutputFaces(ApiBlockData data) {
        if (data == null || data.getMode() != BlockMode.OUTPUT) return;
        pendingOutputFaces.put(data.getId(), 0b111111);
    }

    /**
     * Applies an Output face value and optionally schedules an automatic turn-off pulse.
     */
    public void setOutputPower(ApiBlockData data, BlockFaceDir dir, int power, long durationMs) {
        if (data == null || data.getMode() != BlockMode.OUTPUT) return;
        int clamped = ApiBlockData.clampPower(power);
        String pulseKey = data.getId() + ":" + dir.getIndex();
        long gen = generationSeq.incrementAndGet();
        pulseGenerations.put(pulseKey, gen);

        boolean changed = data.setFacePower(dir, clamped);
        queueOutputFace(data, dir);
        if (changed) {
            repository.markDirty();
            eventHub.publishState(data);
        }

        if (durationMs > 0 && clamped > 0) {
            long boundedMs = Math.min(durationMs, maxPulseDurationMs);
            long ticks = Math.max(1L, Math.round(boundedMs / 50.0));
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                Long currentGen = pulseGenerations.get(pulseKey);
                if (currentGen == null || currentGen != gen) {
                    return; // superseded by a newer API call
                }
                if (repository.getById(data.getId()) == null) return;
                if (data.setFacePower(dir, 0)) {
                    queueOutputFace(data, dir);
                    repository.markDirty();
                    eventHub.publishState(data);
                }
            }, ticks);
        }
    }

    /**
     * Marks an Input block dirty so its 6 faces are re-sampled on the next tick.
     */
    public void markInputDirty(String blockId) {
        pendingInputScans.add(blockId);
    }

    /**
     * Called once per server tick on the main thread.
     */
    public void tick() {
        tickCounter++;
        flushOutputs();
        flushInputs();

        // Periodic lightweight reconciliation (every 20 ticks = 1s) catches edge cases like
        // pistons pushing a redstone block next to an Input block or chunk load status changes.
        if (tickCounter % 20 == 0) {
            reconcileLoadedBlocks();
        }
    }

    private void flushOutputs() {
        if (pendingOutputFaces.isEmpty()) return;
        int budget = maxUpdatesPerTick;
        Iterator<Map.Entry<String, Integer>> it = pendingOutputFaces.entrySet().iterator();
        while (it.hasNext() && budget > 0) {
            Map.Entry<String, Integer> entry = it.next();
            String id = entry.getKey();
            Integer mask = pendingOutputFaces.remove(id);
            if (mask == null || mask == 0) continue;

            ApiBlockData data = repository.getById(id);
            if (data == null || data.getMode() != BlockMode.OUTPUT) continue;

            World world = Bukkit.getWorld(data.getWorld());
            boolean loaded = world != null && world.isChunkLoaded(data.getChunkX(), data.getChunkZ());
            data.setChunkLoaded(loaded);
            if (!loaded) continue;

            Block core = world.getBlockAt(data.getX(), data.getY(), data.getZ());
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                if ((mask & (1 << dir.getIndex())) != 0) {
                    applySingleFaceOutput(core, data, dir);
                    budget--;
                }
            }

            BlockVisualManager vm = this.visualManager;
            if (vm != null) {
                vm.updateVisual(data);
            }
        }
    }

    private void applySingleFaceOutput(Block core, ApiBlockData data, BlockFaceDir dir) {
        int targetPower = (data.isEnabled() && !data.isDepleted()) ? data.getFacePower(dir) : 0;
        Block neighbor = core.getRelative(dir.getBukkitFace());
        Material type = neighbor.getType();
        BlockData bd = neighbor.getBlockData();

        // 1. Primary analog output: Redstone Dust (0-15 exact per-face strength!)
        if (type == Material.REDSTONE_WIRE && bd instanceof AnaloguePowerable) {
            AnaloguePowerable wire = (AnaloguePowerable) bd;
            if (wire.getPower() != targetPower) {
                wire.setPower(targetPower);
                neighbor.setBlockData(wire, true);
            }
            return;
        }

        // 2. Direct-touch Redstone Lamp
        if (type == Material.REDSTONE_LAMP && bd instanceof Lightable) {
            Lightable lamp = (Lightable) bd;
            boolean shouldLit = targetPower > 0;
            if (lamp.isLit() != shouldLit) {
                lamp.setLit(shouldLit);
                neighbor.setBlockData(lamp, true);
            }
            return;
        }

        // 3. Direct-touch Doors, Trapdoors, Fence Gates
        if (bd instanceof Openable && isRedstoneOpenable(type)) {
            Openable openable = (Openable) bd;
            boolean shouldOpen = targetPower > 0;
            if (openable.isOpen() != shouldOpen) {
                openable.setOpen(shouldOpen);
                neighbor.setBlockData(openable, true);
            }
            return;
        }

        // 4. Direct-touch Note Block (plays on rising power)
        if (type == Material.NOTE_BLOCK && bd instanceof NoteBlock && targetPower > 0) {
            NoteBlock nb = (NoteBlock) bd;
            if (!nb.isPowered()) {
                nb.setPowered(true);
                neighbor.setBlockData(nb, true);
            }
        }
    }

    private boolean isRedstoneOpenable(Material type) {
        String name = type.name();
        return name.endsWith("_DOOR") || name.endsWith("_TRAPDOOR") || name.endsWith("_FENCE_GATE");
    }

    /**
     * Intercepts Spigot's BlockRedstoneEvent to pin adjacent Redstone Dust / Lamps
     * at the Output APIBlock's exact per-face signal strength (0-15).
     */
    public void handleRedstoneEvent(BlockRedstoneEvent event) {
        Block block = event.getBlock();
        World world = block.getWorld();
        int cx = block.getX() >> 4;
        int cz = block.getZ() >> 4;

        // O(1) fast path: skip chunks without any nearby APIBlock
        if (!repository.hasBlocksNearChunk(world.getName(), cx, cz)) {
            return;
        }

        int maxApiOutput = 0;
        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            int ax = block.getX() + dir.getModX();
            int ay = block.getY() + dir.getModY();
            int az = block.getZ() + dir.getModZ();
            ApiBlockData adj = repository.getAt(world.getName(), ax, ay, az);
            if (adj == null) continue;

            if (adj.getMode() == BlockMode.OUTPUT && adj.isEnabled() && !adj.isDepleted()) {
                // `dir` goes from redstone block -> APIBlock, so opposite() goes from APIBlock -> redstone block
                int p = adj.getFacePower(dir.opposite());
                if (p > maxApiOutput) {
                    maxApiOutput = p;
                }
            } else if (adj.getMode() == BlockMode.INPUT) {
                markInputDirty(adj.getId());
            }
        }

        if (maxApiOutput > 0) {
            Material type = block.getType();
            if (type == Material.REDSTONE_WIRE || type == Material.REDSTONE_LAMP) {
                if (event.getNewCurrent() < maxApiOutput) {
                    event.setNewCurrent(maxApiOutput);
                }
            }
        }
    }

    /**
     * Called from BlockPhysicsEvent when a block changes near a chunk containing APIBlocks.
     */
    public void handlePhysicsNear(Block changed) {
        World world = changed.getWorld();
        String wName = world.getName();
        int cx = changed.getX() >> 4;
        int cz = changed.getZ() >> 4;
        if (!repository.hasBlocksNearChunk(wName, cx, cz)) {
            return;
        }

        // Check direct 6 neighbors for Input APIBlocks (O(6) hash lookups, zero allocations)
        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            ApiBlockData adj = repository.getAt(
                    wName,
                    changed.getX() + dir.getModX(),
                    changed.getY() + dir.getModY(),
                    changed.getZ() + dir.getModZ()
            );
            if (adj != null && adj.getMode() == BlockMode.INPUT) {
                markInputDirty(adj.getId());
            }
        }
    }

    /**
     * Called when a player places a redstone component next to an Output APIBlock so it lights up immediately.
     */
    public void handleAdjacentBlockPlaced(Block placed) {
        World world = placed.getWorld();
        String wName = world.getName();
        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            ApiBlockData adj = repository.getAt(
                    wName,
                    placed.getX() + dir.getModX(),
                    placed.getY() + dir.getModY(),
                    placed.getZ() + dir.getModZ()
            );
            if (adj == null) continue;
            if (adj.getMode() == BlockMode.OUTPUT) {
                BlockFaceDir outFace = dir.opposite();
                Bukkit.getScheduler().runTaskLater(plugin, () -> queueOutputFace(adj, outFace), 1L);
            } else if (adj.getMode() == BlockMode.INPUT) {
                markInputDirty(adj.getId());
            }
        }
    }

    private void flushInputs() {
        if (pendingInputScans.isEmpty()) return;
        Iterator<String> it = pendingInputScans.iterator();
        while (it.hasNext()) {
            String id = it.next();
            it.remove();
            ApiBlockData data = repository.getById(id);
            if (data != null && data.getMode() == BlockMode.INPUT) {
                scanInputBlock(data);
            }
        }
    }

    public boolean scanInputBlock(ApiBlockData data) {
        if (data == null || data.getMode() != BlockMode.INPUT) return false;
        World world = Bukkit.getWorld(data.getWorld());
        boolean loaded = world != null && world.isChunkLoaded(data.getChunkX(), data.getChunkZ());
        data.setChunkLoaded(loaded);
        if (!loaded) return false;

        Block core = world.getBlockAt(data.getX(), data.getY(), data.getZ());
        boolean changed = false;
        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            int power = readIncomingFacePower(core, dir);
            if (data.setFacePower(dir, power)) {
                changed = true;
            }
        }

        if (changed) {
            repository.markDirty();
            eventHub.publishState(data);
            BlockVisualManager vm = this.visualManager;
            if (vm != null) {
                vm.updateVisual(data);
            }
        }
        return changed;
    }

    /**
     * Accurately reads the redstone power (0-15) entering `core` from face `dir`.
     */
    private int readIncomingFacePower(Block core, BlockFaceDir dir) {
        int bukkitPower = core.getBlockPower(dir.getBukkitFace());
        Block neighbor = core.getRelative(dir.getBukkitFace());
        Material nType = neighbor.getType();
        // Direct redstone block always provides 15
        if (nType == Material.REDSTONE_BLOCK) {
            return 15;
        }
        // If redstone dust sits directly on top (UP), its own power level is delivered into core
        if (dir == BlockFaceDir.UP && nType == Material.REDSTONE_WIRE) {
            BlockData bd = neighbor.getBlockData();
            if (bd instanceof AnaloguePowerable) {
                bukkitPower = Math.max(bukkitPower, ((AnaloguePowerable) bd).getPower());
            }
        }
        return ApiBlockData.clampPower(bukkitPower);
    }

    private void reconcileLoadedBlocks() {
        for (ApiBlockData data : repository.listAll()) {
            World world = Bukkit.getWorld(data.getWorld());
            boolean loaded = world != null && world.isChunkLoaded(data.getChunkX(), data.getChunkZ());
            boolean wasLoaded = data.isChunkLoaded();
            data.setChunkLoaded(loaded);
            if (!loaded) continue;

            if (data.getMode() == BlockMode.INPUT) {
                scanInputBlock(data);
            } else if (!wasLoaded) {
                queueAllOutputFaces(data);
            }
        }
    }

    public void onChunkLoad(Chunk chunk) {
        Set<ApiBlockData> blocks = repository.getInChunk(chunk.getWorld().getName(), chunk.getX(), chunk.getZ());
        if (blocks.isEmpty()) return;
        for (ApiBlockData data : blocks) {
            data.setChunkLoaded(true);
            if (data.getMode() == BlockMode.OUTPUT) {
                queueAllOutputFaces(data);
            } else {
                markInputDirty(data.getId());
            }
            BlockVisualManager vm = this.visualManager;
            if (vm != null) {
                vm.ensureVisual(data);
            }
        }
    }

    public void onChunkUnload(Chunk chunk) {
        Set<ApiBlockData> blocks = repository.getInChunk(chunk.getWorld().getName(), chunk.getX(), chunk.getZ());
        if (blocks.isEmpty()) return;
        for (ApiBlockData data : blocks) {
            data.setChunkLoaded(false);
            BlockVisualManager vm = this.visualManager;
            if (vm != null) {
                vm.removeVisual(data.getId());
            }
        }
    }

    public void zeroAndDisconnectBlock(ApiBlockData data) {
        if (data == null || data.getMode() != BlockMode.OUTPUT) return;
        data.zeroAllFaces();
        World world = Bukkit.getWorld(data.getWorld());
        if (world != null && world.isChunkLoaded(data.getChunkX(), data.getChunkZ())) {
            Block core = world.getBlockAt(data.getX(), data.getY(), data.getZ());
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                applySingleFaceOutput(core, data, dir);
            }
        }
    }

    /**
     * Cleans up adjacent redstone dust/lamps left behind after a piston pushes an Output APIBlock away.
     */
    public void refreshOldNeighbors(String worldName, int oldX, int oldY, int oldZ) {
        World world = Bukkit.getWorld(worldName);
        if (world == null || !world.isChunkLoaded(oldX >> 4, oldZ >> 4)) return;
        Block oldCore = world.getBlockAt(oldX, oldY, oldZ);
        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            Block neighbor = oldCore.getRelative(dir.getBukkitFace());
            Material type = neighbor.getType();
            BlockData bd = neighbor.getBlockData();
            if (type == Material.REDSTONE_WIRE && bd instanceof AnaloguePowerable) {
                AnaloguePowerable wire = (AnaloguePowerable) bd;
                if (wire.getPower() > 0) {
                    wire.setPower(0);
                    neighbor.setBlockData(wire, true);
                }
            } else if (type == Material.REDSTONE_LAMP && bd instanceof Lightable) {
                Lightable lamp = (Lightable) bd;
                if (lamp.isLit()) {
                    lamp.setLit(false);
                    neighbor.setBlockData(lamp, true);
                }
            }
        }
    }
}
