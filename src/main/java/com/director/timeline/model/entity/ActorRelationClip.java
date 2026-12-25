package com.director.timeline.model.entity;

import java.util.UUID;

/**
 * ActorRelationClip
 *
 * <p>定义演员和目标演员之间的相对关系（对话、跟随、编队偏移）。</p>
 */
public class ActorRelationClip extends EntityClip {

    public enum RelationType {
        FACE_TO_FACE,
        FOLLOW,
        CIRCLE_AROUND,
        MIRROR,
        PASS_OBJECT,
        RELATIVE_POSITION
    }

    private UUID targetActorId;
    private RelationType relationType = RelationType.FACE_TO_FACE;
    private float distance = 2.0f;
    private float angle = 0f;
    private float angularSpeed = 30f;
    private float heightOffset = 0f;
    private boolean maintainLookAt = true;

    public ActorRelationClip(String name, float startTime, float endTime) {
        this(java.util.UUID.randomUUID(), name, startTime, endTime);
    }

    public ActorRelationClip(java.util.UUID id, String name, float startTime, float endTime) {
        super(id, name, startTime, endTime);
    }

    @Override
    public EntityClipType getClipType() {
        return EntityClipType.ACTOR_RELATION;
    }

    @Override
    public TimelineClipVisualType getVisualType() {
        return TimelineClipVisualType.BLOCK;
    }

    public UUID getTargetActorId() {
        return targetActorId;
    }

    public void setTargetActorId(UUID targetActorId) {
        this.targetActorId = targetActorId;
        samplingChanged();
    }

    public RelationType getRelationType() {
        return relationType;
    }

    public void setRelationType(RelationType relationType) {
        this.relationType = relationType != null ? relationType : RelationType.FACE_TO_FACE;
        samplingChanged();
    }

    public float getDistance() {
        return distance;
    }

    public void setDistance(float distance) {
        requireFinite("distance", distance, 0.1f, 64f);
        this.distance = distance;
        samplingChanged();
    }

    public float getAngle() {
        return angle;
    }

    public void setAngle(float angle) {
        requireFinite("angle", angle, -3600f, 3600f);
        this.angle = angle;
        samplingChanged();
    }

    public float getAngularSpeed() { return angularSpeed; }

    public void setAngularSpeed(float degreesPerSecond) {
        requireFinite("angularSpeed", degreesPerSecond, -3600f, 3600f);
        angularSpeed = degreesPerSecond;
        samplingChanged();
    }

    public float getHeightOffset() {
        return heightOffset;
    }

    public void setHeightOffset(float heightOffset) {
        requireFinite("heightOffset", heightOffset, -64f, 64f);
        this.heightOffset = heightOffset;
        samplingChanged();
    }

    private static void requireFinite(String name, float value, float min, float max) {
        if (!Float.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(name + " must be finite and within [" + min + ", " + max + "]");
        }
    }

    public boolean isMaintainLookAt() {
        return maintainLookAt;
    }

    public void setMaintainLookAt(boolean maintainLookAt) {
        this.maintainLookAt = maintainLookAt;
        samplingChanged();
    }
}
