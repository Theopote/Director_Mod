package com.director.client.debug;

import com.director.actor.runtime.ActorPerformanceMetrics;
import com.director.client.camera.CameraDepthOfField;
import com.director.client.camera.CameraDepthOfFieldLifecycle;
import com.director.lighting.PointLightRuntime;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Default-off, fixed-capacity, zero-hotpath-allocation performance diagnostics for Director (Phase 2.10-G.0).
 * <p>
 * Guarantees:
 * <ul>
 *   <li>Disabled by default: callers check {@link #isEnabled()} before timing or updating counters.</li>
 *   <li>Fixed 120-frame primitive ring buffer; percentiles (P95/P99) are computed on demand when
 *       {@link #snapshot()} is requested, never sorted per frame.</li>
 *   <li>Never persisted, never triggers Dirty or Undo, never logs per frame, never conflates Java
 *       heap memory with GPU VRAM.</li>
 * </ul>
 */
public final class DirectorPerformanceDiagnostics {

    public static final int FRAME_HISTORY_CAPACITY = 120;

    private static final DirectorPerformanceDiagnostics INSTANCE = new DirectorPerformanceDiagnostics();

    public record Snapshot(
            boolean enabled,
            int sampleCount,
            double fps,
            double lastFrameMs,
            double avgFrameMs,
            double p95FrameMs,
            double p99FrameMs,
            int activeContainers,
            int sampledBlocks,
            int virtualBlocks,
            int activeActors,
            int activeLights,
            long particleRequested,
            long particleAccepted,
            long particleRejected,
            long effectExecutions,
            long effectBudgetFastSkips,
            int attachedLights,
            long actorPoseSamples,
            long actorPoseReuses,
            long lightTransformUpdates,
            long lightCacheRebuilds,
            long lightSpatialSamples,
            double containerSampleMs,
            double actorSampleMs,
            double lightSampleMs,
            double effectsMs,
            double cameraSampleMs,
            double uiMs,
            double exportCpuMs,
            double heapUsedMiB,
            double heapMaxMiB,
            CameraDepthOfFieldLifecycle.Stats dofStats,
            int trackCount,
            int clipCount,
            int containerPendingSections,
            int containerMaxPendingSections,
            long containerStaleDiscarded
    ) {}

    private volatile boolean enabled = false;

    // Fixed-capacity primitive ring buffer (only touched when enabled)
    private final long[] frameNanosRing = new long[FRAME_HISTORY_CAPACITY];
    private final long[] scratchSort = new long[FRAME_HISTORY_CAPACITY];
    private int ringCursor = 0;
    private int ringCount = 0;
    private long lastFrameTimestampNanos = 0L;
    private long lastFrameNanos = 0L;

    // Scene gauges
    private final AtomicInteger activeContainers = new AtomicInteger();
    private final AtomicInteger sampledBlocks = new AtomicInteger();
    private final AtomicInteger virtualBlocks = new AtomicInteger();

    // Particle budget counters (per-particle unit)
    private final AtomicLong particleRequested = new AtomicLong();
    private final AtomicLong particleAccepted = new AtomicLong();
    private final AtomicLong particleRejected = new AtomicLong();

    // Emitter-level effect execution & fast-skip counters (distinct unit from per-particle counters)
    private final AtomicLong effectExecutions = new AtomicLong();
    private final AtomicLong effectBudgetFastSkips = new AtomicLong();
    private final AtomicLong frameEffectsAccumNanos = new AtomicLong();

    // Actor-bound lighting & spatial light sampling counters (Phase 2.10-G.2)
    private final AtomicInteger attachedLights = new AtomicInteger();
    private final AtomicLong actorPoseSamples = new AtomicLong();
    private final AtomicLong actorPoseReuses = new AtomicLong();
    private final AtomicLong lightTransformUpdates = new AtomicLong();
    private final AtomicLong lightCacheRebuilds = new AtomicLong();
    private final AtomicLong lightSpatialSamples = new AtomicLong();

    // CPU section timings (nanoseconds, last recorded frame)
    private volatile long containerSampleNanos;
    private volatile long effectsNanos;
    private volatile long cameraSampleNanos;
    private volatile long uiNanos;
    private volatile long exportCpuNanos;

    private DirectorPerformanceDiagnostics() {}

    public static DirectorPerformanceDiagnostics get() {
        return INSTANCE;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public synchronized void setEnabled(boolean enable) {
        if (this.enabled == enable) {
            return;
        }
        this.enabled = enable;
        ActorPerformanceMetrics.get().setEnabled(enable);
        if (!enable) {
            lastFrameTimestampNanos = 0L;
        } else {
            resetLocked();
        }
    }

    /** Records a frame boundary using wall-clock interval since previous call. No-op when disabled. */
    public void onFrameEnd() {
        if (!enabled) {
            return;
        }
        long now = System.nanoTime();
        long prev = lastFrameTimestampNanos;
        lastFrameTimestampNanos = now;
        if (prev > 0L && now > prev) {
            effectsNanos = frameEffectsAccumNanos.getAndSet(0L);
            recordFrameNanos(now - prev);
        }
    }

    /** Records an explicit frame duration in nanoseconds (also used by unit tests). No-op when disabled. */
    public synchronized void recordFrameNanos(long nanos) {
        if (!enabled || nanos <= 0L) {
            return;
        }
        lastFrameNanos = nanos;
        frameNanosRing[ringCursor] = nanos;
        ringCursor = (ringCursor + 1) % FRAME_HISTORY_CAPACITY;
        if (ringCount < FRAME_HISTORY_CAPACITY) {
            ringCount++;
        }
    }

    public void recordParticleDecision(boolean accepted) {
        if (!enabled) {
            return;
        }
        particleRequested.incrementAndGet();
        if (accepted) {
            particleAccepted.incrementAndGet();
        } else {
            particleRejected.incrementAndGet();
        }
    }

    public void recordContainerStats(int containers, int blocks, int virtuals, long sampleNanos) {
        if (!enabled) {
            return;
        }
        activeContainers.set(Math.max(0, containers));
        sampledBlocks.set(Math.max(0, blocks));
        virtualBlocks.set(Math.max(0, virtuals));
        containerSampleNanos = Math.max(0L, sampleNanos);
    }

    public void recordEffectExecution(long nanos) {
        if (!enabled) {
            return;
        }
        effectExecutions.incrementAndGet();
        if (nanos > 0L) {
            frameEffectsAccumNanos.addAndGet(nanos);
        }
    }

    public void recordEffectBudgetFastSkip() {
        if (!enabled) {
            return;
        }
        effectBudgetFastSkips.incrementAndGet();
    }

    public void recordLightAttachmentStats(int attachedCount, int poseSamples, int poseReuses,
                                           int transformUpdates, boolean cacheRebuilt) {
        if (!enabled) {
            return;
        }
        attachedLights.set(Math.max(0, attachedCount));
        if (poseSamples > 0) actorPoseSamples.addAndGet(poseSamples);
        if (poseReuses > 0) actorPoseReuses.addAndGet(poseReuses);
        if (transformUpdates > 0) lightTransformUpdates.addAndGet(transformUpdates);
        if (cacheRebuilt) lightCacheRebuilds.incrementAndGet();
    }

    public void recordLightSpatialSample() {
        if (!enabled) {
            return;
        }
        lightSpatialSamples.incrementAndGet();
    }

    public void recordEffectsNanos(long nanos) {
        if (!enabled) return;
        effectsNanos = Math.max(0L, nanos);
    }

    public void recordCameraSampleNanos(long nanos) {
        if (!enabled) return;
        cameraSampleNanos = Math.max(0L, nanos);
    }

    public void recordUiNanos(long nanos) {
        if (!enabled) return;
        uiNanos = Math.max(0L, nanos);
    }

    public void recordExportCpuNanos(long nanos) {
        if (!enabled) return;
        exportCpuNanos = Math.max(0L, nanos);
    }

    public synchronized void reset() {
        resetLocked();
    }

    private void resetLocked() {
        ringCursor = 0;
        ringCount = 0;
        lastFrameTimestampNanos = 0L;
        lastFrameNanos = 0L;
        activeContainers.set(0);
        sampledBlocks.set(0);
        virtualBlocks.set(0);
        particleRequested.set(0);
        particleAccepted.set(0);
        particleRejected.set(0);
        effectExecutions.set(0);
        effectBudgetFastSkips.set(0);
        frameEffectsAccumNanos.set(0);
        attachedLights.set(0);
        actorPoseSamples.set(0);
        actorPoseReuses.set(0);
        lightTransformUpdates.set(0);
        lightCacheRebuilds.set(0);
        lightSpatialSamples.set(0);
        containerSampleNanos = 0L;
        effectsNanos = 0L;
        cameraSampleNanos = 0L;
        uiNanos = 0L;
        exportCpuNanos = 0L;
        ActorPerformanceMetrics.get().reset();
    }

    /** Computes an immutable diagnostic snapshot on demand (sorts only the fixed scratch buffer). */
    public synchronized Snapshot snapshot() {
        int n = ringCount;
        double avgMs = 0.0;
        double p95Ms = 0.0;
        double p99Ms = 0.0;
        double fps = 0.0;
        if (n > 0) {
            long sum = 0L;
            for (int i = 0; i < n; i++) {
                long v = frameNanosRing[i];
                scratchSort[i] = v;
                sum += v;
            }
            Arrays.sort(scratchSort, 0, n);
            double avgNanos = (double) sum / n;
            avgMs = avgNanos / 1_000_000.0;
            fps = avgNanos > 0.0 ? 1_000_000_000.0 / avgNanos : 0.0;
            p95Ms = scratchSort[Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1)] / 1_000_000.0;
            p99Ms = scratchSort[Math.min(n - 1, (int) Math.ceil(n * 0.99) - 1)] / 1_000_000.0;
        }

        Runtime rt = Runtime.getRuntime();
        double heapUsedMiB = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
        double heapMaxMiB = rt.maxMemory() / (1024.0 * 1024.0);

        var actorMetrics = ActorPerformanceMetrics.get();
        long actorFrames = actorMetrics.frameCount.get();
        double actorMs = actorFrames > 0
                ? (actorMetrics.frameTotalNanos.get() / 1_000_000.0) / actorFrames
                : 0.0;

        PointLightRuntime.Diagnostics lightDiag = PointLightRuntime.diagnostics();
        CameraDepthOfFieldLifecycle.Stats dofStats = CameraDepthOfField.diagnostics();

        int trackCount = 0;
        int clipCount = 0;
        try {
            if (com.director.core.DirectorServices.isInitialized()) {
                var model = com.director.timeline.playback.TimelinePlaybackSampler.resolveModel();
                if (model != null) {
                    var tracks = model.getTracks();
                    trackCount = tracks.size();
                    for (int i = 0; i < tracks.size(); i++) {
                        var tr = tracks.get(i);
                        if (tr != null) {
                            clipCount += tr.getClips().size();
                            clipCount += tr.getCameraPathClips().size();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // Diagnostics must never throw when headless or during project teardown.
        }

        int pendingSections = 0;
        int maxPendingSections = 0;
        long staleDiscarded = 0L;
        try {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            Object world = client != null ? client.world : null;
            var secDiag = com.director.core.animation.WholeContainerRenderSections.getInstance().diagnostics(world);
            pendingSections = secDiag.pendingCount();
            maxPendingSections = secDiag.maxPendingObserved();
            staleDiscarded = secDiag.staleResultsDiscarded();
        } catch (Throwable ignored) {
            // Diagnostics must never throw if render section coordinator is unavailable.
        }

        return new Snapshot(
                enabled,
                n,
                fps,
                lastFrameNanos / 1_000_000.0,
                avgMs,
                p95Ms,
                p99Ms,
                activeContainers.get(),
                sampledBlocks.get(),
                virtualBlocks.get(),
                actorMetrics.activeActorCount.get(),
                lightDiag.lights(),
                particleRequested.get(),
                particleAccepted.get(),
                particleRejected.get(),
                effectExecutions.get(),
                effectBudgetFastSkips.get(),
                attachedLights.get(),
                actorPoseSamples.get(),
                actorPoseReuses.get(),
                lightTransformUpdates.get(),
                lightCacheRebuilds.get(),
                lightSpatialSamples.get(),
                containerSampleNanos / 1_000_000.0,
                actorMs,
                lightDiag.sampleMillis(),
                effectsNanos / 1_000_000.0,
                cameraSampleNanos / 1_000_000.0,
                uiNanos / 1_000_000.0,
                exportCpuNanos / 1_000_000.0,
                heapUsedMiB,
                heapMaxMiB,
                dofStats,
                trackCount,
                clipCount,
                pendingSections,
                maxPendingSections,
                staleDiscarded
        );
    }
}
