package dev.apiblock.model;

import org.bukkit.block.BlockFace;

public enum BlockFaceDir {
    NORTH(0, "north", BlockFace.NORTH, 0, 0, -1),
    SOUTH(1, "south", BlockFace.SOUTH, 0, 0, 1),
    EAST(2, "east", BlockFace.EAST, 1, 0, 0),
    WEST(3, "west", BlockFace.WEST, -1, 0, 0),
    UP(4, "up", BlockFace.UP, 0, 1, 0),
    DOWN(5, "down", BlockFace.DOWN, 0, -1, 0);

    public static final BlockFaceDir[] ALL = values();

    private final int index;
    private final String apiName;
    private final BlockFace bukkitFace;
    private final int modX;
    private final int modY;
    private final int modZ;

    BlockFaceDir(int index, String apiName, BlockFace bukkitFace, int modX, int modY, int modZ) {
        this.index = index;
        this.apiName = apiName;
        this.bukkitFace = bukkitFace;
        this.modX = modX;
        this.modY = modY;
        this.modZ = modZ;
    }

    public int getIndex() {
        return index;
    }

    public String getApiName() {
        return apiName;
    }

    public BlockFace getBukkitFace() {
        return bukkitFace;
    }

    public int getModX() {
        return modX;
    }

    public int getModY() {
        return modY;
    }

    public int getModZ() {
        return modZ;
    }

    public BlockFaceDir opposite() {
        switch (this) {
            case NORTH: return SOUTH;
            case SOUTH: return NORTH;
            case EAST: return WEST;
            case WEST: return EAST;
            case UP: return DOWN;
            case DOWN: return UP;
            default: return NORTH;
        }
    }

    public static BlockFaceDir fromApiName(String name) {
        if (name == null) return null;
        String lower = name.trim().toLowerCase();
        switch (lower) {
            case "north": case "n": return NORTH;
            case "south": case "s": return SOUTH;
            case "east": case "e": return EAST;
            case "west": case "w": return WEST;
            case "up": case "top": case "u": return UP;
            case "down": case "bottom": case "d": return DOWN;
            default: return null;
        }
    }

    public static BlockFaceDir fromBukkitFace(BlockFace face) {
        if (face == null) return null;
        switch (face) {
            case NORTH: return NORTH;
            case SOUTH: return SOUTH;
            case EAST: return EAST;
            case WEST: return WEST;
            case UP: return UP;
            case DOWN: return DOWN;
            default: return null;
        }
    }
}
