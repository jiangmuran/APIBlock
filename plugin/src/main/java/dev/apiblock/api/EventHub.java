package dev.apiblock.api;

import com.google.gson.JsonObject;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.ratelimit.TpsTracker;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Central pub/sub event bus fanning out real-time APIBlock state changes to:
 *  - Direct HTTP SSE subscribers
 *  - Cloudflare Worker reverse WebSocket tunnel
 */
public final class EventHub {

    public static final String STATE = "state";
    public static final String DELETED = "deleted";
    /** The block's key was rotated: streams authorized with the old key must end. */
    public static final String REVOKED = "revoked";

    public interface Listener {
        /** Called on the publishing thread, often the server main thread. Must never block. */
        void onBlockEvent(String eventType, String blockId, String jsonPayload);

        /** False for internal relays that are not a user-facing live stream. */
        default boolean isLiveStream() {
            return true;
        }
    }

    private final TpsTracker tpsTracker;
    private final Set<Listener> globalListeners = new CopyOnWriteArraySet<>();
    private final ConcurrentHashMap<String, Set<Listener>> blockListeners = new ConcurrentHashMap<>();

    public EventHub(TpsTracker tpsTracker) {
        this.tpsTracker = tpsTracker;
    }

    public void addGlobalListener(Listener listener) {
        globalListeners.add(listener);
    }

    public void removeGlobalListener(Listener listener) {
        globalListeners.remove(listener);
    }

    public void addBlockListener(String blockId, Listener listener) {
        blockListeners.compute(blockId, (id, set) -> {
            Set<Listener> target = set != null ? set : new CopyOnWriteArraySet<>();
            target.add(listener);
            return target;
        });
    }

    public void removeBlockListener(String blockId, Listener listener) {
        blockListeners.computeIfPresent(blockId, (id, set) -> {
            set.remove(listener);
            return set.isEmpty() ? null : set;
        });
    }

    public int countActiveStreams() {
        int count = 0;
        for (Set<Listener> set : blockListeners.values()) {
            count += set.size();
        }
        for (Listener l : globalListeners) {
            if (l.isLiveStream()) count++;
        }
        return count;
    }

    public void publishState(ApiBlockData block) {
        if (globalListeners.isEmpty() && !blockListeners.containsKey(block.getId())) return;
        String payload = block.toApiJson(false, tpsTracker.getTps(), null).toString();
        dispatch(STATE, block.getId(), payload);
    }

    public void publishDeleted(String blockId) {
        publishEnd(DELETED, blockId);
    }

    public void publishRevoked(String blockId) {
        publishEnd(REVOKED, blockId);
    }

    private void publishEnd(String eventType, String blockId) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", blockId);
        dispatch(eventType, blockId, obj.toString());
    }

    private void dispatch(String eventType, String blockId, String jsonPayload) {
        Set<Listener> perBlock = blockListeners.get(blockId);
        if (perBlock != null) {
            for (Listener l : perBlock) {
                try {
                    l.onBlockEvent(eventType, blockId, jsonPayload);
                } catch (Throwable ignored) {
                }
            }
        }
        for (Listener l : globalListeners) {
            try {
                l.onBlockEvent(eventType, blockId, jsonPayload);
            } catch (Throwable ignored) {
            }
        }
    }
}
