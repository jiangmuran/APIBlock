package dev.apiblock.crafting;

import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.plugin.Plugin;

/**
 * Stops APIBlock items from being consumed as their vanilla base material.
 *
 * Recipes match on material alone, so without this guard an APIBlock based on a netherite block
 * uncrafts into nine ingots while costing one: an unlimited resource duplication.
 */
public final class CraftingGuard implements Listener {

    private final Plugin plugin;
    private final ItemFactory itemFactory;
    private final RecipeManager recipeManager;

    public CraftingGuard(Plugin plugin, ItemFactory itemFactory, RecipeManager recipeManager) {
        this.plugin = plugin;
        this.itemFactory = itemFactory;
        this.recipeManager = recipeManager;
    }

    public void register() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        registerCrafterBlock();
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (event.getRecipe() != null && !isAllowed(event.getRecipe(), event.getInventory().getMatrix())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSmelt(FurnaceSmeltEvent event) {
        if (itemFactory.isApiBlock(event.getSource())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBurn(FurnaceBurnEvent event) {
        if (itemFactory.isApiBlock(event.getFuel())) event.setCancelled(true);
    }

    /** The auto-crafter block (MC 1.21+) fires its own event, absent from the 1.16 API we compile against. */
    private void registerCrafterBlock() {
        try {
            Class<? extends Event> type = Class.forName("org.bukkit.event.block.CrafterCraftEvent").asSubclass(Event.class);
            java.lang.reflect.Method getRecipe = type.getMethod("getRecipe");
            Bukkit.getPluginManager().registerEvent(type, this, EventPriority.HIGHEST, (listener, event) -> {
                if (!type.isInstance(event)) return;
                try {
                    Block crafter = ((BlockEvent) event).getBlock();
                    BlockState state = crafter.getState();
                    if (state instanceof InventoryHolder && !isAllowed(
                            (Recipe) getRecipe.invoke(event), ((InventoryHolder) state).getInventory().getContents())) {
                        ((Cancellable) event).setCancelled(true);
                    }
                } catch (ReflectiveOperationException e) {
                    ((Cancellable) event).setCancelled(true);
                }
            }, plugin, true);
        } catch (ReflectiveOperationException ignored) {
            // Server predates the crafter block
        }
    }

    private boolean isAllowed(Recipe recipe, ItemStack[] ingredients) {
        for (ItemStack item : ingredients) {
            if (itemFactory.isApiBlock(item)) {
                return recipe instanceof Keyed && recipeManager.isConversion(((Keyed) recipe).getKey());
            }
        }
        return true;
    }
}
