package com.director.timeline.model.entity;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.clip.ClipKeyframe;

import java.util.List;
import java.util.Objects;

public class EntityTimelineClip extends TimelineClip {
    private final EntityClip entityClip;
    private boolean syncingFromEntity;
    private boolean syncingToEntity;

    public EntityTimelineClip(EntityClip entityClip, int color) {
        super(
                Objects.requireNonNull(entityClip, "entityClip").getName(),
                entityClip.getStartTime(),
                entityClip.getEndTime(),
                color
        );
        this.entityClip = entityClip;
        this.entityClip.setTimelineClip(this);
        super.setTimeRange(entityClip.getStartTime(), entityClip.getEndTime());
        syncKeyframesFromEntityClip(entityClip);
    }

    @Override public void setParentTrack(com.director.timeline.model.TimelineTrack track) {
        super.setParentTrack(track);
        if(entityClip instanceof EntitySpawnClip spawn) spawn.syncBoneAnimation();
    }

    public EntityClip getEntityClip() {
        return entityClip;
    }

    @Override public TimelineClip snapshot() {
        var copy=new EntityTimelineClip(com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(
                com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(entityClip)),getColor());
        copy.restoreStateFrom(super.snapshot());
        return copy;
    }
    @Override public void restoreStateFrom(TimelineClip source) {
        float offset=entityClip.getSourceOffset();
        Float length=entityClip.getStoredSourceLength();
        if (source instanceof EntityTimelineClip other) {
            offset=other.entityClip.getSourceOffset();length=other.entityClip.getStoredSourceLength();
        }
        boolean trim=Float.compare(offset,entityClip.getSourceOffset())!=0
                || !Objects.equals(length,entityClip.getStoredSourceLength());
        super.restoreStateFrom(source);
        if(trim) entityClip.restoreSourceRange(source.getStartTime(),source.getEndTime(),offset,length);
        else entityClip.setTimeRange(source.getStartTime(),source.getEndTime());
        entityClip.setName(source.getLabel());
        if (source instanceof EntityTimelineClip other) {
            entityClip.replaceKeyframes(other.entityClip.getKeyframes());
        } else {
            syncKeyframesFromEntityClip(entityClip);
        }
    }

    public void trimTimeRange(float start,float end) { entityClip.trimTimeRange(start,end); }

    /**
     * 获取视觉类型（委托给 EntityClip）
     * <p>用于 Timeline 渲染时区分不同的视觉风格
     *
     * @return 视觉类型
     */
    public TimelineClipVisualType getVisualType() {
        return entityClip != null ? entityClip.getVisualType() : TimelineClipVisualType.CURVE;
    }

    void syncFromEntityClip(EntityClip source) {
        if (syncingToEntity) {
            return;
        }
        syncingFromEntity = true;
        try {
            super.setLabel(source.getName());
            super.setTimeRange(source.getStartTime(), source.getEndTime());
        } finally {
            syncingFromEntity = false;
        }
    }

    @Override
    public void setLabel(String label) {
        super.setLabel(label);
        syncEntityName();
    }

    @Override
    public void setTimeRange(float newStart, float newEnd) {
        super.setTimeRange(newStart, newEnd);
        syncEntityTimeRange();
    }

    @Override
    public void setStartTime(float startTime) {
        super.setStartTime(startTime);
        syncEntityTimeRange();
    }

    @Override
    public void setEndTime(float endTime) {
        super.setEndTime(endTime);
        syncEntityTimeRange();
    }

    @Override
    public void setLength(float length) {
        super.setLength(length);
        syncEntityTimeRange();
    }

    @Override
    public void offsetTime(float delta) {
        if (!Float.isFinite(delta)) throw new IllegalArgumentException("Non-finite offset");
        entityClip.setTimeRange(entityClip.getStartTime()+delta, entityClip.getEndTime()+delta);
    }

    private void syncEntityName() {
        if (syncingFromEntity) {
            return;
        }
        syncingToEntity = true;
        try {
            entityClip.setName(getLabel());
        } finally {
            syncingToEntity = false;
        }
    }

    private void syncEntityTimeRange() {
        if (syncingFromEntity) {
            return;
        }
        syncingToEntity = true;
        try {
            entityClip.setTimeRange(getStartTime(), getEndTime());
        } finally {
            syncingToEntity = false;
        }
        syncKeyframesFromEntityClip(entityClip);
    }

    @Override public void addKeyframe(float time) {
        if (!containsTime(time) || entityClip.findKeyframeAt(time, .0001f) != null) return;
        addKeyframe(new EntityClipKeyframe(time));
    }
    @Override public void addKeyframe(ClipKeyframe key) {
        if (syncingFromEntity) { super.addKeyframe(key); return; }
        if (key == null) return;
        EntityClipKeyframe actorKey;
        if (key instanceof EntityClipKeyframe existing) actorKey = existing;
        else {
            actorKey = new EntityClipKeyframe(key.getId(), key.getTime());
            actorKey.setInterpolation(key.getInterpolation());
        }
        entityClip.addKeyframe(actorKey);
    }
    @Override public boolean removeKeyframe(java.util.UUID id) {
        return syncingFromEntity ? super.removeKeyframe(id) : entityClip.removeKeyframe(id);
    }
    @Override public boolean removeKeyframe(float time) {
        var key = entityClip.findKeyframeAt(time, .0001f);
        return key != null && entityClip.removeKeyframe(key.getId());
    }

    /**
     * 同步 EntityClip 的关键帧到 TimelineClip
     * <p>将 EntityClip 的 EntityClipKeyframe 同步为 TimelineClip 的 ClipKeyframe
     *
     * @param source EntityClip 源对象
     */
    void syncKeyframesFromEntityClip(EntityClip source) {
        if (syncingToEntity) {
            return;
        }
        syncingFromEntity = true;
        try {
            // 清空现有关键帧（只清空 ClipKeyframe，保留 Float keyframes 用于兼容）
            List<ClipKeyframe> toRemove =
                new java.util.ArrayList<>(this.getClipKeyframes());
            for (com.director.timeline.model.clip.ClipKeyframe kf : toRemove) {
                super.removeKeyframe(kf.getId());
            }
            
            // 添加 EntityClip 的关键帧（时间已经是全局时间）
            for (EntityClipKeyframe ekf : source.getKeyframes()) {
                super.addKeyframe(ekf);
            }
        } finally {
            syncingFromEntity = false;
        }
    }
}
