package com.director.season;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Aggregated season counters for DIR-038 / DIR-039; cheap client-thread sampling. */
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

    // DIR-039-02 / §6
    public final AtomicInteger totalSnowCells = new AtomicInteger();
    public final AtomicInteger visibleSnowCells = new AtomicInteger();
    public final AtomicInteger renderCacheHits = new AtomicInteger();
    public final AtomicInteger renderEntriesCreated = new AtomicInteger();
    public final AtomicInteger dirtyPartitions = new AtomicInteger();
    public final AtomicInteger meshRebuilds = new AtomicInteger();
    public final AtomicInteger snowDataVersionBumps = new AtomicInteger();
    public final AtomicInteger renderSafetyCaps = new AtomicInteger();
    public final AtomicLong renderPrepareNanos = new AtomicLong();
    public final AtomicLong scanNanos = new AtomicLong();
    public final AtomicLong frameNanosSum = new AtomicLong();
    public final AtomicInteger frameSamples = new AtomicInteger();
    public final AtomicLong frameNanosP95Bucket = new AtomicLong();
    // DIR-041-06 / DIR-042-04: virtual ice & evaluation queue counters
    public final AtomicInteger totalIceCells = new AtomicInteger();
    public final AtomicInteger visibleIceCells = new AtomicInteger();
    public final AtomicInteger iceDataVersionBumps = new AtomicInteger();
    public final AtomicInteger iceMeshRebuilds = new AtomicInteger();
    public final AtomicInteger iceWorldWrites = new AtomicInteger();
    public final AtomicInteger iceWaterCacheSize = new AtomicInteger();
    public final AtomicInteger iceEvalQueueRebuilds = new AtomicInteger();
    public final AtomicLong iceEvalQueueSortNanos = new AtomicLong();
    public final AtomicInteger iceEvalQueueRemaining = new AtomicInteger();
    public final AtomicInteger iceStateChanges = new AtomicInteger();
    public final AtomicInteger iceSectionRebuilds = new AtomicInteger();
    // DIR-043 / R4.5.6: export readiness wait + ice/actor sync counters
    public final AtomicInteger exportAwaitCalls = new AtomicInteger();
    public final AtomicLong exportAwaitNanos = new AtomicLong();
    public final AtomicInteger exportActorIceSyncs = new AtomicInteger();
    private volatile boolean lastExporting;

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

    public void noteExporting(boolean exporting) {
        lastExporting = exporting;
    }

    public void noteFrameNanos(long nanos) {
        frameNanosSum.addAndGet(nanos);
        frameSamples.incrementAndGet();
        // Cheap running max as a stand-in until a true histogram is wired; not claimed as lab P95.
        long cur = frameNanosP95Bucket.get();
        if (nanos > cur) {
            frameNanosP95Bucket.compareAndSet(cur, nanos);
        }
    }

    public void reset() {
        tickNanos.set(0);
        tickCount.set(0);
        worldWrites.set(0);
        dirtyColumnsFlushed.set(0);
        invalidateColumns.set(0);
        scanColumnsProcessed.set(0);
        totalSnowCells.set(0);
        visibleSnowCells.set(0);
        renderCacheHits.set(0);
        renderEntriesCreated.set(0);
        dirtyPartitions.set(0);
        meshRebuilds.set(0);
        snowDataVersionBumps.set(0);
        renderSafetyCaps.set(0);
        renderPrepareNanos.set(0);
        scanNanos.set(0);
        frameNanosSum.set(0);
        frameSamples.set(0);
        frameNanosP95Bucket.set(0);
        totalIceCells.set(0);
        visibleIceCells.set(0);
        iceDataVersionBumps.set(0);
        iceMeshRebuilds.set(0);
        iceWorldWrites.set(0);
        iceWaterCacheSize.set(0);
        iceEvalQueueRebuilds.set(0);
        iceEvalQueueSortNanos.set(0);
        iceEvalQueueRemaining.set(0);
        iceStateChanges.set(0);
        iceSectionRebuilds.set(0);
        exportAwaitCalls.set(0);
        exportAwaitNanos.set(0);
        exportActorIceSyncs.set(0);
        lastExporting = false;
    }

    public String summaryLine() {
        int ticks = Math.max(1, tickCount.get());
        double avgMs = tickNanos.get() / 1_000_000.0 / ticks;
        int frames = Math.max(1, frameSamples.get());
        double avgFrameMs = frameNanosSum.get() / 1_000_000.0 / frames;
        double peakFrameMs = frameNanosP95Bucket.get() / 1_000_000.0;
        double prepMs = renderPrepareNanos.get() / 1_000_000.0;
        return String.format(
                "backend=%s exporting=%s seasonTicks=%d avgTickMs=%.3f worldWrites=%d iceWorldWrites=%d "
                        + "snow=%d visible=%d ice=%d visibleIce=%d waterCache=%d iceEvalQ=%d iceFlip=%d "
                        + "cacheHit=%d entryNew=%d dirtyPart=%d meshRebuild=%d iceSectionRebuild=%d "
                        + "verBump=%d iceVerBump=%d safetyCap=%d prepMs=%.3f avgFrameMs=%.3f peakFrameMs=%.3f "
                        + "exportAwait=%d exportAwaitMs=%.3f actorIceSync=%d geom=%d queue=%d scanCols=%d",
                SeasonBackend.mode(),
                lastExporting,
                tickCount.get(),
                avgMs,
                worldWrites.get(),
                iceWorldWrites.get(),
                totalSnowCells.get() > 0 ? totalSnowCells.get() : snowMapSize.get(),
                visibleSnowCells.get(),
                totalIceCells.get(),
                visibleIceCells.get(),
                iceWaterCacheSize.get(),
                iceEvalQueueRemaining.get(),
                iceStateChanges.get(),
                renderCacheHits.get(),
                renderEntriesCreated.get(),
                dirtyPartitions.get(),
                meshRebuilds.get(),
                iceSectionRebuilds.get(),
                snowDataVersionBumps.get(),
                iceDataVersionBumps.get(),
                renderSafetyCaps.get(),
                prepMs,
                avgFrameMs,
                peakFrameMs,
                exportAwaitCalls.get(),
                exportAwaitNanos.get() / 1_000_000.0,
                exportActorIceSyncs.get(),
                geometryCacheSize.get(),
                animationQueueSize.get(),
                scanColumnsProcessed.get());
    }
}
