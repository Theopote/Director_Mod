package com.director.ui.coordinator;

import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import net.minecraft.client.render.RenderTickCounter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bridges the Minecraft render loop to {@link PlaybackOrchestrator}.
 * <p>
 * Playback must advance in {@code GameRenderer.renderWorld} HEAD so the same frame's world
 * render samples the updated timeline. Delta comes from Yarn-mapped
 * {@link RenderTickCounter#getDynamicDeltaTicks()} (Loom remaps for production). When the
 * counter is unavailable, a monotonic nano-time fallback is used — never a fixed 1/60 s.
 * <p>
 * Preview catch-up debt is bounded: occasional hitches repay over subsequent frames; sustained
 * low FPS or long hangs discard excess wall time instead of accumulating unbounded debt.
 */
public final class UIPlaybackBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger(UIPlaybackBridge.class);

    /** Max timeline seconds applied to the orchestrator in one render frame. */
    private static final float MAX_STEP_SECONDS = 0.1f;
    /** Hard clamp on a single measured frame interval (hangs / breakpoints). */
    private static final float MAX_FRAME_SECONDS = 0.5f;
    /** Preview catch-up budget; excess wall time is dropped (export uses a fixed clock). */
    private static final float MAX_DEBT_SECONDS = 0.5f;
    /** Gaps at or above this reset mono baseline and clear debt (debugger / suspend). */
    private static final float SUSPEND_GAP_SECONDS = 1.0f;

    private float playbackDebtSeconds = 0f;
    private long monoBaselineNanos = Long.MIN_VALUE;
    private boolean catchUpDegraded;
    private int degradationLogBudget = 1;
    private long lastSyncedClockEpoch = Long.MIN_VALUE;
    private long lastSyncedPlaybackRevision = Long.MIN_VALUE;

    public enum DeltaStatus {
        /** Finite positive interval — advance normally. */
        OK,
        /** Legitimate zero — do not invent time. */
        ZERO,
        /** Negative / NaN / Inf — reject; may use mono fallback at call site. */
        INVALID,
        /** API missing — use mono fallback. */
        UNAVAILABLE
    }

    /** Resolved frame interval in seconds plus classification. */
    public record FrameDelta(float seconds, DeltaStatus status) {
        public static FrameDelta zero() {
            return new FrameDelta(0f, DeltaStatus.ZERO);
        }

        public static FrameDelta unavailable() {
            return new FrameDelta(0f, DeltaStatus.UNAVAILABLE);
        }

        public static FrameDelta invalid() {
            return new FrameDelta(0f, DeltaStatus.INVALID);
        }

        public static FrameDelta ok(float seconds) {
            return new FrameDelta(seconds, DeltaStatus.OK);
        }
    }

    /** Clears catch-up debt and resets the monotonic fallback baseline. */
    public void clearPlaybackDebt() {
        playbackDebtSeconds = 0f;
        catchUpDegraded = false;
        monoBaselineNanos = Long.MIN_VALUE;
        degradationLogBudget = 1;
        lastSyncedClockEpoch = Long.MIN_VALUE;
        lastSyncedPlaybackRevision = Long.MIN_VALUE;
    }

    public boolean isCatchUpDegraded() {
        return catchUpDegraded;
    }

    /** Test/observability: current unpaid catch-up seconds. */
    public float getPlaybackDebtSeconds() {
        return playbackDebtSeconds;
    }

    /**
     * Driven from {@code GameRenderer.renderWorld(HEAD)} with the live render tick counter.
     */
    public void tickFromRenderWorldHead(RenderTickCounter tickCounter) {
        if (VideoExportManager.getInstance().isExporting()) {
            clearPlaybackDebt();
            return;
        }

        try {
            FrameDelta resolved = resolveFrameDelta(tickCounter);
            float frameDelta = secondsForPreview(resolved);
            drivePreviewFrame(frameDelta, resolved.status() == DeltaStatus.ZERO);
        } catch (RuntimeException e) {
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[UIPlaybackBridge] 播放 tick 异常", e);
            }
        }
    }

    /**
     * Production-equivalent debt path with an injected frame interval (unit tests).
     * Does not invent time for zero; still runs lifecycle ticks at 0 delta.
     */
    public void tickPreviewFrameSeconds(float frameDeltaSeconds) {
        if (VideoExportManager.getInstance().isExporting()) {
            clearPlaybackDebt();
            return;
        }
        float frameDelta = frameDeltaSeconds;
        DeltaStatus status = DeltaStatus.OK;
        if (!Float.isFinite(frameDelta) || frameDelta < 0f) {
            frameDelta = 0f;
            status = DeltaStatus.INVALID;
        } else if (frameDelta == 0f) {
            status = DeltaStatus.ZERO;
        }
        // Keep raw magnitude so suspend-gap detection sees hangs before MAX_FRAME clamp.
        drivePreviewFrame(frameDelta, status == DeltaStatus.ZERO);
    }

    /**
     * Legacy entry that bypasses debt accounting. Prefer {@link #tickFromRenderWorldHead} or
     * {@link #tickPreviewFrameSeconds}. Kept for Facade compatibility; must not be the preview
     * render-loop driver.
     */
    public void tick(float deltaSeconds) {
        try {
            float clamped = !Float.isFinite(deltaSeconds) || deltaSeconds < 0f
                    ? 0f
                    : Math.min(deltaSeconds, MAX_FRAME_SECONDS);
            PlaybackOrchestrator.get().tick(clamped);
        } catch (RuntimeException e) {
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[UIPlaybackBridge] 播放 tick 异常", e);
            }
        }
    }

    private void drivePreviewFrame(float frameDelta, boolean zeroInterval) {
        TimelineModel model = PlaybackOrchestrator.get().getBoundModel();
        if (model == null) {
            clearPlaybackDebt();
            return;
        }

        // Seek / speed / pause-resume / range changes must drop stale debt before this frame accrues.
        syncDebtLifecycle(model);

        if (!model.isPlaying()) {
            playbackDebtSeconds = 0f;
            catchUpDegraded = false;
            monoBaselineNanos = Long.MIN_VALUE;
            PlaybackOrchestrator.get().tick(0f);
            return;
        }

        if (zeroInterval) {
            // Legitimate stall: refresh static preview / lifecycle, no discrete time advance.
            PlaybackOrchestrator.get().tick(0f);
            return;
        }

        if (frameDelta >= SUSPEND_GAP_SECONDS) {
            // Long hang / debugger: do not repay suspended wall time via debt.
            playbackDebtSeconds = 0f;
            catchUpDegraded = false;
            float hangStep = Math.min(frameDelta, MAX_STEP_SECONDS);
            PlaybackOrchestrator.get().tick(hangStep);
            return;
        }

        if (frameDelta > MAX_FRAME_SECONDS) {
            frameDelta = MAX_FRAME_SECONDS;
        }

        if (!Float.isFinite(playbackDebtSeconds) || playbackDebtSeconds < 0f) {
            playbackDebtSeconds = 0f;
        }

        float projected = playbackDebtSeconds + frameDelta;
        if (projected > MAX_DEBT_SECONDS) {
            float dropped = projected - MAX_DEBT_SECONDS;
            playbackDebtSeconds = MAX_DEBT_SECONDS;
            markCatchUpDegraded(dropped);
        } else {
            playbackDebtSeconds = projected;
        }

        float step = Math.min(playbackDebtSeconds, MAX_STEP_SECONDS);
        playbackDebtSeconds -= step;
        if (step > 0f) {
            PlaybackOrchestrator.get().tick(step);
        } else {
            PlaybackOrchestrator.get().tick(0f);
        }
    }

    private void syncDebtLifecycle(TimelineModel model) {
        long epoch = model.getPlaybackClockEpoch();
        long revision = model.getPlaybackStateRevision();
        if (epoch != lastSyncedClockEpoch || revision != lastSyncedPlaybackRevision) {
            playbackDebtSeconds = 0f;
            catchUpDegraded = false;
            monoBaselineNanos = Long.MIN_VALUE;
            lastSyncedClockEpoch = epoch;
            lastSyncedPlaybackRevision = revision;
        }
    }

    private void markCatchUpDegraded(float droppedSeconds) {
        catchUpDegraded = true;
        if (degradationLogBudget > 0) {
            degradationLogBudget--;
            LOGGER.warn(
                    "[UIPlaybackBridge] preview catch-up budget exceeded; dropping ~{}s wall time "
                            + "(debt capped at {}s). Continuous sampling slows; discrete events in "
                            + "dropped time are not synthesized. Export uses a fixed frame clock.",
                    droppedSeconds, MAX_DEBT_SECONDS);
        }
    }

    private float secondsForPreview(FrameDelta resolved) {
        // Do not clamp to MAX_FRAME here — drivePreviewFrame needs raw gaps for suspend detection.
        return switch (resolved.status()) {
            case OK -> resolved.seconds();
            case ZERO -> 0f;
            case INVALID, UNAVAILABLE -> readMonotonicDeltaSeconds();
        };
    }

    /**
     * Direct Yarn API — Loom remaps for production. Never uses fixed 1/60 as a nominal source.
     */
    public static FrameDelta resolveFrameDelta(RenderTickCounter tickCounter) {
        if (tickCounter == null) {
            return FrameDelta.unavailable();
        }
        float ticks = tickCounter.getDynamicDeltaTicks();
        if (!Float.isFinite(ticks)) {
            ticks = tickCounter.getFixedDeltaTicks();
        }
        if (!Float.isFinite(ticks)) {
            return FrameDelta.invalid();
        }
        if (ticks < 0f) {
            return FrameDelta.invalid();
        }
        if (ticks == 0f) {
            return FrameDelta.zero();
        }
        float seconds = ticks / 20f;
        if (!Float.isFinite(seconds) || seconds < 0f) {
            return FrameDelta.invalid();
        }
        if (seconds == 0f) {
            return FrameDelta.zero();
        }
        return FrameDelta.ok(seconds);
    }

    /**
     * Float view of {@link #resolveFrameDelta(RenderTickCounter)}. Zero stays zero;
     * unavailable/invalid return 0 (callers that need fallback should use the bridge tick path).
     */
    public static float resolveFrameDeltaSeconds(RenderTickCounter tickCounter) {
        FrameDelta delta = resolveFrameDelta(tickCounter);
        return delta.status() == DeltaStatus.OK ? delta.seconds() : 0f;
    }

    private float readMonotonicDeltaSeconds() {
        long now = System.nanoTime();
        if (monoBaselineNanos == Long.MIN_VALUE) {
            monoBaselineNanos = now;
            return 0f;
        }
        double seconds = (now - monoBaselineNanos) / 1_000_000_000.0;
        monoBaselineNanos = now;
        if (!Double.isFinite(seconds) || seconds < 0.0) {
            return 0f;
        }
        // Preserve large gaps so drivePreviewFrame can classify suspend vs hitch.
        return (float) seconds;
    }
}
