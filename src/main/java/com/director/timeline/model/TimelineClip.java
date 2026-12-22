package com.director.timeline.model;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.ContainerAnimationPreset;
import com.director.ui.util.UIUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.UUID;

/**
 * 时间线片段（Clip）v7.4 - 终极优化版
 * <p>
 * 表示轨道上的一个可编辑区域，包含关键帧。
 * 此版本针对性能、健壮性和封装性进行了优化。
 * <ul>
 *   <li>使用有序 {@link com.director.timeline.model.clip.ClipKeyframe} 列表管理关键帧。</li>
 *   <li>在构造函数和 Setter 中添加了验证，防止无效的时间状态 (startTime > endTime)。</li>
 *   <li>通过返回不可修改的集合视图，增强了封装性。</li>
 *   <li>自动裁剪越界关键帧，确保数据一致性。</li>
 *   <li>提供拷贝构造函数，符合 Java 惯例。</li>
 *   <li>使用 Stream API 实现现代化代码风格。</li>
 * </ul>
 * </p>
 *
 * @author Director Team
 * @version 7.4
 */
public class TimelineClip {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineClip.class);
    private static final float MINIMUM_LENGTH = 0.05f; // 定义最小片段长度常量
    private static final float DEFAULT_POST_ANIMATION_FADE_END = 2.0f;

    private UUID clipId = UUID.randomUUID();
    private String label;
    private float startTime;
    private float endTime;
    private int color;
    /** Clip 内关键帧（唯一数据源）。 */
    private final java.util.List<com.director.timeline.model.clip.ClipKeyframe> clipKeyframes = new java.util.ArrayList<>();

    // ========== 额外属性 ==========
    private ClipAnimationConfig animationConfig = ClipAnimationConfig.defaultConfig();
    private UUID boundContainerId = null;
    private String boundContainerName = null;
    private boolean autoFadePreviousClips = false;
    private float autoFadeOpacity = 0.35f;
    private boolean autoFadeOnlyOccluding = true;
    
    // ========== Post-Animation Fade 状态（问题2修复）==========
    /** 动画结束后的淡化开始时间（相对于有效动画完成时间，秒）*/
    private float postAnimationFadeStart = 0.0f;
    private boolean postAnimationFadeEnabled;
    
    /** 动画结束后的淡化结束时间（相对于有效动画完成时间，秒）。超过此时间后，方块恢复为最终透明度 */
    private float postAnimationFadeEnd = DEFAULT_POST_ANIMATION_FADE_END; // 默认在动画完成后2秒恢复
    
    /** 片段恢复为最终状态的绝对时间（有效动画完成时间 + postAnimationFadeEnd），缓存计算 */
    private transient Float cachedRestoreTime = null;
    
    // ========== 可见性关键帧（问题5修复）==========
    /** 可见性关键帧集合（按时间排序） */
    private final NavigableSet<VisibilityKeyframe> visibilityKeyframes = new TreeSet<>();
    
    // ========== 父引用（用于 O(1) 查找）==========
    private TimelineTrack parentTrack = null;

    public TimelineClip(String label, float startTime, float endTime, int color) {
        requireFinite(startTime, "Start time");
        requireFinite(endTime, "End time");
        if (startTime > endTime) {
            throw new IllegalArgumentException("Start time cannot be after end time.");
        }
        float normalizedEnd = Math.max(startTime + MINIMUM_LENGTH, endTime);
        requireFinite(normalizedEnd, "End time");
        requireFinite(normalizedEnd + DEFAULT_POST_ANIMATION_FADE_END, "Restore time");
        this.label = Objects.requireNonNull(label, "Label cannot be null");
        this.startTime = startTime;
        this.endTime = normalizedEnd;
        this.color = color;
    }

    /**
     * 拷贝构造函数。创建一个与另一个 TimelineClip 实例完全相同的新实例。
     * 这是 Java 中标准的对象复制模式。
     * @param other 要复制的源对象
     */
    public TimelineClip(TimelineClip other) {
        Objects.requireNonNull(other, "Source clip cannot be null");
        this.clipId = UUID.randomUUID();
        this.label = other.label;
        this.startTime = other.startTime;
        this.endTime = other.endTime;
        this.color = other.color;
        for (com.director.timeline.model.clip.ClipKeyframe kf : other.clipKeyframes) {
            if (kf != null) {
                this.clipKeyframes.add(kf.copy());
            }
        }
        this.animationConfig = other.animationConfig != null ? other.animationConfig.copy() : ClipAnimationConfig.defaultConfig();
        this.boundContainerId = other.boundContainerId;
        this.boundContainerName = other.boundContainerName;
        this.autoFadePreviousClips = other.autoFadePreviousClips;
        this.autoFadeOpacity = other.autoFadeOpacity;
        this.autoFadeOnlyOccluding = other.autoFadeOnlyOccluding;
        this.postAnimationFadeStart = other.postAnimationFadeStart;
        this.postAnimationFadeEnabled = other.postAnimationFadeEnabled;
        this.postAnimationFadeEnd = other.postAnimationFadeEnd;
        for (var key : other.visibilityKeyframes)
            this.visibilityKeyframes.add(new VisibilityKeyframe(key.getTime(), key.getAlpha(), key.getMode()));
    }

    public TimelineClip snapshot() {
        TimelineClip copy = new TimelineClip(this);
        copy.clipId = this.clipId;
        copy.clipKeyframes.clear();
        for (var keyframe : clipKeyframes) copy.clipKeyframes.add(keyframe.snapshot());
        copy.animationConfig = animationConfig.snapshot();
        return copy;
    }

    public void restoreStateFrom(TimelineClip source) {
        if (source == null || source == this) throw new IllegalArgumentException("A distinct clip snapshot is required");
        clipId = source.clipId != null ? source.clipId : UUID.randomUUID();
        label = source.label;
        startTime = source.startTime;
        endTime = source.endTime;
        color = source.color;
        clipKeyframes.clear();
        for (var keyframe : source.clipKeyframes) clipKeyframes.add(keyframe.snapshot());
        animationConfig.copyStateFrom(source.animationConfig);
        boundContainerId = source.boundContainerId;
        boundContainerName = source.boundContainerName;
        autoFadePreviousClips = source.autoFadePreviousClips;
        autoFadeOpacity = source.autoFadeOpacity;
        autoFadeOnlyOccluding = source.autoFadeOnlyOccluding;
        postAnimationFadeStart = source.postAnimationFadeStart;
        postAnimationFadeEnabled = source.postAnimationFadeEnabled;
        postAnimationFadeEnd = source.postAnimationFadeEnd;
        visibilityKeyframes.clear();
        for (var keyframe : source.visibilityKeyframes) visibilityKeyframes.add(keyframe.copy());
        cachedRestoreTime = null;
        notifyParentTrackTimeChanged();
    }

    public boolean hasSameStateAs(TimelineClip other) {
        if (other == null) return false;
        if (Float.compare(startTime, other.startTime) != 0 || Float.compare(endTime, other.endTime) != 0
                || color != other.color || !Objects.equals(label, other.label)
                || !Objects.equals(boundContainerId, other.boundContainerId)
                || !Objects.equals(boundContainerName, other.boundContainerName)
                || autoFadePreviousClips != other.autoFadePreviousClips
                || Float.compare(autoFadeOpacity, other.autoFadeOpacity) != 0
                || autoFadeOnlyOccluding != other.autoFadeOnlyOccluding
                || postAnimationFadeEnabled != other.postAnimationFadeEnabled
                || Float.compare(postAnimationFadeStart, other.postAnimationFadeStart) != 0
                || Float.compare(postAnimationFadeEnd, other.postAnimationFadeEnd) != 0
                || !visibilityKeyframes.equals(other.visibilityKeyframes)
                || clipKeyframes.size() != other.clipKeyframes.size()) return false;
        for (int i = 0; i < clipKeyframes.size(); i++) {
            var left = clipKeyframes.get(i);
            var right = other.clipKeyframes.get(i);
            if (!left.hasSameStateAs(right)) return false;
        }
        return animationConfig.hasSameValues(other.animationConfig);
    }

    // ========== 时间操作 ==========

    public float getLength() {
        return endTime - startTime;
    }

    public void setLength(float length) {
        requireFinite(length, "Length");
        float newEnd = this.startTime + Math.max(MINIMUM_LENGTH, length);
        requireFinite(newEnd, "End time");
        requireFinite(newEnd + postAnimationFadeEnd, "Restore time");
        this.endTime = newEnd;
        invalidateRestoreTimeCache();
        pruneOrphanedKeyframes(); // 确保关键帧在范围内
        notifyParentTrackTimeChanged();
    }

    /**
     * 设置片段的开始和结束时间，并自动验证。
     * @param newStart 新的开始时间
     * @param newEnd   新的结束时间
     */
    public void setTimeRange(float newStart, float newEnd) {
        requireFinite(newStart, "Start time");
        requireFinite(newEnd, "End time");
        requireFinite(newEnd - newStart, "Clip length");
        requireFinite(newEnd + postAnimationFadeEnd, "Restore time");
        if (newStart > newEnd) {
            throw new IllegalArgumentException("Start time cannot be after end time.");
        }
        this.cachedRestoreTime = null;
        this.startTime = newStart;
        this.endTime = newEnd;
        pruneOrphanedKeyframes(); // 确保关键帧在范围内
        notifyParentTrackTimeChanged();
    }

    /**
     * 移动整个片段（包括其内部的关键帧）
     * @param delta 时间偏移量
     */
    public void offsetTime(float delta) {
        requireFinite(delta, "Time offset");
        float newStart = this.startTime + delta;
        float newEnd = this.endTime + delta;
        requireFinite(newStart, "Start time");
        requireFinite(newEnd, "End time");
        requireFinite(newEnd - newStart, "Clip length");
        requireFinite(newEnd + postAnimationFadeEnd, "Restore time");
        for (com.director.timeline.model.clip.ClipKeyframe keyframe : this.clipKeyframes) {
            if (keyframe != null) requireFinite(keyframe.getTime() + delta, "Keyframe time");
        }
        this.cachedRestoreTime = null;
        this.startTime = newStart;
        this.endTime = newEnd;

        for (com.director.timeline.model.clip.ClipKeyframe kf : this.clipKeyframes) {
            if (kf != null) {
                kf.setTime(kf.getTime() + delta);
            }
        }
        this.clipKeyframes.sort(java.util.Comparator.comparing(com.director.timeline.model.clip.ClipKeyframe::getTime));
        notifyParentTrackTimeChanged();
    }

    public boolean containsTime(float time) {
        return time >= startTime && time <= endTime;
    }

    // ========== 关键帧管理（ClipKeyframe 为唯一数据源）==========

    /**
     * 添加一个关键帧（按时间）。内部创建 {@link com.director.timeline.model.clip.ClipKeyframe}。
     */
    public void addKeyframe(float time) {
        if (!containsTime(time)) {
            return;
        }
        final float EPS = 0.0001f;
        if (findKeyframeAt(time, EPS) != null) {
            return;
        }
        clipKeyframes.add(new com.director.timeline.model.clip.ClipKeyframe(time));
        clipKeyframes.sort(java.util.Comparator.comparing(com.director.timeline.model.clip.ClipKeyframe::getTime));
    }

    /**
     * 移除一个关键帧（按时间近似匹配）。
     */
    public boolean removeKeyframe(float time) {
        final float EPS = 0.0001f;
        com.director.timeline.model.clip.ClipKeyframe found = findKeyframeAt(time, EPS);
        if (found == null) {
            return false;
        }
        return clipKeyframes.remove(found);
    }

    public boolean hasKeyframeAt(float time, float tolerance) {
        return findKeyframeAt(time, tolerance) != null;
    }

    public void clearKeyframes() {
        clipKeyframes.clear();
    }

    // ========== Getters & Setters ==========

    public UUID getClipId() { return clipId; }
    public void setClipId(UUID clipId) {
        if (clipId != null) {
            this.clipId = clipId;
        }
    }

    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = Objects.requireNonNull(label); }

    public float getStartTime() { return startTime; }
    public void setStartTime(float startTime) {
        requireFinite(startTime, "Start time");
        float newStart = Math.min(startTime, this.endTime - MINIMUM_LENGTH);
        requireFinite(newStart, "Start time");
        this.startTime = newStart;
        pruneOrphanedKeyframes();
        invalidateRestoreTimeCache();
        notifyParentTrackTimeChanged();
    }

    public float getEndTime() { return endTime; }
    public void setEndTime(float endTime) {
        requireFinite(endTime, "End time");
        float newEnd = Math.max(endTime, this.startTime + MINIMUM_LENGTH);
        requireFinite(newEnd, "End time");
        requireFinite(newEnd + postAnimationFadeEnd, "Restore time");
        this.endTime = newEnd;
        pruneOrphanedKeyframes();
        invalidateRestoreTimeCache();
        notifyParentTrackTimeChanged();
    }

    public int getColor() { return color; }
    public void setColor(int color) { this.color = color; }

    public UUID getBoundContainerId() { return boundContainerId; }

    /**
     * DIR-052: bind/unbind container id. When this clip is already on a track, refuse a rebind
     * that would create a second live CONTAINER clip for the same container (product uniqueness).
     * Clearing ({@code null}) is always allowed.
     *
     * <p>Legacy load / recovery that must materialize pre-uniqueness duplicates should call
     * {@link #forceBoundContainerId(UUID)} instead; callers own conflict resolution afterward.
     */
    public void setBoundContainerId(UUID boundContainerId) {
        if (Objects.equals(this.boundContainerId, boundContainerId)) {
            return;
        }
        UUID previous = this.boundContainerId;
        this.boundContainerId = boundContainerId;
        if (boundContainerId != null && parentTrack != null
                && parentTrack.hasConflictingContainerBinding(this)) {
            this.boundContainerId = previous;
            LOGGER.warn("[TimelineClip] 拒绝将片段 {} 绑定到已占用的容器 {}", label, boundContainerId);
        }
    }

    /**
     * Trusted write for persistence/recovery remapping. Does not enforce uniqueness.
     */
    public void forceBoundContainerId(UUID boundContainerId) {
        this.boundContainerId = boundContainerId;
    }

    public String getBoundContainerName() { return boundContainerName; }
    public void setBoundContainerName(String boundContainerName) {
        this.boundContainerName = (boundContainerName == null || boundContainerName.isBlank()) ? null : boundContainerName.trim();
    }

    public void bindToContainer(UUID containerId, String containerName) {
        setBoundContainerId(containerId);
        setBoundContainerName(containerName);
    }

    // ========== ClipKeyframe 对象管理 ==========

    /**
     * 获取所有 ClipKeyframe 对象列表（只读）
     * 
     * @return 关键帧对象列表（按时间排序）
     */
    public java.util.List<com.director.timeline.model.clip.ClipKeyframe> getClipKeyframes() {
        return java.util.Collections.unmodifiableList(clipKeyframes);
    }

    /**
     * 添加一个 ClipKeyframe 对象
     * 
     * @param keyframe 关键帧对象
     */
    public void addKeyframe(com.director.timeline.model.clip.ClipKeyframe keyframe) {
        if (keyframe == null) {
            return;
        }
        // 确保关键帧在片段范围内
        if (containsTime(keyframe.getTime())) {
            clipKeyframes.add(keyframe);
            clipKeyframes.sort(java.util.Comparator.comparing(com.director.timeline.model.clip.ClipKeyframe::getTime));
        }
    }

    /**
     * 移除指定 ID 的关键帧
     * 
     * @param id 关键帧 ID
     */
    public boolean removeKeyframe(java.util.UUID id) {
        return clipKeyframes.removeIf(kf -> kf.getId().equals(id));
    }

    /**
     * 查找指定时间点的 ClipKeyframe 对象
     * 
     * @param time 时间点（全局时间）
     * @param epsilon 允许的误差范围
     * @return 找到的关键帧对象，否则返回 null
     */
    public com.director.timeline.model.clip.ClipKeyframe findKeyframeAt(float time, float epsilon) {
        for (com.director.timeline.model.clip.ClipKeyframe kf : clipKeyframes) {
            if (Math.abs(kf.getTime() - time) <= epsilon) {
                return kf;
            }
        }
        return null;
    }

    /**
     * 移动关键帧到新时间（保持插值等属性不变）
     * 
     * @param keyframe 关键帧对象
     * @param newTime 新时间（全局时间）
     */
    public void moveKeyframe(com.director.timeline.model.clip.ClipKeyframe keyframe, float newTime) {
        if (keyframe == null) {
            return;
        }
        requireFinite(newTime, "Keyframe time");
        // 确保新时间在片段范围内
        if (!containsTime(newTime)) {
            newTime = Math.max(getStartTime(), Math.min(getEndTime(), newTime));
        }
        keyframe.setTime(newTime);
        clipKeyframes.sort(java.util.Comparator.comparing(com.director.timeline.model.clip.ClipKeyframe::getTime));
    }

    // ========== 片段复制（语义方法，Director 风格）==========

    /**
     * 创建片段的浅拷贝（语义方法）
     * 
     * <p>复制片段的基本属性（时间、长度、标签、颜色、关键帧等），
     * 但不复制父轨道引用。用于复制/粘贴、分割等操作。
     * 
     * @return 新的片段实例，包含相同的属性
     */
    public TimelineClip duplicateShallow() {
        return new TimelineClip(this);
    }

    /**
     * 返回动画配置的深拷贝，调用方修改返回值不会影响片段。
     */
    public ClipAnimationConfig getAnimationConfig() {
        return animationConfig != null ? animationConfig.copy() : ClipAnimationConfig.defaultConfig();
    }

    /**
     * 返回内部可变配置，仅供 UI 连续属性编辑事务及确实需要原地修改配置的代码使用。
     * 调用方对返回值的修改会立即反映到片段状态。
     */
    public ClipAnimationConfig getAnimationConfigForEditing() {
        if (animationConfig == null) {
            animationConfig = ClipAnimationConfig.defaultConfig();
        }
        return animationConfig;
    }

    public void setAnimationConfig(ClipAnimationConfig config) {
        this.animationConfig = config != null ? config.copy() : ClipAnimationConfig.defaultConfig();
    }

    public void applyPreset(ContainerAnimationPreset preset) {
        if (preset == null) {
            return;
        }
        ClipAnimationConfig config = getAnimationConfigForEditing();
        config.setMode(preset.getMode());
        config.setDuration(Math.max(config.getDuration(), preset.getSuggestedDuration()));
        config.setDelay(preset.getDelay());
        config.setEasing(preset.getEasing());
        config.getParams().clear();
        config.getParams().putAll(preset.getParams());
    }

    public boolean isAutoFadePreviousClips() {
        return autoFadePreviousClips;
    }

    public void setAutoFadePreviousClips(boolean autoFadePreviousClips) {
        this.autoFadePreviousClips = autoFadePreviousClips;
    }

    public float getAutoFadeOpacity() {
        return autoFadeOpacity;
    }

    public void setAutoFadeOpacity(float autoFadeOpacity) {
        requireFinite(autoFadeOpacity, "Auto fade opacity");
        this.autoFadeOpacity = UIUtils.clamp(autoFadeOpacity, 0f, 1f);
        invalidateRestoreTimeCache();
    }

    public boolean isAutoFadeOnlyOccluding() {
        return autoFadeOnlyOccluding;
    }

    public void setAutoFadeOnlyOccluding(boolean autoFadeOnlyOccluding) {
        this.autoFadeOnlyOccluding = autoFadeOnlyOccluding;
    }
    
    /**
     * 获取 post-animation fade 开始时间（相对于片段结束时间）
     * 
     * @return 淡化开始时间（秒）
     */
    public float getPostAnimationFadeStart() {
        return postAnimationFadeStart;
    }

    public boolean isPostAnimationFadeEnabled() { return postAnimationFadeEnabled; }

    public void setPostAnimationFadeEnabled(boolean enabled) {
        postAnimationFadeEnabled = enabled;
        invalidateRestoreTimeCache();
        notifyParentTrackTimeChanged();
    }
    
    /**
     * 设置 post-animation fade 开始时间（相对于片段结束时间）
     * 
     * @param postAnimationFadeStart 淡化开始时间（秒），必须 >= 0
     */
    public void setPostAnimationFadeStart(float postAnimationFadeStart) {
        requireFinite(postAnimationFadeStart, "Post-animation fade start");
        float newStart = Math.max(0.0f, postAnimationFadeStart);
        float newEnd = Math.max(this.postAnimationFadeEnd, newStart);
        requireFinite(endTime + newStart, "Restore time");
        requireFinite(endTime + newEnd, "Restore time");
        this.postAnimationFadeStart = newStart;
        this.postAnimationFadeEnd = newEnd;
        invalidateRestoreTimeCache();
        notifyParentTrackTimeChanged();
    }
    
    /**
     * 获取 post-animation fade 结束时间（相对于片段结束时间）
     * 
     * @return 淡化结束时间（秒），超过此时间后方块恢复为完全不透明
     */
    public float getPostAnimationFadeEnd() {
        return postAnimationFadeEnd;
    }
    
    /**
     * 设置 post-animation fade 结束时间（相对于片段结束时间）
     * 
     * @param postAnimationFadeEnd 淡化结束时间（秒），必须 >= postAnimationFadeStart
     */
    public void setPostAnimationFadeEnd(float postAnimationFadeEnd) {
        requireFinite(postAnimationFadeEnd, "Post-animation fade end");
        float newEnd = Math.max(this.postAnimationFadeStart, postAnimationFadeEnd);
        requireFinite(endTime + newEnd, "Restore time");
        this.postAnimationFadeEnd = newEnd;
        invalidateRestoreTimeCache();
        notifyParentTrackTimeChanged();
    }
    
    /**
     * 动画实际结束的全局时间。逐块序列的 delay/duration 可能延伸到片段右边界之后；
     * 整容器动画仍以片段右边界为准。透明度、fade 与播放控制器共用此时钟。
     */
    public float getEffectiveAnimationEndTime() {
        return com.director.core.animation.PerBlockAnimationTiming.effectiveAnimationEndTime(
                getAnimationConfigForEditing(), startTime, endTime);
    }

    /**
     * 获取片段恢复为最终状态的绝对时间
     *
     * <p>计算方式：有效动画结束时间 + postAnimationFadeEnd
     *
     * @return 恢复时间（秒）
     */
    public float getRestoreTime() {
        // Animation configuration is intentionally mutable, so its completion clock
        // must be re-evaluated rather than cached only by clip resize/fade setters.
        cachedRestoreTime = getEffectiveAnimationEndTime() + postAnimationFadeEnd;
        return cachedRestoreTime;
    }
    
    /**
     * 检查指定时间是否在片段的 post-animation fade 阶段
     * 
     * @param time 时间（秒）
     * @return 如果在淡化阶段返回 true
     */
    public boolean isInPostAnimationFade(float time) {
        float fadeStart = getEffectiveAnimationEndTime() + postAnimationFadeStart;
        float fadeEnd = getEffectiveAnimationEndTime() + postAnimationFadeEnd;
        return postAnimationFadeEnabled && fadeEnd > fadeStart && time >= fadeStart && time <= fadeEnd;
    }
    
    /**
     * 检查指定时间片段是否已经完全恢复（超过 restoreTime）
     * 
     * @param time 时间（秒）
     * @return 如果已经完全恢复返回 true
     */
    public boolean isFullyRestored(float time) {
        return time >= getRestoreTime();
    }
    
    /**
     * 使 restoreTime 缓存失效（当 endTime 或 postAnimationFadeEnd 改变时调用）
     */
    private void invalidateRestoreTimeCache() {
        cachedRestoreTime = null;
    }

    private static void requireFinite(float value, String name) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException(name + " must be finite");
        }
    }
    
    // ========== 可见性关键帧管理（问题5修复）==========
    
    /**
     * 获取所有可见性关键帧（只读视图）
     * 
     * @return 不可修改的关键帧集合
     */
    public NavigableSet<VisibilityKeyframe> getVisibilityKeyframes() {
        return Collections.unmodifiableNavigableSet(visibilityKeyframes);
    }
    
    /**
     * 添加可见性关键帧
     * 
     * @param keyframe 关键帧
     * @return 如果成功添加返回 true
     */
    /** Slot width for visibility mutation (add/replace/remove). Sampling still uses exact TreeSet order. */
    public static final float VISIBILITY_TIME_EPSILON = 1e-3f;

    public static boolean visibilityTimesMatch(float a, float b) {
        return Math.abs(a - b) < VISIBILITY_TIME_EPSILON;
    }

    public boolean addVisibilityKeyframe(VisibilityKeyframe keyframe) {
        if (keyframe == null) {
            return false;
        }
        float clipLength = getLength();
        if (keyframe.getTime() < 0 || keyframe.getTime() > clipLength) {
            return false;
        }
        // Replace every key in the epsilon slot so two near neighbors cannot both survive.
        removeVisibilityKeyframesNear(keyframe.getTime());
        return visibilityKeyframes.add(keyframe);
    }
    
    /**
     * 移除可见性关键帧
     * 
     * @param keyframe 关键帧
     * @return 如果成功移除返回 true
     */
    public boolean removeVisibilityKeyframe(VisibilityKeyframe keyframe) {
        return keyframe != null && visibilityKeyframes.remove(keyframe);
    }
    
    /**
     * Removes every visibility keyframe whose time falls in the epsilon slot around {@code time}.
     *
     * @return true if at least one keyframe was removed
     */
    public boolean removeVisibilityKeyframeAt(float time) {
        return removeVisibilityKeyframesNear(time);
    }

    private boolean removeVisibilityKeyframesNear(float time) {
        return visibilityKeyframes.removeIf(kf -> visibilityTimesMatch(kf.getTime(), time));
    }

    /** First keyframe in the epsilon slot around {@code time}, or null. */
    public VisibilityKeyframe findVisibilityKeyframeNear(float time) {
        List<VisibilityKeyframe> matches = findVisibilityKeyframesNear(time);
        return matches.isEmpty() ? null : matches.getFirst();
    }

    /** All keyframes in the epsilon slot around {@code time} (deterministic TreeSet order). */
    public List<VisibilityKeyframe> findVisibilityKeyframesNear(float time) {
        List<VisibilityKeyframe> matches = new ArrayList<>();
        for (VisibilityKeyframe kf : visibilityKeyframes) {
            if (visibilityTimesMatch(kf.getTime(), time)) {
                matches.add(kf);
            }
        }
        return matches;
    }

    /**
     * Clears the epsilon slot around {@code slotTime}, then inserts every keyframe without
     * per-key slot collapse so multi-key undo can restore the original set intact.
     */
    public void restoreVisibilityKeyframesInSlot(float slotTime, List<VisibilityKeyframe> keyframes) {
        removeVisibilityKeyframesNear(slotTime);
        if (keyframes == null || keyframes.isEmpty()) {
            return;
        }
        float clipLength = getLength();
        for (VisibilityKeyframe keyframe : keyframes) {
            if (keyframe == null) {
                continue;
            }
            if (keyframe.getTime() < 0 || keyframe.getTime() > clipLength) {
                continue;
            }
            visibilityKeyframes.add(keyframe);
        }
    }
    
    /**
     * 清除所有可见性关键帧
     */
    public void clearVisibilityKeyframes() {
        visibilityKeyframes.clear();
    }
    
    /**
     * 根据时间计算透明度（基于关键帧插值）
     * 
     * <p>使用线性插值在相邻关键帧之间计算透明度值
     * 
     * @param time 时间（相对于片段开始时间，秒）
     * @return 计算出的透明度 [0..1]，如果无关键帧返回 1.0
     */
    public float computeAlphaAt(float time) {
        if (visibilityKeyframes.isEmpty()) {
            return 1.0f; // 无关键帧，默认完全不透明
        }
        
        // 找到时间前后的关键帧
        VisibilityKeyframe lower = visibilityKeyframes.floor(new VisibilityKeyframe(time, 1.0f, VisibilityKeyframe.VisibilityMode.NORMAL));
        VisibilityKeyframe higher = visibilityKeyframes.ceiling(new VisibilityKeyframe(time, 1.0f, VisibilityKeyframe.VisibilityMode.NORMAL));
        
        if (lower == null && higher == null) {
            return 1.0f;
        }
        
        if (lower == null) {
            // 时间在所有关键帧之前，使用第一个关键帧的值
            return higher.getEffectiveAlpha();
        }
        
        if (higher == null) {
            // 时间在所有关键帧之后，使用最后一个关键帧的值
            return lower.getEffectiveAlpha();
        }
        
        if (lower == higher || visibilityTimesMatch(lower.getTime(), higher.getTime())) {
            // 正好在关键帧槽上
            return lower.getEffectiveAlpha();
        }
        
        // 线性插值
        float t = (time - lower.getTime()) / (higher.getTime() - lower.getTime());
        float alpha1 = lower.getEffectiveAlpha();
        float alpha2 = higher.getEffectiveAlpha();
        return alpha1 + (alpha2 - alpha1) * t;
    }
    
    /**
     * 根据全局时间计算透明度
     * 
     * @param globalTime 全局时间（秒）
     * @return 计算出的透明度 [0..1]
     */
    public float computeAlphaAtGlobalTime(float globalTime) {
        float localTime = globalTime - startTime;
        if (localTime < 0) {
            return 0.0f;
        }
        float completion = getEffectiveAnimationEndTime();
        float finalAlpha = computeAlphaAt(getLength());
        if (postAnimationFadeEnabled && postAnimationFadeEnd > postAnimationFadeStart) {
            float fadeStart = completion + postAnimationFadeStart;
            float fadeEnd = completion + postAnimationFadeEnd;
            if (globalTime > fadeEnd) {
                return finalAlpha;
            }
            if (globalTime >= fadeStart) {
                if (fadeEnd <= fadeStart) return finalAlpha;
                float fadeT = (globalTime - fadeStart) / (fadeEnd - fadeStart);
                return finalAlpha * (1.0f - (1.0f - autoFadeOpacity) * fadeT);
            }
            if (globalTime >= completion) {
                return finalAlpha;
            }
        }
        if (localTime > getLength()) {
            return finalAlpha;
        }
        return computeAlphaAt(localTime);
    }
    
    /**
     * 获取父轨道引用（用于 O(1) 反向查找）
     * @return 父轨道，如果未附加到轨道则返回 null
     */
    public TimelineTrack getParentTrack() {
        return parentTrack;
    }
    
    /**
     * 设置父轨道引用（仅供 {@link TimelineTrack} 在添加/移除片段时维护反向引用）
     * @param parentTrack 父轨道引用
     */
    public void setParentTrack(TimelineTrack parentTrack) {
        this.parentTrack = parentTrack;
    }

    // ========== 私有辅助方法 ==========

    private void notifyParentTrackTimeChanged() {
        if (parentTrack != null) {
            parentTrack.clipTimeChanged(this);
        }
    }

    /**
     * 移除所有落在当前 startTime 和 endTime 之外的关键帧，
     * 确保数据模型的内部一致性。
     */
    private void pruneOrphanedKeyframes() {
        clipKeyframes.removeIf(kf -> kf == null || !containsTime(kf.getTime()));
        clipKeyframes.sort(java.util.Comparator.comparing(com.director.timeline.model.clip.ClipKeyframe::getTime));
    }
}
