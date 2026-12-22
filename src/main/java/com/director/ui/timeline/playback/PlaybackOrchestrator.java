package com.director.ui.timeline.playback;

import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import java.util.ArrayList;
import java.util.List;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.PlaybackSubsystemTrace;
import com.director.timeline.playback.TimelinePlaybackSampler;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.camera.TimelineCameraController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PlaybackOrchestrator
 * <p>
 * Single playback driver for preview. Time advances via
 * {@link com.director.ui.coordinator.UIPlaybackBridge#tickFromRenderWorldHead} from
 * {@code GameRenderer.renderWorld} HEAD (not from ImGui / UIManager wall-clock).
 * {@link TimelineModel} remains the sole timeline authority
 * (playing / currentTime / speed / loop / scrubbing).
 *
 * <p>Design goals:
 * <ul>
 *   <li>TimelinePanel is an editor view only — not a system driver</li>
 *   <li>Playback stays consistent when the panel is hidden or unfocused</li>
 *   <li>Facade mutates TimelineModel playback state</li>
 *   <li>Orchestrator turns model state into world presentation</li>
 *   <li>Offline export uses a fixed frame clock and must not go through preview debt</li>
 * </ul>
 *
 * @author Director Team
 * @version 1.3 - clock epoch debt clear, double playhead, end-boundary hardening
 */
public final class PlaybackOrchestrator {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlaybackOrchestrator.class);
    private static final PlaybackOrchestrator INSTANCE = new PlaybackOrchestrator();

    public static PlaybackOrchestrator get() {
        return INSTANCE;
    }

    private TimelineModel model;
    private boolean lastPlaying = false;
    /** Tracks {@link TimelineModel#getPlaybackStateRevision()} across ticks. */
    private long lastPlaybackStateRevision = Long.MIN_VALUE;
    /** Tracks {@link TimelineModel#getPlaybackClockEpoch()} (seek / speed / range / scrub). */
    private long lastPlaybackClockEpoch = Long.MIN_VALUE;
    /** DIR-070-F02: Tracks last successfully synchronized environment state (Season + Weather). */
    private boolean envSynced = false;
    private boolean envDirty = true;
    private int lastEnvTimeBits = 0;
    private long lastEnvClockEpoch = Long.MIN_VALUE;
    private long lastEnvProjectRevision = Long.MIN_VALUE;
    private long lastEnvWorldSessionGen = Long.MIN_VALUE;
    private final TimelineModel.ModelChangeListener envModelChangeListener = changeType -> {
        // DIR-072-04: Unrelated marker edits do not affect Season or Weather sampling.
        if ("marker_added".equals(changeType) || "marker_removed".equals(changeType)) {
            return;
        }
        envDirty = true;
    };
    private Runnable playbackDebtClear = () -> {};

    private static final float MAX_DELTA_SECONDS = 0.1f;
    /** Below this length, loop is treated as stop-at-end to avoid unbounded wrap storms. */
    private static final float MIN_LOOP_LENGTH_SECONDS = 1e-3f;
    /** Cap full-cycle event windows emitted in a single tick. */
    private static final int MAX_LOOP_WRAPS_PER_TICK = 64;
    /**
     * Inclusive Out / loop detection epsilon so float-authored times stored in double still
     * cross rangeEnd (e.g. 1.9f + 0.1f).
     */
    private static final double END_EPSILON = 1e-5;

    private PlaybackOrchestrator() {}

    /** Wired by UIManager so pause/bind/export clear UIPlaybackBridge debt without a second clock. */
    public void setPlaybackDebtClear(Runnable clear) {
        playbackDebtClear = clear != null ? clear : () -> {};
    }

    private void clearPlaybackDebt() {
        playbackDebtClear.run();
    }

    /**
     * Bind TimelineModel (typically from TimelinePanel). Safe to re-bind on world switch.
     */
    public void bindModel(TimelineModel model) {
        if (this.model == model) {
            return;
        }
        if (this.model != null) {
            this.model.removeModelChangeListener(envModelChangeListener);
        }
        this.model = model;
        if (this.model != null) {
            this.model.addModelChangeListener(envModelChangeListener);
        }
        onModelBound(model);
    }

    private void onModelBound(TimelineModel model) {
        if (model != null && model.isPlaying()) {
            model.setPlaying(false);
        }
        TimelineAudioController.getInstance().setTimelineModel(model);
        lastPlaying = false;
        lastPlaybackStateRevision = model != null ? model.getPlaybackStateRevision() : Long.MIN_VALUE;
        lastPlaybackClockEpoch = model != null ? model.getPlaybackClockEpoch() : Long.MIN_VALUE;
        invalidateEnvironmentSync();
        clearPlaybackDebt();
    }

    /** Marks environment sync dirty so the next preview tick re-evaluates Season and Weather. */
    public void invalidateEnvironmentSync() {
        envSynced = false;
        envDirty = true;
    }

    public TimelineModel getBoundModel() {
        return model;
    }

    /**
     * Per-frame update. {@code deltaSeconds} is already debt-gated by UIPlaybackBridge for preview.
     */
    public void tick(float deltaSeconds) {
        tick(deltaSeconds, true);
    }

    /** A recorded take stops at the out point, without changing the saved loop setting. */
    public void tickTake(float deltaSeconds) {
        tick(deltaSeconds, false);
    }

    private void tick(float deltaSeconds, boolean allowLoop) {
        if (VideoExportManager.getInstance().isExporting()
                || !TimelineSamplingContext.current().isPreview()
                || com.director.persistence.ProjectWorldHandoffCoordinator.isPlaybackOrExportBlocked()) {
            if (model != null && model.isPlaying()
                    && com.director.persistence.ProjectWorldHandoffCoordinator.isPlaybackOrExportBlocked()) {
                model.setPlaying(false);
            }
            return;
        }
        if (model == null) {
            return;
        }

        if (!Float.isFinite(deltaSeconds) || deltaSeconds < 0f) {
            deltaSeconds = 0f;
        } else if (deltaSeconds > MAX_DELTA_SECONDS) {
            deltaSeconds = MAX_DELTA_SECONDS;
        }

        long playbackRevision = model.getPlaybackStateRevision();
        if (playbackRevision != lastPlaybackStateRevision) {
            clearPlaybackDebt();
            lastPlaybackStateRevision = playbackRevision;
        }
        long clockEpoch = model.getPlaybackClockEpoch();
        if (clockEpoch != lastPlaybackClockEpoch) {
            clearPlaybackDebt();
            lastPlaybackClockEpoch = clockEpoch;
        }

        boolean playing = model.isPlaying();
        if (playing && !lastPlaying) {
            onPlay();
        } else if (!playing && lastPlaying) {
            onPause();
        }
        lastPlaying = playing;

        List<PlaybackWindow> actorEvents = playing ? advanceTime(deltaSeconds, allowLoop) : List.of();
        driveSubsystems(deltaSeconds, actorEvents);
    }

    private void onPlay() {
        clearPlaybackDebt();
        runSubsystem("audio playback start", () -> TimelineAudioController.getInstance().update());
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[PlaybackOrchestrator] 播放开始");
        }
    }

    private void onPause() {
        clearPlaybackDebt();
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[PlaybackOrchestrator] 播放暂停");
        }
    }

    private List<PlaybackWindow> advanceTime(float deltaSeconds, boolean allowLoop) {
        List<PlaybackWindow> actorEvents = new ArrayList<>();
        float speed = model.getPlaybackSpeed();
        if (!Float.isFinite(speed) || speed <= 0f) {
            speed = 1f;
        }
        double previousTime = model.getCurrentTimePrecise();
        if (!Double.isFinite(previousTime) || previousTime < 0.0) {
            model.setCurrentTimePrecise(0.0);
            previousTime = model.getCurrentTimePrecise();
        }
        float rangeStart = model.getPlaybackRangeStart();
        float rangeEnd = model.getPlaybackRangeEnd();
        float loopLength = rangeEnd - rangeStart;
        boolean canLoop = allowLoop && model.isLoopEnabled()
                && Float.isFinite(loopLength) && loopLength >= MIN_LOOP_LENGTH_SECONDS;

        // Degenerate / zero-length range: never remain in continuous play.
        if (!(Float.isFinite(loopLength)) || loopLength < MIN_LOOP_LENGTH_SECONDS) {
            double land = Float.isFinite(rangeEnd) ? rangeEnd : previousTime;
            model.advancePlaybackTimePrecise(land);
            model.setPlaying(false);
            clearPlaybackDebt();
            sampleEnvironment((float) land);
            return actorEvents;
        }

        // Outside-range playhead: Seek this frame only; resume normal advancement next tick.
        if (previousTime < rangeStart || previousTime > rangeEnd) {
            float seekTarget = previousTime < rangeStart ? rangeStart : rangeEnd;
            model.setCurrentTime(seekTarget);
            sampleEnvironment(seekTarget);
            return actorEvents;
        }

        double newTime = previousTime + (double) deltaSeconds * (double) speed;
        if (!Double.isFinite(newTime)) {
            newTime = previousTime;
        }
        if (newTime < rangeStart) {
            model.setCurrentTime(rangeStart);
            sampleEnvironment(rangeStart);
            return actorEvents;
        }

        // Inclusive Out: landing on / stuck at rangeEnd must stop or loop this frame.
        // Also stop when already at Out with zero delta / float stall while non-looping.
        boolean crossedEnd = newTime + END_EPSILON >= rangeEnd && previousTime < rangeEnd - END_EPSILON * 0.5;
        boolean pastEnd = newTime > rangeEnd + END_EPSILON;
        boolean stuckAtEnd = !canLoop && previousTime + END_EPSILON >= rangeEnd;
        boolean reachedEnd = crossedEnd || pastEnd || stuckAtEnd;
        boolean wrapped = reachedEnd && canLoop;

        if (reachedEnd) {
            if (canLoop) {
                var audio = TimelineAudioController.getInstance();
                if (previousTime < rangeEnd) {
                    audio.playWindow((float) previousTime, rangeEnd, false);
                    actorEvents.add(new PlaybackWindow((float) previousTime, rangeEnd, false));
                }
                double remaining = Math.max(0.0, newTime - rangeEnd);
                int wraps = 0;
                while (remaining >= loopLength && wraps < MAX_LOOP_WRAPS_PER_TICK) {
                    audio.playWindow(rangeStart, rangeEnd, true);
                    actorEvents.add(new PlaybackWindow(rangeStart, rangeEnd, true));
                    remaining -= loopLength;
                    wraps++;
                }
                if (remaining >= loopLength) {
                    double skipped = remaining;
                    remaining = remaining % loopLength;
                    LOGGER.warn(
                            "[PlaybackOrchestrator] loop wrap budget exceeded (max {}); "
                                    + "degrading: stop playback after snapping (skipped ~{}s of cycles)",
                            MAX_LOOP_WRAPS_PER_TICK, skipped);
                    newTime = rangeStart + remaining;
                    emitLoopHeadWindow(audio, actorEvents, rangeStart, (float) newTime);
                    model.advancePlaybackTimePrecise(newTime);
                    model.setPlaying(false);
                    clearPlaybackDebt();
                    sampleEnvironment((float) newTime);
                    return actorEvents;
                }
                newTime = rangeStart + remaining;
                emitLoopHeadWindow(audio, actorEvents, rangeStart, (float) newTime);
                if (LOGGER.isTraceEnabled()) {
                    LOGGER.trace("[PlaybackOrchestrator] 播放循环，回到开始 (时间: {}s)", newTime);
                }
            } else {
                newTime = rangeEnd;
                if (previousTime < rangeEnd) {
                    TimelineAudioController.getInstance()
                            .playWindow((float) previousTime, (float) newTime, false);
                    actorEvents.add(new PlaybackWindow((float) previousTime, (float) newTime, false));
                }
                model.advancePlaybackTimePrecise(newTime);
                model.setPlaying(false);
                clearPlaybackDebt();
                sampleEnvironment((float) newTime);
                return actorEvents;
            }
        }

        if (!wrapped && newTime >= previousTime && model.isPlaying()) {
            TimelineAudioController.getInstance()
                    .playWindow((float) previousTime, (float) newTime, false);
        }
        if (!wrapped && newTime > previousTime) {
            actorEvents.add(new PlaybackWindow((float) previousTime, (float) newTime, false));
        }
        model.advancePlaybackTimePrecise(newTime);
        sampleEnvironment((float) newTime);
        return actorEvents;
    }

    private static void emitLoopHeadWindow(
            TimelineAudioController audio,
            List<PlaybackWindow> actorEvents,
            float rangeStart,
            float newTime) {
        if (newTime > rangeStart) {
            audio.playWindow(rangeStart, newTime, true);
            actorEvents.add(new PlaybackWindow(rangeStart, newTime, true));
        } else {
            audio.playWindow(rangeStart, rangeStart, true);
            actorEvents.add(new PlaybackWindow(rangeStart, rangeStart, true));
        }
    }

    private void sampleEnvironment(float sampledTime) {
        // DIR-070-F02: Only mark synced when both Season and Weather succeed cleanly.
        boolean seasonOk = runSubsystemChecked("季节采样", () -> com.director.timeline.playback.season.TimelineSeasonController
                .getInstance().onTimelineTick(sampledTime));
        boolean weatherOk = runSubsystemChecked("天气采样", () -> com.director.timeline.playback.weather.TimelineWeatherController
                .getInstance().updateForPlayback(sampledTime));
        if (seasonOk && weatherOk && model != null) {
            lastEnvTimeBits = Float.floatToIntBits(sampledTime);
            lastEnvClockEpoch = model.getPlaybackClockEpoch();
            lastEnvProjectRevision = model.getProjectRevision();
            lastEnvWorldSessionGen = com.director.client.WorldPlaySession.currentGeneration();
            envSynced = true;
            envDirty = false;
        } else {
            envSynced = false;
        }
    }

    /**
     * DIR-070-F02: Synchronize Season and Weather to {@code model.getCurrentTime()} whenever
     * playhead, clock epoch, project revision, world session, or track content changed — including
     * paused Stop / GoToStart / GoToEnd / Seek / keyframe edit / export restore. Stationary paused
     * frames return in O(1) without redundant sampling or world rerenders.
     */
    private void syncEnvironmentIfNeeded() {
        if (model == null) {
            return;
        }
        float effectiveTime = model.getCurrentTime();
        int timeBits = Float.floatToIntBits(effectiveTime);
        long clockEpoch = model.getPlaybackClockEpoch();
        long projectRev = model.getProjectRevision();
        long worldGen = com.director.client.WorldPlaySession.currentGeneration();
        if (envSynced && !envDirty
                && timeBits == lastEnvTimeBits
                && clockEpoch == lastEnvClockEpoch
                && projectRev == lastEnvProjectRevision
                && worldGen == lastEnvWorldSessionGen) {
            return;
        }
        sampleEnvironment(effectiveTime);
    }

    /** Stops preview advancement and clears lifecycle/audio cursors before an export owns the timeline. */
    public void onExportStarted() {
        lastPlaying = false;
        invalidateEnvironmentSync();
        clearPlaybackDebt();
        TimelineAudioController.getInstance().reset();
    }

    /** Forces the next preview tick to rebuild playback lifecycle state from the restored model. */
    public void onExportFinished() {
        lastPlaying = false;
        invalidateEnvironmentSync();
        clearPlaybackDebt();
        TimelineAudioController.getInstance().reset();
    }

    public void sampleAt(float timeSeconds) {
        sampleAt(timeSeconds, TimelineSamplingContext.PREVIEW);
    }

    public void sampleAt(float timeSeconds, TimelineSamplingContext context) {
        TimelinePlaybackSampler.sampleWorldAt(timeSeconds, context);
    }

    public void sampleForExport(float timeSeconds) {
        sampleAt(timeSeconds, TimelineSamplingContext.EXPORT);
    }

    public void sampleHeadless(float timeSeconds) {
        sampleAt(timeSeconds, TimelineSamplingContext.HEADLESS);
    }

    private void driveSubsystems(float deltaSeconds, List<PlaybackWindow> actorEvents) {
        runSubsystem("TimelineClipBlockController", () -> {
            var clipController = com.director.timeline.playback.block.TimelineClipBlockController.getInstance();
            if (clipController.needsClipBlockUpdate(model)) {
                clipController.update(actorEvents);
            }
        });
        runSubsystem("TimelineCameraController", () ->
                TimelineCameraController.getInstance().updateOwnerAndSample());
        runSubsystem("TimelineWorldController", () ->
                com.director.timeline.playback.time.TimelineWorldController.getInstance().update());
        runSubsystem("TimelineAudioController", () ->
                com.director.ui.timeline.playback.TimelineAudioController.getInstance().update());
        runSubsystem("ActorRuntimeController", () ->
                com.director.actor.runtime.ActorRuntimeController.getInstance().update(actorEvents));
        runSubsystem("PointLightRuntime", () ->
                com.director.lighting.PointLightRuntime.update(
                        com.director.timeline.playback.TimelinePlaybackSampler.resolveModel()));
        runSubsystem("WeatherRenderer", () ->
                com.director.client.renderer.weather.WeatherRenderer.get().tick());

        // DIR-070-F02 / DIR-070-F04: Ensure Season & Weather match authoritative model time
        // before WeatherEventController.tickEvents runs (no-op on stationary paused frames).
        syncEnvironmentIfNeeded();

        float currentTime = model.getCurrentTime();
        runSubsystem("TimelineWeatherController.tickEvents", () ->
                com.director.timeline.playback.weather.TimelineWeatherController.getInstance()
                        .tickEvents(currentTime));
    }

    private void runSubsystem(String name, Runnable action) {
        runSubsystemChecked(name, action);
    }

    private boolean runSubsystemChecked(String name, Runnable action) {
        PlaybackSubsystemTrace.record(name);
        try {
            action.run();
            return true;
        } catch (RuntimeException e) {
            LOGGER.warn("[PlaybackOrchestrator] {} 失败", name, e);
            return false;
        }
    }
}
