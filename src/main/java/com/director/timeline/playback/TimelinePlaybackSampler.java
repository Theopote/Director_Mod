package com.director.timeline.playback;

import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.season.TimelineSeasonController;
import com.director.timeline.playback.time.TimelineWorldController;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.timeline.playback.block.TimelineClipBlockController;

import java.util.Objects;

/**
 * 以 {@link TimelineModel} 为唯一时钟的时间线采样入口（导出 / 离线抓帧 / 重同步）。
 * <p>
 * UI 帧循环仍由 {@link com.director.ui.timeline.playback.PlaybackOrchestrator} 协调。
 */
public final class TimelinePlaybackSampler {

    private TimelinePlaybackSampler() {
    }

    /**
     * 在指定时间点采样完整世界状态（环境/演员/方块片段，不含相机）。
     */
    public static void sampleWorldAt(float timeSeconds) {
        sampleWorldAt(timeSeconds, TimelineSamplingContext.PREVIEW);
    }

    public static void sampleWorldForExport(float timeSeconds) {
        sampleWorldAt(timeSeconds, TimelineSamplingContext.EXPORT);
    }

    public static void sampleWorldHeadless(float timeSeconds) {
        sampleWorldAt(timeSeconds, TimelineSamplingContext.HEADLESS);
    }

    public static void sampleWorldAt(float timeSeconds, TimelineSamplingContext context) {
        Objects.requireNonNull(context, "context");
        requireFiniteNonNegativeTime(timeSeconds, context);
        try (var ignored = TimelineSamplingContext.open(context)) {
            TimelineModel model = resolveModel();
            if (model == null) {
                if (context.isStrict()) {
                    throw new IllegalStateException(strictLabel(context) + "时间线已关闭或被卸载");
                }
                return;
            }
            TimelineSamplingPolicy policy = TimelineSamplingPolicy.forContext(context);
            HeadlessPlaybackState headlessState = context.mode() == TimelineSamplingContext.Mode.HEADLESS
                    ? HeadlessPlaybackState.captureAndSuspend(model) : null;
            try {
                // Authoritative clamp first — subsystems always see effectiveTime, never raw request.
                model.setCurrentTime(timeSeconds);
                driveFullWorldSample(model, model.getCurrentTime(), policy);
            } finally {
                if (headlessState != null) headlessState.restore(model);
            }
        }
    }

    /**
     * Bind {@link TimelineModel} to {@code requestedTimeSeconds} and return the clamped effective playhead.
     * Camera and world export sampling must both use this value (DIR-030-01).
     */
    public static float bindPlayheadOrThrow(float requestedTimeSeconds) {
        requireFiniteNonNegativeTime(requestedTimeSeconds, TimelineSamplingContext.current());
        TimelineModel model = resolveModel();
        if (model == null) {
            throw new IllegalStateException("时间线已关闭或被卸载");
        }
        model.setCurrentTime(requestedTimeSeconds);
        return model.getCurrentTime();
    }

    /**
     * Drive world subsystems at the already-bound playhead under the <em>current</em> sampling context.
     * Used by export frame preparation after {@link #bindPlayheadOrThrow} so camera/world share one clock
     * without opening a second EXPORT scope (DIR-030-01 / DIR-030-02).
     */
    public static void driveWorldAtBoundPlayhead() {
        TimelineModel model = resolveModel();
        if (model == null) {
            throw new IllegalStateException("时间线已关闭或被卸载");
        }
        TimelineSamplingContext context = TimelineSamplingContext.current();
        var observer = boundPlayheadDriveObserver;
        if (observer != null) {
            observer.accept(context, model.getCurrentTime());
        }
        driveFullWorldSample(model, model.getCurrentTime(), TimelineSamplingPolicy.forContext(context));
    }

    /** Test seam for DIR-031-02: observes the context/clock used by the production bound-drive path. */
    private static volatile java.util.function.BiConsumer<TimelineSamplingContext, Float> boundPlayheadDriveObserver;

    /** Install or clear the bound-drive observer (tests only; production leaves null). */
    public static void setBoundPlayheadDriveObserver(
            java.util.function.BiConsumer<TimelineSamplingContext, Float> observer) {
        boundPlayheadDriveObserver = observer;
    }

