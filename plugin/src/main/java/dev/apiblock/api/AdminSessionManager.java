package dev.apiblock.api;

import dev.apiblock.storage.BlockRepository;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages short-lived cryptographically secure admin login tokens created via `/apiblock admin`.
 */
public final class AdminSessionManager {

    public static final class Session {
        public final String token;
        public final String createdBy;
        public final long createdAt;
        public final long expiresAt;

        public Session(String token, String createdBy, long createdAt, long expiresAt) {
            this.token = token;
            this.createdBy = createdBy;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
        }

        public boolean isExpired() {
            return System.currentTimeMillis() >= expiresAt;
        }
    }

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();
    private volatile long ttlMillis;

    public AdminSessionManager(int ttlMinutes) {
        this.ttlMillis = Math.max(1, ttlMinutes) * 60_000L;
    }

    public void setTtlMinutes(int ttlMinutes) {
        this.ttlMillis = Math.max(1, ttlMinutes) * 60_000L;
    }

    public Session createSession(String createdBy) {
        pruneExpired();
        String token = "adm_" + BlockRepository.generateSecretToken();
        long now = System.currentTimeMillis();
        Session s = new Session(token, createdBy, now, now + ttlMillis);
        sessions.put(token, s);
        return s;
    }

    public Session validate(String token) {
        if (token == null || token.isEmpty()) return null;
        Session s = sessions.get(token);
        if (s == null) return null;
        if (s.isExpired()) {
            sessions.remove(token);
            return null;
        }
        return s;
    }

    public void revokeAll() {
        sessions.clear();
    }

    public void pruneExpired() {
        Iterator<Map.Entry<String, Session>> it = sessions.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().isExpired()) {
                it.remove();
            }
        }
    }
}
