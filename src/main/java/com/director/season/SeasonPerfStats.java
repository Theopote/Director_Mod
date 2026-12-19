package com.director.season;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Aggregated season-tick counters for DIR-038-02; cheap and safe to sample on the client thread. */
public final class SeasonPerfStats {
    private static final SeasonPerfStats INSTANCE = new SeasonPerfStats();

    public final AtomicLong tickNanos = new AtomicLong();
    public final AtomicInteger tickCount = new AtomicInteger();
    public final AtomicInteger worldWrites = new AtomicInteger();
    public final AtomicInteger dirtyColumnsFlushed = new AtomicInteger();
    public final AtomicInteger invalidateColumns = new AtomicInteger();
    public final AtomicInteger geometryCacheSize = new AtomicInteger();
    public final AtomicInteger snowMapSize = new AtomicInteger();
    public final AtomicInteger animationQueueSize = new AtomicInteger();
    public final AtomicInteger scanColumnsProcessed = new AtomicInteger();
    public final AtomicLong lastSnapshotMs = new AtomicLong();

    private SeasonPerfStats() {}

    public static SeasonPerfStats get() {
        return INSTANCE;
    }

    public void snapshotSizes(int geometry, int snow, int queue) {
        geometryCacheSize.set(geometry);
        snowMapSize.set(snow);
        animationQueueSize.set(queue);
        lastSnapshotMs.set(System.currentTimeMillis());
    }

    public void reset() {
        tickNanos.set(0);
        tickCount.set(0);
        worldWrites.set(0);
        dirtyColumnsFlushed.set(0);
        invalidateColumns.set(0);
        scanColumnsProcessed.set(0);
    }

    public String summaryLine() {
        int ticks = Math.max(1, tickCount.get());
        double avgMs = tickNanos.get() / 1_000_000.0 / ticks;
        return String.format(
                "seasonTicks=%d avgTickMs=%.3f worldWrites=%d dirtyFlush=%d invalidate=%d geom=%d snow=%d queue=%d scanCols=%d backend=%s",
                tickCount.get(),
                avgMs,
                worldWrites.get(),
                dirtyColumnsFlushed.get(),
                invalidateColumns.get(),
                geometryCacheSize.get(),
                snowMapSize.get(),
                animationQueueSize.get(),
                scanColumnsProcessed.get(),
                SeasonBackend.mode());
    }
}
