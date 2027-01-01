package com.director.atmosphere;

import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.clip.ClipKeyframe;

import java.util.UUID;

/**
 * 粒子发生器强度关键帧（取值范围 {@code 0.05x .. 2.00x}）。
 *
 * <p>用于驱动喷泉渐启渐停、烟柱/火花强度起伏、爆炸尘淡出等确定性动画。</p>
 */
public class ParticleClipKeyframe extends ClipKeyframe {

    public static final float MIN_INTENSITY = 0.05f;
    public static final float MAX_INTENSITY = 2.00f;

    private float intensity = 1.0f;

    public ParticleClipKeyframe(float time) {
        super(time);
    }

    public ParticleClipKeyframe(float time, TimelineInterpolation interpolation, float intensity) {
        super(time, interpolation);
        setIntensity(intensity);
    }

    private ParticleClipKeyframe(UUID id, float time, TimelineInterpolation interpolation, float intensity) {
        super(id, time, interpolation);
        setIntensity(intensity);
    }

    public float getIntensity() {
        return intensity;
    }

    public void setIntensity(float intensity) {
        this.intensity = Float.isFinite(intensity)
                ? Math.clamp(intensity, MIN_INTENSITY, MAX_INTENSITY)
                : 1.0f;
    }

    @Override
    public String getType() {
        return "ParticleClipKeyframe";
    }

    @Override
    public String getName() {
        return String.format("粒子强度 %.2fx @ %.2fs", intensity, getTime());
    }

    @Override
    public ParticleClipKeyframe copy() {
        return new ParticleClipKeyframe(getTime(), getInterpolation(), intensity);
    }

    @Override
    public ParticleClipKeyframe snapshot() {
        return new ParticleClipKeyframe(getId(), getTime(), getInterpolation(), intensity);
    }

    @Override
    public boolean hasSameStateAs(ClipKeyframe other) {
        return super.hasSameStateAs(other)
                && other instanceof ParticleClipKeyframe pk
                && Float.compare(intensity, pk.intensity) == 0;
    }
}
