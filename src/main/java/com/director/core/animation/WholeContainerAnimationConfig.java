package com.director.core.animation;

import java.io.Serial;
import java.io.Serializable;

/** Clip-local settings; switching scope preserves the per-block settings. */
public final class WholeContainerAnimationConfig implements Serializable {
    @Serial
    private static final long serialVersionUID = 1L;
    public enum Effect { SCALE, FLY, ROTATE, TRANSFORM, FADE, INSTANT }
    public enum FlightPath { STRAIGHT, ARC }
    public enum Pivot { CENTER, BOTTOM_CENTER, CUSTOM }
    public enum DustPreset {
        NONE,
        SOFT_DUST,
        IMPACT_DUST,
        SHOCKWAVE,
        DEBRIS_CLOUD,
        ROLLING_SMOKE,
        COLOSSAL_IMPACT,
        ENERGY_SURGE
    }
    public enum EffectTrigger { AUTO, START, END, CUSTOM }
    public enum Motion { NONE, ELASTIC, BOUNCE }

    private FlightPath flightPath;
    private Float arcHeight;
    private Motion motion;
    private Float motionStrength;
    private Integer motionCycles;
    private Float bounceHeight;
    private Float motionDamping;
    private Float debrisRatio;

    private DustPreset dustPreset;
    private boolean dustEnabled;
    private Float dustIntensity;
    private Float dustSpread;
    private Integer shockwaveCount;
    private Float shockwaveDecay;
    private Float shockwaveStartScale;
    private EffectTrigger effectTrigger;
    private Float effectTriggerProgress;
    private Float effectTimeOffset;
    private Float effectDuration;
    private Boolean debris3dEnabled;
    private Boolean cameraShakeEnabled;
    private Float cameraShakeIntensity;
    private Float cameraShakeDuration;

    private Effect effect = Effect.SCALE;
    private Pivot pivot = Pivot.BOTTOM_CENTER;
    private float scale = 0.0f;
    private float offsetX = 0.0f;
    private float offsetY = 10.0f;
    private float offsetZ = 0.0f;
    private float rotationX = 0.0f;
    private float rotationY = 180.0f;
    private float rotationZ = 0.0f;
    // Null means legacy defaults: all three transform channels on, opacity off.
    private Boolean translationEnabled;
    private Boolean rotationEnabled;
    private Boolean scaleEnabled;
    private Boolean opacityEnabled;
    private float opacity = 0.0f;

    // Relative to the bounds center, so moving the container preserves the authored pivot.
    private float pivotX = 0.0f;
    private float pivotY = 0.0f;
    private float pivotZ = 0.0f;

    public Effect getEffect() { return effect != null ? effect : Effect.SCALE; }
    public void setEffect(Effect value) { effect = value != null ? value : Effect.SCALE; }
    public Pivot getPivot() { return pivot != null ? pivot : Pivot.BOTTOM_CENTER; }
    public void setPivot(Pivot value) { pivot = value != null ? value : Pivot.BOTTOM_CENTER; }
    public float getScale() { return finite(scale, 0.0f, 0.0f, 10.0f); }
    public void setScale(float value) { scale = finite(value, 0.0f, 0.0f, 10.0f); }
    public float getOffsetX() { return finite(offsetX, 0.0f, -10000.0f, 10000.0f); }
    public float getOffsetY() { return finite(offsetY, 10.0f, -10000.0f, 10000.0f); }
    public float getOffsetZ() { return finite(offsetZ, 0.0f, -10000.0f, 10000.0f); }
    public void setOffset(float x, float y, float z) {
        offsetX = finite(x, 0.0f, -10000.0f, 10000.0f);
        offsetY = finite(y, 10.0f, -10000.0f, 10000.0f);
        offsetZ = finite(z, 0.0f, -10000.0f, 10000.0f);
    }
    public float getRotationX() { return finite(rotationX, 0, -3600, 3600); }
    public float getRotationY() { return finite(rotationY, 180, -3600, 3600); }
    public float getRotationZ() { return finite(rotationZ, 0, -3600, 3600); }
    public void setRotation(float x, float y, float z) {
        rotationX = finite(x, 0, -3600, 3600);
        rotationY = finite(y, 180, -3600, 3600);
        rotationZ = finite(z, 0, -3600, 3600);
    }
    public boolean isTranslationEnabled() { return translationEnabled == null || translationEnabled; }
    public void setTranslationEnabled(boolean value) { translationEnabled = value; }
    public boolean isRotationEnabled() { return rotationEnabled == null || rotationEnabled; }
    public void setRotationEnabled(boolean value) { rotationEnabled = value; }
    public boolean isScaleEnabled() { return scaleEnabled == null || scaleEnabled; }
    public void setScaleEnabled(boolean value) { scaleEnabled = value; }
    public boolean isOpacityEnabled() { return Boolean.TRUE.equals(opacityEnabled); }
    public void setOpacityEnabled(boolean value) { opacityEnabled = value; }
    public float getOpacity() { return finite(opacity, 0, 0, 1); }
    public void setOpacity(float value) { opacity = finite(value, 0, 0, 1); }
    public boolean usesTranslation() { return getEffect() == Effect.FLY || getEffect() == Effect.TRANSFORM && isTranslationEnabled(); }
    public boolean usesRotation() { return getEffect() == Effect.ROTATE || getEffect() == Effect.TRANSFORM && isRotationEnabled(); }
    public boolean usesScale() { return getEffect() == Effect.SCALE || getEffect() == Effect.TRANSFORM && isScaleEnabled(); }
    public boolean usesOpacity() { return getEffect() == Effect.FADE || getEffect() == Effect.TRANSFORM && isOpacityEnabled(); }

