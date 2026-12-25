package com.director.timeline.model.entity;

import org.joml.Vector3f;

import java.util.UUID;

/**
 * LookAt：看向某个点/某个演员/演出摄像机。
 * Fade in/out are timeline-local envelopes (same math as pose fades); 0/0 preserves legacy instant strength.
 */
public class EntityLookAtClip extends EntityClip {

    /** Short defaults for newly authored clips only — loaded projects keep authored (often 0) values. */
    public static final float DEFAULT_NEW_FADE_IN = 0.25f;
    public static final float DEFAULT_NEW_FADE_OUT = 0.25f;

    public enum TargetMode {
        WORLD_POINT("世界坐标"),
        ENTITY_UUID("实体"),
        CAMERA("摄像机");

        private final String displayName;

        TargetMode(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    private TargetMode mode = TargetMode.CAMERA;

    private final Vector3f worldPoint = new Vector3f();
    private UUID targetEntityUuid = null;

    /** 头部跟随强度（0-1） */
    private float strength = 1.0f;
    /** Timeline seconds; 0 = no ramp (legacy). */
    private float fadeIn = 0f;
    private float fadeOut = 0f;
    private com.director.actor.runtime.ActorGazeSettings gazeSettings=com.director.actor.runtime.ActorGazeSettings.DEFAULT;
    public com.director.actor.runtime.ActorGazeSettings getGazeSettings() { return gazeSettings; }
    public void setGazeSettings(com.director.actor.runtime.ActorGazeSettings settings) {
        gazeSettings=java.util.Objects.requireNonNull(settings);samplingChanged();
    }

    public EntityLookAtClip(String name, float startTime, float endTime) {
        this(java.util.UUID.randomUUID(), name, startTime, endTime);
    }

    public EntityLookAtClip(java.util.UUID id, String name, float startTime, float endTime) {
        super(id, name, startTime, endTime);
    }

    /** Factory for newly authored clips with short smooth defaults. */
    public static EntityLookAtClip authored(String name, float startTime, float endTime) {
        var clip = new EntityLookAtClip(name, startTime, endTime);
        clip.setFadeIn(DEFAULT_NEW_FADE_IN);
        clip.setFadeOut(DEFAULT_NEW_FADE_OUT);
        return clip;
    }

    @Override
    public EntityClipType getClipType() {
        return EntityClipType.LOOK_AT;
    }

    public TargetMode getMode() {
        return mode;
    }

    public void setMode(TargetMode mode) {
        this.mode = mode != null ? mode : TargetMode.CAMERA;
        samplingChanged();
    }

    public Vector3f getWorldPoint() {
        return worldPoint;
    }

    public void setWorldPoint(float x, float y, float z) {
        worldPoint.set(x, y, z);
        samplingChanged();
    }

    public UUID getTargetEntityUuid() {
        return targetEntityUuid;
    }

    public void setTargetEntityUuid(UUID targetEntityUuid) {
        this.targetEntityUuid = targetEntityUuid;
        samplingChanged();
    }

    public float getStrength() {
        return strength;
    }

    public void setStrength(float strength) {
        this.strength = Math.max(0f, Math.min(1f, strength));
        samplingChanged();
    }

    public float getFadeIn() { return fadeIn; }
    public float getFadeOut() { return fadeOut; }

    public void setFadeIn(float seconds) {
        if (!Float.isFinite(seconds) || seconds < 0f)
            throw new IllegalArgumentException("Fade in must be finite and nonnegative");
        if (fadeIn == seconds) return;
        fadeIn = seconds;
        samplingChanged();
    }

    public void setFadeOut(float seconds) {
        if (!Float.isFinite(seconds) || seconds < 0f)
            throw new IllegalArgumentException("Fade out must be finite and nonnegative");
        if (fadeOut == seconds) return;
        fadeOut = seconds;
        samplingChanged();
    }

    /**
     * Effective strength at absolute timeline time: authored strength × envelope.
     * Envelope uses visible clip window [start, end]; oversized fades shrink proportionally.
     */
    public float effectiveStrengthAt(float timeSeconds) {
        float duration = getLength();
        float local = timeSeconds - getStartTime();
        return strength * envelopeAt(local, duration, fadeIn, fadeOut);
    }

    /** Same smoothstep envelope as {@link com.director.actor.rig.skeleton.PoseBlendSettings#envelopeAt}. */
    public static float envelopeAt(float localTime, float duration, float fadeIn, float fadeOut) {
        if (!Float.isFinite(localTime) || !Float.isFinite(duration) || duration <= 0
                || localTime < 0 || localTime > duration) return 0f;
        if (!Float.isFinite(fadeIn) || fadeIn < 0 || !Float.isFinite(fadeOut) || fadeOut < 0) return 0f;
        double total = (double) fadeIn + fadeOut;
        double scale = total > duration ? duration / total : 1;
        double in = fadeIn * scale, out = fadeOut * scale;
        double rampIn = in == 0 ? 1 : Math.clamp(localTime / in, 0d, 1d);
        double rampOut = out == 0 ? 1 : Math.clamp(((double) duration - localTime) / out, 0d, 1d);
        double t = Math.min(rampIn, rampOut);
        return (float) (t * t * (3 - 2 * t));
    }
}
