package com.director.timeline.model.entity;

import com.director.timeline.model.TimelineSelectable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.IdentityHashMap;

/**
 * EntityClip v1.0
 *
 * <p>演员轨道上的片段（表演段落）。
 *
 * <p>设计特点：
 * <ul>
 *   <li>实现 {@link TimelineSelectable}，可以在时间线上选择和编辑</li>
 *   <li>统一的 start/end 时间</li>
 *   <li>统一的 muted/weight 等（将来做混合/叠加时很有用）</li>
 *   <li>可比较排序（按时间排序）</li>
 * </ul>
 *
 * <p>与 {@link com.director.timeline.model.TimelineClip} 的关系：
 * <ul>
 *   <li>EntityClip 是独立的实体片段系统，不继承 TimelineClip</li>
 *   <li>可以与 TimelineClip 并存，用于不同的使用场景</li>
 *   <li>EntityClip 更适合"导演段落式表演"</li>
 * </ul>
 *
 * @author Director Team
 * @version 1.0
 */
public abstract class EntityClip implements TimelineSelectable, Comparable<EntityClip> {

    private final UUID id;
    private String name;

    private float startTime;
    private float endTime;
    private float sourceOffset;
    private Float sourceLength;
    private transient boolean trimming;
    public float getSourceOffset() { return sourceOffset; }
    public float getSourceLength() { return sourceLength == null ? getLength() : sourceLength; }
    public Float getStoredSourceLength() { return sourceLength; }
    public float sourceTime(float sceneTime) {
        return (float)Math.clamp((double)sceneTime-getStartTime()+sourceOffset,0d,(double)Float.MAX_VALUE);
    }
    protected final boolean isTrimming() { return trimming; }
    public void setSourceClock(float offset, Float length) {
        if (!Float.isFinite(offset) || offset<0 || length!=null && (!Float.isFinite(length) || length<0))
            throw new IllegalArgumentException("Invalid source clock");
        sourceOffset=offset;sourceLength=length;samplingChanged();
    }
    /** Trim visible bounds while preserving source phase and absolute owned intervals. */
    public void trimTimeRange(float start,float end) {
        float offset=sourceOffset+start-getStartTime();
        if (offset< -1e-5f) throw new IllegalArgumentException("Cannot trim before the source begins");
        restoreSourceRange(start,end,Math.max(0,offset),getSourceLength());
    }
    public void restoreSourceRange(float start,float end,float offset,Float length) {
        if(!Float.isFinite(start) || !Float.isFinite(end) || start<0 || end<start)
            throw new IllegalArgumentException("Invalid trimmed range");
        trimming=true;
        try { setSourceClock(offset,length);setTimeRange(start,end); }
        finally { trimming=false; }
    }

    private boolean muted = false;
    private float weight = 1.0f; // 预留：叠加/混合权重
    /** Optional logical batch ID linking clips generated together by an ActorGroup operation. */
    private @Nullable UUID groupBatchId;
    public @Nullable UUID getGroupBatchId() { return groupBatchId; }
    public void setGroupBatchId(@Nullable UUID groupBatchId) { this.groupBatchId = groupBatchId; }
    private transient EntityTimelineClip timelineClip;
    private transient List<String> loadWarnings=List.of();
    public List<String> getLoadWarnings() { return loadWarnings; }
    public void setLoadWarnings(List<String> warnings) { loadWarnings=List.copyOf(warnings); }

    private final transient Set<ActorTrack> owningTracks=Collections.newSetFromMap(new IdentityHashMap<>());
    void attachTrack(ActorTrack track) { owningTracks.add(track); }
    void detachTrack(ActorTrack track) { owningTracks.remove(track); }
    private transient Runnable parentSamplingTouch = () -> {};
    void bindSamplingParent(Runnable touch) { parentSamplingTouch = touch == null ? () -> {} : touch; }
    protected final void samplingChanged() {
        orderedKeys = null;
        for (var track : owningTracks) track.bumpSamplingRevision();
        parentSamplingTouch.run();
    }

    /** 关键帧列表（时间相对于 Clip 开始时间） */
    private final List<EntityClipKeyframe> keyframes = new ArrayList<>();
    private List<EntityClipKeyframe> orderedKeys;

    /**
     * 构造函数
     *
     * @param name 片段名称
     * @param startTime 开始时间（秒）
     * @param endTime 结束时间（秒）
     */
    protected EntityClip(String name, float startTime, float endTime) {
        this(UUID.randomUUID(), name, startTime, endTime);
    }

