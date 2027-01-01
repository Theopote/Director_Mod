package com.director.atmosphere;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TrackType;

/**
 * 定点粒子发生器时间线片段（挂在 {@link TrackType#PARTICLE} 轨道上）。
 *
 * <p>在片段区间 {@code [startTime, endTime]} 内，以确定性局部时间
 * {@code t = currentTime - startTime} 驱动烟花、喷泉、爆炸尘、定向火花或烟柱。</p>
 */
public class ParticleEmitterClip extends TimelineClip {

    private ParticleEmitterConfig config;

    public ParticleEmitterClip(String label, float startTime, float endTime, ParticleEmitterConfig config) {
        super(label != null && !label.isBlank() ? label : defaultLabel(config),
                startTime,
                endTime,
                TrackType.PARTICLE.getClipColor());
        this.config = config != null
                ? config
                : ParticleEmitterConfig.defaults(ParticleEmitterPreset.FIREWORK, 0, 64, 0, 1);
    }

    public ParticleEmitterClip(ParticleEmitterClip other) {
        super(other);
        this.config = other != null && other.config != null
                ? other.config
                : ParticleEmitterConfig.defaults(ParticleEmitterPreset.FIREWORK, 0, 64, 0, 1);
    }

    private static String defaultLabel(ParticleEmitterConfig cfg) {
        return cfg != null && cfg.preset() != null
                ? cfg.preset().displayName()
                : ParticleEmitterPreset.FIREWORK.displayName();
    }

    public ParticleEmitterConfig getConfig() {
        return config;
    }

    public void setConfig(ParticleEmitterConfig config) {
        if (config != null) {
            this.config = config;
        }
    }

    @Override
    public void addKeyframe(float time) {
        if (containsTime(time) && findKeyframeAt(time, 0.0001f) == null) {
            addKeyframe(new ParticleClipKeyframe(
                    time,
                    com.director.timeline.model.TimelineInterpolation.SMOOTH,
                    sampleIntensity(time)));
        }
    }

    @Override
    public void addKeyframe(com.director.timeline.model.clip.ClipKeyframe keyframe) {
        if (keyframe == null) return;
        if (keyframe instanceof ParticleClipKeyframe) {
            super.addKeyframe(keyframe);
        } else {
            super.addKeyframe(new ParticleClipKeyframe(
                    keyframe.getTime(),
                    keyframe.getInterpolation(),
                    sampleIntensity(keyframe.getTime())));
        }
    }

    /**
     * 在给定全局时间采样粒子强度（0.05x .. 2.00x）。
     * 若片段无关键帧则返回静态 {@code config.intensity()}；
     * 若有关键帧则按前关键帧的 {@link com.director.timeline.model.TimelineInterpolation} 平滑插值。
     */
    public float sampleIntensity(float globalTime) {
        var keys = getClipKeyframes();
        if (keys == null || keys.isEmpty()) {
            return config.intensity();
        }
        ParticleClipKeyframe prev = null;
        ParticleClipKeyframe next = null;
        for (var k : keys) {
            if (!(k instanceof ParticleClipKeyframe pk)) continue;
            if (pk.getTime() <= globalTime) {
                if (prev == null || pk.getTime() >= prev.getTime()) {
                    prev = pk;
                }
            } else {
                if (next == null || pk.getTime() < next.getTime()) {
                    next = pk;
                }
            }
        }
        if (prev == null && next == null) {
            return config.intensity();
        }
        if (prev == null) {
            return next.getIntensity();
        }
        if (next == null) {
            return prev.getIntensity();
        }
        float span = next.getTime() - prev.getTime();
        if (span <= 1e-6f) {
            return next.getIntensity();
        }
        float t = Math.clamp((globalTime - prev.getTime()) / span, 0f, 1f);
        var interp = prev.getInterpolation();
        float eased = interp == null ? t : switch (interp) {
            case STEP -> 0f;
            case SMOOTH -> t * t * (3f - 2f * t);
            case LINEAR -> t;
        };
        float val = prev.getIntensity() + (next.getIntensity() - prev.getIntensity()) * eased;
        return Math.clamp(val, ParticleClipKeyframe.MIN_INTENSITY, ParticleClipKeyframe.MAX_INTENSITY);
    }

    /**
     * 返回应用了关键帧插值强度后的当前时刻有效配置。
     */
    public ParticleEmitterConfig sampleConfig(float globalTime) {
        float sampled = sampleIntensity(globalTime);
        return Math.abs(sampled - config.intensity()) < 1e-5f
                ? config
                : config.withIntensity(sampled);
    }
}
