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

    public enum LookAtPart {
        EYES(1.0f),
        CHEST(0.65f),
        FEET(0.1f);

        private final float eyeHeightFactor;

        LookAtPart(float eyeHeightFactor) {
            this.eyeHeightFactor = eyeHeightFactor;
        }

        public float eyeHeightFactor() {
            return eyeHeightFactor;
        }
    }

    private UUID targetActorId;
    private RelationType relationType = RelationType.FACE_TO_FACE;
    private float distance = 2.0f;
    private float angle = 0f;
    private float angularSpeed = 30f;
    private float heightOffset = 0f;
    private boolean maintainLookAt = true;
    private float facingYawOffset = 0f;
    private LookAtPart lookAtPart = LookAtPart.EYES;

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

    public static final float MIN_DISTANCE = 0.1f;
    public static final float MAX_DISTANCE = 64f;
    public static final float MIN_ANGLE = -3600f;
    public static final float MAX_ANGLE = 3600f;
    public static final float MIN_ANGULAR_SPEED = -3600f;
    public static final float MAX_ANGULAR_SPEED = 3600f;
    public static final float MIN_HEIGHT_OFFSET = -64f;
    public static final float MAX_HEIGHT_OFFSET = 64f;
    public static final float MIN_FACING_OFFSET = -180f;
    public static final float MAX_FACING_OFFSET = 180f;

    public float getDistance() {
        return distance;
    }

    public void setDistance(float distance) {
        requireFinite("distance", distance, MIN_DISTANCE, MAX_DISTANCE);
        this.distance = distance;
        samplingChanged();
    }

    public float getAngle() {
        return angle;
    }

    public void setAngle(float angle) {
        requireFinite("angle", angle, MIN_ANGLE, MAX_ANGLE);
        this.angle = angle;
        samplingChanged();
    }

    public float getAngularSpeed() { return angularSpeed; }

    public void setAngularSpeed(float degreesPerSecond) {
        requireFinite("angularSpeed", degreesPerSecond, MIN_ANGULAR_SPEED, MAX_ANGULAR_SPEED);
        angularSpeed = degreesPerSecond;
        samplingChanged();
    }

    public float getHeightOffset() {
        return heightOffset;
    }

    public void setHeightOffset(float heightOffset) {
        requireFinite("heightOffset", heightOffset, MIN_HEIGHT_OFFSET, MAX_HEIGHT_OFFSET);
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

    public float getFacingYawOffset() {
        return facingYawOffset;
    }

    public void setFacingYawOffset(float facingYawOffset) {
        requireFinite("facingYawOffset", facingYawOffset, MIN_FACING_OFFSET, MAX_FACING_OFFSET);
        this.facingYawOffset = facingYawOffset;
        samplingChanged();
    }

    public LookAtPart getLookAtPart() {
        return lookAtPart;
    }

    public void setLookAtPart(LookAtPart lookAtPart) {
        this.lookAtPart = lookAtPart != null ? lookAtPart : LookAtPart.EYES;
        samplingChanged();
    }
}
