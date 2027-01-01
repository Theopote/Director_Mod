package com.director.timeline.model;

import com.director.core.DirectorServices;
import com.director.timeline.audio.TimelineClipSoundCollector;
import com.director.timeline.layout.TimelineClipLayoutResolver;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CustomPathClip;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 时间线轨道（多类型支持）。
 * 包含多个 TimelineClip，支持容器片段与轨道级关键帧。
 */
public class TimelineTrack {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineTrack.class);

    private static volatile TimelineClipSoundCollector clipSoundCollector = TimelineClipSoundCollector.NOOP;

    public static void setClipSoundCollector(TimelineClipSoundCollector collector) {
        clipSoundCollector = collector != null ? collector : TimelineClipSoundCollector.NOOP;
    }

    private UUID id = UUID.randomUUID();
    private String name;
    private TrackType type;  // 轨道类型

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        if (id != null) {
            this.id = id;
        }
    }
    /** 所属模型；离线轨道在加入模型后也使用模型局部唯一性。 */
    private TimelineModel ownerModel;
    private final List<TimelineClip> clips = new ArrayList<>();
    private final List<TimelineClip> clipsView = Collections.unmodifiableList(clips);
    private final List<Float> clipEndPrefix = new ArrayList<>();
    private boolean clipOrderDirty;
    private boolean clipRangeIndexDirty = true;
    private final List<TimelineSelectable> automationKeyframes = new ArrayList<>();
    private boolean locked = false;
    private boolean visible = true;
    private int zOrder = 0;  // Z 轴排序
    private boolean muted = false;  // 静音（对音频轨道有效）
    private boolean solo = false;   // 独奏（只播放此轨道）
    private String boundContainerName;
    private String boundContainerId;
    
    // ========== 实体绑定信息（仅对演员轨道有效）==========
    /** 绑定的演员ID（用于标识这个轨道控制的是哪个演员） */
    private java.util.UUID boundActorId;
    
    /** 实体类型（仅对演员轨道有效） */
    private com.director.timeline.model.entity.EntityKeyframe.EntityType boundEntityType;

    /** 演员显示名称（如 "主角 Steve", "守卫 A"） */
    private String actorDisplayName;

    /** ActorTrack payload（仅对演员轨道有效，用于存储 EntityClip 系统） */
    private com.director.timeline.model.entity.ActorTrack actorTrackPayload;
    
    // ========== 摄像机属性（仅对摄像机轨道有效）==========
    /** 摄像机视口配置（画幅比例、安全区、预览分辨率等） */
    private CameraViewportProfile cameraViewportProfile;

    public void copyCameraViewportFrom(TimelineTrack source) {
        cameraViewportProfile = source.getCameraViewportProfile().copy();
    }
    private List<Float> cameraCutTimes = List.of();

    public List<Float> getCameraCutTimes() {
        return cameraCutTimes;
    }

    public void setCameraCutTimes(List<Float> times) {
        cameraCutTimes = times == null ? List.of() : times.stream()
                .filter(time -> time != null && Float.isFinite(time) && time >= 0)
                .distinct().sorted().toList();
    }
    private CameraKeyframe.SegmentPathType cameraDefaultInterpolation = CameraKeyframe.SegmentPathType.CATMULL_ROM;

    public CameraKeyframe.SegmentPathType getCameraDefaultInterpolation() {
        return cameraDefaultInterpolation;
    }

    public void setCameraDefaultInterpolation(CameraKeyframe.SegmentPathType interpolation) {
        cameraDefaultInterpolation = switch (interpolation == null ? CameraKeyframe.SegmentPathType.DEFAULT : interpolation) {
            case DEFAULT -> CameraKeyframe.SegmentPathType.CATMULL_ROM;
            case HOLD -> CameraKeyframe.SegmentPathType.STEP;
            default -> interpolation;
        };
    }
    
    /** 摄像机路径片段列表（仅对摄像机轨道有效，用于程序化路径生成） */
    private final List<CameraPathClip> cameraPathClips = new ArrayList<>();
    private boolean cameraPathOrderDirty;

    /**
     * 构造函数（默认为容器轨道）。
     */
    public TimelineTrack(String name) {
        this(name, TrackType.CONTAINER);
    }

    /**
     * 构造函数（指定轨道类型）。
     */
    public TimelineTrack(String name, TrackType type) {
        this.name = com.director.util.DisplayNames.clean(name);
        this.type = type != null ? type : TrackType.CONTAINER;
    }

    // ========== Clip 管理 ==========

    /**
     * 添加片段到轨道，并自动设置父引用。
     */
    public boolean addClip(TimelineClip clip) {
        if (!canAddClip(clip)) {
            return false;
        }
        attachClipInternal(clip);
        if (clip.getBoundContainerId() != null && type == TrackType.CONTAINER) {
            clipSoundCollector.collectAndAddSoundEvents(clip);
        }
        return true;
    }

    /**
     * 跨轨道移动已有片段时调用：保持片段身份与音频关联，不重新触发自动音频收集。
     */
    public boolean addMovedClip(TimelineClip clip) {
        if (!canAddClip(clip)) {
            return false;
        }
        attachClipInternal(clip);
        return true;
    }

    /**
     * 仅限持久化恢复历史工程中已存在的重复容器片段：保留用户数据，不静默删除，
     * 交由冲突诊断与播放层隔离处理。
     */
    public boolean addLegacyRestoredClip(TimelineClip clip) {
        if (clip == null || this.clips.contains(clip)) {
            return false;
        }
        if ((clip instanceof com.director.core.voxel.VoxelClip) != (type == TrackType.VOXEL)) return false;
        if ((clip instanceof com.director.atmosphere.ParticleEmitterClip) != (type == TrackType.PARTICLE)) return false;
        if ((clip instanceof com.director.dialogue.DialogueClip) != (type == TrackType.DIALOGUE)) return false;
        if ((clip instanceof com.director.lighting.LightTimelineClip) != (type == TrackType.LIGHT)) {
            return false;
        }
        boolean isAudioClip = clip instanceof com.director.timeline.model.audio.AudioTimelineClip;
        if (!isAudioClip && clip.getBoundContainerId() != null && this.type != TrackType.CONTAINER) {
            return false;
        }
        attachClipInternal(clip);
        return true;
    }

    private void attachClipInternal(TimelineClip clip) {
        this.clips.add(clip);
        clip.setParentTrack(this);
        clips.sort(Comparator.comparing(TimelineClip::getStartTime));
        clipOrderDirty = false;
        clipRangeIndexDirty = true;
        if (type == TrackType.CONTAINER && clip.getBoundContainerId() != null) {
            notifyContainerTimelineBindingChanged();
        }
        if (ownerModel != null) {
            ownerModel.bumpEditRevision();
            ownerModel.markDurationDirtyAndReconcile();
        }
    }

    private static void notifyContainerTimelineBindingChanged() {
        try {
            var svc = DirectorServices.get().containerTimeline();
            if (svc != null) {
                svc.invalidateContainerIdCache();
            }
        } catch (IllegalStateException ignored) {
            // Headless unit tests without initialized DirectorServices
        }
    }

    /**
     * 检查指定时间区间是否与本轨道其他片段重叠（排除 exclude 自身；首尾相接不算重叠）。
     */
    public boolean hasTimeOverlap(float startTime, float endTime, TimelineClip exclude) {
        final float eps = 0.001f;
        for (TimelineClip existing : clips) {
            if (existing == null || existing == exclude) {
                continue;
            }
            if (startTime < existing.getEndTime() - eps && endTime > existing.getStartTime() + eps) {
                return true;
            }
        }
        return false;
    }

    public boolean canAddClip(TimelineClip clip) {
        if (clip == null || this.clips.contains(clip)) {
            return false;
        }
        if ((clip instanceof com.director.core.voxel.VoxelClip) != (type == TrackType.VOXEL)) return false;
        if ((clip instanceof com.director.atmosphere.ParticleEmitterClip) != (type == TrackType.PARTICLE)) return false;
        if ((clip instanceof com.director.dialogue.DialogueClip) != (type == TrackType.DIALOGUE)) return false;
        if ((clip instanceof com.director.lighting.LightTimelineClip) != (type == TrackType.LIGHT)) {
            return false;
        }
        boolean isAudioClip = clip instanceof com.director.timeline.model.audio.AudioTimelineClip;
        if (!isAudioClip && clip.getBoundContainerId() != null) {
            if (this.type != TrackType.CONTAINER) {
                LOGGER.warn("[TimelineTrack] 拒绝添加容器片段到非容器轨道: clip={}, track={}",
                        clip.getLabel(), this.type);
                return false;
            }
            if (isContainerAlreadyOnOtherTimelineClip(clip)) {
                LOGGER.warn("[TimelineTrack] 容器 {} 已存在时间线片段，拒绝重复添加: clip={}",
                        clip.getBoundContainerId(), clip.getLabel());
                return false;
            }
        }
        return true;
    }

    /** Atomically restores a command snapshot without replaying audio collection. */
    public void replaceClips(List<TimelineClip> restoredClips) {
        Objects.requireNonNull(restoredClips, "restoredClips");
        var restored = new ArrayList<TimelineClip>(restoredClips);
        var identities = Collections.newSetFromMap(new IdentityHashMap<>());
        var boundContainers = new HashSet<UUID>();
        for (TimelineClip clip : restored) {
            if (clip == null || !identities.add(clip) || !isReplacementClipValid(clip, boundContainers)) {
                throw new IllegalStateException("Invalid clip snapshot for track " + name);
            }
        }
        for (TimelineClip clip : this.clips) {
            if (!identities.contains(clip)) clip.setParentTrack(null);
        }
        this.clips.clear();
        this.clips.addAll(restored);
        for (TimelineClip clip : restored) clip.setParentTrack(this);
        clips.sort(Comparator.comparing(TimelineClip::getStartTime));
        clipOrderDirty = false;
        clipRangeIndexDirty = true;
    }

    private boolean isReplacementClipValid(TimelineClip clip, Set<UUID> boundContainers) {
        if ((clip instanceof com.director.core.voxel.VoxelClip) != (type == TrackType.VOXEL)) return false;
        if ((clip instanceof com.director.atmosphere.ParticleEmitterClip) != (type == TrackType.PARTICLE)) return false;
        if ((clip instanceof com.director.dialogue.DialogueClip) != (type == TrackType.DIALOGUE)) return false;
        if ((clip instanceof com.director.lighting.LightTimelineClip) != (type == TrackType.LIGHT)) return false;
        if (clip instanceof com.director.timeline.model.audio.AudioTimelineClip
                || clip.getBoundContainerId() == null) return true;
        return type == TrackType.CONTAINER
                && boundContainers.add(clip.getBoundContainerId())
                && !isContainerAlreadyOnOtherTimelineClip(clip);
    }

    /**
     * 从轨道移除片段，并清除父引用。
     */
    public void removeClip(TimelineClip clip) {
        if (clip != null && this.clips.remove(clip)) {
            clip.setParentTrack(null); // 清除父引用
            clipRangeIndexDirty = true;
            if (type == TrackType.CONTAINER && clip.getBoundContainerId() != null) {
                notifyContainerTimelineBindingChanged();
            }
            if (ownerModel != null) {
                ownerModel.bumpEditRevision();
                ownerModel.markDurationDirtyAndReconcile();
            }
        }
    }

    void clipTimeChanged(TimelineClip clip) {
        if (clip != null) {
            clipOrderDirty = true;
            clipRangeIndexDirty = true;
            if (ownerModel != null) {
                ownerModel.bumpEditRevision();
                ownerModel.markDurationDirtyAndReconcile();
            }
        }
    }

    /**
     * DIR-052: true when {@code clip}'s current {@code boundContainerId} already belongs to
     * another live CONTAINER clip (same track or another CONTAINER track on the owner model).
     * Used by {@link TimelineClip#setBoundContainerId} so rebinding cannot bypass {@link #canAddClip}.
     */
    boolean hasConflictingContainerBinding(TimelineClip clip) {
        return isContainerAlreadyOnOtherTimelineClip(clip);
    }

    private boolean isContainerAlreadyOnOtherTimelineClip(TimelineClip candidate) {
        UUID containerId = candidate != null ? candidate.getBoundContainerId() : null;
        if (containerId == null) {
            return false;
        }
        for (TimelineClip existing : clips) {
            if (existing != null && existing != candidate && containerId.equals(existing.getBoundContainerId())) {
                return true;
            }
        }
        if (ownerModel != null) {
            for (TimelineTrack track : ownerModel.getTracks()) {
                if (track == null || track == this || track.getType() != TrackType.CONTAINER) {
                    continue;
                }
                for (TimelineClip existing : track.getClips()) {
                    if (existing != null && existing != candidate && containerId.equals(existing.getBoundContainerId())) {
                        return true;
                    }
                }
            }
            return false;
        }
        var service = DirectorServices.get().containerTimeline();
        for (TimelineClip existing : service.findClipsForContainer(containerId)) {
            if (existing != null && existing != candidate) {
                return true;
            }
        }
        return false;
    }

    void setOwnerModel(TimelineModel ownerModel) {
        this.ownerModel = ownerModel;
    }

    TimelineModel getOwnerModel() {
        return ownerModel;
    }

    /**
     * 查找指定时间点上的片段。
     *
     * @param time 时间点（秒）
     * @return 该时间点上的片段，如果没有则返回 null
     */
    public TimelineClip findClipAtTime(float time) {
        for (TimelineClip clip : clips) {
            if (clip != null && Float.compare(clip.getStartTime(), clip.getEndTime()) == 0
                    && Float.compare(time, clip.getStartTime()) == 0) {
                return clip;
            }
        }
        for (TimelineClip clip : clips) {
            if (clip != null && time >= clip.getStartTime() && time < clip.getEndTime()) {
                return clip;
            }
        }
        return null;
    }


    // ========== 轨道级关键帧（摄像机、天气、标记等）==========

    /**
     * 添加轨道级关键帧。
     */
    public void addAutomationKeyframe(TimelineSelectable keyframe) {
        if (keyframe == null) {
            return;
        }
        automationKeyframes.removeIf(k -> k.getId().equals(keyframe.getId()));
        automationKeyframes.add(keyframe);
        automationKeyframes.sort(Comparator.comparing(TimelineSelectable::getStartTime));
        if (ownerModel != null) {
            ownerModel.bumpEditRevision();
        }
    }

    /**
     * 移除轨道级关键帧。
     */
    public boolean removeAutomationKeyframe(UUID keyframeId) {
        if (keyframeId == null) {
            return false;
        }
        boolean removed = automationKeyframes.removeIf(k -> keyframeId.equals(k.getId()));
        if (removed && ownerModel != null) {
            ownerModel.bumpEditRevision();
        }
        return removed;
    }

    /**
     * 获取轨道上的所有关键帧。
     */
    public List<TimelineSelectable> getAutomationKeyframes() {
        return Collections.unmodifiableList(automationKeyframes);
    }

    public boolean hasAutomationKeyframes() {
        return !automationKeyframes.isEmpty();
    }

    // ========== Getters & Setters ==========

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = com.director.util.DisplayNames.clean(name);
    }

    public List<TimelineClip> getClips() {
        ensureClipOrder();
        return clipsView;
    }

    /** 返回与闭区间 [startTime, endTime] 相交的片段。 */
    public List<TimelineClip> getClipsInRange(float startTime, float endTime) {
        if (clips.isEmpty() || startTime > endTime || Float.isNaN(startTime) || Float.isNaN(endTime)) {
            return List.of();
        }
        ensureClipOrder();
        ensureClipRangeIndex();
        int last = upperBoundClipStart(endTime);
        int earliest = lowerBoundClipEndPrefix(startTime);
        if (earliest >= last) {
            return List.of();
        }
        List<TimelineClip> result = new ArrayList<>();
        for (int i = earliest; i < last; i++) {
            TimelineClip clip = clips.get(i);
            if (clip != null && clip.getEndTime() >= startTime) {
                result.add(clip);
            }
        }
        return result;
    }

    private void ensureClipOrder() {
        if (clipOrderDirty) {
            clips.sort(Comparator.comparing(TimelineClip::getStartTime));
            clipOrderDirty = false;
            clipRangeIndexDirty = true;
        }
    }

    private void ensureClipRangeIndex() {
        if (!clipRangeIndexDirty) {
            return;
        }
        clipEndPrefix.clear();
        float maxEnd = Float.NEGATIVE_INFINITY;
        for (TimelineClip clip : clips) {
            if (clip != null) {
                maxEnd = Math.max(maxEnd, clip.getEndTime());
            }
            clipEndPrefix.add(maxEnd);
        }
        clipRangeIndexDirty = false;
    }

    private int upperBoundClipStart(float time) {
        int low = 0;
        int high = clips.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (clips.get(mid).getStartTime() <= time) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    private int lowerBoundClipEndPrefix(float time) {
        int low = 0;
        int high = clipEndPrefix.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (clipEndPrefix.get(mid) < time) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    public boolean isLocked() {
        return locked;
    }

    public void setLocked(boolean locked) {
        this.locked = locked;
    }

    public boolean isVisible() {
        return visible;
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
    }

    public int getZOrder() {
        return zOrder;
    }

    public void setZOrder(int zOrder) {
        this.zOrder = zOrder;
    }

    public TrackType getType() {
        return type;
    }

    public void setType(TrackType type) {
        TrackType nextType = type != null ? type : TrackType.CONTAINER;
        if (nextType != this.type && (!clips.isEmpty() || !automationKeyframes.isEmpty()
                || !cameraPathClips.isEmpty())) {
            throw new IllegalStateException("Cannot change track type while it contains timeline items");
        }
        this.type = nextType;
    }

    public boolean isMuted() {
        return muted;
    }

    public void setMuted(boolean muted) {
        this.muted = muted;
    }

    public boolean isSolo() {
        return solo;
    }

    public void setSolo(boolean solo) {
        this.solo = solo;
    }

    public String getBoundContainerName() {
        return boundContainerName;
    }

    public void setBoundContainerName(String boundContainerName) {
        this.boundContainerName = (boundContainerName == null || boundContainerName.isBlank())
            ? null
            : boundContainerName.trim();
    }

    public String getBoundContainerId() {
        return boundContainerId;
    }

    public void setBoundContainerId(String boundContainerId) {
        this.boundContainerId = (boundContainerId == null || boundContainerId.isBlank())
            ? null
            : boundContainerId.trim();
    }

    // ========== ActorTrack payload getter/setter（仅对演员轨道有效）==========

    /**
     * 获取 ActorTrack payload。
     *
     * @return ActorTrack，如果未设置则返回 null
     */
    public com.director.timeline.model.entity.ActorTrack getActorTrackPayload() {
        return actorTrackPayload;
    }

    /**
     * 设置 ActorTrack payload。
     *
     * @param actorTrack ActorTrack
     */
    public void setActorTrackPayload(com.director.timeline.model.entity.ActorTrack actorTrack) {
        this.actorTrackPayload = actorTrack;
    }

    /**
     * 获取或创建 ActorTrack payload（如果不存在则创建）。
     *
     * @return ActorTrack
     */
    public com.director.timeline.model.entity.ActorTrack getOrCreateActorTrackPayload() {
        if (actorTrackPayload == null) {
            String displayName = actorDisplayName != null ? actorDisplayName : name;
            actorTrackPayload = new com.director.timeline.model.entity.ActorTrack(displayName);
            // 同步绑定信息
            if (boundActorId != null) {
                // 注意：ActorTrack 的 actorId 是自动生成的，这里只同步显示名称
            }
            if (boundEntityType != null) {
                // 可以在这里设置 EntityBinding
                com.director.timeline.model.entity.EntityBinding binding = 
                    new com.director.timeline.model.entity.EntityBinding();
                // 根据 boundEntityType 设置 entityTypeId（简化处理）
                binding.setEntityTypeId("minecraft:villager"); // 默认值
                actorTrackPayload.setBinding(binding);
            }
        }
        return actorTrackPayload;
    }

    // ========== 摄像机属性 getter/setter（仅对摄像机轨道有效）==========
    
    /**
     * 获取摄像机视口配置。
     *
     * @return CameraViewportProfile，如果未设置则返回默认值
     */
    public CameraViewportProfile getCameraViewportProfile() {
        if (cameraViewportProfile == null) {
            cameraViewportProfile = new CameraViewportProfile();
        }
        return cameraViewportProfile;
    }
    
    // ========== 摄像机路径片段管理（仅对摄像机轨道有效）==========
    
    /**
     * 获取摄像机路径片段列表
     */
    public List<CameraPathClip> getCameraPathClips() {
        ensureCameraPathOrder();
        return Collections.unmodifiableList(cameraPathClips);
    }
    
    /**
     * 添加路径片段
     */
    public void addCameraPathClip(CameraPathClip clip) {
        if (clip != null && !cameraPathClips.contains(clip)) {
            cameraPathClips.add(clip);
            clip.setTimeChangeListener(this::cameraPathTimeChanged);
            // 按开始时间排序
            cameraPathClips.sort(java.util.Comparator.comparingDouble(CameraPathClip::getStartTime));
            cameraPathOrderDirty = false;
            if (ownerModel != null) {
                ownerModel.bumpEditRevision();
                ownerModel.markDurationDirtyAndReconcile();
            }
        }
    }
    
    /**
     * 移除路径片段
     */
    public void removeCameraPathClip(CameraPathClip clip) {
        if (clip != null && cameraPathClips.remove(clip)) {
            clip.setTimeChangeListener(null);
            if (ownerModel != null) {
                ownerModel.bumpEditRevision();
                ownerModel.markDurationDirtyAndReconcile();
            }
        }
    }

    private void cameraPathTimeChanged() {
        cameraPathOrderDirty = true;
        if (ownerModel != null) {
            ownerModel.bumpEditRevision();
            ownerModel.markDurationDirtyAndReconcile();
        }
    }

    private void ensureCameraPathOrder() {
        if (cameraPathOrderDirty) {
            cameraPathClips.sort(java.util.Comparator.comparingDouble(CameraPathClip::getStartTime));
            cameraPathOrderDirty = false;
        }
    }
    
    /**
     * 查找指定时间点激活的路径片段
     */
    public CameraPathClip findActivePathClip(float timeSeconds) {
        ensureCameraPathOrder();
        for (CameraPathClip clip : cameraPathClips) {
            if (clip.isActiveAt(timeSeconds)) {
                return clip;
            }
        }
        return null;
    }

    /**
     * 查找指定时间点可写入关键帧的自定义路径片段。
     */
    public CustomPathClip findCustomPathClipAt(float timeSeconds) {
        ensureCameraPathOrder();
        for (CameraPathClip clip : cameraPathClips) {
            if (clip instanceof CustomPathClip custom && custom.isActiveAt(timeSeconds)) {
                return custom;
            }
        }
        return null;
    }

    public CustomPathClip findCustomPathClipForKeyframe(CameraKeyframe keyframe) {
        if (keyframe == null) {
            return null;
        }
        for (CameraPathClip clip : cameraPathClips) {
            if (clip instanceof CustomPathClip custom && custom.containsKeyframe(keyframe)) {
                return custom;
            }
        }
        return null;
    }

    public com.director.timeline.model.camera.path.OrthoPathClip findOrthoPathClipForKeyframe(
            com.director.timeline.model.camera.path.OrthoPathClip.OrthoKeyframe keyframe) {
        if (keyframe == null) {
            return null;
        }
        for (CameraPathClip clip : cameraPathClips) {
            if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho
                    && ortho.containsKeyframe(keyframe)) {
                return ortho;
            }
        }
        return null;
    }
    
    /**
     * 检查是否有路径片段
     */
    public boolean hasCameraPathClips() {
        return !cameraPathClips.isEmpty();
    }
    
    /**
     * ⭐ 检查 Path Clip 是否与其他 Path Clip 重叠（用于拖动/拉伸时的约束检查）
     * 
     * @param start 开始时间
     * @param end 结束时间
     * @param exclude 要排除的 Path Clip（通常是正在拖动的那个）
     * @return 如果存在重叠则返回 true
     */
    public boolean hasCameraPathOverlap(float start, float end, CameraPathClip exclude) {
        ensureCameraPathOrder();
        for (CameraPathClip clip : cameraPathClips) {
            if (clip == null || clip == exclude || !clip.isEnabled()) {
                continue;
            }
            float clipStart = clip.getStartTime();
            float clipEnd = clip.getEndTime();
            if (clipEnd <= clipStart) {
                continue;
            }
            // 检查是否有重叠：end > clipStart && start < clipEnd
            if (end > clipStart && start < clipEnd) {
                return true;
            }
        }
        return false;
    }

    /**
     * 检查容器/演员/音频等 {@link TimelineClip} 是否与其他片段重叠。
     */
    public boolean hasClipOverlap(float start, float end, TimelineClip exclude) {
        for (TimelineClip clip : clips) {
            if (clip == null || clip == exclude) {
                continue;
            }
            if (end > clip.getStartTime() && start < clip.getEndTime()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 解析不重叠的片段起点（就近贴在相邻片段前/后）。
     */
    public float resolveClipStartTime(float candidateStart, float length, TimelineClip exclude) {
        return TimelineClipLayoutResolver.resolveNearestStart(
                TimelineClipLayoutResolver.clipIntervalsOnTrack(this, exclude),
                candidateStart,
                length,
                0f);
    }

    /**
     * 解析不重叠的 Path Clip 起点。
     */
    public float resolvePathClipStartTime(float candidateStart, float length, CameraPathClip exclude) {
        return TimelineClipLayoutResolver.resolveNearestStart(
                TimelineClipLayoutResolver.pathClipIntervalsOnTrack(this, exclude),
                candidateStart,
                length,
                0f);
    }

}
