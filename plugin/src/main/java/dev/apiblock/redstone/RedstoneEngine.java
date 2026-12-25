package dev.apiblock.redstone;

import dev.apiblock.api.EventHub;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.visual.BlockVisualManager;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.AnaloguePowerable;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.type.NoteBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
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

    // Running pulses: "blockId:faceIdx" -> generation of the write that started it
    private final ConcurrentHashMap<String, Long> activePulses = new ConcurrentHashMap<>();
    private final AtomicLong generationSeq = new AtomicLong();

    private static final double NOTE_RANGE = 48.0;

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
     * Applies one or more Output faces as a single change (one live event, whatever the face count) and
     * optionally schedules an automatic turn-off pulse. Callable from any thread.
     */
    public void setOutputPowers(ApiBlockData data, Map<BlockFaceDir, Integer> powers, long durationMs) {
        if (data.getMode() != BlockMode.OUTPUT) return;
        long generation = generationSeq.incrementAndGet();
        List<BlockFaceDir> pulsed = new ArrayList<>();
        for (Map.Entry<BlockFaceDir, Integer> entry : powers.entrySet()) {
            BlockFaceDir dir = entry.getKey();
            // Any newer write supersedes a pulse still running on that face
            if (durationMs > 0 && entry.getValue() > 0) {
                activePulses.put(pulseKey(data, dir), generation);
                pulsed.add(dir);
            } else {
                activePulses.remove(pulseKey(data, dir));
            }
            data.setFacePower(dir, entry.getValue());
            queueOutputFace(data, dir);
        }
        repository.markDirty();
        eventHub.publishState(data);

        if (!pulsed.isEmpty()) {
            long ticks = Math.max(1L, Math.round(Math.min(durationMs, maxPulseDurationMs) / 50.0));
            Bukkit.getScheduler().runTaskLater(plugin, () -> endPulse(data, pulsed, generation), ticks);
        }
    }

    private void endPulse(ApiBlockData data, List<BlockFaceDir> faces, long generation) {
        boolean changed = false;
        for (BlockFaceDir dir : faces) {
            if (activePulses.remove(pulseKey(data, dir), generation) && data.setFacePower(dir, 0)) {
                queueOutputFace(data, dir);
                changed = true;
            }
        }
        if (changed && repository.getById(data.getId()) != null) {
            repository.markDirty();
            eventHub.publishState(data);
        }
    }

    /** Ends running pulses before shutdown; otherwise a pulse cut off by a restart would be saved as "on" forever. */
    public void settlePulses() {
        for (ApiBlockData data : repository.listAll()) {
            for (BlockFaceDir dir : BlockFaceDir.ALL) {
                if (activePulses.remove(pulseKey(data, dir)) != null) data.setFacePower(dir, 0);
            }
        }
    }

    private static String pulseKey(ApiBlockData data, BlockFaceDir dir) {
        return data.getId() + ":" + dir.getIndex();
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
        if (!isNeighborLoaded(core, dir)) return;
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

        boolean on = targetPower > 0;

        // 2. Direct-touch Note Block: plays once per rising edge, then re-arms
        if (type == Material.NOTE_BLOCK && bd instanceof NoteBlock) {
            NoteBlock note = (NoteBlock) bd;
            if (note.isPowered() != on) {
                note.setPowered(on);
                neighbor.setBlockData(note, true);
                if (on) playNote(neighbor, note);
            }
            return;
        }

        // Another circuit is still driving this component: leave it alone when our own signal is off
        if (!on && neighbor.isBlockIndirectlyPowered()) return;

        // 3. Direct-touch Redstone Lamp
        if (type == Material.REDSTONE_LAMP && bd instanceof Lightable) {
            Lightable lamp = (Lightable) bd;
            if (lamp.isLit() != on) {
                lamp.setLit(on);
                neighbor.setBlockData(lamp, true);
            }
            return;
        }

        // 4. Direct-touch Doors, Trapdoors, Fence Gates
        if (bd instanceof Openable && isRedstoneOpenable(type)) {
            Openable openable = (Openable) bd;
            if (openable.isOpen() != on) {
                openable.setOpen(on);
                neighbor.setBlockData(openable, true);
            }
        }
    }

    /** Setting the powered state through the API is silent, so the sound has to be sent explicitly. */
    private static void playNote(Block block, NoteBlock note) {
        if (!block.getRelative(BlockFace.UP).getType().isAir()) return;
        Location at = block.getLocation();
        for (Player player : block.getWorld().getPlayers()) {
            if (player.getLocation().distanceSquared(at) <= NOTE_RANGE * NOTE_RANGE) {
                player.playNote(at, note.getInstrument(), note.getNote());
            }
        }
    }

    /** Reading a block in an unloaded chunk would load it synchronously, so faces on a chunk border check first. */
    private static boolean isNeighborLoaded(Block core, BlockFaceDir dir) {
        return core.getWorld().isChunkLoaded((core.getX() + dir.getModX()) >> 4, (core.getZ() + dir.getModZ()) >> 4);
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

        ApiBlockData self = repository.getAt(wName, changed.getX(), changed.getY(), changed.getZ());
        if (self != null && self.getMode() == BlockMode.INPUT) {
            markInputDirty(self.getId());
        }

        // Check direct 6 neighbors for Input APIBlocks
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
            if (!isNeighborLoaded(core, dir)) continue; // keep the last known value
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
            if (!isNeighborLoaded(oldCore, dir)) continue;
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
