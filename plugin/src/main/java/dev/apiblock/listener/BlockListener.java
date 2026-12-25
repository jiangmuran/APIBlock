package dev.apiblock.listener;

import dev.apiblock.api.EventHub;
import dev.apiblock.crafting.ItemFactory;
import dev.apiblock.lifecycle.BlockLifecycle;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import dev.apiblock.redstone.RedstoneEngine;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.transport.TransportManager;
import dev.apiblock.visual.BlockVisualManager;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

public final class BlockListener implements Listener {

    private final Plugin plugin;
    private final BlockRepository repository;
    private final RedstoneEngine redstoneEngine;
    private final ItemFactory itemFactory;
    private final BlockVisualManager visualManager;
    private final TransportManager transportManager;
    private final BlockLifecycle lifecycle;
    private final EventHub eventHub;
    private volatile int maxBlocksPerPlayer;
    private volatile boolean allowPistonMove = true;

    public BlockListener(
            Plugin plugin,
            BlockRepository repository,
            RedstoneEngine redstoneEngine,
            ItemFactory itemFactory,
            BlockVisualManager visualManager,
            TransportManager transportManager,
            BlockLifecycle lifecycle,
            EventHub eventHub,
            int maxBlocksPerPlayer
    ) {
        this.plugin = plugin;
        this.repository = repository;
        this.redstoneEngine = redstoneEngine;
        this.itemFactory = itemFactory;
        this.visualManager = visualManager;
        this.transportManager = transportManager;
        this.lifecycle = lifecycle;
        this.eventHub = eventHub;
        this.maxBlocksPerPlayer = maxBlocksPerPlayer;
    }

    public void setMaxBlocksPerPlayer(int maxBlocksPerPlayer) {
        this.maxBlocksPerPlayer = maxBlocksPerPlayer;
    }

    public void setAllowPistonMove(boolean allowPistonMove) {
        this.allowPistonMove = allowPistonMove;
    }