    private static void requireFiniteNonNegativeTime(float timeSeconds, TimelineSamplingContext context) {
        if (!Float.isFinite(timeSeconds) || timeSeconds < 0) {
            throw new IllegalArgumentException(timeLabel(context) + "时间无效");
        }
    }

    private static String timeLabel(TimelineSamplingContext context) {
        if (context == null) return "采样";
        return switch (context.mode()) {
            case PREVIEW -> "采样";
            case HEADLESS -> "无头采样";
            case EXPORT -> "导出";
        };
    }

    private static String strictLabel(TimelineSamplingContext context) {
        return context.mode() == TimelineSamplingContext.Mode.HEADLESS ? "无头" : "导出";
    }

    /**
     * Captures authoritative playhead + transport flags for HEADLESS queries.
     * Restores the clock only — continuous world state is left for the caller / next UI tick
     * (HEADLESS has no production callers today; see Phase 2.6.3 report).
     */
    static record HeadlessPlaybackState(double time, boolean playing, boolean scrubbing) {
        static HeadlessPlaybackState captureAndSuspend(TimelineModel model) {
            var state = new HeadlessPlaybackState(
                    model.getCurrentTimePrecise(), model.isPlaying(), model.isScrubbing());
            model.setPlaying(false);
            model.setScrubbing(false);
            return state;
        }

        void restore(TimelineModel model) {
            model.setCurrentTimePrecise(time);
            model.setScrubbing(scrubbing);
            model.setPlaying(playing);
        }
    }

    public static float resolveDuration(float fallbackSeconds) {
        TimelineModel model = resolveModel();
        if (model == null) {
            return fallbackSeconds;
        }
        float duration = model.getDuration();
        return duration > 0f ? duration : fallbackSeconds;
    }

    public static TimelineModel resolveModel() {
        var service = DirectorServices.get().containerTimeline();
        if (service == null) {
            return null;
        }
        return service.getTimelineModel();
    }

    /**
     * Production offline/export subsystem order (actors before lights; blocks last).
     * Shared by {@link #sampleWorldAt} and DIR-029 order probes — do not duplicate in tests.
     */
    static void driveFullWorldSample(TimelineModel model, float timeSeconds, TimelineSamplingPolicy policy) {
        policy.run("季节采样", timeSeconds, () -> {
            TimelineSeasonController.getInstance().onTimelineTick(timeSeconds);
            // DIR-042-05 / DIR-043-01: advance at most one budgeted virtual-ice tick before actors.
            // This is NOT season convergence — export still waits via SeasonWorldEffects.awaitTerrain().
            if (com.director.season.SeasonBackend.isVirtual()
                    && com.director.season.WaterFreezeManager.get().hasPendingWork()) {
                var client = net.minecraft.client.MinecraftClient.getInstance();
                if (client != null && client.world != null && client.gameRenderer != null) {
                    com.director.season.WaterFreezeManager.get().tick(
                            client.world, com.director.season.SeasonWorldEffects.cameraPosition(client));
                }
            }
        });
        policy.run("天气采样", timeSeconds, () -> TimelineWeatherController.getInstance().updateForPlayback(timeSeconds));
        policy.run("世界时间", timeSeconds, () -> TimelineWorldController.getInstance().update());
        policy.run("演员运行时", timeSeconds, () -> {
            com.director.actor.runtime.ActorRuntimeController.getInstance().update();
            // DIR-043-01: successful actor sample observes the ice version present at this clock.
            com.director.season.SeasonWorldEffects.markActorsSyncedToCurrentIce();
        });
        policy.run("WeatherRenderer", timeSeconds, () -> com.director.client.renderer.weather.WeatherRenderer.get().tick());
        policy.run("天气事件", timeSeconds, () -> TimelineWeatherController.getInstance().tickEvents(timeSeconds));
        policy.run("点光源", timeSeconds, () -> com.director.lighting.PointLightRuntime.update(model));
        policy.run("方块片段", timeSeconds, () -> TimelineClipBlockController.getInstance().update());
    }

}
