package dev.apiblock.compat;

import org.bukkit.Bukkit;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cross-version parser supporting both classic Minecraft versions (1.16.5 - 1.21.x)
 * and Mojang's year-based versions (26.1, 26.2, 27.1, etc.).
 */
public final class ServerVersion {

    private static final Pattern VERSION_PATTERN = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    private final String raw;
    private final int major;
    private final int minor;
    private final int patch;

    public ServerVersion(String raw, int major, int minor, int patch) {
        this.raw = raw;
        this.major = major;
        this.minor = minor;
        this.patch = patch;
    }

    public static ServerVersion detect() {
        return parse(Bukkit.getBukkitVersion());
    }

    public static ServerVersion parse(String rawVersion) {
        if (rawVersion == null) {
            return new ServerVersion("unknown", 1, 16, 5);
        }
        Matcher m = VERSION_PATTERN.matcher(rawVersion);
        if (m.find()) {
            int maj = Integer.parseInt(m.group(1));
            int min = Integer.parseInt(m.group(2));
            int pat = m.group(3) != null ? Integer.parseInt(m.group(3)) : 0;
            return new ServerVersion(rawVersion, maj, min, pat);
        }
        return new ServerVersion(rawVersion, 1, 16, 5);
    }

    public String getRaw() {
        return raw;
    }

    public String getShortDisplay() {
        return patch > 0 ? major + "." + minor + "." + patch : major + "." + minor;
    }

    public int getMajor() {
        return major;
    }

    public int getMinor() {
        return minor;
    }

    public int getPatch() {
        return patch;
    }

    /**
     * Mojang transitioned from 1.21.x to year-based versioning (26.1+) in 2026.
     */
    public boolean isYearBased() {
        return major >= 26;
    }

    /**
     * Compares against a target version, treating any year-based release (26.x+)
     * as newer than all classic 1.x releases.
     */
    public boolean isAtLeast(int reqMajor, int reqMinor, int reqPatch) {
        if (reqMajor == 1 && this.major >= 26) {
            return true;
        }
        if (this.major == 1 && reqMajor >= 26) {
            return false;
        }
        if (this.major != reqMajor) {
            return this.major > reqMajor;
        }
        if (this.minor != reqMinor) {
            return this.minor > reqMinor;
        }
        return this.patch >= reqPatch;
    }

    /**
     * Display entities (BlockDisplay / TextDisplay) were introduced in MC 1.19.4
     * and remain available in all 1.20.x, 1.21.x, and 26.x+ releases.
     */
    public boolean supportsDisplayEntities() {
        return isAtLeast(1, 19, 4);
    }

    @Override
    public String toString() {
        return getShortDisplay() + " (" + raw + ")";
    }
}
