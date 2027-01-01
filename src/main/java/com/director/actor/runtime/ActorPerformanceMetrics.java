package com.director.actor.runtime;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Opt-in, default-off lightweight performance metrics for the actor runtime (Phase 2.8-G.1 / G.2.1).
 *
 * <p>Design guarantees:</p>
 * <ul>
 *   <li>Disabled by default: callers check {@link #isEnabled()} before calling {@link System#nanoTime()}
 *       or formatting anything — zero timing, string, or temporary object overhead when off.</li>
 *   <li>Never persisted into project files, never emits Undo/Dirty, never logs per frame.</li>
 *   <li>Holds only primitive counters — never retains worlds, entities, tracks, or projects.</li>
 * </ul>
 */
public final class ActorPerformanceMetrics {

    private static final ActorPerformanceMetrics INSTANCE = new ActorPerformanceMetrics();

    private volatile boolean enabled = false;

    // Instantaneous gauges
    public final AtomicInteger activeActorCount = new AtomicInteger();
    public final AtomicInteger actorTrackCount = new AtomicInteger();
    public final AtomicInteger activePropCount = new AtomicInteger();

    // Evaluation counts & durations (nanoseconds)
    public final AtomicLong frameCount = new AtomicLong();
    public final AtomicLong frameTotalNanos = new AtomicLong();
    public final AtomicLong frameMaxNanos = new AtomicLong();

    public final AtomicLong rehearsalSamples = new AtomicLong();
    public final AtomicLong rehearsalHits = new AtomicLong();
    public final AtomicLong poseEvalCount = new AtomicLong();
    public final AtomicLong poseEvalNanos = new AtomicLong();
    public final AtomicLong historicalPoseRebuildCount = new AtomicLong();

    public final AtomicLong pathSampleCount = new AtomicLong();
    public final AtomicLong pathSampleNanos = new AtomicLong();

    public final AtomicLong relationEvalCount = new AtomicLong();
    public final AtomicLong relationEvalNanos = new AtomicLong();

    // Prop evaluation & G.2.1 incremental replay metrics
    public final AtomicLong propCompileCount = new AtomicLong();
    public final AtomicLong propEventsCompiledCount = new AtomicLong();
    public final AtomicLong propSpawnIndexRebuildCount = new AtomicLong();
    public final AtomicLong propHistoryRebuildCount = new AtomicLong();
    public final AtomicLong propHistoryRebuildNanos = new AtomicLong();
    public final AtomicLong propFullRebuildCount = new AtomicLong();
    public final AtomicLong propIncrementalAdvanceCount = new AtomicLong();
    public final AtomicLong propCheckpointHits = new AtomicLong();
    public final AtomicLong propHistoricalQueryCount = new AtomicLong();
    /** Actual events executed per evaluation (never cumulative cursor). */
    public final AtomicLong propEventsExecutedCount = new AtomicLong();
    /** Alias kept in sync with {@link #propEventsExecutedCount} for G.1 report continuity. */
    public final AtomicLong propEventsReplayedCount = new AtomicLong();
    public final AtomicLong propCacheInvalidations = new AtomicLong();

    // Visual sync & DisplayEntity lifecycle (Phase 2.8-G.2.3)
    public final AtomicLong propVisualSyncCount = new AtomicLong();
    public final AtomicLong propVisualSyncAttemptCount = new AtomicLong();
    public final AtomicLong propVisualNoopCount = new AtomicLong();
    public final AtomicLong propVisualPositionUpdateCount = new AtomicLong();
    public final AtomicLong propVisualTransformUpdateCount = new AtomicLong();
    public final AtomicLong propVisualItemContextUpdateCount = new AtomicLong();
    public final AtomicLong propVisualResourceRebuildCount = new AtomicLong();
    public final AtomicLong propVisualVisibilityChangeCount = new AtomicLong();
    public final AtomicLong propVisualSyncNanos = new AtomicLong();
    public final AtomicLong displayEntityCreatedCount = new AtomicLong();
    public final AtomicLong displayEntityDiscardedCount = new AtomicLong();
    public final AtomicLong displayEntityReusedCount = new AtomicLong();

    // Cache hits, misses & invalidations
    public final AtomicLong clipCacheHits = new AtomicLong();
    public final AtomicLong clipCacheMisses = new AtomicLong();
    public final AtomicLong clipCacheInvalidations = new AtomicLong();

    public final AtomicLong poseCacheHits = new AtomicLong();
    public final AtomicLong poseCacheMisses = new AtomicLong();
    public final AtomicLong poseCacheInvalidations = new AtomicLong();

    public final AtomicLong propCacheHits = new AtomicLong();
    public final AtomicLong propCacheMisses = new AtomicLong();
    public final AtomicLong propSnapshotInvalidations = new AtomicLong();
    // Phase 2.8-G.2.2: invalidation reason breakdown
    public final AtomicLong invalidationByTrackEdit = new AtomicLong();
    public final AtomicLong invalidationByAssetChange = new AtomicLong();
    public final AtomicLong invalidationByPathChange = new AtomicLong();
    public final AtomicLong invalidationByRelationChange = new AtomicLong();
    public final AtomicLong invalidationByPropDefChange = new AtomicLong();
    public final AtomicLong invalidationByOther = new AtomicLong();

    private ActorPerformanceMetrics() {}

    public static ActorPerformanceMetrics get() {
        return INSTANCE;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public void recordFrameNanos(long nanos) {
        if (!enabled) return;
        frameCount.incrementAndGet();
        frameTotalNanos.addAndGet(nanos);
        long cur = frameMaxNanos.get();
        while (nanos > cur && !frameMaxNanos.compareAndSet(cur, nanos)) {
            cur = frameMaxNanos.get();
        }
    }

    public void reset() {
        activeActorCount.set(0);
        actorTrackCount.set(0);
        activePropCount.set(0);
        frameCount.set(0);
        frameTotalNanos.set(0);
        frameMaxNanos.set(0);
        rehearsalSamples.set(0);
        rehearsalHits.set(0);
        poseEvalCount.set(0);
        poseEvalNanos.set(0);
        historicalPoseRebuildCount.set(0);
        pathSampleCount.set(0);
        pathSampleNanos.set(0);
        relationEvalCount.set(0);
        relationEvalNanos.set(0);
        propCompileCount.set(0);
        propEventsCompiledCount.set(0);
        propSpawnIndexRebuildCount.set(0);
        propHistoryRebuildCount.set(0);
        propHistoryRebuildNanos.set(0);
        propFullRebuildCount.set(0);
        propIncrementalAdvanceCount.set(0);
        propCheckpointHits.set(0);
        propHistoricalQueryCount.set(0);
        propEventsExecutedCount.set(0);
        propEventsReplayedCount.set(0);
        propCacheInvalidations.set(0);
        propVisualSyncCount.set(0);
        propVisualSyncAttemptCount.set(0);
        propVisualNoopCount.set(0);
        propVisualPositionUpdateCount.set(0);
        propVisualTransformUpdateCount.set(0);
        propVisualItemContextUpdateCount.set(0);
        propVisualResourceRebuildCount.set(0);
        propVisualVisibilityChangeCount.set(0);
        propVisualSyncNanos.set(0);
        displayEntityCreatedCount.set(0);
        displayEntityDiscardedCount.set(0);
        displayEntityReusedCount.set(0);
        clipCacheHits.set(0);
        clipCacheMisses.set(0);
        clipCacheInvalidations.set(0);
        poseCacheHits.set(0);
        poseCacheMisses.set(0);
        poseCacheInvalidations.set(0);
        propCacheHits.set(0);
        propCacheMisses.set(0);
        propSnapshotInvalidations.set(0);
        invalidationByTrackEdit.set(0);
        invalidationByAssetChange.set(0);
        invalidationByPathChange.set(0);
        invalidationByRelationChange.set(0);
        invalidationByPropDefChange.set(0);
        invalidationByOther.set(0);
    }

    /** On-demand plain-text summary for debug inspection or benchmark reports. */
    public String formatSummary() {
        long frames = frameCount.get();
        double avgFrameMs = frames == 0 ? 0.0 : (frameTotalNanos.get() / 1_000_000.0) / frames;
        double maxFrameMs = frameMaxNanos.get() / 1_000_000.0;
        return String.format(java.util.Locale.ROOT,
                "ActorPerf[actors=%d/%d, props=%d, frames=%d (avg=%.3fms max=%.3fms), "
                        + "rehearsal(samples=%d, heldHits=%d), pose=%d (%.2fms, histRebuild=%d), path=%d (%.2fms), rel=%d (%.2fms), "
                        + "prop(eval=%d %.2fms, compile=%d/%d, spawnIdx=%d, inc=%d, full=%d, cpHit=%d, histQ=%d, exec=%d, inv=%d), "
                        + "propVisualSync=%d (attempt=%d, noop=%d, pos=%d, xform=%d, ctx=%d, rebuild=%d, vis=%d, %.2fms, created=%d, discarded=%d, reused=%d), "
                        + "cache(clip=%d/%d inv=%d, pose=%d/%d inv=%d, prop=%d/%d)]",
                activeActorCount.get(), actorTrackCount.get(), activePropCount.get(),
                frames, avgFrameMs, maxFrameMs,
                rehearsalSamples.get(), rehearsalHits.get(),
                poseEvalCount.get(), poseEvalNanos.get() / 1_000_000.0, historicalPoseRebuildCount.get(),
                pathSampleCount.get(), pathSampleNanos.get() / 1_000_000.0,
                relationEvalCount.get(), relationEvalNanos.get() / 1_000_000.0,
                propHistoryRebuildCount.get(), propHistoryRebuildNanos.get() / 1_000_000.0,
                propCompileCount.get(), propEventsCompiledCount.get(),
                propSpawnIndexRebuildCount.get(), propIncrementalAdvanceCount.get(),
                propFullRebuildCount.get(), propCheckpointHits.get(),
                propHistoricalQueryCount.get(), propEventsExecutedCount.get(), propCacheInvalidations.get(),
                propVisualSyncCount.get(), propVisualSyncAttemptCount.get(), propVisualNoopCount.get(),
                propVisualPositionUpdateCount.get(), propVisualTransformUpdateCount.get(),
                propVisualItemContextUpdateCount.get(), propVisualResourceRebuildCount.get(),
                propVisualVisibilityChangeCount.get(), propVisualSyncNanos.get() / 1_000_000.0,
                displayEntityCreatedCount.get(), displayEntityDiscardedCount.get(), displayEntityReusedCount.get(),
                clipCacheHits.get(), clipCacheMisses.get(), clipCacheInvalidations.get(),
                poseCacheHits.get(), poseCacheMisses.get(), poseCacheInvalidations.get(),
                propCacheHits.get(), propCacheMisses.get());
    }
}
