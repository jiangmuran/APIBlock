package dev.apiblock.crafting;

import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;

/**
 * Constructs and identifies tiered APIBlock items (Wood -> Stone -> Iron -> Diamond -> Netherite -> Eternal)
 * while preserving remaining durability in PersistentDataContainer when broken & reclaimed.
 */
public final class ItemFactory {

    private final NamespacedKey modeKey;
    private final NamespacedKey tierKey;
    private final NamespacedKey durabilityKey;

    public ItemFactory(Plugin plugin) {
        this.modeKey = new NamespacedKey(plugin, "apiblock_mode");
        this.tierKey = new NamespacedKey(plugin, "apiblock_tier");
        this.durabilityKey = new NamespacedKey(plugin, "apiblock_durability");
    }

    public ItemStack createBlockItem(BlockMode mode, BlockTier tier, int amount) {
        return createBlockItem(mode, tier, amount, tier.getMaxDurability());
    }

    public ItemStack createBlockItem(BlockMode mode, BlockTier tier, int amount, long remainingDurability) {
        BlockTier safeTier = tier != null ? tier : BlockTier.IRON;
        Material mat = safeTier.getBaseMaterial(mode);
        ItemStack stack = new ItemStack(mat, Math.max(1, amount));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String icon = mode == BlockMode.OUTPUT ? "◆" : "◈";
            String modeTag = mode == BlockMode.OUTPUT
                    ? ChatColor.RED + "[输出端]"
                    : ChatColor.AQUA + "[读取端]";
            meta.setDisplayName(safeTier.getColor() + "" + ChatColor.BOLD + icon + " " + safeTier.getZhName() + " APIBlock " + modeTag);

            List<String> lore = new ArrayList<>();
            if (safeTier.isInfiniteDurability()) {
                lore.add(ChatColor.LIGHT_PURPLE + "耐久: ∞ 无限耐久 (下界之星赋能)");
            } else {
                long dur = Math.max(0L, Math.min(safeTier.getMaxDurability(), remainingDurability));
                lore.add(ChatColor.GRAY + "耐久: " + formatDurabilityBar(dur, safeTier.getMaxDurability())
                        + ChatColor.WHITE + " " + dur + "/" + safeTier.getMaxDurability());
                lore.add(ChatColor.DARK_GRAY + "修复方式: 潜行右键手持 " + safeTier.getRepairLabel());
            }
            lore.add(ChatColor.GRAY + "速率上限: " + ChatColor.YELLOW + (int) safeTier.getRps() + " req/s"
                    + ChatColor.DARK_GRAY + " (突发 " + (int) safeTier.getBurst() + ")");

            String signalDesc = safeTier.supportsAnalogSignal()
                    ? ChatColor.GREEN + "0-15 精确模拟强度" + (safeTier.supportsPulse() ? " + 脉冲" : "")
                    : ChatColor.YELLOW + "仅开关 (ON / OFF)";
            lore.add(ChatColor.GRAY + "红石精度: " + signalDesc);

            StringBuilder feat = new StringBuilder();
            if (safeTier.supportsBasicSensors()) feat.append("光照/天气 ");
            if (safeTier.supportsNeighborSensors()) feat.append("邻接/箱子 ");
            if (safeTier.supportsPistonMove()) feat.append("活塞移动 ");
            if (safeTier.supportsLocalScan()) feat.append("3D扫描 ");
            if (safeTier.supportsVoxelCamera()) feat.append("体素相机 ");
            if (safeTier.getChunkLeaseMaxSec() > 0) feat.append("区块加载(").append(safeTier.getChunkLeaseMaxSec()).append("s)");
            if (feat.length() > 0) {
                lore.add(ChatColor.AQUA + "解锁特性: " + ChatColor.WHITE + feat.toString().trim());
            } else {
                lore.add(ChatColor.DARK_GRAY + "升级至石制/铁制/钻石可解锁模拟强度、传感与相机");
            }
            lore.add("");
            lore.add(ChatColor.DARK_GRAY + "放置后点击聊天链接即可预览 API 文档并控制 6 个面");

            meta.setLore(lore);
            meta.setCustomModelData(safeTier.getCustomModelData(mode));

            // Enchant glint on Iron+ or Eternal for unmistakable look in inventory
            if (safeTier.getLevel() >= BlockTier.IRON.getLevel()) {
                Enchantment glint = Enchantment.getByKey(NamespacedKey.minecraft("unbreaking"));
                if (glint != null) {
                    meta.addEnchant(glint, 1, true);
                }
            }
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES);

            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            pdc.set(modeKey, PersistentDataType.STRING, mode.name());
            pdc.set(tierKey, PersistentDataType.STRING, safeTier.name());
            if (!safeTier.isInfiniteDurability()) {
                pdc.set(durabilityKey, PersistentDataType.LONG, Math.max(0L, remainingDurability));
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public boolean isApiBlock(ItemStack item) {
        return readBlockMode(item) != null;
    }

    public BlockMode readBlockMode(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        String raw = meta.getPersistentDataContainer().get(modeKey, PersistentDataType.STRING);
        return BlockMode.fromString(raw);
    }

    public BlockTier readBlockTier(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return BlockTier.IRON;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return BlockTier.IRON;
        String raw = meta.getPersistentDataContainer().get(tierKey, PersistentDataType.STRING);
        return BlockTier.fromString(raw);
    }

    public long readDurability(ItemStack item, BlockTier tier) {
        if (tier.isInfiniteDurability()) return -1L;
        if (item == null || !item.hasItemMeta()) return tier.getMaxDurability();
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return tier.getMaxDurability();
        Long val = meta.getPersistentDataContainer().get(durabilityKey, PersistentDataType.LONG);
        return val != null ? Math.max(0L, Math.min(tier.getMaxDurability(), val)) : tier.getMaxDurability();
    }

    public static String formatDurabilityBar(long current, long max) {
        if (max < 0) {
            return ChatColor.LIGHT_PURPLE + "∞ 无限";
        }
        double ratio = Math.max(0.0, Math.min(1.0, (double) current / Math.max(1L, max)));
        int filled = (int) Math.round(ratio * 10.0);
        ChatColor barColor = ratio > 0.5 ? ChatColor.GREEN : (ratio > 0.2 ? ChatColor.YELLOW : ChatColor.RED);
        StringBuilder sb = new StringBuilder();
        sb.append(barColor);
        for (int i = 0; i < filled; i++) sb.append('█');
        sb.append(ChatColor.DARK_GRAY);
        for (int i = filled; i < 10; i++) sb.append('░');
        return sb.toString();
    }
}
