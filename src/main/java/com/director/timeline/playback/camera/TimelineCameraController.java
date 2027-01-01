package com.director.timeline.playback.camera;

import com.director.client.DirectorClientController;
import com.director.client.camera.CameraRenderOverride;
import com.director.client.renderer.CameraPathRenderer;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.AbstractModelTimelinePlaybackController;
import com.director.timeline.playback.TimelinePlaybackThreading;
import net.minecraft.client.MinecraftClient;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.jetbrains.annotations.Nullable;

/**
 * TimelineCameraController v5.0 (Multi-Camera Tracks)
 * <p>
 * 职责：
 * - 管理多条 CAMERA 轨道，但任意时刻只有一条为 active
 * - 从激活轨道收集摄像机关键帧，交给 TimelineCameraPathManager 生成轨迹
 * - 根据播放 / 拖动 / 预览状态采样 CameraSample，写入 CameraRuntime
 * - 在需要时接管/释放相机控制权（CameraRuntime.Owner）
 * - 提供「从当前视角捕捉关键帧」等高级操作
 *
 * @see TimelinePlaybackThreading
 */
public final class TimelineCameraController extends AbstractModelTimelinePlaybackController<CameraSample> {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineCameraController.class);
    private static final TimelineCameraController INSTANCE = new TimelineCameraController();

    /** 每帧采样用的核心工具（仅对 activeTrack 的关键帧生效） */
    private final CameraTrackSampler sampler = new CameraTrackSampler(CameraAccessor::configuredFov,
            (actorId, time) -> com.director.actor.runtime.ActorRuntimeController.getInstance()
                    .sampleHistoricalActorEye(actorId, time));

    /** Package-visible for DIR-027-R01/R04 mode-lifecycle tests. */
    CameraTrackSampler sampler() {
        return sampler;
    }

    /** 用于 UI / 世界渲染的路径采样管理 */
    private final TimelineCameraPathManager pathManager = new TimelineCameraPathManager();

    /**
     * 性能优化：摄像机轨道数据是否需要重建（keyframes/path）。
     *
     * <p>
     * 之前在 updateOwnerAndSample() 中每帧 rebuildFromActiveTrack()，会频繁分配/排序，导致播放掉帧。
     * </p>
     */
    private boolean cameraDataDirty = true;
    private TimelineTrack sampledTrack;
    private CameraCut sampledCut;
    private CameraSample scheduledSeed;

    private record CameraCut(TimelineTrack track, float time) {
        boolean scheduled() { return time >= 0f; }
    }

    /**
     * 摄像机工作模式：
     * <ul>
     *   <li>{@link #FREE_EDIT}：自由编辑（默认）— 前导/尾部空档释放回玩家视角，方便自由构图。</li>
     *   <li>{@link #PROGRAM_PREVIEW}：成片预览 — 复用与视频导出完全一致的确定性覆盖与空档保持规则。</li>
     * </ul>
     */
    public enum CameraWorkMode {
        FREE_EDIT,
        PROGRAM_PREVIEW
    }

    /** 记录最近一次有效实时采样样本的完整来源，用于停播静态预览的严格来源验证（A.2.1） */
    private record LiveSampleProvenance(
            TimelineModel model,
            TimelineTrack track,
            @Nullable CameraPathClip clip,
            float cutTime,
            float sampleTime,
            CameraSample sample
    ) {}

    /** 连续播放或正常拖动交接允许的最大时间步长（秒），禁止同片段跨时间沿用旧样本（R1.1） */
    private static final float MAX_CONTINUOUS_HANDOFF_GAP = 0.10f;

    private CameraWorkMode workMode = CameraWorkMode.FREE_EDIT;
    private boolean programPreviewUnavailable = false;
    private LiveSampleProvenance lastLiveProvenance = null;

    /** 是否处于「单帧预览关键帧」的状态 */
    private boolean previewing = false;
    private float previewTimeSeconds = 0f;
    private CameraSample previewSample = null;

    // scrubbing 状态完全由 TimelineModel.isScrubbing() 管理

    /** 帧间隔计时器：用于计算精确的 delta seconds */

    private TimelineCameraController() {
        super(LOGGER, true);
        CameraPathRenderer.getInstance().setPathManager(pathManager);
    }

    public static TimelineCameraController getInstance() {
        return INSTANCE;
    }

    @Override
    protected String logTag() {
        return "TimelineCamera";
    }

    @Override
    protected TrackType expectedTrackType() {
        return TrackType.CAMERA;
    }

    public synchronized CameraWorkMode getWorkMode() {
        return workMode;
    }

    public synchronized boolean isProgramPreviewMode() {
        return workMode == CameraWorkMode.PROGRAM_PREVIEW;
    }

    public synchronized boolean isProgramPreviewUnavailable() {
        return programPreviewUnavailable;
    }

    /**
     * 切换摄像机工作模式（不修改 TimelineModel，不产生工程 Dirty 标记）。
     */
    public synchronized void setWorkMode(CameraWorkMode mode) {
        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            return;
        }
        CameraWorkMode target = mode == null ? CameraWorkMode.FREE_EDIT : mode;
        if (target == CameraWorkMode.PROGRAM_PREVIEW
                && com.director.client.camera.PlayerCameraRecorder.active()) {
            target = CameraWorkMode.FREE_EDIT;
        }
        if (this.workMode == target) {
            return;
        }
        this.workMode = target;
        this.programPreviewUnavailable = false;
        this.lastLiveProvenance = null;
        this.previewSample = null;

        if (timelineModel == null) {
            return;
        }
        if (target == CameraWorkMode.PROGRAM_PREVIEW) {
            if (timelineModel.isPlaying() || timelineModel.isScrubbing()) {
                updateOwnerAndSample();
            } else {
                setStaticPreviewAt(timelineModel.getCurrentTime(), null);
            }
        } else {
            // 退出成片预览后恢复正常自由编辑能力
            if (timelineModel.isPlaying() || timelineModel.isScrubbing()) {
                updateOwnerAndSample();
            } else {
                releaseCameraToPlayer(false);
            }
        }
    }

    public synchronized void toggleProgramPreviewMode() {
        setWorkMode(workMode == CameraWorkMode.PROGRAM_PREVIEW
                ? CameraWorkMode.FREE_EDIT : CameraWorkMode.PROGRAM_PREVIEW);
    }

    /** 摄像机录制启动时调用，自动退出成片预览避免控制权冲突。 */
    public synchronized void exitProgramPreviewForRecording() {
        if (workMode == CameraWorkMode.PROGRAM_PREVIEW) {
            workMode = CameraWorkMode.FREE_EDIT;
            programPreviewUnavailable = false;
            lastLiveProvenance = null;
            releaseCameraToPlayer(false);
        }
    }

    @Override
    protected void onModelDetached() {
        sampledTrack = null;
        sampledCut = null;
        scheduledSeed = null;
        lastLiveProvenance = null;
        workMode = CameraWorkMode.FREE_EDIT;
        programPreviewUnavailable = false;
        sampler.setKeyframes(new ArrayList<>());
        pathManager.setKeyframes(new ArrayList<>());
        cameraDataDirty = false;
        sampler.setCameraTrack(null);
        sampler.resetPathState();
        CameraRuntime.getInstance().reset();
        CameraRenderOverride.publishTimelineActive(false);
        setCameraInputHidden(false);
        previewing = false;
        previewSample = null;
        CameraPathRenderer.getInstance().clearOverlayCache();
        com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
        com.director.client.camera.PlayerCameraRecorder.cancelForProjectSwitch();
        com.director.ui.properties.adapters.CameraClipPropertyClipboard.clear();
    }

    @Override
    protected void onSingleTrackAutoActivatedOnModelChange(TimelineTrack track) {
        logger.info("[TimelineCamera] 模型变更：检测到只有一个摄像机轨道，自动激活: {}", track.getName());
    }

    @Override
    protected void onActiveTrackRemovedFromModel(TimelineTrack fallback) {
        if (fallback != null) {
            logger.info("[TimelineCamera] 模型变更：当前激活轨道无效，切换到: {}", fallback.getName());
        }
    }

    @Override
    protected void onModelAttached(TimelineModel model) {
        syncActiveTrackIdToModel();
    }

    @Override
    protected TimelineTrack findPreferredInitialTrack() {
        if (timelineModel != null) {
            java.util.UUID savedId = timelineModel.getActiveCameraTrackId();
            if (savedId != null) {
                for (TimelineTrack track : timelineModel.getTracks()) {
                    if (track != null && track.getType() == TrackType.CAMERA && savedId.equals(track.getId())) {
                        return track;
                    }
                }
            }
        }
        return findFirstTrackOfType();
    }

    private void syncActiveTrackIdToModel() {
        if (timelineModel != null) {
            timelineModel.setActiveCameraTrackId(activeTrack != null ? activeTrack.getId() : null);
        }
    }

    @Override
    protected void onModelStructureChangedComplete() {
        syncActiveTrackIdToModel();
        logger.debug("[TimelineCameraController] 模型变更，刷新摄像机关键帧");
    }

    @Override
    protected synchronized void activateTrack(TimelineTrack track) {
        if (track == activeTrack) return;
        if (track != null && (track.getType() != TrackType.CAMERA || (timelineModel != null && !isTrackInModel(track)))) {
            return;
        }
        sampledTrack = null;
        sampledCut = null;
        scheduledSeed = null;
        previewSample = null;
        lastLiveProvenance = null;
        sampler.resetPathState();
        cameraDataDirty = true;
        super.activateTrack(track);
        syncActiveTrackIdToModel();
        if (workMode == CameraWorkMode.PROGRAM_PREVIEW && previewing
                && timelineModel != null && !timelineModel.isPlaying() && !timelineModel.isScrubbing()
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            setStaticPreviewAt(previewTimeSeconds, null);
        }
    }

    // ================== 生命周期 / 绑定模型 ==================

    /**
     * 绑定 TimelineModel。
     */
    @Override
    public synchronized void init(TimelineModel model) {
        if (this.timelineModel == model) return;
        if (this.timelineModel != null) {
            onTimelineUiClosed();
            CameraPathRenderer.getInstance().clearOverlayCache();
            com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
            com.director.client.camera.PlayerCameraRecorder.cancelForProjectSwitch();
            com.director.ui.properties.adapters.CameraClipPropertyClipboard.clear();
        }
        sampledTrack = null;
        sampledCut = null;
        scheduledSeed = null;
        lastLiveProvenance = null;
        workMode = CameraWorkMode.FREE_EDIT;
        programPreviewUnavailable = false;
        sampler.resetPathState(); previewSample = null;
        cameraDataDirty = true;
        super.init(model);
    }

    @Nullable
    public synchronized TimelineTrack getActiveCameraTrack() {
        return getActiveTrack();
    }

    public synchronized void setActiveCameraTrack(@Nullable TimelineTrack track) {
        activateTrack(track);
    }

    /**
     * 当关键帧发生变化时可以显式调用（例如某些命令直接操作 keyframe 列表）。
     * ⭐ v5.0：只刷新激活轨道的关键帧
     */
    public synchronized void onKeyframeChanged() {
        cameraDataDirty = true;
        lastLiveProvenance = null;
        // Drop PathClip enter caches so predecessor / seed resolution cannot reuse stale clips.
        sampler.resetPathState();
        rebuildFromActiveTrack();
        if (previewing && timelineModel != null && !timelineModel.isPlaying() && !timelineModel.isScrubbing()) {
            setStaticPreviewAt(previewTimeSeconds, null);
        }
    }

    /**
     * 拖拽预览用的轻量刷新：
     * 仅让路径缓存失效，不触发关键帧列表重建。
     */
    public synchronized void onKeyframePreviewMoved() {
        markCustomPathClipsDirty(activeTrack);
        pathManager.markPathDirty();
        if (previewing && timelineModel != null && !timelineModel.isPlaying() && !timelineModel.isScrubbing()) {
            setStaticPreviewAt(previewTimeSeconds, null);
        }
    }

    @Override
    public synchronized void rebuildFromActiveTrack() {
        rebuildCameraData(activeTrack);
    }

    private void rebuildCameraData(TimelineTrack track) {
        sampledTrack = track;
        sampledCut = null;
        previewSample = null;
        if (!isValidTrack(track)) {
            sampler.setCameraTrack(null);
            sampler.setKeyframes(List.of());
            pathManager.setKeyframes(List.of());
        } else {
            markCustomPathClipsDirty(track);
            sampler.setCameraTrack(track);
            sampler.setKeyframes(collectTrackCameraKeyframes(track));
            pathManager.setDefaultInterpolation(track.getCameraDefaultInterpolation());
            pathManager.setKeyframes(collectAllCameraKeyframes(track));
        }
        sampler.setScheduledEntry(false, null);
        cameraDataDirty = false;
    }

    private void ensureCameraDataBuilt() {
        ensureCameraDataBuilt(new CameraCut(activeTrack, -1f));
    }

    private void ensureCameraDataBuilt(TimelineTrack track) {
        if (cameraDataDirty || sampledTrack != track) rebuildCameraData(track);
    }

    private void ensureCameraDataBuilt(CameraCut cut) {
        ensureCameraDataBuilt(cut.track());
        if (cut.equals(sampledCut)) return;
        scheduledSeed = cut.scheduled() ? resolveCutSeed(cut) : null;
        sampler.setScheduledEntry(cut.scheduled(), scheduledSeed);
        sampledCut = cut;
    }

    private CameraCut resolveCameraCut(float time) {
        TimelineTrack selected = activeTrack;
        float latest = -1f;
        if (timelineModel != null && Float.isFinite(time)) {
            for (var track : timelineModel.getTracks()) {
                if (!isValidTrack(track) || track.isMuted()) continue;
                for (float cut : track.getCameraCutTimes()) {
                    if (cut > time) break;
                    if (cut > latest) {
                        latest = cut;
                        selected = track;
                    }
                }
            }
        }
        // Muted active track with no unmuted cut must release camera ownership.
        if (latest < 0f && selected != null && selected.isMuted()) {
            selected = null;
        }
        return new CameraCut(selected, latest);
    }

    /** Resolve previous shots in chronological order without borrowing playback state. */
    private CameraSample resolveCutSeed(CameraCut target) {
        var chain = new ArrayList<CameraCut>();
        for (var cut = target; cut.scheduled(); cut = resolveCameraCut(Math.nextDown(cut.time()))) {
            chain.add(cut);
        }
        CameraSample seed = null;
        for (var cut : chain.reversed()) {
            float before = Math.nextDown(cut.time());
            var previous = resolveCameraCut(before).track();
            if (!isValidTrack(previous) || before < 0f) {
                seed = null;
                continue;
            }
            seed = sampler.sampleSnapshot(previous, collectTrackCameraKeyframes(previous), before, seed).orElse(null);
        }
        return seed;
    }

    // ================== 播放 / 拖动 / 预览 状态控制 ==================

    /**
     * ⭐ UI 事件驱动：开始拖动播放头（scrubbing）
     * 由 TimelineInteractionHandler 在鼠标按下播放头时调用
     *
     * <p>
     * 注意：scrubbing 状态由 TimelineModel.setScrubbing(true) 设置，这里只负责摄像机采样
     * <p>
     * ⭐ 关键点：即使没有关键帧，也会在 updateOwnerAndSample 中正确切 owner
     * <p>
     * ⭐ 修复：使用 tick() 统一入口，确保 Scrub 和 Play 逻辑一致
     */
    public synchronized void beginScrubbing(float timeSeconds) {
        this.previewing = false;
        this.previewSample = null;
        ensureCameraDataBuilt();
        // ⭐ 按当前播放头时间采样
        updateOwnerAndSample();
        LOGGER.debug("[TimelineCameraController] 开始 scrubbing @ {}s", String.format("%.2f", timeSeconds));
    }

    /**
     * ⭐ UI 事件驱动：更新拖动播放头位置
     * 由 TimelineInteractionHandler 在鼠标拖动时调用
     *
     * <p>
     * 注意：scrubbing 状态由 TimelineModel.isScrubbing() 检查
     * <p>
     * ⭐ 修复：使用 tick() 统一入口，确保 Scrub 和 Play 逻辑一致
     * <p>
     * 注意：时间已经在 TimelineModel 中更新，这里只需要采样当前时间
     */
    public synchronized void updateScrubbing(float timeSeconds) {
        // 检查 model 的状态（单一真相源）
        if (timelineModel == null || !timelineModel.isScrubbing()) {
            // 如果不在 scrubbing 状态，忽略更新
            return;
        }

        ensureCameraDataBuilt();
        // ⭐ 按当前播放头时间采样
        updateOwnerAndSample();
    }

    /**
     * ⭐ UI 事件驱动：结束拖动播放头
     * 由 TimelineInteractionHandler 在鼠标释放时调用
     * 
     * <p>
     * 注意：scrubbing 状态由 TimelineModel.setScrubbing(false) 设置，这里只负责摄像机状态同步
     */
    public synchronized void endScrubbing(float timeSeconds) {
        LiveSampleProvenance prov = CameraRuntime.getInstance().isTimelineOwner() ? lastLiveProvenance : null;
        setStaticPreviewAt(timeSeconds, prov);

        LOGGER.debug("[TimelineCameraController] 结束 scrubbing @ {}s", String.format("%.2f", timeSeconds));
    }

    /**
     * ⭐ UI 事件驱动：开始播放
     * 由 TimelineModel.setPlaying(true) 通过 startPlayback() 调用
     *
     * <p>
     * ⭐ 关键修复：在事件发生时更新轨迹，而不是在 update() 中每帧 setKeyframes
     * <p>
     * ⭐ 修复：使用 tick() 统一入口，立即应用当前时间的采样并设置 owner
     */
    public synchronized void startPlayback() {
        clearPreviewState();
        ensureCameraDataBuilt();
        updateOwnerAndSample();
    }

    /**
     * ⭐ UI 事件驱动：停止播放
     * 由 TimelineModel.setPlaying(false) 通过 stopPlayback() 调用
     * 
     * <p>
     * ⭐ 修复：清空 PathClip 状态，确保下次播放时 onEnter() 能重新触发
     */
    public synchronized void stopPlayback() {
        if (com.director.client.camera.PlayerCameraRecorder.active()) {
            exitProgramPreviewForRecording();
            return;
        }
        if (timelineModel != null) {
            LiveSampleProvenance prov = CameraRuntime.getInstance().isTimelineOwner() ? lastLiveProvenance : null;
            setStaticPreviewAt(timelineModel.getCurrentTime(), prov);
        } else {
            releaseCameraToPlayer(false);
        }
        LOGGER.debug("[TimelineCameraController] 停止播放");
    }

    /** 由 TimelineModel.setPlaying(false) 通知 */
    public synchronized void onPlaybackStopped() {
        LOGGER.debug("[TimelineCameraController] 播放停止");
        stopPlayback();
    }

    /**
     * UI 关闭时调用，彻底释放时间线对摄像机的控制，恢复玩家控制。
     * 由 DirectorScreen.close() 统一调用一次。
     */
    public synchronized void onTimelineUiClosed() {
        this.previewing = false;
        this.previewSample = null;
        // scrubbing 状态由 TimelineModel 管理，这里不需要设置
        if (timelineModel != null) {
            timelineModel.setPlaying(false);
            timelineModel.setScrubbing(false);
        }
        clearPreviewState();
        sampledCut = null;
        scheduledSeed = null;
        lastLiveProvenance = null;
        workMode = CameraWorkMode.FREE_EDIT;
        programPreviewUnavailable = false;
        sampler.resetPathState();
        CameraRuntime.getInstance().reset();
        CameraRenderOverride.publishTimelineActive(false);
        setCameraInputHidden(false);
        commitState();
        LOGGER.debug("[TimelineCameraController] UI 关闭，释放摄像机控制权");
    }

    /**
     * 调试用：返回当前时间线时间（秒）。若模型为空则返回 0。
     */
    public synchronized float getCurrentTimeSeconds() {
        return currentTimelineTime();
    }

    public synchronized TimelineModel getTimelineModel() {
        return timelineModel;
    }

    // ================== 每帧更新（由 TimelinePanel 调用） ==================

    /**
     * TimelinePanel 每帧调用：根据播放/拖动/预览状态切换 owner 并采样。
     * ⭐ 修复：添加 synchronized，与 setActiveCameraTrack / init 等保持一致，
     *   避免并发读写 activeCameraTrack / previewing / timelineModel 导致状态撕裂。
     */
    public synchronized void updateOwnerAndSample() {
        if (com.director.client.camera.PlayerCameraRecorder.active()) {
            exitProgramPreviewForRecording();
            return;
        }
        if (timelineModel == null) {
            lastLiveProvenance = null;
            programPreviewUnavailable = false;
            CameraRuntime.getInstance().reset();
            CameraRenderOverride.publishTimelineActive(false);
            commitState(); return;
        }
        // Export publishes its camera explicitly; ordinary preview must not overwrite it.
        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) return;
        boolean playing = timelineModel.isPlaying(), scrubbing = timelineModel.isScrubbing();
        CameraSample sampled = null;
        float sampleTime = (playing || scrubbing) ? timelineModel.getCurrentTime() : previewTimeSeconds;
        var cut = resolveCameraCut(sampleTime);
        boolean holdingTrailingGap = false;
        if (workMode == CameraWorkMode.PROGRAM_PREVIEW) {
            if (playing || scrubbing || previewing) {
                float modelTime = timelineModel.getCurrentTime();
                if (!playing && !scrubbing && previewSample != null
                        && Float.compare(previewTimeSeconds, modelTime) == 0) {
                    sampleTime = previewTimeSeconds;
                    sampled = previewSample;
                } else {
                    float queryTime = modelTime;
                    sampleTime = queryTime;
                    // R1.2: 复用与 applySampleForExport 完全一致的 ensureCameraDataBuilt(cut) + ExportCameraCoverage 路径，
                    // 避免每帧重复回溯前序切点，同时保证采样结果与视频导出 100% 一致
                    var pCut = resolveCameraCut(queryTime);
                    ensureCameraDataBuilt(pCut);
                    sampler.setAllowRuntimeSeed(false);
                    TimelineTrack pTrack = pCut.track();
                    if (isValidTrack(pTrack) && !pTrack.isMuted()) {
                        sampled = sampler.sample(queryTime).orElse(null);
                        if (sampled == null) {
                            sampled = com.director.export.video.ExportCameraCoverage
                                    .holdSample(sampler, pTrack, collectTrackCameraKeyframes(pTrack), queryTime)
                                    .orElse(null);
                        }
                    }
                    if (!playing && !scrubbing) {
                        previewTimeSeconds = queryTime;
                        previewSample = sampled;
                    }
                }
                programPreviewUnavailable = (sampled == null);
            } else {
                // 暂停且用户已手动释放（鼠标/WASD/定位世界对象），不抢回玩家控制权（R1.4）
                programPreviewUnavailable = false;
            }
            lastLiveProvenance = null;
        } else if (isValidTrack(cut.track()) && !cut.track().isMuted() && (playing || scrubbing || previewing)) {
            programPreviewUnavailable = false;
            ensureCameraDataBuilt(cut);
            // Derive each frame from mode — do not sticky-close after scrub (DIR-027-R01).
            // Scheduled cuts / static preview / scrub never borrow free-look; live play may.
            boolean allowRuntimeSeed = playing && !scrubbing && !cut.scheduled();
            sampler.setAllowRuntimeSeed(allowRuntimeSeed);
            if (playing || scrubbing) {
                sampled = sampler.tick(timelineModel).orElse(null);
                if (sampled != null) {
                    CameraPathClip activeClip = cut.track().findActivePathClip(sampleTime);
                    lastLiveProvenance = new LiveSampleProvenance(
                            timelineModel, cut.track(), activeClip, cut.time(), sampleTime, sampled);
                } else {
                    lastLiveProvenance = null;
                    // 最后一个有效片段结束后保持其最后一帧画面（避免跳回首个片段前的玩家旧视角），
                    // 同时不锁定玩家输入，用户可随时自由移动接管。
                    if (com.director.export.video.ExportCameraCoverage
                            .latestClipEndingOnOrBefore(cut.track(), sampleTime) != null) {
                        sampled = com.director.export.video.ExportCameraCoverage
                                .holdSample(sampler, cut.track(), collectTrackCameraKeyframes(cut.track()), sampleTime)
                                .orElse(null);
                        holdingTrailingGap = (sampled != null);
                    }
                }
            } else {
                if (previewSample == null) previewSample = sampler.sample(previewTimeSeconds).orElse(null);
                sampled = previewSample;
            }
        } else {
            programPreviewUnavailable = false;
            if (playing || scrubbing) {
                lastLiveProvenance = null;
            }
        }
        var runtime = CameraRuntime.getInstance();
        if (sampled != null) {
            sampled = com.director.actor.runtime.ActorAnimationEventEffects.getInstance()
                    .decorate(sampled, sampleTime);
            runtime.applyTimelineSampleAndTakeOwnership(sampled);
            setCameraInputHidden(!holdingTrailingGap);
        } else {
            runtime.reset();
            setCameraInputHidden(false);
        }
        CameraRenderOverride.publishTimelineActive((playing || scrubbing) && sampled != null && !holdingTrailingGap);
        commitState();
    }

    private static void setCameraInputHidden(boolean hidden) {
        if (MinecraftClient.getInstance() != null)
            DirectorClientController.getInstance().setHideCrosshair(hidden);
    }

    @Override
    public synchronized boolean isEnabled() {
        return timelineModel != null;
    }

    @Override
    public synchronized void setEnabled(boolean enabled) {
        if (!enabled) {
            clear();
        }
    }

    @Override
    public boolean hasOverride() {
        return cachedHasOverride;
    }

    /** Historical query without changing camera owner, playhead or playback path state. */
    public synchronized Optional<CameraSample> sampleSnapshot(float time) {
        var cut = resolveCameraCut(time);
        var track = cut.track();
        if (!isValidTrack(track)) return Optional.empty();
        var frames = collectTrackCameraKeyframes(track);
        if (!cut.scheduled()) return sampler.sampleSnapshot(track, frames, time);
        var seed = cut.equals(sampledCut) && !cameraDataDirty ? scheduledSeed : resolveCutSeed(cut);
        return sampler.sampleSnapshot(track, frames, time, seed);
    }

    @Override
    public synchronized CameraSample getCurrentSample() {
        return CameraRuntime.getInstance().getCurrentSample();
    }

    @Override
    public synchronized void clear() {
        releaseCameraToPlayer(false);
    }

    public void update() {
        updateOwnerAndSample();
    }

    // ================== 预览相关 ==================

    /**
     * 清除预览状态（供外部调用，例如检测到玩家输入时）
     */
    public synchronized void clearPreviewState() {
        if (previewing) {
            previewing = false;
            previewSample = null;
            LOGGER.debug("[TimelineCameraController] 清除预览状态");
        }
        // ⭐ 同时清除关键帧编辑预览，避免残留状态导致下一帧又切回 TIMELINE
    }

    public synchronized void releaseCameraToPlayer() {
        releaseCameraToPlayer(true);
    }

    private synchronized void releaseCameraToPlayer(boolean syncPlayerPosition) {
        CameraRuntime runtime = CameraRuntime.getInstance();
        if (runtime.isTimelineOwner()) {
            CameraSample stoppedSample = runtime.getCurrentSample();
            if (syncPlayerPosition) {
                CameraAccessor.handoffCameraToPlayer(MinecraftClient.getInstance(), stoppedSample);
            } else {
                CameraAccessor.applyOrientationToPlayer(MinecraftClient.getInstance(), stoppedSample);
            }
            runtime.setOwner(CameraRuntime.Owner.PLAYER);
        }
        sampler.onStop();
        sampledCut = null;
        lastLiveProvenance = null;
        this.previewing = false;
        this.previewSample = null;
        setCameraInputHidden(false);
        CameraRenderOverride.publishTimelineActive(false);
        commitState();
    }

    /**
     * 检查时间线是否真正在活动（播放、scrubbing 或关键帧属性编辑预览）
     * 用于判断是否应该保持 TIMELINE owner
     */
    public synchronized boolean isTimelineActive() {
        if (timelineModel == null) {
            return false;
        }
        return timelineModel.isPlaying() || timelineModel.isScrubbing();
    }

    /**
     * 当用户点击摄像机关键帧进行预览时调用。
     * ⭐ 注意：预览会设置 owner = TIMELINE，如果用户想添加关键帧，需要先退出预览
     */
    public synchronized void previewAt(float timeSeconds) {
        if (!isValidTrack(activeTrack)) {
            LOGGER.warn("[TimelineCamera] previewAt({}) 但当前没有有效摄像机轨道", timeSeconds);
            return;
        }

        setStaticPreviewAt(timeSeconds);
        LOGGER.debug("[TimelineCameraController] 预览 @ {}s", String.format("%.2f", timeSeconds));
    }

    /**
     * Phase 2.9-B.3 (B.3.4): 临时预览任意摄像机轨道（支持未激活轨道），绝不修改工程的激活输出轨道，
     * 也不污染当前激活轨道的实时采样缓存。
     */
    public synchronized void previewTrackAt(@Nullable TimelineTrack track, float timeSeconds) {
        if (track == null || track == activeTrack) {
            previewAt(timeSeconds);
            return;
        }
        if (!isValidTrack(track) || track.isMuted() || !Float.isFinite(timeSeconds)) {
            return;
        }
        Optional<CameraSample> opt = sampleTrackSnapshot(track, timeSeconds);
        if (opt.isEmpty()) {
            return;
        }
        CameraSample sample = opt.get();
        this.previewing = true;
        this.previewTimeSeconds = timeSeconds;
        this.previewSample = sample;
        this.lastLiveProvenance = null;
        CameraRuntime runtime = CameraRuntime.getInstance();
        runtime.setOwner(CameraRuntime.Owner.TIMELINE);
        runtime.applyTimelineSample(sample);
        CameraRenderOverride.publishTimelineActive(true);
        setCameraInputHidden(true);
    }

    /**
     * Phase 2.9-B.3: 对指定摄像机轨道执行无副作用的只读快照采样（支持未激活轨道的辅助显示与临时预览）。
     */
    public synchronized Optional<CameraSample> sampleTrackSnapshot(@Nullable TimelineTrack track, float timeSeconds) {
        if (!isValidTrack(track) || track.isMuted() || !Float.isFinite(timeSeconds)) {
            return Optional.empty();
        }
        List<CameraKeyframe> keyframes = collectTrackCameraKeyframes(track);
        Optional<CameraSample> direct = sampler.sampleSnapshot(track, keyframes, timeSeconds);
        if (direct.isPresent()) {
            return direct;
        }
        return com.director.export.video.ExportCameraCoverage.holdSample(sampler, track, keyframes, timeSeconds);
    }

    /**
     * ⭐ v5.0：对指定时间采样，并写入 CameraRuntime
     */
    private Optional<CameraSample> applySampleAtTime(float timeSeconds) {
        Optional<CameraSample> opt = sampler.sample(timeSeconds);
        CameraRuntime runtime = CameraRuntime.getInstance();

        opt.ifPresent(runtime::applyTimelineSample);
        return opt;
    }

    private synchronized void setStaticPreviewAt(float timeSeconds) {
        setStaticPreviewAt(timeSeconds, null);
    }

    /**
     * 优先通过确定性片段终点采样获取停播姿态（A.2.1 / R1.1）：
     * 当 {@code prov} 证明播放头刚刚在同一模型/轨道/切点下<strong>连续</strong>播放至某已启用片段右边界时，
     * 优先以 {@link com.director.export.video.ExportCameraCoverage#holdInstantForClipEnd} 进行离线采样。
     */
    private Optional<CameraSample> resolveDeterministicClipEndSample(
            CameraCut cut, @Nullable LiveSampleProvenance prov, float timeSeconds) {
        if (prov == null || prov.model() != timelineModel || cut.track() == null
                || prov.track() != cut.track() || Float.compare(prov.cutTime(), cut.time()) != 0) {
            return Optional.empty();
        }
        if (!Float.isFinite(prov.sampleTime()) || !Float.isFinite(timeSeconds)) {
            return Optional.empty();
        }
        CameraPathClip clip = prov.clip();
        if (clip == null || !clip.isEnabled() || !cut.track().getCameraPathClips().contains(clip)) {
            return Optional.empty();
        }
        // R1.1: 必须来自该片段内部的连续采样，禁止从片段前段非连续跳到终点沿用旧样本
        if (prov.sampleTime() < clip.getStartTime() || prov.sampleTime() >= clip.getEndTime()) {
            return Optional.empty();
        }
        if (Math.abs(timeSeconds - prov.sampleTime()) > MAX_CONTINUOUS_HANDOFF_GAP) {
            return Optional.empty();
        }
        if (timeSeconds < clip.getEndTime() || timeSeconds > clip.getEndTime() + 0.05f) {
            return Optional.empty();
        }
        float endInstant = com.director.export.video.ExportCameraCoverage.holdInstantForClipEnd(clip);
        if (!Float.isFinite(endInstant)) {
            return Optional.empty();
        }
        var frames = collectTrackCameraKeyframes(cut.track());
        CameraSample seed = cut.scheduled()
                ? (cut.equals(sampledCut) && !cameraDataDirty ? scheduledSeed : resolveCutSeed(cut))
                : null;
        return cut.scheduled()
                ? sampler.sampleSnapshot(cut.track(), frames, endInstant, seed)
                : sampler.sampleSnapshot(cut.track(), frames, endInstant);
    }

    /**
     * 严格验证实时回退样本来源与时间连续性（A.2.1 / R1.1）：
     * 禁止跨轨道、跨工程、跨切点、以及同一片段/关键帧轨道内跨较大时间范围沿用旧样本；
     * 禁止已删除/禁用片段或静音轨道沿用旧样本。
     */
    private boolean isProvenanceValidForStaticFallback(
            @Nullable LiveSampleProvenance prov, CameraCut cut, float timeSeconds) {
        if (prov == null || prov.sample() == null || prov.sample() == CameraSample.EMPTY
                || prov.sample().position() == null
                || !Double.isFinite(prov.sample().position().lengthSquared())) {
            return false;
        }
        if (!Float.isFinite(prov.sampleTime()) || !Float.isFinite(timeSeconds)) {
            return false;
        }
        // R1.1: 严格时间连续性验证 — 区分连续播放/拖动结束与非连续跳转
        if (Math.abs(timeSeconds - prov.sampleTime()) > MAX_CONTINUOUS_HANDOFF_GAP) {
            return false;
        }
        if (prov.model() != timelineModel || cut.track() == null || prov.track() != cut.track()) {
            return false;
        }
        if (!isValidTrack(cut.track()) || cut.track().isMuted()) {
            return false;
        }
        if (Float.compare(prov.cutTime(), cut.time()) != 0) {
            return false;
        }
        CameraPathClip clip = prov.clip();
        if (clip != null) {
            if (!clip.isEnabled() || !cut.track().getCameraPathClips().contains(clip)) {
                return false;
            }
            if (prov.sampleTime() < clip.getStartTime() || prov.sampleTime() >= clip.getEndTime()) {
                return false;
            }
            if (cut.track().findActivePathClip(timeSeconds) == clip) {
                return true;
            }
            // 仅允许同一已启用片段连续到达右边界 [endTime, endTime + 0.05s] 时停住
            return timeSeconds >= clip.getEndTime() && timeSeconds <= clip.getEndTime() + 0.05f;
        }
        // 纯关键帧轨道：必须仍有有效关键帧，且采样时间与停播时间均落在关键帧时间覆盖范围内
        var frames = collectTrackCameraKeyframes(cut.track());
        if (frames.isEmpty()) {
            return false;
        }
        float firstT = frames.getFirst().getTime();
        float lastT = frames.getLast().getTime();
        return prov.sampleTime() >= firstT && prov.sampleTime() <= lastT
                && timeSeconds >= firstT && timeSeconds <= lastT + 0.05f;
    }

    /**
     * 静止预览只在进入静止状态时采样一次。
     * <ul>
     *   <li>{@link CameraWorkMode#PROGRAM_PREVIEW}：严格复用 {@link #resolveExportSample(float)}。</li>
     *   <li>{@link CameraWorkMode#FREE_EDIT}：优先确定性采样 → 确定性片段终点采样 → 严格来源校验后的实时样本回退。</li>
     * </ul>
     */
    private synchronized void setStaticPreviewAt(float timeSeconds, @Nullable LiveSampleProvenance fallbackProvenance) {
        this.previewing = true;
        this.previewTimeSeconds = timeSeconds;

        if (workMode == CameraWorkMode.PROGRAM_PREVIEW) {
            this.previewSample = resolveExportSample(timeSeconds).orElse(null);
            this.programPreviewUnavailable = (this.previewSample == null);
            if (this.previewSample == null) {
                releaseCameraToPlayer(false);
                return;
            }
            CameraRuntime runtime = CameraRuntime.getInstance();
            CameraSample decorated = com.director.actor.runtime.ActorAnimationEventEffects.getInstance()
                    .decorate(previewSample, timeSeconds);
            runtime.applyTimelineSampleAndTakeOwnership(decorated);
            CameraRenderOverride.publishTimelineActive(false);
            setCameraInputHidden(true);
            commitState();
            return;
        }

        var cut = resolveCameraCut(timeSeconds);
        boolean validTrack = isValidTrack(cut.track()) && !cut.track().isMuted();
        ensureCameraDataBuilt(cut);
        // Static preview is offline-deterministic; never sticky-alter play permissions alone.
        sampler.setAllowRuntimeSeed(false);
        this.previewSample = validTrack ? applySampleAtTime(timeSeconds).orElse(null) : null;

        if (previewSample == null && validTrack) {
            this.previewSample = resolveDeterministicClipEndSample(cut, fallbackProvenance, timeSeconds).orElse(null);
        }

        // 最后一个有效片段之后的尾部空档：确定性保持最后一个片段的终点画面，除非用户主动自由移动接管
        if (previewSample == null && validTrack
                && com.director.export.video.ExportCameraCoverage
                        .latestClipEndingOnOrBefore(cut.track(), timeSeconds) != null) {
            this.previewSample = com.director.export.video.ExportCameraCoverage
                    .holdSample(sampler, cut.track(), collectTrackCameraKeyframes(cut.track()), timeSeconds)
                    .orElse(null);
        }

        if (previewSample == null
                && validTrack
                && isProvenanceValidForStaticFallback(fallbackProvenance, cut, timeSeconds)) {
            this.previewSample = fallbackProvenance.sample();
        }

        if (previewSample == null) {
            releaseCameraToPlayer(false);
            return;
        }

        CameraRuntime runtime = CameraRuntime.getInstance();
        CameraSample decorated = com.director.actor.runtime.ActorAnimationEventEffects.getInstance()
                .decorate(previewSample, timeSeconds);
        runtime.applyTimelineSampleAndTakeOwnership(decorated);
        CameraRenderOverride.publishTimelineActive(false);
        setCameraInputHidden(true);
        commitState();
    }

    // ================== 属性面板实时预览 ==================

    /**
     * 属性面板实时预览：将关键帧直接转换为 CameraSample 并应用到 CameraRuntime。
     * <p>
     * 无需重建 PathManager，适合拖拽编辑时的低延迟实时预览。
     * 仅在控件修改时调用；保留最终预览，玩家输入可释放接管。
     *
     * @param kf 当前正在编辑的关键帧
     */
    public synchronized void previewKeyframeDirect(CameraKeyframe kf) {
        if (kf == null || timelineModel == null || timelineModel.isPlaying() || timelineModel.isScrubbing()
                || com.director.export.video.VideoExportManager.getInstance().isExporting()) return;
        previewing = true; previewTimeSeconds = kf.getTime();
        previewSample = pathManager.toSample(kf);
        var runtime = CameraRuntime.getInstance();
        runtime.applyTimelineSampleAndTakeOwnership(previewSample);
        CameraRenderOverride.publishTimelineActive(false);
        setCameraInputHidden(true);
        commitState();
    }

    /**
     * 点击时间标尺时：用时间线接管相机并停在当前路径位置。
     * 玩家输入会通过 MouseMixin / KeyboardInputMixin 释放预览，恢复自由控制。
     */
    public synchronized void jumpToTimeAsPlayer(float timeSeconds) {
        if (!isValidTrack(activeTrack)) {
            return;
        }

        this.previewTimeSeconds = timeSeconds;

        setStaticPreviewAt(timeSeconds);
        LOGGER.debug("[TimelineCamera] jumpToTimeAsPlayer @ {}s", timeSeconds);
    }

    /** State belongs to the editor session that started the export. */
    public record ExportState(TimelineModel model, double time, boolean playing,
            TimelineTrack track, boolean previewing, float previewTime, CameraSample previewSample,
            CameraWorkMode workMode) {}

    public synchronized ExportState saveStateForExport() {
        var state = new ExportState(timelineModel,
                timelineModel == null ? 0.0 : timelineModel.getCurrentTimePrecise(),
                timelineModel != null && timelineModel.isPlaying(),
                activeTrack, previewing, previewTimeSeconds, previewSample, workMode);
        if (timelineModel != null) timelineModel.setPlaying(false);
        return state;
    }

    /** Caller clears the exporting flag before restoring, on the client thread. */
    public synchronized void restoreStateAfterExport(ExportState state) {
        if (state == null || state.model() != timelineModel) return;
        try {
            cameraDataDirty = true;
            sampledCut = null;
            sampledTrack = null;
            lastLiveProvenance = null;
            workMode = state.workMode() == null ? CameraWorkMode.FREE_EDIT : state.workMode();
            programPreviewUnavailable = false;
            sampler.setScheduledEntry(false, null);
            setActiveCameraTrack(state.track());
            previewing = state.previewing(); previewTimeSeconds = state.previewTime();
            previewSample = state.previewSample();
        } finally {
            // Playback state must survive a camera-track/sampler restoration failure.
            if (timelineModel != null) {
                timelineModel.setCurrentTimePrecise(state.time());
                timelineModel.setPlaying(state.playing());
            }
        }
        updateOwnerAndSample();
    }

    public synchronized void preparePlayerCameraForExport() {
        clearPreviewState();
        CameraRuntime.getInstance().reset();
        CameraRenderOverride.publishTimelineActive(false);
        setCameraInputHidden(false);
        commitState();
    }

    /**
     * Phase 2.12-E.1: 只读解析导出在指定时间点实际生效的摄像机轨道（与 {@link #applySampleForExport(float)}
     * 共享 {@link #resolveCameraCut(float)} 镜头切换逻辑，不修改激活轨道或播放状态）。
     */
    public synchronized TimelineTrack resolveExportTrackAt(float timeSeconds) {
        var cut = resolveCameraCut(timeSeconds);
        TimelineTrack track = cut.track();
        return isValidTrack(track) ? track : null;
    }

    /** Export owns the camera only when this frame has a valid shot. */
    public synchronized void applySampleForExport(float timeSeconds) {
        clearPreviewState();
        var cut = resolveCameraCut(timeSeconds);
        ensureCameraDataBuilt(cut);
        // Export frames are offline-deterministic — never borrow free-look entry seeds.
        sampler.setAllowRuntimeSeed(false);
        TimelineTrack track = cut.track();
        CameraSample sample = null;
        if (isValidTrack(track) && !track.isMuted()) {
            sample = sampler.sample(timeSeconds).orElse(null);
            // DIR-046-01: uncovered intervals hold a deterministic predecessor/successor pose.
            if (sample == null) {
                sample = com.director.export.video.ExportCameraCoverage
                        .holdSample(sampler, track, collectTrackCameraKeyframes(track), timeSeconds)
                        .orElse(null);
            }
        }
        var runtime = CameraRuntime.getInstance();
        if (sample == null) {
            preparePlayerCameraForExport();
            throw new IllegalStateException("Selected timeline camera has no sample at " + timeSeconds + "s");
        }
        runtime.applyTimelineSampleAndTakeOwnership(com.director.actor.runtime.ActorAnimationEventEffects.getInstance()
                .decorate(sample, timeSeconds));
        CameraRenderOverride.publishTimelineActive(true);
        setCameraInputHidden(true);
        commitState();
    }

    /**
     * Offline query matching {@link #applySampleForExport} coverage rules without taking ownership
     * or mutating live playback/sampler state. Used by export preflight (DIR-046-02).
     */
    public synchronized Optional<CameraSample> resolveExportSample(float timeSeconds) {
        var cut = resolveCameraCut(timeSeconds);
        TimelineTrack track = cut.track();
        if (!isValidTrack(track) || track.isMuted()) {
            return Optional.empty();
        }
        var frames = collectTrackCameraKeyframes(track);
        CameraSample seed = cut.scheduled()
                ? (cut.equals(sampledCut) && !cameraDataDirty ? scheduledSeed : resolveCutSeed(cut))
                : null;
        var live = cut.scheduled()
                ? sampler.sampleSnapshot(track, frames, timeSeconds, seed)
                : sampler.sampleSnapshot(track, frames, timeSeconds);
        if (live.isPresent()) {
            return live;
        }
        var offlineProbe = new CameraTrackSampler(CameraAccessor::configuredFov,
                (actorId, t) -> com.director.actor.runtime.ActorRuntimeController.getInstance()
                        .sampleHistoricalActorEye(actorId, t));
        offlineProbe.setCameraTrack(track);
        if (cut.scheduled()) {
            offlineProbe.setScheduledEntry(true, seed);
        }
        return com.director.export.video.ExportCameraCoverage.holdSample(offlineProbe, track, frames, timeSeconds);
    }


    public enum CaptureResult { CAPTURED, CAMERA_CONTROLLED, UNAVAILABLE }

    /** 从当前玩家摄像机捕捉状态并写入关键帧。 */
    public synchronized CaptureResult captureFromCurrentCamera(CameraKeyframe keyframe) {
        if (keyframe == null)
            return CaptureResult.UNAVAILABLE;

        CameraRuntime runtime = CameraRuntime.getInstance();
        MinecraftClient client = MinecraftClient.getInstance();

        // 只允许玩家模式下捕捉，避免时间线接管时错采样
        if (!runtime.isPlayerOwner()) {
            LOGGER.warn("[TimelineCameraController] 当前非玩家控制，忽略关键帧捕捉");
            return CaptureResult.CAMERA_CONTROLLED;
        }

        CameraSample sample = CameraAccessor.sampleFromGameCamera(client);
        if (sample == null) {
            // 如果无法从游戏摄像机采样，尝试从 CameraRuntime 读取（降级方案）
            sample = runtime.getCurrentSample();
            if (sample == null || sample == CameraSample.EMPTY) {
                LOGGER.warn("[TimelineCameraController] 无法获取当前相机状态，无法设置关键帧");
                return CaptureResult.UNAVAILABLE;
            }
            LOGGER.warn("[TimelineCameraController] 从游戏摄像机采样失败，使用 CameraRuntime 中的状态（可能不是最新）");
        } else {
            // ⭐ 将采样结果同步到 CameraRuntime，保持状态一致
            // 使用 updateCurrentSample 而不是 applyTimelineSample，因为这是玩家摄像机采样
            // updateCurrentSample 只更新状态，不改变 owner
            runtime.updateCurrentSample(sample);
        }

        keyframe.setPosition(new Vector3f(
                (float) sample.position().x,
                (float) sample.position().y,
                (float) sample.position().z));

        // rotation.x = pitch, rotation.y = yaw, rotation.z = roll
        keyframe.setRotation(new Vector3f(
                sample.pitch(), // x = pitch
                sample.yaw(), // y = yaw
                sample.roll() // z = roll
        ));
        keyframe.copyOpticalFrom(sample);

        LOGGER.info("[TimelineCameraController] 捕捉当前视角到 CameraKeyframe@{}s", keyframe.getTime());
        return CaptureResult.CAPTURED;
    }

    /**
     * ⭐ v5.0：从指定轨道收集摄像机关键帧
     * 
     * <p>
     * 注意：此方法只收集传入 track 的关键帧，不会遍历所有摄像机轨道。
     * 用于确保每条摄像机轨道有独立的路径（多机位系统）。
     * 
     * @param track 目标摄像机轨道（通常为 activeCameraTrack）
     * @return 排序后的关键帧列表
     */
    private List<CameraKeyframe> collectTrackCameraKeyframes(TimelineTrack track) {
        List<CameraKeyframe> result = new ArrayList<>();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return result;
        }

        // 只收集旧数据/兼容路径中的轨道级关键帧。片段内关键帧不能进入 fallback 采样，
        // 否则自定义路径片段会在片段外继续驱动摄像机。
        for (TimelineSelectable selectable : track.getAutomationKeyframes()) {
            if (selectable instanceof CameraKeyframe ck) {
                result.add(ck);
            }
        }
        result.sort(Comparator.comparing(CameraKeyframe::getTime));
        return result;
    }

    private List<CameraKeyframe> collectAllCameraKeyframes(TimelineTrack track) {
        List<CameraKeyframe> result = collectTrackCameraKeyframes(track);
        if (track == null || track.getType() != TrackType.CAMERA) {
            return result;
        }

        for (CameraPathClip pathClip : track.getCameraPathClips()) {
            if (pathClip instanceof CustomPathClip customPathClip) {
                result.addAll(customPathClip.getKeyframes());
            }
        }
        result.sort(Comparator.comparing(CameraKeyframe::getTime));
        return result;
    }

    private void markCustomPathClipsDirty(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.CAMERA) {
            return;
        }
        for (CameraPathClip pathClip : track.getCameraPathClips()) {
            if (pathClip instanceof CustomPathClip customPathClip) {
                customPathClip.onKeyframeChanged();
            }
        }
    }

    @Override
    protected boolean computeHasOverride() {
        return CameraRuntime.getInstance().isTimelineOwner();
    }

    @Override
    protected void publishRenderSnapshot() {
        // 快照由 CameraRuntime 写入；此处仅刷新热路径缓存
    }

    @Override
    protected void onDisabled() {
    }

    @Override
    protected void onSampleApplied(CameraSample sample) {
    }

    @Override
    protected void onOverrideCleared(boolean fullReset) {
    }
}
