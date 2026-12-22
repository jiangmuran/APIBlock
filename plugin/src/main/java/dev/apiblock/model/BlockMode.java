package dev.apiblock.model;

public enum BlockMode {
    OUTPUT,
    INPUT;

    public static BlockMode fromString(String value) {
        if (value == null) return null;
        String upper = value.trim().toUpperCase();
        if ("OUTPUT".equals(upper) || "OUT".equals(upper)) return OUTPUT;
        if ("INPUT".equals(upper) || "IN".equals(upper)) return INPUT;
        return null;
    }
}
