package dev.apiblock.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.apiblock.model.ApiBlockData;

/**
 * Typed access to a JSON request body. Every malformed value becomes a 400 instead of an internal error.
 */
final class JsonBody {

    private final JsonObject root;

    private JsonBody(JsonObject root) {
        this.root = root;
    }

    /** Parses a body that must be a JSON object. */
    static JsonBody require(String raw, String hint) {
        JsonObject obj = parse(raw);
        if (obj == null) throw new ApiException(400, hint);
        return new JsonBody(obj);
    }

    /** Parses a body that may be omitted entirely, but must be a JSON object when present. */
    static JsonBody optional(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new JsonBody(new JsonObject());
        return require(raw, "Request body must be a JSON object");
    }

    private static JsonObject parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            JsonElement el = new JsonParser().parse(raw);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    boolean has(String key) {
        return root.has(key) && !root.get(key).isJsonNull();
    }

    JsonObject raw() {
        return root;
    }

    JsonObject objectOrNull(String key) {
        return has(key) && root.get(key).isJsonObject() ? root.getAsJsonObject(key) : null;
    }

    String string(String key) {
        JsonElement el = root.get(key);
        if (el == null || !el.isJsonPrimitive()) throw new ApiException(400, "'" + key + "' must be a string");
        return el.getAsString();
    }

    long integer(String key, long fallback) {
        return has(key) ? toLong(key, root.get(key)) : fallback;
    }

    boolean bool(String key) {
        return toBoolean(key, root.get(key));
    }

    /** Reads a face strength given either as a number (clamped to 0-15) or as a boolean. */
    static int toPower(String key, JsonElement el) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()) {
            return el.getAsBoolean() ? 15 : 0;
        }
        return ApiBlockData.clampPower((int) Math.max(0L, Math.min(15L, toLong(key, el))));
    }

    private static long toLong(String key, JsonElement el) {
        try {
            if (el.isJsonPrimitive() && !el.getAsJsonPrimitive().isBoolean()) {
                double d = el.getAsDouble();
                if (!Double.isNaN(d) && !Double.isInfinite(d)) return (long) d;
            }
        } catch (NumberFormatException ignored) {
            // reported below
        }
        throw new ApiException(400, "'" + key + "' must be a number");
    }

    private static boolean toBoolean(String key, JsonElement el) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isBoolean()) return el.getAsBoolean();
        throw new ApiException(400, "'" + key + "' must be true or false");
    }
}