    /**
     * 完整构造函数
     *
     * @param id 唯一ID
     * @param name 片段名称
     * @param startTime 开始时间（秒）
     * @param endTime 结束时间（秒）
     */
    protected EntityClip(UUID id, String name, float startTime, float endTime) {
        if (!Float.isFinite(startTime) || !Float.isFinite(endTime) || startTime < 0 || startTime > endTime) {
            throw new IllegalArgumentException("Clip time range must be finite, non-negative and ordered");
        }
        this.id = Objects.requireNonNull(id, "id");
        this.name = (name == null || name.isBlank()) ? getType() : name;
        this.startTime = startTime;
        this.endTime = endTime;
    }

    /**
     * 获取片段类型（由子类实现）
     *
     * @return 片段类型
     */
    public abstract EntityClipType getClipType();

    /**
     * 获取视觉类型（用于 Timeline 渲染区分）
     * <p>默认返回 CURVE（连续变化），子类可以覆盖以返回 BLOCK（状态区间）或 EVENT（瞬时事件）
     *
     * @return 视觉类型
     */
    public TimelineClipVisualType getVisualType() {
        return TimelineClipVisualType.CURVE;
    }

    // ========== TimelineSelectable 实现 ==========

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public float getStartTime() {
        return startTime;
    }

    @Override
    public float getEndTime() {
        return endTime;
    }

    @Override
    public String getType() {
        return "EntityClip:" + getClipType().name();
    }

    // ========== 基础属性 ==========

    /**
     * 设置片段名称
     *
     * @param name 名称
     */
    public void setName(String name) {
        this.name = (name == null || name.isBlank()) ? getType() : name;
        syncTimelineClip();
    }

    /**
     * 设置时间范围
     *
     * @param startTime 开始时间（秒）
     * @param endTime 结束时间（秒）
     */
    public void setTimeRange(float startTime, float endTime) {
        if (!Float.isFinite(startTime) || !Float.isFinite(endTime) || startTime < 0 || startTime > endTime) {
            throw new IllegalArgumentException("Clip time range must be finite, non-negative and ordered");
        }
        float oldStart = this.startTime;
        float oldEnd = this.endTime;
        float oldLen = oldEnd - oldStart;
        float newLen = endTime - startTime;
        float delta = startTime - oldStart;
        boolean translated = Math.abs(newLen - oldLen) < 1e-4f;
        boolean keyframesChanged = false;
        if (!keyframes.isEmpty()) {
            if (translated && delta != 0f) {
                for (var key : keyframes) key.setTime(key.getTime() + delta);
                keyframesChanged = true;
            } else if (!translated && oldLen > 1e-6f && newLen > 1e-6f) {
                // Proportionally rescale clip keyframes to stay inside [startTime, endTime]
                for (var key : keyframes) {
                    float ratio = (key.getTime() - oldStart) / oldLen;
                    float mapped = startTime + ratio * newLen;
                    key.setTime(Math.max(startTime, Math.min(endTime, mapped)));
                }
                keyframes.sort(Comparator.comparing(EntityClipKeyframe::getTime));
                keyframesChanged = true;
            }
        }
        boolean timingChanged = Float.compare(this.startTime, startTime) != 0 || Float.compare(this.endTime, endTime) != 0;
        this.startTime = startTime;
        this.endTime = endTime;
        if (timingChanged) for (var track : owningTracks) track.clipTimingChanged(this);
        syncTimelineClip();
        if (keyframesChanged) syncKeyframesToTimelineClip();
        if (timingChanged || keyframesChanged) samplingChanged();
    }

    /**
     * 检查是否静音（不执行）
     *
     * @return 如果静音则返回 true
     */
    public boolean isMuted() {
        return muted;
    }

    /**
     * 设置是否静音
     *
     * @param muted 是否静音
     */
    public void setMuted(boolean muted) {
        this.muted = muted;
        samplingChanged();
    }

    /**
     * 获取权重（用于叠加/混合）
     *
     * @return 权重 [0-1]
     */
    public float getWeight() {
        return weight;
    }

    /**
     * 设置权重
     *
     * @param weight 权重 [0-1]
     */
    public void setWeight(float weight) {
        this.weight = Math.clamp(weight, 0.0f, 1.0f);
        samplingChanged();
    }

    /**
     * 获取片段长度
     *
     * @return 长度（秒）
     */
    public float getLength() {
        return endTime - startTime;
    }

    /**
     * 片段整体平移时间
     *
     * @param delta 时间偏移量（秒）
     */
    public void offsetTime(float delta) {
        setTimeRange(this.startTime+delta,this.endTime+delta);
    }

    public EntityTimelineClip getTimelineClip() {
        return timelineClip;
    }

    public void setTimelineClip(EntityTimelineClip timelineClip) {
        this.timelineClip = timelineClip;
    }

    private void syncTimelineClip() {
        if (timelineClip != null) {
            timelineClip.syncFromEntityClip(this);
        }
    }

    // ========== 关键帧管理 ==========

