package dev.apiblock.ratelimit;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Multi-tier TPS-aware token-bucket rate limiter:
 *  1. Per-block bucket (protects individual redstone circuits)
 *  2. Per-player bucket (prevents one player with many blocks from dominating)
 *  3. Global server bucket (caps overall server API load)
 *  4. TPS-aware scaling (automatically throttles down if server TPS drops)
 */
public final class RateLimiter {

    public static final class Decision {
        public final boolean allowed;
        public final int remaining;
        public final int retryAfterSec;
        public final String reason;

        public Decision(boolean allowed, int remaining, int retryAfterSec, String reason) {
            this.allowed = allowed;
            this.remaining = remaining;
            this.retryAfterSec = retryAfterSec;
            this.reason = reason;
        }
    }

    private static final class Bucket {
        double tokens;
        long lastRefillNanos;

        Bucket(double initialTokens) {
            this.tokens = initialTokens;
            this.lastRefillNanos = System.nanoTime();
        }

        synchronized int tryConsume(double ratePerSec, double burst) {
            long now = System.nanoTime();
            double elapsedSec = (now - lastRefillNanos) / 1_000_000_000.0;
            if (elapsedSec > 0) {
                tokens = Math.min(burst, tokens + elapsedSec * ratePerSec);
                lastRefillNanos = now;
            }
            if (tokens < 1.0) {
                return -1;
            }
            tokens -= 1.0;
            return (int) Math.floor(tokens);
        }
    }

    private final TpsTracker tpsTracker;
    private volatile double perBlockRps;
    private volatile double perBlockBurst;
    private volatile double perPlayerRps;
    private volatile double perPlayerBurst;
    private volatile double globalRps;
    private volatile double globalBurst;
    private volatile boolean tpsProtectionEnabled;
    private volatile double softTps;
    private volatile double hardTps;

    private final Bucket globalBucket;
    private final ConcurrentHashMap<String, Bucket> blockBuckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Bucket> playerBuckets = new ConcurrentHashMap<>();

    // Rolling 60-second observability counters
    private final AtomicLong requestsThisMinute = new AtomicLong();
    private final AtomicLong throttledThisMinute = new AtomicLong();
    private volatile long lastMinuteReset = System.currentTimeMillis();
    private volatile long lastMinuteRequests = 0;
    private volatile long lastMinuteThrottled = 0;

    public RateLimiter(
            TpsTracker tpsTracker,
            double perBlockRps, double perBlockBurst,
            double perPlayerRps, double perPlayerBurst,
            double globalRps, double globalBurst,
            boolean tpsProtectionEnabled, double softTps, double hardTps
    ) {
        this.tpsTracker = tpsTracker;
        this.perBlockRps = perBlockRps;
        this.perBlockBurst = perBlockBurst;
        this.perPlayerRps = perPlayerRps;
        this.perPlayerBurst = perPlayerBurst;
        this.globalRps = globalRps;
        this.globalBurst = globalBurst;
        this.tpsProtectionEnabled = tpsProtectionEnabled;
        this.softTps = softTps;
        this.hardTps = hardTps;
        this.globalBucket = new Bucket(globalBurst);
    }

    public void updateConfig(
            double perBlockRps, double perBlockBurst,
            double perPlayerRps, double perPlayerBurst,
            double globalRps, double globalBurst,
            boolean tpsProtectionEnabled, double softTps, double hardTps
    ) {
        this.perBlockRps = perBlockRps;
        this.perBlockBurst = perBlockBurst;
        this.perPlayerRps = perPlayerRps;
        this.perPlayerBurst = perPlayerBurst;
        this.globalRps = globalRps;
        this.globalBurst = globalBurst;
        this.tpsProtectionEnabled = tpsProtectionEnabled;
        this.softTps = softTps;
        this.hardTps = hardTps;
    }

    public double computeTpsScale() {
        if (!tpsProtectionEnabled) return 1.0;
        double tps = tpsTracker.getTps();
        if (tps >= softTps) return 1.0;
        if (tps <= hardTps) return 0.15;
        double span = Math.max(0.1, softTps - hardTps);
        double ratio = (tps - hardTps) / span; // 0..1
        return 0.15 + ratio * 0.85;
    }

