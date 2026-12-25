package dev.apiblock.command;

import dev.apiblock.APIBlockPlugin;
import dev.apiblock.api.AdminSessionManager;
import dev.apiblock.api.EventHub;
import dev.apiblock.crafting.ItemFactory;
import dev.apiblock.lifecycle.BlockLifecycle;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import dev.apiblock.ratelimit.RateLimiter;
import dev.apiblock.ratelimit.TpsTracker;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.transport.TransportManager;
import dev.apiblock.visual.BlockVisualManager;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class ApiBlockCommand implements CommandExecutor, TabCompleter {

    private final APIBlockPlugin plugin;
    private final BlockRepository repository;
    private final ItemFactory itemFactory;
    private final AdminSessionManager adminSessions;
    private final TransportManager transportManager;
    private final TpsTracker tpsTracker;
    private final RateLimiter rateLimiter;
    private final EventHub eventHub;
    private final BlockVisualManager visualManager;
    private final BlockLifecycle lifecycle;

    public ApiBlockCommand(
            APIBlockPlugin plugin,
            BlockRepository repository,
            ItemFactory itemFactory,
            AdminSessionManager adminSessions,
            TransportManager transportManager,
            TpsTracker tpsTracker,
            RateLimiter rateLimiter,
            EventHub eventHub,
            BlockVisualManager visualManager,
            BlockLifecycle lifecycle
    ) {
        this.plugin = plugin;
        this.repository = repository;
        this.itemFactory = itemFactory;
        this.adminSessions = adminSessions;
        this.transportManager = transportManager;
        this.tpsTracker = tpsTracker;
        this.rateLimiter = rateLimiter;
        this.eventHub = eventHub;
        this.visualManager = visualManager;
        this.lifecycle = lifecycle;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        if (!sender.hasPermission("apiblock.use") && !sender.hasPermission("apiblock.admin")) {
            sender.sendMessage(ChatColor.RED + "你没有使用 APIBlock 的权限。");
            return true;
        }

        String sub = args[0].toLowerCase();
        switch (sub) {
            case "admin":
                return handleAdminLink(sender);
            case "give":
                return handleGive(sender, args);
            case "list":
                return handleList(sender);
            case "rename":
                return handleRename(sender, args);
            case "regen":
                return handleRegen(sender, args);
            case "status":
                return handleStatus(sender);
            case "reload":
                return handleReload(sender);
            default:
                sendHelp(sender);
                return true;
        }
    }

    private boolean handleAdminLink(CommandSender sender) {
        if (!sender.hasPermission("apiblock.admin")) {
            sender.sendMessage(ChatColor.RED + "需要管理员权限 (apiblock.admin)。");
            return true;
        }
        AdminSessionManager.Session session = adminSessions.createSession(sender.getName());
        String url = transportManager.buildAdminUrl(session.token);
        long ttlMin = Math.max(1, (session.expiresAt - System.currentTimeMillis()) / 60_000L);

        sender.sendMessage(ChatColor.DARK_GRAY + "────────────────────────────────────────");
        sender.sendMessage(ChatColor.LIGHT_PURPLE + "" + ChatColor.BOLD + "◆ APIBlock 管理员总控面板链接");
        sender.sendMessage(ChatColor.GRAY + "有效期: " + ChatColor.WHITE + ttlMin + " 分钟" + ChatColor.GRAY + " (可查看并管理全服所有方块)");

        if (sender instanceof Player) {
            Player p = (Player) sender;
            TextComponent openBtn = new TextComponent("  [打开管理员控制台]  ");
            openBtn.setColor(ChatColor.LIGHT_PURPLE);
            openBtn.setBold(true);
            openBtn.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url));
            openBtn.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder("打开全服 APIBlock 管理与监控面板\n").color(ChatColor.GRAY)
                            .append(url).color(ChatColor.YELLOW).create()));

            TextComponent copyBtn = new TextComponent("[复制链接]");
            copyBtn.setColor(ChatColor.AQUA);
            copyBtn.setClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, url));

            TextComponent row = new TextComponent();
            row.addExtra(openBtn);
            row.addExtra(copyBtn);
            p.spigot().sendMessage(row);
        } else {
            sender.sendMessage(ChatColor.YELLOW + url);
        }
        sender.sendMessage(ChatColor.DARK_GRAY + "────────────────────────────────────────");
        return true;
    }

    private boolean handleGive(CommandSender sender, String[] args) {
        if (!sender.hasPermission("apiblock.admin")) {
            sender.sendMessage(ChatColor.RED + "需要管理员权限 (apiblock.admin)。");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /apiblock give <玩家> <output|input> [等级:wood|stone|iron|diamond|netherite|eternal] [数量]");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage(ChatColor.RED + "找不到在线玩家: " + args[1]);
            return true;
        }
        BlockMode mode = BlockMode.fromString(args[2]);
        if (mode == null) {
            sender.sendMessage(ChatColor.RED + "无效模式，请使用 output 或 input。");
            return true;
        }
        BlockTier tier = BlockTier.IRON;
        int amount = 1;
        if (args.length >= 4) {
            try {
                amount = Math.max(1, Math.min(64, Integer.parseInt(args[3])));
            } catch (NumberFormatException e) {
                tier = BlockTier.fromString(args[3], null);
                if (tier == null) {
                    sender.sendMessage(ChatColor.RED + "未知等级: " + args[3] + "，可选 wood|stone|iron|diamond|netherite|eternal。");
                    return true;
                }
                if (args.length >= 5) {
                    try {
                        amount = Math.max(1, Math.min(64, Integer.parseInt(args[4])));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        // Whatever does not fit in the inventory is dropped at the player's feet instead of vanishing
        for (ItemStack leftover : target.getInventory().addItem(itemFactory.createBlockItem(mode, tier, amount)).values()) {
            target.getWorld().dropItemNaturally(target.getLocation(), leftover);
        }
        sender.sendMessage(ChatColor.GREEN + "已给予 " + target.getName() + " " + amount + " 个 "
                + tier.getZhName() + " APIBlock [" + mode.name() + "]。");
        return true;
    }

    private boolean handleList(CommandSender sender) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.GRAY + "全服已注册 APIBlock 总数: " + repository.size());
            return true;
        }
        Player p = (Player) sender;
        List<ApiBlockData> owned = repository.listByOwner(p.getUniqueId());
        if (owned.isEmpty()) {
            p.sendMessage(ChatColor.GRAY + "你还没有放置任何 APIBlock。合成并放置后将自动生成 API 链接！");
            return true;
        }
        p.sendMessage(ChatColor.GOLD + "你的 APIBlock 列表 (" + owned.size() + "):");
        for (ApiBlockData b : owned) {
            String url = transportManager.buildBlockUrl(b.getId(), b.getToken());
            TextComponent item = new TextComponent(" • [" + b.getMode().name() + "] " + b.getLabel()
                    + " (" + b.getWorld() + " " + b.getX() + "," + b.getY() + "," + b.getZ() + ") ");
            item.setColor(b.getMode() == BlockMode.OUTPUT ? ChatColor.RED : ChatColor.AQUA);

            TextComponent link = new TextComponent("[打开链接]");
            link.setColor(ChatColor.GREEN);
            link.setBold(true);
            link.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url));
            link.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                    new ComponentBuilder("点击打开 " + b.getLabel() + " 的控制面板").color(ChatColor.GRAY).create()));
            item.addExtra(link);
            p.spigot().sendMessage(item);
        }
        return true;
    }

    private boolean handleRename(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /apiblock rename <方块ID> <新名称>");
            return true;
        }
        ApiBlockData data = repository.getById(args[1]);
        if (data == null) {
            sender.sendMessage(ChatColor.RED + "未找到方块 ID: " + args[1]);
            return true;
        }
        if (!canManage(sender, data)) {
            sender.sendMessage(ChatColor.RED + "你无权修改该方块。");
            return true;
        }
        StringBuilder name = new StringBuilder();
        for (int i = 2; i < args.length; i++) {
            if (i > 2) name.append(' ');
            name.append(args[i]);
        }
        String clean = ApiBlockData.sanitizeLabel(name.toString(), data.getId());
        data.setLabel(clean);
        repository.markDirty();
        lifecycle.announce(data);
        sender.sendMessage(ChatColor.GREEN + "已将 " + data.getId() + " 重命名为: " + clean);
        return true;
    }

    private boolean handleRegen(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.YELLOW + "用法: /apiblock regen <方块ID>");
            return true;
        }
        ApiBlockData data = repository.getById(args[1]);
        if (data == null) {
            sender.sendMessage(ChatColor.RED + "未找到方块 ID: " + args[1]);
            return true;
        }
        if (!canManage(sender, data)) {
            sender.sendMessage(ChatColor.RED + "你无权重置该方块密钥。");
            return true;
        }
        lifecycle.rotateToken(data);
        sender.sendMessage(ChatColor.GREEN + "已重置 " + data.getId() + " 的访问密钥，旧链接已立即失效！");
        if (sender instanceof Player) {
            plugin.getBlockListener().sendBlockLinkCard((Player) sender, data, false);
        } else {
            sender.sendMessage(ChatColor.YELLOW + transportManager.buildBlockUrl(data.getId(), data.getToken()));
        }
        return true;
    }

    private boolean handleStatus(CommandSender sender) {
        sender.sendMessage(ChatColor.DARK_GRAY + "────────────────────────────────────────");
        sender.sendMessage(ChatColor.AQUA + "" + ChatColor.BOLD + "◆ APIBlock 运行状态");
        sender.sendMessage(ChatColor.GRAY + "服务端版本: " + ChatColor.WHITE + plugin.getServerVersion()
                + ChatColor.GRAY + " | 3D Display: " + (visualManager.isDisplayApiReady() ? ChatColor.GREEN + "已启用" : ChatColor.YELLOW + "粒子降级模式"));
        sender.sendMessage(ChatColor.GRAY + "当前 TPS: " + ChatColor.GREEN + String.format("%.1f", tpsTracker.getTps())
                + ChatColor.GRAY + " | 动态限流系数: " + ChatColor.WHITE + Math.round(rateLimiter.computeTpsScale() * 100) + "%");
        sender.sendMessage(ChatColor.GRAY + "已注册方块: " + ChatColor.WHITE + repository.size()
                + ChatColor.GRAY + " | 活跃实时流: " + ChatColor.WHITE + eventHub.countActiveStreams());
        sender.sendMessage(ChatColor.GRAY + "近 1 分钟请求 / 限流: " + ChatColor.WHITE
                + rateLimiter.getRequestsLastMinute() + " / " + rateLimiter.getThrottledLastMinute());
        sender.sendMessage(ChatColor.GRAY + "直连端口模式: " + (transportManager.isDirectEnabled()
                ? ChatColor.GREEN + "运行中 (:" + transportManager.getDirectPort() + ")" : ChatColor.DARK_GRAY + "关闭"));
        sender.sendMessage(ChatColor.GRAY + "Cloudflare Worker 隧道: " + (!transportManager.isWorkerEnabled()
                ? ChatColor.DARK_GRAY + "未启用"
                : (transportManager.isWorkerConnected() ? ChatColor.GREEN + "已连接" : ChatColor.YELLOW + "重连中...")));
        sender.sendMessage(ChatColor.GRAY + "主链接地址: " + ChatColor.WHITE + transportManager.getPrimaryBaseUrl());
        sender.sendMessage(ChatColor.DARK_GRAY + "────────────────────────────────────────");
        return true;
    }

    private boolean handleReload(CommandSender sender) {
        if (!sender.hasPermission("apiblock.admin")) {
            sender.sendMessage(ChatColor.RED + "需要管理员权限 (apiblock.admin)。");
            return true;
        }
        plugin.reloadPluginConfig();
        sender.sendMessage(ChatColor.GREEN + "APIBlock 配置、合成配方与通信通道已热重载。");
        return true;
    }

    private boolean canManage(CommandSender sender, ApiBlockData data) {
        if (sender.hasPermission("apiblock.admin")) return true;
        return sender instanceof Player && data.getOwnerUuid().equals(((Player) sender).getUniqueId());
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(ChatColor.GOLD + "=== APIBlock 指令帮助 ===");
        sender.sendMessage(ChatColor.YELLOW + "/apiblock list " + ChatColor.GRAY + "- 查看你拥有的 APIBlock 与链接");
        sender.sendMessage(ChatColor.YELLOW + "/apiblock rename <ID> <名称> " + ChatColor.GRAY + "- 重命名方块");
        sender.sendMessage(ChatColor.YELLOW + "/apiblock regen <ID> " + ChatColor.GRAY + "- 重置方块密钥 (立即作废旧链接)");
        sender.sendMessage(ChatColor.YELLOW + "/apiblock status " + ChatColor.GRAY + "- 查看插件性能、TPS 与通道状态");
        if (sender.hasPermission("apiblock.admin")) {
            sender.sendMessage(ChatColor.LIGHT_PURPLE + "/apiblock admin " + ChatColor.GRAY + "- 生成管理员 Web 总控登录链接");
            sender.sendMessage(ChatColor.LIGHT_PURPLE + "/apiblock give <玩家> <output|input> [等级] [数量] " + ChatColor.GRAY + "- 发放方块");
            sender.sendMessage(ChatColor.LIGHT_PURPLE + "/apiblock reload " + ChatColor.GRAY + "- 重载配置与隧道连接");
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(Arrays.asList("list", "rename", "regen", "status"));
            if (sender.hasPermission("apiblock.admin")) {
                subs.addAll(Arrays.asList("admin", "give", "reload"));
            }
            return filterPrefix(subs, args[0]);
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase();
            if ("give".equals(sub) && sender.hasPermission("apiblock.admin")) {
                List<String> names = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) names.add(p.getName());
                return filterPrefix(names, args[1]);
            }
            if (("rename".equals(sub) || "regen".equals(sub)) && sender instanceof Player) {
                List<String> ids = new ArrayList<>();
                for (ApiBlockData b : repository.listByOwner(((Player) sender).getUniqueId())) {
                    ids.add(b.getId());
                }
                return filterPrefix(ids, args[1]);
            }
        }
        if (args.length == 3 && "give".equalsIgnoreCase(args[0]) && sender.hasPermission("apiblock.admin")) {
            return filterPrefix(Arrays.asList("output", "input"), args[2]);
        }
        if (args.length == 4 && "give".equalsIgnoreCase(args[0]) && sender.hasPermission("apiblock.admin")) {
            return filterPrefix(Arrays.asList("wood", "stone", "iron", "diamond", "netherite", "eternal"), args[3]);
        }
        return Collections.emptyList();
    }

    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase();
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase().startsWith(lower)) out.add(c);
        }
        return out;
    }
}