    /**
     * 添加关键帧
     * <p>关键帧时间应该是全局时间，会自动验证是否在 Clip 范围内
     *
     * @param keyframe 关键帧对象（时间应为全局时间）
     */
    public void addKeyframe(EntityClipKeyframe keyframe) {
        if (keyframe == null) {
            return;
        }
        
        float globalTime = keyframe.getTime();
        
        // 确保关键帧在 Clip 时间范围内
        if (!Float.isFinite(globalTime) || globalTime < this.startTime || globalTime > this.endTime) {
            return;
        }
        restoreKeyframe(keyframe);
    }
        
    /** Restore saved keys, including handles outside a non-destructively trimmed range. */
    public void restoreKeyframe(EntityClipKeyframe keyframe) {
        if (keyframe == null || !Float.isFinite(keyframe.getTime())) return;
        float globalTime = keyframe.getTime();

        // 检查是否已存在相同时间的关键帧（容差范围内）
        float epsilon = 0.0001f;
        EntityClipKeyframe existing = findKeyframeAt(globalTime, epsilon);
        if (existing != null) {
            // 如果已存在，移除旧的
            keyframes.remove(existing);
        }
        
        keyframe.bindSamplingTouch(this::samplingChanged);
        keyframes.add(keyframe);
        keyframes.sort(Comparator.comparing(EntityClipKeyframe::getTime));
        
        // 同步到 TimelineClip
        syncKeyframesToTimelineClip();
        samplingChanged();
    }

    /** Replaces all keyframes from a snapshot, preserving existing keyframe object identity by UUID. */
    void replaceKeyframes(List<EntityClipKeyframe> nextKeys) {
        java.util.Map<UUID, EntityClipKeyframe> existingById = new java.util.HashMap<>();
        for (var k : keyframes) existingById.put(k.getId(), k);
        keyframes.clear();
        if (nextKeys != null) {
            for (var k : nextKeys) {
                if (k == null || !Float.isFinite(k.getTime())) continue;
                EntityClipKeyframe reused = existingById.get(k.getId());
                if (reused != null) {
                    reused.restoreFrom(k);
                    reused.bindSamplingTouch(this::samplingChanged);
                    keyframes.add(reused);
                } else {
                    var copy = (EntityClipKeyframe) k.snapshot();
                    copy.bindSamplingTouch(this::samplingChanged);
                    keyframes.add(copy);
                }
            }
            keyframes.sort(Comparator.comparing(EntityClipKeyframe::getTime));
        }
        syncKeyframesToTimelineClip();
        samplingChanged();
    }

    /**
     * 移除关键帧
     *
     * @param keyframeId 关键帧 ID
     * @return 如果成功移除返回 true
     */
    public boolean removeKeyframe(UUID keyframeId) {
        boolean removed = keyframes.removeIf(kf -> kf.getId().equals(keyframeId));
        if (removed) {
            syncKeyframesToTimelineClip();
            samplingChanged();
        }
        return removed;
    }

    /**
     * 获取所有关键帧（只读）
     *
     * @return 关键帧列表（按时间排序）
     */
    public List<EntityClipKeyframe> getKeyframes() {
        if (orderedKeys == null) orderedKeys = keyframes.stream()
                .sorted(Comparator.comparing(EntityClipKeyframe::getTime)).toList();
        return orderedKeys;
    }

    /**
     * 查找指定时间的关键帧
     * <p>时间参数是全局时间
     *
     * @param globalTime 全局时间（秒）
     * @param epsilon 允许的误差范围（秒）
     * @return 找到的关键帧，如果不存在则返回 null
     */
    @Nullable
    public EntityClipKeyframe findKeyframeAt(float globalTime, float epsilon) {
        for (EntityClipKeyframe kf : keyframes) {
            if (Math.abs(kf.getTime() - globalTime) <= epsilon) {
                return kf;
            }
        }
        return null;
    }

    /**
     * 清除所有关键帧
     */
    public void clearKeyframes() {
        if (keyframes.isEmpty()) return;
        keyframes.clear();
        syncKeyframesToTimelineClip();
        samplingChanged();
    }

    /**
     * 同步关键帧到 TimelineClip
     */
    private void syncKeyframesToTimelineClip() {
        orderedKeys = null;
        if (timelineClip != null) {
            timelineClip.syncKeyframesFromEntityClip(this);
        }
    }

    // ========== Comparable 实现 ==========

    @Override
    public int compareTo(@NotNull EntityClip other) {
        int c = Float.compare(this.startTime, other.startTime);
        if (c != 0) {
            return c;
        }
        // 时间相同时，用 ID 作为次排序键，保证 TreeSet 等结构中不重复
        return this.id.compareTo(other.id);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        EntityClip that = (EntityClip) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return getClass().getSimpleName() + "{" +
                "id=" + id +
                ", name='" + name + '\'' +
                ", startTime=" + startTime +
                ", endTime=" + endTime +
                ", clipType=" + getClipType() +
                '}';
    }
}