    public Decision check(String blockId, UUID ownerUuid, boolean isWrite) {
        return check(blockId, ownerUuid, isWrite, perBlockRps, perBlockBurst);
    }

    public Decision check(String blockId, UUID ownerUuid, boolean isWrite, double blockRpsOverride, double blockBurstOverride) {
        rollMetricsIfNeeded();
        requestsThisMinute.incrementAndGet();

        double scale = computeTpsScale();
        // Reads are cheaper than redstone writes; give reads 1.5x headroom
        double opFactor = isWrite ? 1.0 : 1.5;

        double effGlobalRps = Math.max(1.0, globalRps * scale * opFactor);
        double effGlobalBurst = Math.max(2.0, globalBurst * scale * opFactor);
        int gRem = globalBucket.tryConsume(effGlobalRps, effGlobalBurst);
        if (gRem < 0) {
            throttledThisMinute.incrementAndGet();
            return new Decision(false, 0, 1, "Global server API rate limit reached (TPS protection)");
        }

        int pRem = Integer.MAX_VALUE;
        if (ownerUuid != null) {
            double effPlayerRps = Math.max(1.0, perPlayerRps * scale * opFactor);
            double effPlayerBurst = Math.max(2.0, perPlayerBurst * scale * opFactor);
            Bucket pb = playerBuckets.computeIfAbsent(ownerUuid, k -> new Bucket(effPlayerBurst));
            pRem = pb.tryConsume(effPlayerRps, effPlayerBurst);
            if (pRem < 0) {
                throttledThisMinute.incrementAndGet();
                return new Decision(false, 0, 1, "Player API rate limit exceeded");
            }
        }

        int bRem = Integer.MAX_VALUE;
        if (blockId != null) {
            double baseRps = blockRpsOverride > 0 ? blockRpsOverride : perBlockRps;
            double baseBurst = blockBurstOverride > 0 ? blockBurstOverride : perBlockBurst;
            double effBlockRps = Math.max(0.5, baseRps * scale * opFactor);
            double effBlockBurst = Math.max(1.0, baseBurst * scale * opFactor);
            Bucket bb = blockBuckets.computeIfAbsent(blockId, k -> new Bucket(effBlockBurst));
            bRem = bb.tryConsume(effBlockRps, effBlockBurst);
            if (bRem < 0) {
                throttledThisMinute.incrementAndGet();
                return new Decision(false, 0, 1, "Block tier rate limit exceeded (" + baseRps + " req/s)");
            }
        }

        return new Decision(true, Math.min(gRem, Math.min(pRem, bRem)), 0, null);
    }

    private void rollMetricsIfNeeded() {
        long now = System.currentTimeMillis();
        if (now - lastMinuteReset >= 60_000L) {
            synchronized (this) {
                if (now - lastMinuteReset >= 60_000L) {
                    lastMinuteRequests = requestsThisMinute.getAndSet(0);
                    lastMinuteThrottled = throttledThisMinute.getAndSet(0);
                    lastMinuteReset = now;
                }
            }
        }
    }

    public long getRequestsLastMinute() {
        rollMetricsIfNeeded();
        return Math.max(lastMinuteRequests, requestsThisMinute.get());
    }

    public long getThrottledLastMinute() {
        rollMetricsIfNeeded();
        return Math.max(lastMinuteThrottled, throttledThisMinute.get());
    }

    public void evictBlock(String blockId) {
        blockBuckets.remove(blockId);
    }

    /**
     * Prevents unbounded map growth on long-running servers by pruning idle buckets (>10 min inactive).
     */
    public void pruneIdleBuckets() {
        long cutoff = System.nanoTime() - 600_000_000_000L;
        blockBuckets.entrySet().removeIf(e -> e.getValue().lastRefillNanos < cutoff);
        playerBuckets.entrySet().removeIf(e -> e.getValue().lastRefillNanos < cutoff);
    }
}
