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

    public interface Listener {
        void onBlockEvent(String eventType, String blockId, String jsonPayload);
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
        blockListeners.computeIfAbsent(blockId, k -> new CopyOnWriteArraySet<>()).add(listener);
    }

    public void removeBlockListener(String blockId, Listener listener) {
        Set<Listener> set = blockListeners.get(blockId);
        if (set != null) {
            set.remove(listener);
            if (set.isEmpty()) {
                blockListeners.remove(blockId, set);
            }
        }
    }

    public int countActiveStreams() {
        int count = 0;
        for (Set<Listener> set : blockListeners.values()) {
            count += set.size();
        }
        return count + globalListeners.size();
    }

    public void publishState(ApiBlockData block) {
        String payload = block.toApiJson(false, tpsTracker.getTps(), null).toString();
        dispatch("state", block.getId(), payload);
    }

    public void publishDeleted(String blockId) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", blockId);
        dispatch("deleted", blockId, obj.toString());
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
