package com.director.ui.timeline.playback;

import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import java.util.ArrayList;
import java.util.List;
import com.director.export.video.VideoExportManager;
import net.minecraft.client.MinecraftClient;
import com.director.ui.coordinator.UIPlaybackBridge;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.TimelinePlaybackSampler;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.camera.TimelineCameraController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PlaybackOrchestrator
 * <p>
 * ✅ 单一播放驱动入口（替代 TimelinePanel 内的 updatePlayback + 一堆 Controller.tick）
 * ✅ 每帧由 UIManager 调用 tick(deltaSeconds)
 * ✅ TimelineModel 作为单一真相源（playing/currentTime/speed/loop/scrubbing）
 *
 * <p>设计目标：
 * <ul>
 *   <li>TimelinePanel 只做"编辑器视图"，不做系统驱动</li>
 *   <li>播放系统在任何情况下（面板隐藏/失焦）都保持一致</li>
 *   <li>Facade 负责改 TimelineModel 的播放状态</li>
 *   <li>Orchestrator 负责"把 TimelineModel 的状态变成世界表现"</li>
 * </ul>
 * 
 * @author Director Team
 * @version 1.2 - 生命周期钩子、模型绑定优化、Facade 闭环对齐
 */
public final class PlaybackOrchestrator {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlaybackOrchestrator.class);
    private static final PlaybackOrchestrator INSTANCE = new PlaybackOrchestrator();

    public static PlaybackOrchestrator get() {
        return INSTANCE;
    }

    private TimelineModel model;
    private boolean lastPlaying = false; // 用于检测播放状态变化

    // 防止长时间卡顿后的巨大跳跃
    private static final float MAX_DELTA_SECONDS = 0.1f; // 100ms
    /** Below this length, loop is treated as stop-at-end to avoid unbounded wrap storms. */
    private static final float MIN_LOOP_LENGTH_SECONDS = 1e-3f;
    /** Cap full-cycle event windows emitted in a single tick (excess folds into the head window). */
    private static final int MAX_LOOP_WRAPS_PER_TICK = 64;

    private PlaybackOrchestrator() {}

    /**
     * 绑定 TimelineModel（通常来自 TimelinePanel）
     * 可重复绑定（例如世界切换/重建模型）
     * 
     * <p>v1.2 改进：避免重复绑定相同模型，只在生命周期节点绑定
     */
    public void bindModel(TimelineModel model) {
        if (this.model == model) {
            return; // 避免重复绑定
        }
        this.model = model;
        onModelBound(model);
    }
    
    /**
     * 模型绑定后的初始化（v1.2 新增）
     */
    private void onModelBound(TimelineModel model) {
        // 初始化播放状态（必要时）
        if (model != null && model.isPlaying()) {
            model.setPlaying(false); // 确保初始状态为暂停
        }
        TimelineAudioController.getInstance().setTimelineModel(model);
        lastPlaying = false; // 重置状态追踪
    }

    public TimelineModel getBoundModel() {
        return model;
    }

    /**
     * 每帧更新（由 UIManager 驱动）
     * @param deltaSeconds UI帧间隔秒数（建议已做clamp）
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
                || !TimelineSamplingContext.current().isPreview()) {
            return;
        }
        if (model == null) {
            return;
        }

        // Clamp delta；NaN/Infinity 必须显式拒绝（比较运算符无法过滤 NaN）
        if (!Float.isFinite(deltaSeconds) || deltaSeconds < 0f) {
            deltaSeconds = 0f;
        } else if (deltaSeconds > MAX_DELTA_SECONDS) {
            deltaSeconds = MAX_DELTA_SECONDS;
        }

        // ⭐ v1.2 改进：检测播放状态变化并触发生命周期钩子
        boolean playing = model.isPlaying();
        if (playing && !lastPlaying) {
            onPlay();
        } else if (!playing && lastPlaying) {
            onPause();
        }
        lastPlaying = playing;

        // 1) 驱动"播放时间推进"（只有 playing 时推进）
        List<PlaybackWindow> actorEvents = playing ? advanceTime(deltaSeconds, allowLoop) : List.of();

        // 2) 驱动"子系统更新"（每帧都跑：内部可根据 scrubbing/playing 自行决定行为）
        driveSubsystems(deltaSeconds, actorEvents);
    }
    
    /**
     * 播放生命周期钩子：开始播放（v1.2 新增）
     * 从 paused → playing 时调用
     */
    private void onPlay() {
        runSubsystem("audio playback start", () -> TimelineAudioController.getInstance().update());
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[PlaybackOrchestrator] 播放开始");
        }
    }
    
    /**
     * 播放生命周期钩子：暂停播放（v1.2 新增）
     * 从 playing → paused 时调用
     */
    private void onPause() {
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[PlaybackOrchestrator] 播放暂停");
        }
    }
    
    /**
     * 播放生命周期钩子：停止播放（v1.2 新增）
     * playing → stopped（time reset / end）时调用
     */
    private void onStop() {
        runSubsystem("onStop", () -> TimelineCameraController.getInstance().onPlaybackStopped());
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[PlaybackOrchestrator] 播放停止");
        }
    }

    private List<PlaybackWindow> advanceTime(float deltaSeconds, boolean allowLoop) {
        List<PlaybackWindow> actorEvents = new ArrayList<>();
        float speed = model.getPlaybackSpeed();
        if (!Float.isFinite(speed) || speed <= 0f) {
            speed = 1f;
        }
        float previousTime = model.getCurrentTime();
        if (!Float.isFinite(previousTime) || previousTime < 0f) {
            model.setCurrentTime(0f);
            previousTime = model.getCurrentTime();
        }
        float newTime = previousTime + deltaSeconds * speed;
        if (!Float.isFinite(newTime)) {
            newTime = previousTime;
        }
        float rangeStart = model.getPlaybackRangeStart();
        float rangeEnd = model.getPlaybackRangeEnd();

        if (newTime < rangeStart) {
            newTime = rangeStart;
        }

        float loopLength = rangeEnd - rangeStart;
        boolean canLoop = allowLoop && model.isLoopEnabled()
                && Float.isFinite(loopLength) && loopLength >= MIN_LOOP_LENGTH_SECONDS;
        // Inclusive Out: landing exactly on rangeEnd must stop/loop this frame (not wait for the next tick).
        boolean reachedEnd = newTime >= rangeEnd && previousTime < rangeEnd
                || newTime > rangeEnd;
        boolean wrapped = reachedEnd && canLoop;
        // 处理超界：loop or stop
        if (reachedEnd) {
            if (canLoop) {
                var audio = TimelineAudioController.getInstance();
                if (previousTime < rangeEnd) {
                    audio.playWindow(previousTime, rangeEnd, false);
                    actorEvents.add(new PlaybackWindow(previousTime, rangeEnd, false));
                }
                float remaining = Math.max(0f, newTime - rangeEnd);
                int wraps = 0;
                while (remaining > loopLength && wraps < MAX_LOOP_WRAPS_PER_TICK) {
                    audio.playWindow(rangeStart, rangeEnd, true);
                    actorEvents.add(new PlaybackWindow(rangeStart, rangeEnd, true));
                    remaining -= loopLength;
                    wraps++;
                }
                if (remaining > loopLength) {
                    // Fold excess cycles without allocating unbounded event windows.
                    remaining = remaining % loopLength;
                }
                newTime = rangeStart + remaining;
                audio.playWindow(rangeStart, newTime, true);
                actorEvents.add(new PlaybackWindow(rangeStart, newTime, true));
                if (LOGGER.isTraceEnabled()) {
                    LOGGER.trace("[PlaybackOrchestrator] 播放循环，回到开始 (时间: {}s)", newTime);
                }
            } else {
                // Advance to the final time before stopping so camera static preview uses rangeEnd.
                newTime = rangeEnd;
                if (previousTime < rangeEnd) {
                    TimelineAudioController.getInstance().playWindow(previousTime, newTime, false);
                    actorEvents.add(new PlaybackWindow(previousTime, newTime, false));
                }
                model.advancePlaybackTime(newTime);
                model.setPlaying(false);
                // setPlaying(false) already notifies TimelineCameraController.stopPlayback();
                // do not call onStop() again (duplicate stop + stale-time risk).

                if (LOGGER.isTraceEnabled()) {
                    LOGGER.trace("[PlaybackOrchestrator] 播放结束，停在终点 (时间: {}s)", newTime);
                }
                float sampledTime = newTime;
                runSubsystem("季节采样", () -> com.director.timeline.playback.season.TimelineSeasonController
                        .getInstance().onTimelineTick(sampledTime));
                runSubsystem("天气采样", () -> com.director.timeline.playback.weather.TimelineWeatherController
                        .getInstance().updateForPlayback(sampledTime));
                return actorEvents;
            }
        }

        if (!wrapped && newTime >= previousTime && model.isPlaying())
            TimelineAudioController.getInstance().playWindow(previousTime, newTime, false);
        if (!wrapped && newTime > previousTime) {
            actorEvents.add(new PlaybackWindow(previousTime, newTime, false));
        }
        model.advancePlaybackTime(newTime);

        float sampledTime = newTime;
        runSubsystem("季节采样", () -> com.director.timeline.playback.season.TimelineSeasonController
                .getInstance().onTimelineTick(sampledTime));
        runSubsystem("天气采样", () -> com.director.timeline.playback.weather.TimelineWeatherController
                .getInstance().updateForPlayback(sampledTime));
        return actorEvents;
    }

    /** Stops preview advancement and clears lifecycle/audio cursors before an export owns the timeline. */
    public void onExportStarted() {
        lastPlaying = false;
        TimelineAudioController.getInstance().reset();
    }

    /** Forces the next preview tick to rebuild playback lifecycle state from the restored model. */
    public void onExportFinished() {
        lastPlaying = false;
        TimelineAudioController.getInstance().reset();
    }

    /** 在指定时间点采样整条时间线（交互预览 / 离线抓帧）。 */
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
        float renderDelta = getRenderDeltaFallback(deltaSeconds);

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
                com.director.lighting.PointLightRuntime.update(com.director.timeline.playback.TimelinePlaybackSampler.resolveModel()));
        // ActorGizmoController：改由 DirectorScreen.tick 驱动（与 Gizmo 交互同帧）
        runSubsystem("WeatherRenderer", () ->
                com.director.client.renderer.weather.WeatherRenderer.get().tick());

        float currentTime = model.getCurrentTime();
        runSubsystem("TimelineWeatherController.tickEvents", () ->
                com.director.timeline.playback.weather.TimelineWeatherController.getInstance()
                        .tickEvents(currentTime));
    }

    private void runSubsystem(String name, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            LOGGER.warn("[PlaybackOrchestrator] {} 失败", name, e);
        }
    }

    private float getRenderDeltaFallback(float deltaSeconds) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.getRenderTickCounter() != null) {
            return UIPlaybackBridge.resolveFrameDeltaSeconds(client.getRenderTickCounter());
        }
        return deltaSeconds;
    }
}