    public FlightPath getFlightPath() { return flightPath != null ? flightPath : FlightPath.STRAIGHT; }
    public void setFlightPath(FlightPath value) { flightPath = value != null ? value : FlightPath.STRAIGHT; }
    public float getArcHeight() { return finite(arcHeight != null ? arcHeight : 3, 3, -1000, 1000); }
    public void setArcHeight(float value) { arcHeight = finite(value, 3, -1000, 1000); }

    public DustPreset getDustPreset() {
        return !dustEnabled ? DustPreset.NONE
                : dustPreset != null && dustPreset != DustPreset.NONE ? dustPreset : DustPreset.SOFT_DUST;
    }
    public void setDustPreset(DustPreset value) {
        dustPreset = value != null ? value : DustPreset.NONE;
        dustEnabled = dustPreset != DustPreset.NONE;
        if (dustEnabled) {
            float defaultIntensity = switch (dustPreset) {
                case COLOSSAL_IMPACT -> 3.0f;
                case ROLLING_SMOKE, ENERGY_SURGE, IMPACT_DUST, DEBRIS_CLOUD -> 2.5f;
                default -> 1.0f;
            };
            float defaultSpread = switch (dustPreset) {
                case COLOSSAL_IMPACT -> 2.2f;
                case ROLLING_SMOKE -> 1.8f;
                case ENERGY_SURGE -> 1.6f;
                case IMPACT_DUST, DEBRIS_CLOUD -> 1.2f;
                case SHOCKWAVE -> 0.8f;
                default -> 0.6f;
            };
            setDustIntensity(defaultIntensity);
            setDustSpread(defaultSpread);
            debris3dEnabled = (dustPreset == DustPreset.COLOSSAL_IMPACT || dustPreset == DustPreset.DEBRIS_CLOUD);
            cameraShakeEnabled = (dustPreset == DustPreset.COLOSSAL_IMPACT || dustPreset == DustPreset.SHOCKWAVE);
        } else {
            debris3dEnabled = false;
            cameraShakeEnabled = false;
        }
    }
    public int getShockwaveCount() { return shockwaveCount != null ? Math.clamp(shockwaveCount, 1, 6) : 3; }
    public void setShockwaveCount(int value) { shockwaveCount = Math.clamp(value, 1, 6); }
    public float getShockwaveDecay() { return finite(shockwaveDecay != null ? shockwaveDecay : 0.35f, 0.35f, 0, 1); }
    public void setShockwaveDecay(float value) { shockwaveDecay = finite(value, 0.35f, 0, 1); }
    public float getShockwaveStartScale() { return finite(shockwaveStartScale != null ? shockwaveStartScale : 1.0f, 1.0f, 0.10f, 2.50f); }
    public void setShockwaveStartScale(float value) { shockwaveStartScale = finite(value, 1.0f, 0.10f, 2.50f); }
    public EffectTrigger getEffectTrigger() { return effectTrigger != null ? effectTrigger : EffectTrigger.AUTO; }
    public void setEffectTrigger(EffectTrigger value) { effectTrigger = value != null ? value : EffectTrigger.AUTO; }
    public float getEffectTriggerProgress() { return finite(effectTriggerProgress != null ? effectTriggerProgress : 0.5f, 0.5f, 0.0f, 1.0f); }
    public void setEffectTriggerProgress(float value) { effectTriggerProgress = finite(value, 0.5f, 0.0f, 1.0f); }
    public float getEffectTimeOffset() { return finite(effectTimeOffset != null ? effectTimeOffset : 0.0f, 0.0f, -5.0f, 5.0f); }
    public void setEffectTimeOffset(float value) { effectTimeOffset = finite(value, 0.0f, -5.0f, 5.0f); }
    public float getEffectDuration() { return finite(effectDuration != null ? effectDuration : 1.5f, 1.5f, 0.3f, 6.0f); }
    public void setEffectDuration(float value) { effectDuration = finite(value, 1.5f, 0.3f, 6.0f); }
    /** Legacy projects missing {@code debris3dEnabled} default to {@code false} to preserve prior output. */
    public boolean isDebris3dEnabled() {
        return Boolean.TRUE.equals(debris3dEnabled);
    }
    public void setDebris3dEnabled(boolean value) { debris3dEnabled = value; }
    /** Legacy projects missing {@code cameraShakeEnabled} default to {@code false} to preserve prior output. */
    public boolean isCameraShakeEnabled() {
        return Boolean.TRUE.equals(cameraShakeEnabled);
    }
    public void setCameraShakeEnabled(boolean value) { cameraShakeEnabled = value; }
    public float getCameraShakeIntensity() { return finite(cameraShakeIntensity != null ? cameraShakeIntensity : 0.75f, 0.75f, 0.0f, 3.0f); }
    public void setCameraShakeIntensity(float value) { cameraShakeIntensity = finite(value, 0.75f, 0.0f, 3.0f); }
    public float getCameraShakeDuration() { return finite(cameraShakeDuration != null ? cameraShakeDuration : 0.45f, 0.45f, 0.10f, 2.50f); }
    public void setCameraShakeDuration(float value) { cameraShakeDuration = finite(value, 0.45f, 0.10f, 2.50f); }
    public void copyDustFrom(WholeContainerAnimationConfig source) {
        dustPreset = source.dustPreset; dustEnabled = source.dustEnabled;
        dustIntensity = source.dustIntensity; dustSpread = source.dustSpread;
        debrisRatio = source.debrisRatio;
        shockwaveCount = source.shockwaveCount; shockwaveDecay = source.shockwaveDecay;
        shockwaveStartScale = source.shockwaveStartScale;
        effectTrigger = source.effectTrigger; effectTriggerProgress = source.effectTriggerProgress;
        effectTimeOffset = source.effectTimeOffset; effectDuration = source.effectDuration;
        debris3dEnabled = source.debris3dEnabled;
        cameraShakeEnabled = source.cameraShakeEnabled;
        cameraShakeIntensity = source.cameraShakeIntensity;
        cameraShakeDuration = source.cameraShakeDuration;
    }
    public boolean isDustEnabled() { return dustEnabled; }
    public void setDustEnabled(boolean value) { dustEnabled = value; }
    public float getDustIntensity() { return finite(dustIntensity != null ? dustIntensity : 1, 1, 0, 5); }
    public void setDustIntensity(float value) { dustIntensity = finite(value, 1, 0, 5); }
    public float getDustSpread() { return finite(dustSpread != null ? dustSpread : 0.6f, 0.6f, 0, 5); }
    public void setDustSpread(float value) { dustSpread = finite(value, 0.6f, 0, 5); }

