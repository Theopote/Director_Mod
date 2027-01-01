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
}
