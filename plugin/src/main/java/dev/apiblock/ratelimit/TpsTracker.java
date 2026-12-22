package dev.apiblock.ratelimit;

/**
 * Pure-Bukkit rolling TPS tracker (requires zero NMS, works on 1.16.5 through 26.x+).
 * Call {@link #tick()} once per server tick via BukkitScheduler.
 */
public final class TpsTracker {

    private static final int SAMPLE_WINDOW = 100; // 5 seconds at 20 TPS
    private final long[] tickTimes = new long[SAMPLE_WINDOW];
    private int cursor = 0;
    private int count = 0;
    private volatile double currentTps = 20.0;

    public void tick() {
        long now = System.nanoTime();
        if (count >= SAMPLE_WINDOW) {
            long oldest = tickTimes[cursor];
            long elapsedNanos = now - oldest;
            if (elapsedNanos > 0) {
                double tps = (SAMPLE_WINDOW * 1_000_000_000.0) / elapsedNanos;
                currentTps = Math.min(20.0, Math.max(1.0, tps));
            }
        } else {
            count++;
        }
        tickTimes[cursor] = now;
        cursor = (cursor + 1) % SAMPLE_WINDOW;
    }

    public double getTps() {
        return currentTps;
    }
}