    // Every change follows the same two steps: veto early if we must, but only commit at MONITOR,
    // once protection plugins had their say. Committing earlier would leave registry and world out of step.

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void checkBlockPlace(BlockPlaceEvent event) {
        if (!itemFactory.isApiBlock(event.getItemInHand())) return;
        Player player = event.getPlayer();
        if (!player.hasPermission("apiblock.use")) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.RED + "你没有使用 APIBlock 的权限。");
            return;
        }
        int owned = repository.countByOwner(player.getUniqueId());
        if (owned >= maxBlocksPerPlayer && !player.hasPermission("apiblock.bypass.limit")) {
            event.setCancelled(true);
            player.sendMessage(ChatColor.RED + "你已达到 APIBlock 放置上限 (" + owned + "/" + maxBlocksPerPlayer + ")。");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        ItemStack hand = event.getItemInHand();
        Block placed = event.getBlockPlaced();

        // Something could be placed here, so whatever was registered at this spot is long gone
        ApiBlockData stale = at(placed);
        if (stale != null) lifecycle.unregister(stale);

        BlockMode mode = itemFactory.readBlockMode(hand);
        if (mode == null) {
            // Regular block placed (e.g. redstone dust or lever) next to an existing APIBlock
            redstoneEngine.handleAdjacentBlockPlaced(placed);
            return;
        }

        BlockTier tier = itemFactory.readBlockTier(hand);
        long durability = itemFactory.readDurability(hand, tier);
        String id = BlockRepository.generateBlockId(mode);
        String token = BlockRepository.generateSecretToken();
        String defaultLabel = tier.getZhName() + "-" + (mode == BlockMode.OUTPUT ? "Out-" : "In-")
                + id.substring(id.indexOf('_') + 1, Math.min(id.length(), id.indexOf('_') + 5));

        ApiBlockData data = new ApiBlockData(
                id,
                token,
                mode,
                tier,
                durability,
                placed.getWorld().getName(),
                placed.getX(),
                placed.getY(),
                placed.getZ(),
                player.getUniqueId(),
                player.getName(),
                defaultLabel,
                true,
                new int[6],
                System.currentTimeMillis(),
                0L,
                0L
        );
        data.setChunkLoaded(true);
        repository.register(data);
        visualManager.ensureVisual(data);

        if (mode == BlockMode.INPUT) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> redstoneEngine.scanInputBlock(data), 1L);
        }
        eventHub.publishState(data);

        player.playSound(placed.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 0.6f, mode == BlockMode.OUTPUT ? 1.3f : 1.7f);
        sendBlockLinkCard(player, data, true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void suppressVanillaDrops(BlockBreakEvent event) {
        if (at(event.getBlock()) != null) event.setDropItems(false);
    }

    // No owner-only break lock (it would double as cheap bedrock); claim plugins are honored instead.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        ApiBlockData data = at(event.getBlock());
        if (data == null || !lifecycle.unregister(data)) return;
        Player player = event.getPlayer();
        if (player.getGameMode() != GameMode.CREATIVE) {
            dropItem(event.getBlock(), data);
        }
        player.sendMessage(ChatColor.GRAY + "已拆除 APIBlock " + ChatColor.WHITE + data.getId() + ChatColor.GRAY + "，对应 API 链接已自动失效。");
    }

    /** Wooden tiers are flammable; a burnt block leaves nothing behind. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        ApiBlockData data = at(event.getBlock());
        if (data != null) lifecycle.unregister(data);
    }

    /** Withers and similar mobs break blocks through this event and would drop the bare base block. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        ApiBlockData data = at(event.getBlock());
        if (data == null) return;
        event.setCancelled(true);
        if (lifecycle.unregister(data)) {
            event.getBlock().setType(Material.AIR);
            dropItem(event.getBlock(), data);
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block clicked = event.getClickedBlock();
        if (clicked == null) return;

        ApiBlockData data = at(clicked);
        if (data == null) return;

        Player player = event.getPlayer();
        ItemStack hand = event.getItem();

        // Sneak + Right-Click with tier repair material restores +25% durability!
        if (player.isSneaking() && hand != null && data.getTier().isRepairItem(hand.getType())) {
            event.setCancelled(true);
            if (data.isInfiniteDurability()) {
                sendActionBar(player, ChatColor.LIGHT_PURPLE + "◆ 星辰合金 APIBlock 拥有无限耐久，无需修复");
                return;
            }
            if (data.getDurability() >= data.getTier().getMaxDurability()) {
                sendActionBar(player, ChatColor.GREEN + "该 APIBlock 当前耐久已满 (" + data.getDurability() + "/" + data.getTier().getMaxDurability() + ")");
                return;
            }
            if (player.getGameMode() != GameMode.CREATIVE) {
                hand.setAmount(hand.getAmount() - 1);
            }
            boolean wasDepleted = data.isDepleted();
            long after = data.repairPercent(0.25);
            repository.markDirty();
            if (wasDepleted && data.getMode() == BlockMode.OUTPUT) {
                redstoneEngine.queueAllOutputFaces(data);
            }
            visualManager.updateVisual(data);
            eventHub.publishState(data);
            player.playSound(clicked.getLocation(), Sound.BLOCK_ANVIL_USE, 0.55f, 1.4f);
            sendActionBar(player, ChatColor.GREEN + "▸ 已修复 | 当前耐久: "
                    + ItemFactory.formatDurabilityBar(after, data.getTier().getMaxDurability())
                    + ChatColor.WHITE + " " + after + "/" + data.getTier().getMaxDurability());
            return;
        }

        // Sneaking with anything in hand means "use that item on this block", as in vanilla. Checking
        // Material.isBlock() here would refuse redstone dust, which is an item, not a block.
        if (player.isSneaking() && hand != null) {
            return;
        }

        event.setCancelled(true);
        boolean canSeeSecret = data.getOwnerUuid().equals(player.getUniqueId()) || player.hasPermission("apiblock.admin");
        if (canSeeSecret) {
            sendBlockLinkCard(player, data, false);
        } else {
            player.sendMessage(ChatColor.DARK_GRAY + "----------------------------------------");
            player.sendMessage(ChatColor.AQUA + "APIBlock " + ChatColor.WHITE + data.getLabel()
                    + ChatColor.GRAY + " [" + data.getMode().name() + "]");
            player.sendMessage(ChatColor.GRAY + "所有者: " + ChatColor.WHITE + data.getOwnerName());
            player.sendMessage(ChatColor.GRAY + "6 面强度: " + formatFaceSummary(data));
            player.sendMessage(ChatColor.DARK_GRAY + "----------------------------------------");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRedstone(BlockRedstoneEvent event) {
        redstoneEngine.handleRedstoneEvent(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent event) {
        redstoneEngine.handlePhysicsNear(event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void checkPistonExtend(BlockPistonExtendEvent event) {
        if (!canMove(event.getBlocks())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void checkPistonRetract(BlockPistonRetractEvent event) {
        if (!canMove(event.getBlocks())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        followPiston(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        followPiston(event.getBlocks(), event.getDirection());
    }

    private boolean canMove(List<Block> movedBlocks) {
        for (Block b : movedBlocks) {
            ApiBlockData data = at(b);
            if (data != null && (!allowPistonMove || !data.getTier().supportsPistonMove())) return false;
        }
        return true;
    }

    private void followPiston(List<Block> movedBlocks, BlockFace direction) {
        List<ApiBlockData> affected = new ArrayList<>();
        for (Block b : movedBlocks) {
            ApiBlockData data = at(b);
            if (data != null) affected.add(data);
        }
        if (affected.isEmpty()) return;

        // Record old & target coordinates before mutating so adjacent pushed APIBlocks never clobber each other
        int[][] oldCoords = new int[affected.size()][3];
        int[][] targets = new int[affected.size()][3];
        for (int i = 0; i < affected.size(); i++) {
            ApiBlockData d = affected.get(i);
            oldCoords[i][0] = d.getX();
            oldCoords[i][1] = d.getY();
            oldCoords[i][2] = d.getZ();
            targets[i][0] = d.getX() + direction.getModX();
            targets[i][1] = d.getY() + direction.getModY();
            targets[i][2] = d.getZ() + direction.getModZ();
        }

        for (int i = 0; i < affected.size(); i++) {
            repository.moveBlock(affected.get(i), targets[i][0], targets[i][1], targets[i][2]);
        }

        // Smoothly teleport visuals in-place, drop orphaned redstone at old positions, and sync new state
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (int i = 0; i < affected.size(); i++) {
                ApiBlockData d = affected.get(i);
                if (repository.getById(d.getId()) == null) continue;
                if (d.getMode() == BlockMode.OUTPUT) {
                    redstoneEngine.refreshOldNeighbors(d.getWorld(), oldCoords[i][0], oldCoords[i][1], oldCoords[i][2]);
                    redstoneEngine.queueAllOutputFaces(d);
                } else {
                    redstoneEngine.scanInputBlock(d);
                }
                visualManager.moveVisual(d);
                eventHub.publishState(d);
            }
        }, 2L);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (destroysBlocks(event)) cleanupExplodedBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (destroysBlocks(event)) cleanupExplodedBlocks(event.blockList());
    }

    /** Since MC 1.21 wind charges also fire explode events, but only flip levers and doors. */
    private static boolean destroysBlocks(Event event) {
        try {
            String result = String.valueOf(event.getClass().getMethod("getExplosionResult").invoke(event));
            return result.startsWith("DESTROY");
        } catch (ReflectiveOperationException e) {
            return true; // older API: these events only ever meant destruction
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        redstoneEngine.onChunkLoad(event.getChunk());
    }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent event) {
        redstoneEngine.onChunkUnload(event.getChunk());
    }

    private ApiBlockData at(Block block) {
        return repository.getAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    /** Drops the APIBlock item, preserving tier and remaining durability. */
    private void dropItem(Block block, ApiBlockData data) {
        block.getWorld().dropItemNaturally(
                block.getLocation().add(0.5, 0.5, 0.5),
                itemFactory.createBlockItem(data.getMode(), data.getTier(), 1, data.getDurability())
        );
    }

    /**
     * Honors authentic vanilla blast resistance (zero fake bedrock immunity).
     * If an explosion destroys an APIBlock, cleanly unregisters it and drops the custom item.
     */
    private void cleanupExplodedBlocks(List<Block> blocks) {
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            Block b = it.next();
            ApiBlockData data = at(b);
            if (data != null && lifecycle.unregister(data)) {
                it.remove();
                b.setType(Material.AIR);
                dropItem(b, data);
            }
        }
    }

    public void sendBlockLinkCard(Player player, ApiBlockData data, boolean justPlaced) {
        String url = transportManager.buildBlockUrl(data.getId(), data.getToken());
        ChatColor accent = data.getMode() == BlockMode.OUTPUT ? ChatColor.RED : ChatColor.AQUA;

        player.sendMessage(ChatColor.DARK_GRAY + "────────────────────────────────────────");
        player.sendMessage(accent + "" + ChatColor.BOLD + (data.getMode() == BlockMode.OUTPUT ? "◆ APIBlock [输出端]" : "◈ APIBlock [读取端]")
                + " " + data.getTier().getColor() + "[" + data.getTier().getZhName() + "] "
                + ChatColor.WHITE + data.getLabel()
                + ChatColor.DARK_GRAY + " (" + data.getId() + ")");

        if (data.isInfiniteDurability()) {
            player.sendMessage(ChatColor.GRAY + "耐久度: " + ChatColor.LIGHT_PURPLE + "∞ 无限耐久"
                    + ChatColor.GRAY + " | 速率: " + ChatColor.YELLOW + (int) data.getTier().getRps() + " req/s");
        } else {
            player.sendMessage(ChatColor.GRAY + "耐久度: "
                    + ItemFactory.formatDurabilityBar(data.getDurability(), data.getTier().getMaxDurability())
                    + ChatColor.WHITE + " " + data.getDurability() + "/" + data.getTier().getMaxDurability()
                    + ChatColor.DARK_GRAY + " (潜行持 " + data.getTier().getRepairLabel() + " 右键修复)");
        }

        if (justPlaced) {
            player.sendMessage(ChatColor.GRAY + "已部署于 " + ChatColor.WHITE + data.getWorld()
                    + " (" + data.getX() + ", " + data.getY() + ", " + data.getZ() + ")");
        } else {
            player.sendMessage(ChatColor.GRAY + "当前 6 面强度: " + formatFaceSummary(data));
        }

        TextComponent openBtn = new TextComponent("  [打开 Web 控制台与 API 文档]  ");
        openBtn.setColor(ChatColor.GREEN);
        openBtn.setBold(true);
        openBtn.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url));
        openBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new ComponentBuilder("点击在浏览器打开 APIBlock 控制台与接口文档\n").color(ChatColor.GRAY)
                        .append(url).color(ChatColor.YELLOW).create()));

        TextComponent copyBtn = new TextComponent("[复制链接]");
        copyBtn.setColor(ChatColor.AQUA);
        copyBtn.setClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, url));
        copyBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                new ComponentBuilder("复制完整 APIBlock 链接到剪贴板").color(ChatColor.GRAY).create()));

        TextComponent line = new TextComponent();
        line.addExtra(openBtn);
        line.addExtra(copyBtn);
        player.spigot().sendMessage(line);

        player.sendMessage(ChatColor.DARK_GRAY + "提示: 请勿随意泄露链接；重置密钥可执行 /apiblock regen " + data.getId());
        player.sendMessage(ChatColor.DARK_GRAY + "────────────────────────────────────────");
    }

    public static void sendActionBar(Player player, String legacyText) {
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(legacyText));
    }

    private String formatFaceSummary(ApiBlockData data) {
        StringBuilder sb = new StringBuilder();
        for (BlockFaceDir dir : BlockFaceDir.ALL) {
            int p = data.getFacePower(dir);
            sb.append(ChatColor.GRAY).append(dir.getApiName().substring(0, 1).toUpperCase()).append(":");
            sb.append(p > 0 ? ChatColor.YELLOW : ChatColor.DARK_GRAY).append(p).append(" ");
        }
        return sb.toString().trim();
    }
}