    public float getMotionDamping() { return finite(motionDamping != null ? motionDamping : 6, 6, 0.5f, 12); }
    public void setMotionDamping(float value) { motionDamping = finite(value, 6, 0.5f, 12); }
    public float getDebrisRatio() { return finite(debrisRatio != null ? debrisRatio : 0.8f, 0.8f, 0, 1); }
    public void setDebrisRatio(float value) { debrisRatio = finite(value, 0.8f, 0, 1); }
    public Motion getMotion() { return motion != null ? motion : Motion.NONE; }
    public void setMotion(Motion value) { motion = value != null ? value : Motion.NONE; }
    public float getMotionStrength() { return finite(motionStrength != null ? motionStrength : 1, 1, 0, 1); }
    public void setMotionStrength(float value) { motionStrength = finite(value, 1, 0, 1); }
    public int getMotionCycles() { return motionCycles != null ? Math.clamp(motionCycles, 1, 8) : 3; }
    public void setMotionCycles(int value) { motionCycles = Math.clamp(value, 1, 8); }
    public float getBounceHeight() { return finite(bounceHeight != null ? bounceHeight : 1, 1, 0, 100); }
    public void setBounceHeight(float value) { bounceHeight = finite(value, 1, 0, 100); }
    public boolean usesGeometry() { return usesTranslation() || usesRotation() || usesScale(); }

    public float getPivotX() { return finite(pivotX, 0, -10000, 10000); }
    public float getPivotY() { return finite(pivotY, 0, -10000, 10000); }
    public float getPivotZ() { return finite(pivotZ, 0, -10000, 10000); }
    public void setCustomPivot(float x, float y, float z) {
        pivotX = finite(x, 0, -10000, 10000);
        pivotY = finite(y, 0, -10000, 10000);
        pivotZ = finite(z, 0, -10000, 10000);
    }
    private static float finite(float value, float fallback, float min, float max) {
        return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback;
    }
    public WholeContainerAnimationConfig copy() {
        WholeContainerAnimationConfig copy = new WholeContainerAnimationConfig();
        copy.copyStateFrom(this);
        return copy;
    }

