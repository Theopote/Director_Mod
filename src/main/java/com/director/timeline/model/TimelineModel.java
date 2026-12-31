package com.director.timeline.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import com.director.config.DirectorConfig;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.audio.TimelineAudioLoadHook;
import com.director.timeline.audio.TimelineClipSoundCollector;
import com.director.timeline.audio.TimelineTrackPlaybackListener;
import com.director.timeline.playback.TimelinePlaybackLifecycle;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.snapping.TimelineSnapSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Timeline 数据模型（v7.4 统一真相源）
 * <p>
 * 负责管理时间轴的所有业务数据，与 UI 渲染完全解耦
 * <p>
 * 架构改进：
 * - ✅ 单一真相源：TimelineModel 拥有所有数据，不再委托
 * - ✅ 消除单例依赖：不依赖旧 AnimationState 或 core 播放路径
 * - ✅ 完全自洽：模型管理自己的状态
 * - ✅ 易于测试：无全局依赖
 * 
 * @author Director Team
 * @version 7.4
 */
public class TimelineModel implements ITimelineProject, ActorTimelineSource {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineModel.class);

    private float frameRate = DirectorConfig.getDefaultFrameRate();
    private int timeUnit = 0;
    // ========== 核心动画状态（现在直接拥有）==========
    private long actorEditContextRevision;
    private long projectRevision;
    /** C3-01: 单调递增的持久化内容编辑版本号（仅内容/参数变更递增；播放、拖动、缩放、选区绝不递增）。 */
    private final java.util.concurrent.atomic.AtomicLong editRevision = new java.util.concurrent.atomic.AtomicLong(0L);

    /** Changes when the active project's contents are replaced or reset. */
    public long getProjectRevision() { return projectRevision; }
    /** Monotonic revision of persistent timeline content edits (excludes playback/scrub/zoom/selection). */
    public long getEditRevision() { return editRevision.get(); }
    /** Explicitly records a persistent timeline content edit (e.g. clip/keyframe drag from UI). */
    public long bumpEditRevision() { return editRevision.incrementAndGet(); }
    /** Transient gesture invalidation; never serialized or used to guard committed undo commands. */
    public long getActorEditContextRevision() { return actorEditContextRevision; }
    @Override public void invalidateActorEditContext() { actorEditContextRevision++; }
    private void selectionChanged(java.util.Set<Object> before, Object previousLast) {
        if(!before.equals(selectedItems) || previousLast != lastClickedItem) actorEditContextRevision++;
    }
    private boolean playing = false;
    /** High-precision playhead; {@link #getCurrentTime()} exposes float for existing samplers. */
    private double currentTime = 0.0;
    private long audioSeekRevision;
    public long getAudioSeekRevision() { return audioSeekRevision; }
    @Override public long getEventSeekRevision() { return audioSeekRevision; }
    /** Bumps whenever playing flips via model APIs (including scrub-forced stop). */
    private long playbackStateRevision;
    public long getPlaybackStateRevision() { return playbackStateRevision; }
    /**
     * Bumps on editor seek, scrub edges, speed/range changes — clears preview catch-up debt.
     * Not bumped by {@link #advancePlaybackTime(float)} / {@link #advancePlaybackTimePrecise(double)}.
     */
    private long playbackClockEpoch;
    public long getPlaybackClockEpoch() { return playbackClockEpoch; }

    /** Playback progression is distinct from an editor seek. */
    public void advancePlaybackTime(float time) {
        advancePlaybackTimePrecise(time);
    }

    /** Double-precision playback progression without seek / clock-epoch side effects. */
    public void advancePlaybackTimePrecise(double time) {
        long seekRevision = audioSeekRevision;
        long clockEpoch = playbackClockEpoch;
        setCurrentTimePrecise(time);
        audioSeekRevision = seekRevision;
        playbackClockEpoch = clockEpoch;
    }

    /** 默认工程时长（秒），同时作为 C3-07 非空工程判定基线。 */
    public static final float DEFAULT_DURATION = 20.0f;

    private float duration = DEFAULT_DURATION; // 默认持续时间
    private boolean loopEnabled = false; // 循环播放
    private float playbackSpeed = 1.0f; // 播放速度倍率（0.5x/1x/2x/3x...）
    private boolean scrubbing = false; // 是否正在拖动播放头
    private Float inPoint = null; // 播放入点（null 表示未设置）
    private Float outPoint = null; // 播放出点（null 表示未设置）
    // 持久化反序列化期间抑制写回，避免加载过程中的 setter 触发空数据覆盖存档。
    private boolean suppressPersistenceWrites = false;
    /**
     * After a partial recovery (skipped damaged tracks/clips), refuse to overwrite the primary
     * timeline file until the user confirms overwrite and that save succeeds.
     */
    private boolean recoveredPartialLoad = false;
    /** Absolute path of the timeline file that entered partial recovery; null if unknown. */
    private java.nio.file.Path recoveredTimelineFile = null;
    /** One-shot authorization for a single confirmed overwrite attempt; cleared after the attempt. */
    private boolean recoveredOverwriteAuthorized = false;
    
    // ========== 视图状态（由外部注入）==========
    private final TimelineViewportState viewportState;
    
    // ========== 吸附设置（统一配置系统）==========
    private final TimelineSnapSettings snapSettings = new TimelineSnapSettings();

    private TimelineTrackPlaybackListener trackPlaybackListener = TimelineTrackPlaybackListener.NOOP;
    private TimelineAudioLoadHook audioLoadHook = TimelineAudioLoadHook.NOOP;
    private TimelinePlaybackLifecycle playbackLifecycle = TimelinePlaybackLifecycle.NOOP;
    
    // ========== 轨道数据 ==========
    private final List<TimelineTrack> tracks = new CopyOnWriteArrayList<>();
    /** Stable unmodifiable view — identity-sensitive callers (e.g. DeleteTrackCommand) may compare to this. */
    private final List<TimelineTrack> tracksView = java.util.Collections.unmodifiableList(tracks);
    /** 持久化记录的激活摄像机轨道稳定 ID（仅用于保存/恢复/快照，运行时权威仍为 TimelineCameraController）。 */
    private java.util.UUID activeCameraTrackId;

    public java.util.UUID getActiveCameraTrackId() {
        return activeCameraTrackId;
    }

    public void setActiveCameraTrackId(java.util.UUID activeCameraTrackId) {
        this.activeCameraTrackId = activeCameraTrackId;
    }
    private Object voxelSession = new Object();
    public Object voxelSession() { return voxelSession; }
    private List<com.director.core.voxel.VoxelAsset> voxelAssets = List.of();
    public List<com.director.core.voxel.VoxelAsset> getVoxelAssets() { return voxelAssets; }
    public void setVoxelAssets(List<com.director.core.voxel.VoxelAsset> values) {
        voxelAssets = com.director.core.voxel.VoxelAsset.checked(values);
    }

    private final List<com.director.lighting.PointLight> pointLights = new ArrayList<>();
    
    // ========== 标记数据（全局标记，不属于任何轨道）==========
    private final List<TimelineMarker> markers = new ArrayList<>();
    
    // ========== 性能优化：缓存动态时长 ==========
    private float cachedDynamicDuration = 0f;
    private boolean isDurationDirty = true; // 初始时需要计算
    
    // ========== 统一的选择状态（单一真相源）==========
    private final Set<Object> selectedItems = new HashSet<>();  // 可以是 Keyframe, Clip 等（使用 Set 避免重复）
    private Object lastClickedItem = null;
    private boolean multiSelectMode = false;  // Ctrl 键是否按下
    
    // ========== 模型变更监听器系统 ==========
    /**
     * 模型变更监听器接口
     */
    public interface ModelChangeListener {
        /**
         * 当模型数据发生变更时调用
         * @param changeType 变更类型（如 "clip_added", "track_deleted" 等）
         */
        void onModelChanged(String changeType);
    }
    
    private final List<ModelChangeListener> listeners = new CopyOnWriteArrayList<>();
    private final List<ActorTimelineSource.TrackStructureListener> trackStructureListeners = new CopyOnWriteArrayList<>();
    
    // ⭐ 性能优化：防止 notifyModelChanged 的无限循环
    private boolean isNotifyingListeners = false;
    private volatile long lastSaveTime = 0;
    private volatile Instant lastTimelineSave;
    private static final long MIN_SAVE_INTERVAL_MS = 1000; // 最小保存间隔：1秒（避免频繁保存导致崩溃）

    /**
     * 通知所有监听器模型已变更
     * @param changeType 变更类型
     */
    public void notifyModelChanged(String changeType) {
        if (!"model_changed".equals(changeType)
                && !"project_restored".equals(changeType)
                && !"timeline_reset".equals(changeType)) {
            editRevision.incrementAndGet();
        }
        // ⭐ 性能优化：防止监听器回调中再次调用 markDirty() 导致的无限循环
        if (isNotifyingListeners) {
            // 如果正在通知监听器，跳过本次通知（防止循环）
            return;
        }
        
        isNotifyingListeners = true;
        try {
            for (ModelChangeListener listener : listeners) {
                try {
                    listener.onModelChanged(changeType);
                } catch (RuntimeException e) {
                    LOGGER.warn("[TimelineModel] 监听器异常 (changeType={}): {}", changeType, e.getMessage());
                    LOGGER.debug("[TimelineModel] 监听器异常详情", e);
                }
            }
            // Phase 2.8-B / B06: timeline_reset / project_restored also invalidate track structure
            // so ActorRuntimeController rebuilds immediately instead of waiting for pruneDeadTracks.
            if ("track_added".equals(changeType) || "track_removed".equals(changeType) || "track_moved".equals(changeType)
                    || "timeline_reset".equals(changeType) || "project_restored".equals(changeType)) {
                for (ActorTimelineSource.TrackStructureListener listener : trackStructureListeners) {
                    try {
                        listener.onTrackStructureChanged();
                    } catch (RuntimeException e) {
                        LOGGER.warn("[TimelineModel] 轨道结构监听器异常: {}", e.getMessage());
                        LOGGER.debug("[TimelineModel] 轨道结构监听器异常详情", e);
                    }
                }
            }
        } finally {
            isNotifyingListeners = false;
        }
    }
    
    /**
     * 添加模型变更监听器
     * @param listener 要添加的监听器
     */
    public void addModelChangeListener(ModelChangeListener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }
    
    /**
     * 移除模型变更监听器
     * @param listener 要移除的监听器
     */
    public void removeModelChangeListener(ModelChangeListener listener) {
        if (listener != null) {
            listeners.remove(listener);
        }
    }

    @Override
    public void addTrackStructureListener(TrackStructureListener listener) {
        if (listener != null && !trackStructureListeners.contains(listener)) {
            trackStructureListeners.add(listener);
        }
    }

    @Override
    public void removeTrackStructureListener(TrackStructureListener listener) {
        if (listener != null) {
            trackStructureListeners.remove(listener);
        }
    }
    
    /**
     * 标记模型已变更（同时标记时长需要重新计算）
     * ⭐ 性能优化：添加防重复调用机制和节流保存
     */
    public void markDirty() {
        editRevision.incrementAndGet();
        // Offline sampling suppresses disk writes, but still needs an up-to-date animation tail.
        markDurationDirty();
        if (suppressPersistenceWrites) {
            return;
        }

        notifyModelChanged("model_changed");

        // ⭐ 性能优化：节流保存操作，避免频繁的文件 I/O 阻塞主线程
        long currentTime = System.currentTimeMillis();
        if (currentTime - lastSaveTime >= MIN_SAVE_INTERVAL_MS) {
            if (save()) {
                lastSaveTime = currentTime;
            }
        }
    }
    
    // ========== 构造函数 ==========
    public TimelineModel(TimelineViewportState viewportState) {
        this(viewportState, true);
    }

    /**
     * @param loadSavedData 是否在构造完成后读取当前世界的时间线存档。
     *                     持久化加载使用 {@code false} 创建暂存模型，避免递归读盘。
     */
    public TimelineModel(TimelineViewportState viewportState, boolean loadSavedData) {
        this.viewportState = viewportState != null ? viewportState : new TimelineViewportState();

        if (loadSavedData) {
            // C.2.3: always load into shared editor libraries — never the project overlay merge view.
            com.director.actor.rig.skeleton.CustomRigPersistence.loadFromWorld(
                    com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance());
            com.director.actor.rig.skeleton.BuiltInCustomRigs.registerDefaults();
            // Animation decoding resolves rig IDs, so skeleton definitions must already exist.
            com.director.actor.animation.asset.AnimationAssetPersistence.loadFromWorld(
                    com.director.actor.animation.asset.AnimationAssetLibrary.getEditorInstance());
            com.director.actor.model.CustomModelPersistence.loadFromWorld(
                    com.director.actor.model.CustomModelLibrary.getEditorInstance());
            com.director.actor.model.BuiltInCustomModels.registerDefaults();
            // Clip preset validation needs the project's animation purposes.
            if (TimelineModelPersistence.hasSavedData()) {
                lastTimelineSave = TimelineModelPersistence.loadFromFile(this, this.viewportState);
            }
        }
        // 如果没有保存的数据，轨道列表已初始化为空，时间线为空
    }
    
    /**
     * 保存当前时间线数据
     *
     * @return 时间线与 Actor 数据是否均成功落盘
     */
    public boolean save() {
        if (suppressPersistenceWrites) {
            return true;
        }
        if (recoveredPartialLoad && !recoveredOverwriteAuthorized) {
            LOGGER.warn("[TimelineModel] Refusing to save: project was partially recovered; confirm overwrite before replacing the primary file");
            return false;
        }

        // Prefer the bound recovered primary so confirmation cannot write a different world file.
        boolean timelineOk = recoveredTimelineFile != null
                ? TimelineModelPersistence.saveToFile(this, viewportState, recoveredTimelineFile)
                : TimelineModelPersistence.saveToFile(this, viewportState);
        if (timelineOk) {
            lastTimelineSave = Instant.now();
        }
        // Coordinated project save must flush each project domain; enqueue-only is not enough.
        boolean actorOk = com.director.actor.ActorRegistryManager.saveImmediately();
        boolean pathOk = com.director.actor.path.ActorPathLibraryManager.saveImmediately();
        boolean animationAssetOk = com.director.actor.animation.asset.AnimationAssetPersistence.saveToWorld(
                com.director.actor.animation.asset.AnimationAssetLibrary.getEditorInstance());
        boolean customRigOk = com.director.actor.rig.skeleton.CustomRigPersistence.saveToWorld(
                com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance());
        boolean customModelOk = com.director.actor.model.CustomModelPersistence.saveToWorld(
                com.director.actor.model.CustomModelLibrary.getEditorInstance());
        boolean allOk = timelineOk && actorOk && pathOk && animationAssetOk && customRigOk && customModelOk;
        if (!allOk) {
            LOGGER.warn(
                    "[TimelineModel] Project save incomplete: timeline={} actors={} paths={} animations={} rigs={} models={}",
                    timelineOk, actorOk, pathOk, animationAssetOk, customRigOk, customModelOk);
        }
        return allOk;
    }

    /** Clears one-shot overwrite authorization after a failed confirmed save attempt. */
    public void revokeRecoveredOverwriteAuthorization() {
        recoveredOverwriteAuthorized = false;
    }

    public boolean isRecoveredPartialLoad() {
        return recoveredPartialLoad;
    }

    public boolean isRecoveredOverwriteAuthorized() {
        return recoveredOverwriteAuthorized;
    }

    public java.nio.file.Path getRecoveredTimelineFile() {
        return recoveredTimelineFile;
    }

    /** Marks that load skipped damaged data; blocks primary overwrite until a confirmed successful save. */
    public void markRecoveredPartialLoad(java.nio.file.Path timelineFile) {
        this.recoveredPartialLoad = true;
        this.recoveredTimelineFile = timelineFile == null ? null : timelineFile.toAbsolutePath().normalize();
        this.recoveredOverwriteAuthorized = false;
    }

    /** @deprecated use {@link #markRecoveredPartialLoad(java.nio.file.Path)} */
    @Deprecated
    public void markRecoveredPartialLoad() {
        markRecoveredPartialLoad(null);
    }

    /**
     * User confirmed overwrite intent for the bound recovered file.
     * Does not clear recovery protection or SaveGuard — that happens only after a successful write.
     */
    public void authorizeRecoveredOverwrite() {
        if (!recoveredPartialLoad) {
            return;
        }
        this.recoveredOverwriteAuthorized = true;
    }

    /**
     * Clears recovery context after a successful write to the bound recovered file.
     * Does not dismiss unrelated PersistenceSaveStatus failures from other sources.
     */
    public void completeRecoveredOverwrite(java.nio.file.Path writtenFile) {
        java.nio.file.Path written = writtenFile == null ? null : writtenFile.toAbsolutePath().normalize();
        if (recoveredTimelineFile != null && written != null && !recoveredTimelineFile.equals(written)) {
            LOGGER.warn("[TimelineModel] Ignoring recovery completion for unbound file {} (bound {})",
                    written, recoveredTimelineFile);
            return;
        }
        java.nio.file.Path guardTarget = recoveredTimelineFile != null ? recoveredTimelineFile : written;
        recoveredPartialLoad = false;
        recoveredOverwriteAuthorized = false;
        recoveredTimelineFile = null;
        TimelineModelPersistence.clearSaveGuard(guardTarget);
        com.director.persistence.PersistenceSaveStatus.reportSuccess(
                com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE,
                com.director.persistence.PersistenceSaveStatus.SOURCE_TIMELINE);
    }

    /** Clears in-memory recovery flags without touching SaveGuard for other files. */
    public void clearRecoveryContext() {
        recoveredPartialLoad = false;
        recoveredOverwriteAuthorized = false;
        recoveredTimelineFile = null;
    }

    /**
     * @deprecated Prefer {@link #authorizeRecoveredOverwrite()} then a successful {@link #save()}.
     * Kept for callers that previously cleared protection before writing; now only authorizes.
     */
    @Deprecated
    public void acknowledgeRecoveredLoad() {
        authorizeRecoveredOverwrite();
    }

    public Instant getLastTimelineSave() {
        return lastTimelineSave;
    }

    /**
     * 设置是否抑制持久化写入（仅供持久化层在加载阶段使用）。
     */
    public boolean isSuppressPersistenceWrites() { return suppressPersistenceWrites; }

    public void setSuppressPersistenceWrites(boolean suppress) {
        this.suppressPersistenceWrites = suppress;
    }


    /**
     * 提交一个已完成反序列化和校验的暂存模型。
     *
     * <p>所有可能失败的 DTO 校验都必须在调用前完成。本方法先复制集合与设置，
     * 再一次性替换 live model 的持久化状态，不创建新的 {@code TimelineModel}，
     * 也不触发加载过程中的自动保存。调用方负责在提交后重建音频链接。</p>
     */
    public void commitRestoredState(TimelineModel restored, TimelineViewportState targetViewport) {
        if (restored == null || restored == this) {
            throw new IllegalArgumentException("必须提交一个独立的暂存时间线模型");
        }

        // 预计算提交内容；此后不再执行 DTO 校验或可能拒绝数据的模型操作。
        List<TimelineTrack> previousTracks = List.copyOf(tracks);
        List<TimelineTrack> restoredTracks = List.copyOf(restored.tracks);
        List<com.director.lighting.PointLight> restoredLights = List.copyOf(restored.pointLights);
        List<TimelineMarker> restoredMarkers = List.copyOf(restored.markers);
        TimelineSnapSettings restoredSnapSettings = new TimelineSnapSettings();
        restoredSnapSettings.copyFrom(restored.snapSettings);
        float restoredPixelsPerSecond = restored.viewportState.getPixelsPerSecond();
        float restoredScrollX = restored.viewportState.getScrollX();

        tracks.clear();
        tracks.addAll(restoredTracks);
        this.activeCameraTrackId = restored.activeCameraTrackId;
        for (TimelineTrack track : previousTracks) {
            if (track != null && track.getOwnerModel() == this) {
                track.setOwnerModel(null);
            }
        }
        voxelSession = new Object();
        voxelAssets = restored.voxelAssets;
        pointLights.clear();
        lightGroups.clear();
        pointLights.addAll(restoredLights);
        lightGroups.putAll(restored.lightGroups);
        markers.clear();
        markers.addAll(restoredMarkers);

        for (TimelineTrack track : tracks) {
            track.setOwnerModel(this);
        }
        frameRate = restored.frameRate;
        timeUnit = restored.timeUnit;
        duration = restored.duration;
        loopEnabled = restored.loopEnabled;
        playbackSpeed = restored.playbackSpeed;
        inPoint = restored.inPoint;
        outPoint = restored.outPoint;
        currentTime = Math.max(0.0, restored.currentTime);
        playing = false;
        snapSettings.copyFrom(restoredSnapSettings);
        cachedDynamicDuration = 0f;
        isDurationDirty = true;

        selectedItems.clear();
        lastClickedItem = null;
        multiSelectMode = false;
        projectRevision++;
        actorEditContextRevision++;
        audioSeekRevision++;

        TimelineViewportState viewport = targetViewport != null ? targetViewport : this.viewportState;
        viewport.setPixelsPerSecond(restoredPixelsPerSecond);
        viewport.setScrollX(restoredScrollX);

        // 使用既有轨道结构事件通知 UI/音频采样器一次，避免提交前暴露部分状态。
        notifyModelChanged("track_added");
        // Content identity changed in-place: command history must drop stale model-A commands.
        notifyModelChanged("project_restored");
    }

    public void setClipSoundCollector(TimelineClipSoundCollector collector) {
        TimelineClipSoundCollector clipSoundCollector = collector != null ? collector : TimelineClipSoundCollector.NOOP;
        TimelineTrack.setClipSoundCollector(clipSoundCollector);
    }

    public void setTrackPlaybackListener(TimelineTrackPlaybackListener listener) {
        this.trackPlaybackListener = listener != null ? listener : TimelineTrackPlaybackListener.NOOP;
    }

    public void setAudioLoadHook(TimelineAudioLoadHook hook) {
        this.audioLoadHook = hook != null ? hook : TimelineAudioLoadHook.NOOP;
    }

    public void setPlaybackLifecycle(TimelinePlaybackLifecycle lifecycle) {
        this.playbackLifecycle = lifecycle != null ? lifecycle : TimelinePlaybackLifecycle.NOOP;
    }

    public TimelineAudioLoadHook getAudioLoadHook() {
        return audioLoadHook;
    }

    
    /**
     * 重新加载保存的数据
     */
    public void reload() {
        // 同时重新加载 ActorRegistry
        com.director.actor.ActorRegistry registry = 
            com.director.actor.ActorRegistryManager.getInstance();
        com.director.actor.persistence.ActorRegistryPersistence.loadFromFile(registry);
        com.director.actor.rig.skeleton.CustomRigPersistence.loadFromWorld(
                com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance());
        com.director.actor.rig.skeleton.BuiltInCustomRigs.registerDefaults();
        // Animation decoding resolves rig IDs, so skeleton definitions must already exist.
        com.director.actor.animation.asset.AnimationAssetPersistence.loadFromWorld(
                com.director.actor.animation.asset.AnimationAssetLibrary.getEditorInstance());
        com.director.actor.model.CustomModelPersistence.loadFromWorld(
                com.director.actor.model.CustomModelLibrary.getEditorInstance());
        com.director.actor.model.BuiltInCustomModels.registerDefaults();
        lastTimelineSave = TimelineModelPersistence.loadFromFile(this, viewportState);
    }

    /**
     * ⭐ 按“当前存档”重新加载（用于存档切换时：新存档为空；老存档恢复上次工程）。
     * <p>
     * 注意：如果当前存档没有任何保存文件，本方法会清空内存并保持空工程，避免把上一个存档的数据带过来。
     * </p>
     */
    public void reloadForCurrentWorld() {
        resetInMemoryToDefaults();

        try {
            com.director.actor.ActorRegistryManager.createNewRegistry();
        } catch (Exception e) {
            LOGGER.error("[TimelineModel] 切档重载 ActorRegistry 失败", e);
        }

        try {
            com.director.actor.path.ActorPathLibraryManager.reloadForCurrentWorld();
        } catch (Exception e) {
            LOGGER.error("[TimelineModel] 切档重载 ActorPathLibrary 失败", e);
        }

        com.director.actor.animation.asset.AnimationAssetLibrary assets =
                com.director.actor.animation.asset.AnimationAssetLibrary.getEditorInstance();
        assets.clear();
        com.director.actor.rig.skeleton.CustomRigLibrary customRigs =
                com.director.actor.rig.skeleton.CustomRigLibrary.getEditorInstance();
        customRigs.clear();
        com.director.actor.rig.skeleton.CustomRigPersistence.loadFromWorld(customRigs);
        com.director.actor.rig.skeleton.BuiltInCustomRigs.registerDefaults();
        com.director.actor.animation.asset.AnimationAssetPersistence.loadFromWorld(assets);

        com.director.actor.model.CustomModelLibrary customModels =
                com.director.actor.model.CustomModelLibrary.getEditorInstance();
        customModels.clear();
        com.director.actor.model.CustomModelPersistence.loadFromWorld(customModels);
        com.director.actor.model.BuiltInCustomModels.registerDefaults();
        if (TimelineModelPersistence.hasSavedData()) {
            lastTimelineSave = TimelineModelPersistence.loadFromFile(this, viewportState);
        }
    }

    /**
     * 仅重置内存状态（不删除/写入任何持久化文件）。
     * 用于“切换世界”这类场景：让 UI 从干净状态开始，然后再选择性加载该世界的存档。
     */
    /** Apply empty in-memory workspace after durable new-project COMMITTED proof (C.2.1-R1). */
    public void resetInMemoryToDefaults() {
        projectRevision++;
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        actorEditContextRevision++;
        clearRecoveryContext();
        lastTimelineSave = null;
        playing = false;
        scrubbing = false;
        loopEnabled = false;
        playbackSpeed = 1.0f;
        currentTime = 0.0;
        playbackClockEpoch++;
        playbackStateRevision++;
        frameRate = DirectorConfig.getDefaultFrameRate();
        timeUnit = 0;
        duration = 20.0f;
        inPoint = null;
        outPoint = null;
        cachedDynamicDuration = 0f;
        isDurationDirty = true;
        for (TimelineTrack track : tracks) {
            if (track != null && track.getOwnerModel() == this) {
                track.setOwnerModel(null);
            }
        }
        tracks.clear();
        this.activeCameraTrackId = null;
        voxelSession = new Object();
        voxelAssets = List.of();
        pointLights.clear();
        lightGroups.clear();
        audioSeekRevision++;
        notifyModelChanged("timeline_reset");
        markers.clear();
        selectedItems.clear();
        // World-shared AnimationAssetLibrary must survive "new project" / in-memory reset.
        // Clearing it here left RAM empty while animation_assets.json remained on disk (ACT-A-13).
        // True world switch rebinds via AnimationAssetPersistence.loadFromWorld / bindWorld.
        lastClickedItem = null;
        multiSelectMode = false;

        // 重置视图
        viewportState.setPixelsPerSecond(80f);
        viewportState.setScrollX(0f);
        viewportState.setScrollY(0f);

        // 重置吸附
        snapSettings.setEnabled(true);
        snapSettings.setSnapToGrid(true);
        snapSettings.setSnapToClipEdges(true);
        snapSettings.setSnapToKeyframes(true);
        snapSettings.setGridInterval(0.1f);
        snapSettings.setPixelThreshold(8f);

        // 断开摄像机驱动（避免切档瞬间残留状态）
        playbackLifecycle.onTimelineMemoryReset();
    }

    /**
     * 重置为全新的空时间线（用于新存档或“新建动画”）。
     */
    /**
     * 事务式重置为空工程：先在磁盘安全提交空工程（含旧文件备份与受控写提交），
     * 仅在磁盘提交成功后才清空实时内存模型与恢复上下文；失败时保留当前有效模型与 SAVE_GUARD。
     *
     * @return 是否成功重置
     */
    public boolean resetToEmpty() {
        java.nio.file.Path target = recoveredTimelineFile != null
                ? recoveredTimelineFile
                : com.director.timeline.persistence.TimelineModelPersistence.getTimelineFileForGuard();
        return resetToEmpty(target);
    }

    public boolean resetToEmpty(java.nio.file.Path targetFile) {
        if (!suppressPersistenceWrites && targetFile != null) {
            if (!com.director.timeline.persistence.TimelineModelPersistence.resetProjectFile(targetFile)) {
                return false;
            }
        }
        resetInMemoryToDefaults();
        com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
        return true;
    }
    
    // ========== 播放控制（现在直接管理自己的状态）==========
    
    public void play() {
        setPlaying(true);
    }
    
    public void pause() {
        setPlaying(false);
    }
    
    public void togglePlay() {
        boolean newState = !this.playing;
        setPlaying(newState);
    }

    @Override
    public float getFrameRate() {
        return frameRate;
    }

    @Override
    public void setFrameRate(float frameRate) {
        if (!Float.isFinite(frameRate)) {
            return;
        }
        this.frameRate = Math.clamp(frameRate, 1.0f, 240.0f);
        markDirty();
    }

    @Override
    public int getTimeUnit() {
        return timeUnit;
    }

    @Override
    public void setTimeUnit(int timeUnit) {
        this.timeUnit = Math.clamp(timeUnit, 0, 2);
        markDirty();
    }

    /**
     * 校验并一次性提交时间线设置，全部成功后才通知模型变更。
     */
    public boolean applySettings(float frameRate, int timeUnit, TimelineSnapSettings snapSettings) {
        if (!Float.isFinite(frameRate) || frameRate < 1.0f || frameRate > 240.0f
                || timeUnit < 0 || timeUnit > 2
                || snapSettings == null || !snapSettings.isValid()) {
            return false;
        }

        this.frameRate = frameRate;
        this.timeUnit = timeUnit;
        this.snapSettings.copyFrom(snapSettings);
        markDirty();
        return true;
    }
    
    public void jumpToStart() {
        setCurrentTime(0f);
    }
    
    public void jumpToEnd() {
        setCurrentTime(getDuration());
        setPlaying(false);
    }
    
    public boolean isLoopEnabled() {
        return loopEnabled;
    }
    
    public void setLoopEnabled(boolean loopEnabled) {
        if (this.loopEnabled == loopEnabled) {
            return;
        }
        this.loopEnabled = loopEnabled;
        markDirty();
    }

    public float getPlaybackSpeed() {
        return playbackSpeed;
    }

    public void setPlaybackSpeed(float playbackSpeed) {
        // NaN/Infinity bypass Math.clamp; reject non-finite so persistence and sampling stay clean.
        if (!Float.isFinite(playbackSpeed)) {
            return;
        }
        // 合理范围：防止 0 或负数导致卡死/倒放（如需倒放以后再单独实现）
        float clamped = Math.clamp(playbackSpeed, 0.1f, 8.0f);
        if (Math.abs(this.playbackSpeed - clamped) < 0.0001f) {
            return;
        }
        this.playbackSpeed = clamped;
        playbackClockEpoch++;
        markDirty();
    }

    public boolean hasInPoint() {
        return inPoint != null;
    }

    public boolean hasOutPoint() {
        return outPoint != null;
    }

    public float getInPoint() {
        return inPoint != null ? inPoint : 0f;
    }

    public float getOutPoint() {
        return outPoint != null ? outPoint : getDuration();
    }

    public void setInPoint(float point) {
        if (!Float.isFinite(point)) {
            return;
        }
        Float oldInPoint = inPoint;
        Float oldOutPoint = outPoint;
        float clamped = clamp(point, getDuration());
        inPoint = clamped;
        if (outPoint != null && outPoint < clamped) {
            outPoint = clamped;
        }
        if (currentTime < clamped) {
            setCurrentTime(clamped);
        }
        if (!java.util.Objects.equals(oldInPoint, inPoint) || !java.util.Objects.equals(oldOutPoint, outPoint)) {
            playbackClockEpoch++;
            markDirty();
        }
    }

    public void setOutPoint(float point) {
        if (!Float.isFinite(point)) {
            return;
        }
        Float oldOutPoint = outPoint;
        float clamped = clamp(point, getDuration());
        if (inPoint != null && clamped < inPoint) {
            clamped = inPoint;
        }
        outPoint = clamped;
        if (currentTime > clamped) {
            setCurrentTime(clamped);
        }
        if (!java.util.Objects.equals(oldOutPoint, outPoint)) {
            playbackClockEpoch++;
            markDirty();
        }
    }

    public void clearInOut() {
        if (inPoint == null && outPoint == null) {
            return;
        }
        inPoint = null;
        outPoint = null;
        playbackClockEpoch++;
        markDirty();
    }

    public float getPlaybackRangeStart() {
        return inPoint != null ? inPoint : 0f;
    }

    public float getPlaybackRangeEnd() {
        float start = getPlaybackRangeStart();
        float durationValue = getDuration();
        float end = outPoint != null ? outPoint : durationValue;
        end = Math.min(end, durationValue);
        return Math.max(start, end);
    }

    public void setZoom(float pps) {
        viewportState.setPixelsPerSecond(pps);
    }

    // ========== 坐标转换 ==========
    
    public float screenToTime(float mouseX, float contentX) {
        return screenToTime(mouseX, contentX, viewportState.getPixelsPerSecond());
    }
    
    private float screenToTime(float mouseX, float contentX, float pps) {
        return (mouseX - contentX + viewportState.getScrollX()) / pps;
    }
    
    // ========== 吸附配置 API（Director 统一风格）==========
    
    /**
     * 获取吸附配置对象（UI / 面板可以直接修改这里）
     * 
     * @return 吸附配置对象
     */
    public TimelineSnapSettings getSnapSettings() {
        return snapSettings;
    }

    /**
     * 像素吸附阈值（px）——给工具栏 / 设置面板使用
     * 
     * @return 像素吸附阈值
     */
    public float getSnapPixelThreshold() {
        return snapSettings.getPixelThreshold();
    }
    
    // ---------- 统一"是否启用"入口 ----------
    
    /**
     * 是否启用吸附系统（统一 API）
     * 
     * @return 是否启用吸附
     */
    public boolean isSnappingEnabled() {
        return snapSettings.isEnabled();
    }
    
    /**
     * 设置是否启用吸附系统
     * 
     * @param enabled 是否启用
     */
    public void setSnappingEnabled(boolean enabled) {
        if (snapSettings.isEnabled() == enabled) {
            return;
        }
        snapSettings.setEnabled(enabled);
        markDirty();
    }
    
    // ---------- 网格吸附（供 TimelineSnapping 调用） ----------
    
    /**
     * 吸附到网格（仅做数学运算，不检查开关）
     * 
     * <p>注意：此方法不检查吸附是否启用，仅执行数学运算。
     * 调用方应通过 {@link #isSnapToGridEnabled()} 检查是否启用网格吸附。
     * 
     * @param time 原始时间（秒）
     * @return 吸附后的时间（秒）
     */
    public float snapToGrid(float time) {
        float interval = snapSettings.getGridInterval();
        if (interval <= 0.0001f) return time;
        float n = Math.round(time / interval);
        return n * interval;
    }
    
    // ---------- 供 TimelineSnapping 查询的开关 ----------
    
    /**
     * 是否启用网格吸附（总开关 + 网格开关）
     * 
     * @return 是否启用网格吸附
     */
    public boolean isSnapToGridEnabled() {
        return snapSettings.isEnabled() && snapSettings.isSnapToGrid();
    }
    
    /**
     * 是否吸附片段边缘（总开关 + 片段边缘开关）
     * 
     * @return 是否吸附片段边缘
     */
    public boolean snapToClipEdges() {
        return snapSettings.isEnabled() && snapSettings.isSnapToClipEdges();
    }
    
    /**
     * 是否吸附关键帧（总开关 + 关键帧开关）
     * 
     * @return 是否吸附关键帧
     */
    public boolean snapToKeyframes() {
        return snapSettings.isEnabled() && snapSettings.isSnapToKeyframes();
    }
    
    // ====== 轨道访问（提供给吸附 / 命中检测使用）======
    
    /**
     * 返回全部轨道列表（只读视图）。
     * <p>修改轨道请使用 {@link #addTrack(TimelineTrack)}、{@link #insertTrack(int, TimelineTrack)}、
     * {@link #removeTrack(TimelineTrack)}，以便触发时长缓存、监听器与播放钩子。
     */
    public List<TimelineTrack> getAllTracks() {
        return tracksView;
    }
    
    // ========== 轨道管理 ==========
    
    public void addTrack(TimelineTrack track) {
        insertTrack(tracks.size(), track);
    }

    public void insertTrack(int index, TimelineTrack track) {
        tracks.add(Math.clamp(index, 0, tracks.size()), track);
        if (track != null) {
            track.setOwnerModel(this);
        }
        markDurationDirty(); // 轨道添加可能影响总时长
        notifyModelChanged("track_added"); // ⭐ 通知监听器（如 TimelineCameraController）轨道已添加
        trackPlaybackListener.onTrackAdded(track);
    }
    
    public void removeTrack(TimelineTrack track) {
        tracks.remove(track);
        if (track != null && track.getOwnerModel() == this) {
            track.setOwnerModel(null);
        }
        pruneDetachedSelection();
        markDurationDirtyAndReconcile(); // 轨道移除可能缩短有效时长
        notifyModelChanged("track_removed"); // ⭐ 通知监听器轨道已移除
        trackPlaybackListener.onTrackRemoved(track);
    }

    /**
     * Checks whether a timeline object (track, clip, path clip, keyframe, or marker) still belongs to this model.
     */
    public boolean containsSelectable(Object item) {
        if (item == null) {
            return false;
        }
        if (item instanceof TimelineTrack track) {
            return tracks.contains(track);
        }
        if (item instanceof TimelineClip clip) {
            TimelineTrack owner = findTrackForClip(clip);
            return owner != null && tracks.contains(owner);
        }
        if (item instanceof com.director.timeline.model.camera.path.CameraPathClip pathClip) {
            for (TimelineTrack t : tracks) {
                if (t != null && t.getCameraPathClips().contains(pathClip)) {
                    return true;
                }
            }
            return false;
        }
        if (item instanceof com.director.timeline.model.TimelineMarker marker) {
            return markers.contains(marker);
        }
        if (item instanceof com.director.timeline.model.clip.ClipKeyframe clipKf) {
            for (TimelineTrack t : tracks) {
                if (t == null) continue;
                for (TimelineClip c : t.getClips()) {
                    if (c != null && c.getClipKeyframes().contains(clipKf)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (item instanceof com.director.timeline.model.entity.EntityClip entityClip) {
            for (TimelineTrack t : tracks) {
                if (t == null) continue;
                for (TimelineClip c : t.getClips()) {
                    if (c instanceof com.director.timeline.model.entity.EntityTimelineClip etc
                            && etc.getEntityClip() == entityClip) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (item instanceof TimelineSelectable selectable) {
            for (TimelineTrack t : tracks) {
                if (t == null) continue;
                if (t.getAutomationKeyframes().contains(selectable)) {
                    return true;
                }
                if (selectable instanceof com.director.timeline.model.camera.CameraKeyframe camKf
                        && t.findCustomPathClipForKeyframe(camKf) != null) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    /**
     * Removes any detached tracks, clips, path clips, keyframes, or markers from {@code selectedItems}
     * and clears {@code lastClickedItem} if detached. Preserves all still-attached selections.
     *
     * @return {@code true} if at least one detached item was pruned
     */
    public boolean pruneDetachedSelection() {
        boolean changed = selectedItems.removeIf(item -> !containsSelectable(item));
        if (lastClickedItem != null && !containsSelectable(lastClickedItem)) {
            lastClickedItem = null;
            changed = true;
        }
        return changed;
    }
    
    public TimelineTrack getTrackAt(int index) {
        if (index >= 0 && index < tracks.size()) {
            return tracks.get(index);
        }
        return null;
    }

    /**
     * 返回轨道在列表中的索引。
     *
     * @return 索引；未找到时返回 -1
     */
    public int getTrackIndex(TimelineTrack track) {
        if (track == null) {
            return -1;
        }
        return tracks.indexOf(track);
    }

    /**
     * 将轨道从 {@code fromIndex} 移动到 {@code toIndex}。
     */
    public void moveTrack(int fromIndex, int toIndex) {
        if (fromIndex < 0 || fromIndex >= tracks.size()
                || toIndex < 0 || toIndex >= tracks.size()
                || fromIndex == toIndex) {
            return;
        }
        TimelineTrack track = tracks.remove(fromIndex);
        tracks.add(toIndex, track);
        notifyModelChanged("track_moved");
    }

    /**
     * 诊断历史工程中同一容器被多个 CONTAINER 片段绑定的冲突。
     * 结果完全由当前轨道与片段派生，不维护易失同步的缓存状态。
     */
    public java.util.Map<java.util.UUID, List<TimelineClip>> findDuplicateContainerClipConflicts() {
        java.util.Map<java.util.UUID, List<TimelineClip>> byContainer = new java.util.LinkedHashMap<>();
        for (TimelineTrack track : tracks) {
            if (track == null || track.getType() != TrackType.CONTAINER) {
                continue;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip == null || clip instanceof com.director.timeline.model.audio.AudioTimelineClip) {
                    continue;
                }
                java.util.UUID containerId = clip.getBoundContainerId();
                if (containerId != null) {
                    byContainer.computeIfAbsent(containerId, ignored -> new ArrayList<>()).add(clip);
                }
            }
        }
        java.util.Map<java.util.UUID, List<TimelineClip>> conflicts = new java.util.LinkedHashMap<>();
        for (var entry : byContainer.entrySet()) {
            if (entry.getValue().size() > 1) {
                conflicts.put(entry.getKey(), java.util.Collections.unmodifiableList(entry.getValue()));
            }
        }
        return java.util.Collections.unmodifiableMap(conflicts);
    }

    public boolean hasDuplicateContainerClipConflicts() {
        return !findDuplicateContainerClipConflicts().isEmpty();
    }
    
    // ========== 标记管理 ==========
    
    /**
     * 添加标记（全局标记，不属于任何轨道）
     */
    public void addMarker(TimelineMarker marker) {
        if (marker == null) {
            return;
        }
        markers.add(marker);
        notifyModelChanged("marker_added");
    }
    
    /**
     * 移除标记
     */
    public void removeMarker(java.util.UUID markerId) {
        markers.removeIf(m -> m.getId().equals(markerId));
        notifyModelChanged("marker_removed");
    }
    
    /**
     * 获取所有标记
     */
    public List<TimelineMarker> getMarkers() {
        return new ArrayList<>(markers);
    }

    /**
     * 获取轨道数量（语义方法）
     * 
     * @return 轨道数量
     */
    public int getTrackCount() {
        return tracks.size();
    }


    // ========== 片段查找（O(1) 高效操作）==========
    
    /**
     * 查找片段所在的轨道（O(1) 高效操作）。
     * 使用父引用实现超快查找，避免遍历整个数据结构。
     * @param clip 要查找的片段
     * @return 片段所属的轨道，如果片段未附加到轨道则返回 null
     */
    public TimelineTrack findTrackForClip(TimelineClip clip) {
        if (clip == null) return null;
        return clip.getParentTrack(); // O(1) 超高效！
    }
    
    /**
     * 查找自动化关键帧所在的轨道。
     * 遍历所有轨道查找包含该关键帧的轨道。
     * @param keyframe 要查找的关键帧
     * @return 关键帧所属的轨道，如果未找到则返回 null
     */
    public TimelineTrack findTrackForKeyframe(TimelineSelectable keyframe) {
        if (keyframe == null) {
            return null;
        }
        
        for (TimelineTrack track : tracks) {
            for (TimelineSelectable kf : track.getAutomationKeyframes()) {
                if (kf != null && kf.getId().equals(keyframe.getId())) {
                    return track;
                }
            }
            if (keyframe instanceof com.director.timeline.model.camera.CameraKeyframe cameraKeyframe
                    && track.findCustomPathClipForKeyframe(cameraKeyframe) != null) {
                return track;
            }
        }
        
        return null;
    }

    public com.director.timeline.model.camera.path.CustomPathClip findCustomPathClipForKeyframe(
            com.director.timeline.model.camera.CameraKeyframe keyframe) {
        if (keyframe == null) {
            return null;
        }
        for (TimelineTrack track : tracks) {
            com.director.timeline.model.camera.path.CustomPathClip clip = track.findCustomPathClipForKeyframe(keyframe);
            if (clip != null) {
                return clip;
            }
        }
        return null;
    }

    // ========== Clip 管理（语义方法，Director 风格）==========

    /**
     * 添加片段到轨道（语义方法）
     *
     * <p>将片段添加到指定轨道，并自动设置父引用。
     *
     * @param track 目标轨道
     * @param clip 要添加的片段
     */
    public void addClip(TimelineTrack track, TimelineClip clip) {
        if (track != null && clip != null) {
            if (track.addClip(clip)) {
                markDirty();
                markDurationDirty();
            }
        }
    }

    // ========== 工具方法 ==========
    
    private double clampPrecise(double v, float bound) {
        float b = bound;
        if (!Float.isFinite(b) || b < 0f) {
            b = 0f;
        }
        if (v < 0.0) {
            return 0.0;
        }
        if (v > b) {
            return b;
        }
        return v;
    }

    private float clamp(float v, float b) {
        if (!Float.isFinite(v) || !Float.isFinite(b) || b < 0f) {
            return 0f;
        }
        return Math.max(0f, Math.min(b, v));
    }
    
    // ========== Getters & Setters（直接管理自己的状态）==========
    
    /**
     * 获取播放状态
     */
    public boolean isPlaying() { 
        return this.playing; 
    }
    
    /**
     * 设置播放状态
     * 
     * <p>⭐ 摄像机模式切换：
     * <ul>
     *   <li>播放开始时通知 TimelineCameraController 进入播放模式</li>
     *   <li>播放停止时通知 TimelineCameraController 停止播放</li>
     * </ul>
     */
    public void setPlaying(boolean playing) {
        boolean wasPlaying = this.playing;
        if (playing && this.scrubbing) {
            // Playing and scrubbing are mutually exclusive in both directions.
            this.scrubbing = false;
            actorEditContextRevision++;
        }
        if (this.playing != playing) actorEditContextRevision++;
        this.playing = playing;
        
        // ⭐ 关键修复：播放状态改变时通知摄像机控制器
        if (wasPlaying != playing) {
            playbackStateRevision++;
            com.director.timeline.playback.camera.TimelineCameraController controller = 
                com.director.timeline.playback.camera.TimelineCameraController.getInstance();
            
            if (playing) {
                // ⭐ UI 事件驱动：开始播放
                com.director.actor.runtime.ActorEditorOverrides.get().clearTransientPreviews();
                com.director.client.focus.WorldFocusService.getInstance().onPlaybackStarted();
                controller.startPlayback();
            } else {
                // ⭐ UI 事件驱动：停止播放
                controller.stopPlayback();
            }
        }
    }
    
    /**
     * 获取当前时间（float 采样兼容视图）
     */
    public float getCurrentTime() {
        return (float) this.currentTime;
    }

    /** High-precision playhead for accumulation / export alignment. */
    public double getCurrentTimePrecise() {
        return this.currentTime;
    }
    
    /**
     * 设置当前时间（自动限制在有效范围内）
     */
    public void setCurrentTime(float currentTime) {
        setCurrentTimePrecise(currentTime);
    }

    /** Editor/export seek with double precision; bumps seek + clock epoch when the value changes. */
    public void setCurrentTimePrecise(double currentTime) {
        if (!Double.isFinite(currentTime)) {
            return;
        }
        double nextTime = clampPrecise(currentTime, getDuration());
        if (Double.compare(this.currentTime, nextTime) != 0) {
            actorEditContextRevision++;
            audioSeekRevision++;
            playbackClockEpoch++;
        }
        this.currentTime = nextTime;
    }
    
    /**
     * 获取是否正在拖动播放头（scrubbing）
     */
    public boolean isScrubbing() {
        return this.scrubbing;
    }
    
    /**
     * 设置是否正在拖动播放头（scrubbing）
     * 
     * <p>⭐ UI 状态管理：
     * <ul>
     *   <li>scrubbing 和 playing 应该是互斥的</li>
     *   <li>UI 层负责设置此状态，CameraController 根据此状态控制摄像机</li>
     * </ul>
     */
    public void setScrubbing(boolean scrubbing) {
        boolean wasScrubbing = this.scrubbing;
        if (wasScrubbing != scrubbing) {
            actorEditContextRevision++;
            playbackClockEpoch++;
        }
        if (scrubbing && this.playing) {
            // scrubbing 和 playing 互斥，如果开始 scrubbing，先停止播放
            actorEditContextRevision++;
            this.playing = false;
            playbackStateRevision++;
            com.director.timeline.playback.camera.TimelineCameraController.getInstance().onPlaybackStopped();
        }
        this.scrubbing = scrubbing;
        if (wasScrubbing && !scrubbing && !this.playing) {
            com.director.timeline.playback.camera.TimelineCameraController.getInstance()
                    .endScrubbing((float) currentTime);
        }
    }
    
    /**
     * 获取持续时间（取用户设定值和片段最大结束时间中的较大值）
     * 使用缓存机制避免频繁重新计算，提升性能。
     * 这样既能自动适应片段长度，又允许用户手动设置更长的时长
     * 
     * <p>★ 功能：当片段的长度超过预定义的时长时，总时长自动扩张到片段的末尾
     */
    public float getDuration() {
        refreshDurationCache();
        // Effective duration is max(user floor, clip extent). Do not permanently raise the user
        // floor on expand — otherwise deleting the longest clip cannot shrink the timeline.
        // Playhead / In-Out correction belongs in {@link #reconcilePlaybackBounds()}, not this getter.
        return Math.max(this.duration, this.cachedDynamicDuration);
    }

    private void refreshDurationCache() {
        if (isDurationDirty) {
            this.cachedDynamicDuration = calculateDynamicDuration();
            this.isDurationDirty = false;
        }
    }

    /**
     * After structural edits that may shrink effective duration, clamp playhead and In/Out through
     * normal state paths so Seek / edit-context revisions stay consistent.
     */
    public void reconcilePlaybackBounds() {
        float effective = getDuration();
        boolean pointsChanged = false;
        if (inPoint != null && inPoint > effective) {
            inPoint = effective;
            pointsChanged = true;
        }
        if (outPoint != null && outPoint > effective) {
            outPoint = effective;
            pointsChanged = true;
        }
        if (pointsChanged) {
            markDirty();
        }
        if (currentTime > effective) {
            setCurrentTime(effective);
        }
    }
    
    /**
     * 动态计算持续时间：遍历所有轨道和片段，找到最大的结束时间
     * @return 最大的片段结束时间，如果没有片段则返回 0
     */
    private float calculateDynamicDuration() {
        float maxEndTime = 0f;
        
        for (TimelineTrack track : tracks) {
            // 轨道级关键帧（摄像机/天气/时间/季节等）
            if (track != null) {
                for (TimelineSelectable kf : track.getAutomationKeyframes()) {
                    if (kf == null) continue;
                    maxEndTime = Math.max(maxEndTime, kf.getStartTime());
                }
                // 音频事件（音频轨道）
                if (track instanceof com.director.timeline.model.audio.AudioTrack at) {
                    for (com.director.timeline.model.audio.AudioEvent e : at.getEvents()) {
                        if (e == null) continue;
                        maxEndTime = Math.max(maxEndTime, e.getStartTime());
                    }
                }
            }

            if (track != null) {
                for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
                    if (pathClip == null) continue;
                    maxEndTime = Math.max(maxEndTime, pathClip.getEndTime());
                    if (pathClip instanceof com.director.timeline.model.camera.path.CustomPathClip customPathClip) {
                        for (com.director.timeline.model.camera.CameraKeyframe keyframe : customPathClip.getKeyframes()) {
                            if (keyframe == null) continue;
                            maxEndTime = Math.max(maxEndTime, keyframe.getTime());
                        }
                    }
                }
                for (TimelineClip clip : track.getClips()) {
                    maxEndTime = Math.max(maxEndTime, clip.getEndTime());
                    if (track.getType() == TrackType.CONTAINER && clip.getBoundContainerId() != null) {
                        maxEndTime = Math.max(maxEndTime, clip.getEffectiveAnimationEndTime());
                        if (clip.isPostAnimationFadeEnabled()) {
                            maxEndTime = Math.max(maxEndTime, clip.getRestoreTime());
                        }
                    }
                    // clip 内关键帧（理论上应在 clip 范围内，但这里做兜底）
                    for (com.director.timeline.model.clip.ClipKeyframe kf : clip.getClipKeyframes()) {
                        if (kf == null) continue;
                        maxEndTime = Math.max(maxEndTime, kf.getTime());
                    }
                }
            }
        }
        
        return maxEndTime;
    }
    
    /**
     * 标记时长需要重新计算（当片段添加/删除/修改时调用）
     * 
     * <p>应该在以下情况下调用：
     * <ul>
     *   <li>片段添加/删除时</li>
     *   <li>片段移动时</li>
     *   <li>片段调整大小时（resize）</li>
     *   <li>片段时间范围改变时</li>
     * </ul>
     */
    public void markDurationDirty() {
        this.isDurationDirty = true;
    }

    /** Marks duration dirty and reconciles playhead / In-Out if the effective length shrank. */
    public void markDurationDirtyAndReconcile() {
        markDurationDirty();
        reconcilePlaybackBounds();
    }
    
    /**
     * 设置持续时间（用户手动设置）
     * 
     * <p>注意：如果动态计算的时长大于此值，实际时长会使用动态值
     */
    public void setDuration(float duration) {
        if (!Float.isFinite(duration)) {
            return;
        }
        this.duration = Math.max(0.1f, duration);
        // User floor change may shrink effective length — reconcile via normal Seek paths.
        markDurationDirtyAndReconcile();
        markDirty();
    }
    
    public TimelineViewportState getViewportState() {
        return viewportState;
    }

    public float getPixelsPerSecond() { return viewportState.getPixelsPerSecond(); }
    public float getScrollX() { return viewportState.getScrollX(); }
    public void setScrollX(float scrollX) { viewportState.setScrollX(scrollX); }

    
    private final java.util.Map<String,com.director.lighting.LightGroup> lightGroups = new java.util.LinkedHashMap<>();
    public java.util.Map<String,com.director.lighting.LightGroup> getLightGroups() { return java.util.Map.copyOf(lightGroups); }
    public com.director.lighting.LightGroup getLightGroup(String name) { return lightGroups.getOrDefault(name,com.director.lighting.LightGroup.DEFAULT); }
    public void setLightGroup(String name,com.director.lighting.LightGroup value) {
        if (value == null || value.equals(com.director.lighting.LightGroup.DEFAULT)) lightGroups.remove(name);
        else lightGroups.put(name,value);
        lightEditRevision.incrementAndGet();
        editRevision.incrementAndGet();
    }
    public List<com.director.lighting.PointLight> getPointLights() { return List.copyOf(pointLights); }
    public com.director.lighting.PointLight getPointLight(java.util.UUID id) {
        if (id == null) return null;
        for (int i = 0; i < pointLights.size(); i++) {
            var light = pointLights.get(i);
            if (id.equals(light.id())) return light;
        }
        return null;
    }
    /** Preview changes are committed by one StateChangeCommand when the gesture ends. */
    public void replacePointLight(java.util.UUID id, com.director.lighting.PointLight light) {
        if (light != null && !id.equals(light.id())) throw new IllegalArgumentException("Light ID mismatch");
        int index=-1;
        for (int i=0;i<pointLights.size();i++) if (pointLights.get(i).id().equals(id)) { index=i; break; }
        if (light == null) { if (index>=0) pointLights.remove(index); }
        else if (index>=0) pointLights.set(index,light);
        else pointLights.add(light);
        lightEditRevision.incrementAndGet();
        editRevision.incrementAndGet();
    }
    private final java.util.concurrent.atomic.AtomicLong lightEditRevision = new java.util.concurrent.atomic.AtomicLong(0);
    public long getLightEditRevision() { return lightEditRevision.get(); }
    /** Unmodifiable view — mutate via add/insert/removeTrack only. */
    public List<TimelineTrack> getTracks() {
        return tracksView;
    }
    
    /**
     * 获取当前选中的单个片段（便利方法）。
     * 如果选中了多个片段，则返回最后点击的那个（如果是片段的话）。
     * @return 选中的 TimelineClip，如果没有或选中的不是 Clip，则返回 null。
     */
    public TimelineClip getSelectedClip() {
        if (lastClickedItem instanceof TimelineClip && selectedItems.contains(lastClickedItem)) {
            return (TimelineClip) lastClickedItem;
        }
        // 作为备选，返回集合中的第一个 Clip
        return selectedItems.stream()
                .filter(TimelineClip.class::isInstance)
                .map(TimelineClip.class::cast)
                .findFirst()
                .orElse(null);
    }
    
    /**
     * 选择单个片段，这会覆盖当前的所有选择。
     * @param clip 要选择的片段，如果为 null 则清空选择。
     */
    public void setSelectedClip(TimelineClip clip) {
        var previousSelection = new java.util.HashSet<>(selectedItems);
        Object previousLast = lastClickedItem;
        try {
            selectedItems.clear();
            if (clip != null) {
                selectedItems.add(clip);
            }
            lastClickedItem = clip;

        } finally { selectionChanged(previousSelection,previousLast); }
    }
    
    // ========== v4.5 多选功能 ==========
    
    /**
     * 选择单个项目
     * @param item 要选择的项目（Keyframe, Clip等）
     * @param addToSelection 是否添加到选择（Ctrl键）
     */
    public void selectItem(Object item, boolean addToSelection) {
        var previousSelection = new java.util.HashSet<>(selectedItems);
        Object previousLast = lastClickedItem;
        try {
            if (item == null) {
                return;
            }

            if (addToSelection) {
                // 多选模式：切换选中状态
                if (selectedItems.contains(item)) {
                    selectedItems.remove(item);
                } else {
                    selectedItems.add(item);
                }
            } else {
                // 单选模式：清空后选中
                selectedItems.clear();
                selectedItems.add(item);
            }

            lastClickedItem = item;

        } finally { selectionChanged(previousSelection,previousLast); }
    }

    /**
     * 批量添加到选择。
     * @param items 要添加的项目
     * @param clearFirst 是否先清空现有选择（框选默认会清空，按住 Ctrl 则不清空）
     */
    public void addItemsToSelection(java.util.Collection<?> items, boolean clearFirst) {
        var previousSelection = new java.util.HashSet<>(selectedItems);
        Object previousLast = lastClickedItem;
        try {
            if (clearFirst) {
                selectedItems.clear();
            }
            if (items == null || items.isEmpty()) {
                if (clearFirst) {
                    lastClickedItem = null;
                }
                return;
            }
            Object last = null;
            for (Object it : items) {
                if (it == null) continue;
                selectedItems.add(it);
                last = it;
            }
            if (last != null) {
                lastClickedItem = last;
            }

        } finally { selectionChanged(previousSelection,previousLast); }
    }


    /**
     * 清除所有选择
     */
    public void clearSelection() {
        var previousSelection = new java.util.HashSet<>(selectedItems);
        Object previousLast = lastClickedItem;
        try {
            selectedItems.clear();
            lastClickedItem = null;

        } finally { selectionChanged(previousSelection,previousLast); }
    }

    /**
     * 获取所有选中的项目
     */
    public List<Object> getSelectedItems() {
        return new ArrayList<>(selectedItems);
    }
    
    /**
     * 获取选中项目的数量
     */
    public int getSelectedCount() {
        return selectedItems.size();
    }
    
    /**
     * 检查项目是否被选中
     */
    public boolean isSelected(Object item) {
        return selectedItems.contains(item);
    }

}
