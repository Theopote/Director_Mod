package com.director.core.animation.effect.preset;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.i18n.DirectorI18n;

import java.util.List;

/**
 * 大地隆起 / 破土尾迹预设包：开场大范围破土爆尘 + 运动过程位移尾迹。
 */
public class EarthRisePreset implements EffectPreset {

    @Override
    public String getName() {
        return DirectorI18n.translate("gui.director.effect.preset.earth_rise.name");
    }

    @Override
    public String getDescription() {
        return DirectorI18n.translate("gui.director.effect.preset.earth_rise.desc");
    }

    @Override
    public List<String> getTags() {
        return List.of("nature", "earth", "trail", "kinetic");
    }

    @Override
    public void applyTo(ClipAnimationConfig config) {
        if (config == null) return;
        EffectInstance.EffectPhase phase = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT
                ? EffectInstance.EffectPhase.EXIT
                : EffectInstance.EffectPhase.ENTER;

        // 1. 破土/起飞爆尘
        EffectInstance burst = new EffectInstance(EffectType.DUST_BURST);
        burst.setStartOffset(0.0f);
        burst.setDuration(0.35f);
        burst.setEnabled(true);
        burst.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        burst.setPhase(phase);
        IBlockEffect burstImpl = BlockEffectRegistry.get(EffectType.DUST_BURST);
        if (burstImpl != null) burst.getParams().putAll(burstImpl.getDefaultParams());
        burst.setFloat("intensity", 2.2f);
        burst.setFloat("radius", 0.85f);
        config.addEffect(burst);

        // 2. 运动过程位移尾迹
        EffectInstance trail = new EffectInstance(EffectType.MOTION_TRAIL);
        trail.setStartOffset(0.05f);
        trail.setDuration(0.80f);
        trail.setEnabled(true);
        trail.setTriggerMode(EffectInstance.TriggerMode.CONTINUOUS);
        trail.setPhase(phase);
        IBlockEffect trailImpl = BlockEffectRegistry.get(EffectType.MOTION_TRAIL);
        if (trailImpl != null) trail.getParams().putAll(trailImpl.getDefaultParams());
        trail.setFloat("intensity", 1.0f);
        trail.setFloat("density", 1.0f);
        config.addEffect(trail);
    }
}