    public void copyStateFrom(WholeContainerAnimationConfig source) {
        flightPath = source.flightPath;
        arcHeight = source.arcHeight;
        motion = source.motion;
        motionStrength = source.motionStrength;
        motionCycles = source.motionCycles;
        bounceHeight = source.bounceHeight;
        motionDamping = source.motionDamping;
        debrisRatio = source.debrisRatio;
        dustPreset = source.dustPreset;
        dustEnabled = source.dustEnabled;
        dustIntensity = source.dustIntensity;
        dustSpread = source.dustSpread;
        shockwaveCount = source.shockwaveCount;
        shockwaveDecay = source.shockwaveDecay;
        shockwaveStartScale = source.shockwaveStartScale;
        effectTrigger = source.effectTrigger;
        effectTriggerProgress = source.effectTriggerProgress;
        effectTimeOffset = source.effectTimeOffset;
        effectDuration = source.effectDuration;
        debris3dEnabled = source.debris3dEnabled;
        cameraShakeEnabled = source.cameraShakeEnabled;
        cameraShakeIntensity = source.cameraShakeIntensity;
        cameraShakeDuration = source.cameraShakeDuration;
        effect = source.effect;
        pivot = source.pivot;
        scale = source.scale;
        offsetX = source.offsetX;
        offsetY = source.offsetY;
        offsetZ = source.offsetZ;
        rotationX = source.rotationX;
        rotationY = source.rotationY;
        rotationZ = source.rotationZ;
        translationEnabled = source.translationEnabled;
        rotationEnabled = source.rotationEnabled;
        scaleEnabled = source.scaleEnabled;
        opacityEnabled = source.opacityEnabled;
        opacity = source.opacity;
        pivotX = source.pivotX;
        pivotY = source.pivotY;
        pivotZ = source.pivotZ;
    }

    public boolean hasSameValues(WholeContainerAnimationConfig other) {
        return other != null
                && getEffect() == other.getEffect() && getPivot() == other.getPivot()
                && Float.compare(getScale(), other.getScale()) == 0
                && Float.compare(getOffsetX(), other.getOffsetX()) == 0
                && Float.compare(getOffsetY(), other.getOffsetY()) == 0
                && Float.compare(getOffsetZ(), other.getOffsetZ()) == 0
                && Float.compare(getRotationX(), other.getRotationX()) == 0
                && Float.compare(getRotationY(), other.getRotationY()) == 0
                && Float.compare(getRotationZ(), other.getRotationZ()) == 0
                && isTranslationEnabled() == other.isTranslationEnabled()
                && isRotationEnabled() == other.isRotationEnabled()
                && isScaleEnabled() == other.isScaleEnabled()
                && isOpacityEnabled() == other.isOpacityEnabled()
                && Float.compare(getOpacity(), other.getOpacity()) == 0
                && getFlightPath() == other.getFlightPath()
                && Float.compare(getArcHeight(), other.getArcHeight()) == 0
                && getMotion() == other.getMotion()
                && Float.compare(getMotionStrength(), other.getMotionStrength()) == 0
                && getMotionCycles() == other.getMotionCycles()
                && Float.compare(getBounceHeight(), other.getBounceHeight()) == 0
                && Float.compare(getMotionDamping(), other.getMotionDamping()) == 0
                && getDustPreset() == other.getDustPreset()
                && isDustEnabled() == other.isDustEnabled()
                && Float.compare(getDustIntensity(), other.getDustIntensity()) == 0
                && Float.compare(getDustSpread(), other.getDustSpread()) == 0
                && getShockwaveCount() == other.getShockwaveCount()
                && Float.compare(getShockwaveDecay(), other.getShockwaveDecay()) == 0
                && Float.compare(getShockwaveStartScale(), other.getShockwaveStartScale()) == 0
                && getEffectTrigger() == other.getEffectTrigger()
                && Float.compare(getEffectTriggerProgress(), other.getEffectTriggerProgress()) == 0
                && Float.compare(getEffectTimeOffset(), other.getEffectTimeOffset()) == 0
                && Float.compare(getEffectDuration(), other.getEffectDuration()) == 0
                && isDebris3dEnabled() == other.isDebris3dEnabled()
                && isCameraShakeEnabled() == other.isCameraShakeEnabled()
                && Float.compare(getCameraShakeIntensity(), other.getCameraShakeIntensity()) == 0
                && Float.compare(getCameraShakeDuration(), other.getCameraShakeDuration()) == 0
                && Float.compare(getDebrisRatio(), other.getDebrisRatio()) == 0
                && Float.compare(getPivotX(), other.getPivotX()) == 0
                && Float.compare(getPivotY(), other.getPivotY()) == 0
                && Float.compare(getPivotZ(), other.getPivotZ()) == 0;
    }
}
