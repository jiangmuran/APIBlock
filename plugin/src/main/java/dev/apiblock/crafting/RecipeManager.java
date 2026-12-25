package dev.apiblock.crafting;

import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Registers survival-balanced, mass-production-friendly crafting recipes across all 6 tiers:
 *   WOOD (x2) -> STONE (x2) -> IRON (x2) -> DIAMOND (x2) -> NETHERITE (x2) -> ETERNAL/NetherStar (x2)
 * Plus optional shapeless mode toggles (Output <-> Input) for every tier.
 */
public final class RecipeManager {

    private final Plugin plugin;
    private final ItemFactory itemFactory;
    private final List<NamespacedKey> registeredKeys = new ArrayList<>();
    private final Set<NamespacedKey> conversionKeys = new HashSet<>();

    public RecipeManager(Plugin plugin, ItemFactory itemFactory) {
        this.plugin = plugin;
        this.itemFactory = itemFactory;
    }

    public void reload(boolean enabled, boolean allowModeConversion) {
        unregisterAll();
        if (!enabled) return;

        RecipeChoice anyPlank = new RecipeChoice.MaterialChoice(Tag.PLANKS);
        RecipeChoice anyLog = new RecipeChoice.MaterialChoice(Tag.LOGS);
        RecipeChoice anyCobbleOrStone = new RecipeChoice.MaterialChoice(Material.COBBLESTONE, Material.STONE, Material.SMOOTH_STONE);

        // ------------------------------------------------------------------
        // Tier 1: WOOD (~12 logs equiv: 4 logs + 4 planks + cobble/redstone -> x2!)
        //   L P L
        //   C R C
        //   P T P
        // ------------------------------------------------------------------
        addShaped("wood_output", itemFactory.createBlockItem(BlockMode.OUTPUT, BlockTier.WOOD, BlockTier.WOOD.getCraftYield()),
                new String[]{"LPL", "CRC", "PTP"},
                r -> {
                    r.setIngredient('L', anyLog);
                    r.setIngredient('P', anyPlank);
                    r.setIngredient('C', Material.COBBLESTONE);
                    r.setIngredient('R', Material.REDSTONE);
                    r.setIngredient('T', Material.REDSTONE_TORCH);
                });
        addShaped("wood_input", itemFactory.createBlockItem(BlockMode.INPUT, BlockTier.WOOD, BlockTier.WOOD.getCraftYield()),
                new String[]{"LPL", "CRC", "PVP"},
                r -> {
                    r.setIngredient('L', anyLog);
                    r.setIngredient('P', anyPlank);
                    r.setIngredient('C', Material.COBBLESTONE);
                    r.setIngredient('R', Material.REDSTONE);
                    r.setIngredient('V', Material.LEVER);
                });

        // ------------------------------------------------------------------
        // Tier 2: STONE (mass-producible mid-early analog 0-15 -> x2!)
        //   S R S
        //   Q N Q
        //   S T S
        // ------------------------------------------------------------------
        addShaped("stone_output", itemFactory.createBlockItem(BlockMode.OUTPUT, BlockTier.STONE, BlockTier.STONE.getCraftYield()),
                new String[]{"SRS", "QNQ", "STS"},
                r -> {
                    r.setIngredient('S', anyCobbleOrStone);
                    r.setIngredient('R', Material.REDSTONE);
                    r.setIngredient('Q', Material.REPEATER);
                    r.setIngredient('N', Material.IRON_NUGGET);
                    r.setIngredient('T', Material.REDSTONE_TORCH);
                });
        addShaped("stone_input", itemFactory.createBlockItem(BlockMode.INPUT, BlockTier.STONE, BlockTier.STONE.getCraftYield()),
                new String[]{"SRS", "QNQ", "SPS"},
                r -> {
                    r.setIngredient('S', anyCobbleOrStone);
                    r.setIngredient('R', Material.REDSTONE);
                    r.setIngredient('Q', Material.REPEATER);
                    r.setIngredient('N', Material.IRON_NUGGET);
                    r.setIngredient('P', Material.STONE_PRESSURE_PLATE);
                });

        // ------------------------------------------------------------------
        // Tier 3: IRON (factory workhorse: neighbors, containers, pistons -> x2!)
        //   I T I
        //   C E C
        //   I B I
        // ------------------------------------------------------------------
        addShaped("iron_output", itemFactory.createBlockItem(BlockMode.OUTPUT, BlockTier.IRON, BlockTier.IRON.getCraftYield()),
                new String[]{"ITI", "CEC", "IBI"},
                r -> {
                    r.setIngredient('I', Material.IRON_INGOT);
                    r.setIngredient('T', Material.REDSTONE_TORCH);
                    r.setIngredient('C', Material.COMPARATOR);
                    r.setIngredient('E', Material.ENDER_PEARL);
                    r.setIngredient('B', Material.REDSTONE_BLOCK);
                });
        addShaped("iron_input", itemFactory.createBlockItem(BlockMode.INPUT, BlockTier.IRON, BlockTier.IRON.getCraftYield()),
                new String[]{"IDI", "CEC", "IOI"},
                r -> {
                    r.setIngredient('I', Material.IRON_INGOT);
                    r.setIngredient('D', Material.DAYLIGHT_DETECTOR);
                    r.setIngredient('C', Material.COMPARATOR);
                    r.setIngredient('E', Material.ENDER_PEARL);
                    r.setIngredient('O', Material.OBSERVER);
                });

        // ------------------------------------------------------------------
        // Tier 4: DIAMOND (unlocks 3D scan, radar, voxel camera, chunk wake -> x2!)
        //   D O D
        //   C Y C
        //   D B D
        // ------------------------------------------------------------------
        addShaped("diamond_output", itemFactory.createBlockItem(BlockMode.OUTPUT, BlockTier.DIAMOND, BlockTier.DIAMOND.getCraftYield()),
                new String[]{"DOD", "CYC", "DBD"},
                r -> {
                    r.setIngredient('D', Material.DIAMOND);
                    r.setIngredient('O', Material.OBSERVER);
                    r.setIngredient('C', Material.COMPARATOR);
                    r.setIngredient('Y', Material.ENDER_EYE);
                    r.setIngredient('B', Material.REDSTONE_BLOCK);
                });
        addShaped("diamond_input", itemFactory.createBlockItem(BlockMode.INPUT, BlockTier.DIAMOND, BlockTier.DIAMOND.getCraftYield()),
                new String[]{"DLD", "CYC", "DOD"},
                r -> {
                    r.setIngredient('D', Material.DIAMOND);
                    r.setIngredient('L', Material.DAYLIGHT_DETECTOR);
                    r.setIngredient('C', Material.COMPARATOR);
                    r.setIngredient('Y', Material.ENDER_EYE);
                    r.setIngredient('O', Material.OBSERVER);
                });

        // ------------------------------------------------------------------
        // Tier 5: NETHERITE (1M durability, 30 RPS, 120s chunk lease -> x2!)
        //   Q D Q
        //   C N C
        //   Q B Q
        // ------------------------------------------------------------------
        addShaped("netherite_output", itemFactory.createBlockItem(BlockMode.OUTPUT, BlockTier.NETHERITE, BlockTier.NETHERITE.getCraftYield()),
                new String[]{"QDQ", "CNC", "QBQ"},
                r -> {
                    r.setIngredient('Q', Material.CRYING_OBSIDIAN);
                    r.setIngredient('D', Material.DIAMOND);
                    r.setIngredient('C', Material.COMPARATOR);
                    r.setIngredient('N', Material.NETHERITE_INGOT);
                    r.setIngredient('B', Material.REDSTONE_BLOCK);
                });
        addShaped("netherite_input", itemFactory.createBlockItem(BlockMode.INPUT, BlockTier.NETHERITE, BlockTier.NETHERITE.getCraftYield()),
                new String[]{"QDQ", "CNC", "QOQ"},
                r -> {
                    r.setIngredient('Q', Material.CRYING_OBSIDIAN);
                    r.setIngredient('D', Material.DIAMOND);
                    r.setIngredient('C', Material.COMPARATOR);
                    r.setIngredient('N', Material.NETHERITE_INGOT);
                    r.setIngredient('O', Material.OBSERVER);
                });

        // ------------------------------------------------------------------
        // Tier 6: ETERNAL (Nether Star + Netherite = INFINITE DURABILITY -> x2!)
        //   N Y N
        //   Q S Q
        //   B Y B
        // ------------------------------------------------------------------
        addShaped("eternal_output", itemFactory.createBlockItem(BlockMode.OUTPUT, BlockTier.ETERNAL, BlockTier.ETERNAL.getCraftYield()),
                new String[]{"NYN", "QSQ", "BYB"},
                r -> {
                    r.setIngredient('N', Material.NETHERITE_INGOT);
                    r.setIngredient('Y', Material.ENDER_EYE);
                    r.setIngredient('Q', Material.CRYING_OBSIDIAN);
                    r.setIngredient('S', Material.NETHER_STAR);
                    r.setIngredient('B', Material.REDSTONE_BLOCK);
                });
        addShaped("eternal_input", itemFactory.createBlockItem(BlockMode.INPUT, BlockTier.ETERNAL, BlockTier.ETERNAL.getCraftYield()),
                new String[]{"NYN", "QSQ", "OYO"},
                r -> {
                    r.setIngredient('N', Material.NETHERITE_INGOT);
                    r.setIngredient('Y', Material.ENDER_EYE);
                    r.setIngredient('Q', Material.CRYING_OBSIDIAN);
                    r.setIngredient('S', Material.NETHER_STAR);
                    r.setIngredient('O', Material.OBSERVER);
                });

        // Optional shapeless Output <-> Input conversion per tier
        if (allowModeConversion) {
            for (BlockTier tier : BlockTier.ALL) {
                NamespacedKey o2i = new NamespacedKey(plugin, "apiblock_" + tier.name().toLowerCase() + "_out_to_in");
                ShapelessRecipe r1 = new ShapelessRecipe(o2i, itemFactory.createBlockItem(BlockMode.INPUT, tier, 1));
                r1.addIngredient(new RecipeChoice.ExactChoice(itemFactory.createBlockItem(BlockMode.OUTPUT, tier, 1)));
                r1.addIngredient(Material.OBSERVER);
                if (Bukkit.addRecipe(r1)) registerConversion(o2i);

                NamespacedKey i2o = new NamespacedKey(plugin, "apiblock_" + tier.name().toLowerCase() + "_in_to_out");
                ShapelessRecipe r2 = new ShapelessRecipe(i2o, itemFactory.createBlockItem(BlockMode.OUTPUT, tier, 1));
                r2.addIngredient(new RecipeChoice.ExactChoice(itemFactory.createBlockItem(BlockMode.INPUT, tier, 1)));
                r2.addIngredient(Material.REDSTONE_TORCH);
                if (Bukkit.addRecipe(r2)) registerConversion(i2o);
            }
        }
    }

    private void addShaped(String suffix, org.bukkit.inventory.ItemStack result, String[] shape, java.util.function.Consumer<ShapedRecipe> configurer) {
        NamespacedKey key = new NamespacedKey(plugin, "apiblock_" + suffix);
        ShapedRecipe recipe = new ShapedRecipe(key, result);
        recipe.shape(shape);
        configurer.accept(recipe);
        if (Bukkit.addRecipe(recipe)) {
            registeredKeys.add(key);
        }
    }

    private void registerConversion(NamespacedKey key) {
        registeredKeys.add(key);
        conversionKeys.add(key);
    }

    /** True for the Output/Input toggle recipes, the only ones that may consume an APIBlock item. */
    public boolean isConversion(NamespacedKey key) {
        return conversionKeys.contains(key);
    }

    public void unregisterAll() {
        for (NamespacedKey key : registeredKeys) {
            try {
                Bukkit.removeRecipe(key);
            } catch (Throwable ignored) {
            }
        }
        registeredKeys.clear();
        conversionKeys.clear();
    }
}
