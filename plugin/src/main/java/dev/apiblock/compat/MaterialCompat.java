package dev.apiblock.compat;

import org.bukkit.Material;

/**
 * Safe Material resolution across MC 1.16.5 - 26.x+ without hardcoding version-locked enum constants.
 */
public final class MaterialCompat {

    private MaterialCompat() {}

    public static Material matchOrDefault(String preferredName, Material fallback) {
        if (preferredName != null && !preferredName.trim().isEmpty()) {
            Material matched = Material.matchMaterial(preferredName.trim().toUpperCase());
            if (matched != null && matched.isBlock() && matched.isSolid()) {
                return matched;
            }
        }
        return fallback;
    }

    public static Material firstAvailable(String... names) {
        for (String name : names) {
            Material m = Material.matchMaterial(name);
            if (m != null) {
                return m;
            }
        }
        return Material.IRON_BLOCK;
    }
}
