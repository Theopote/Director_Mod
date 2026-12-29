package com.director.core.animation.effect.preset;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.i18n.DirectorI18n;

import java.util.List;

/**
 * 科幻扫描组装预设包：开场瞬闪白光 + 科技感高频脉冲 + 轻量位移尾迹。
 */
public class SciFiAssemblePreset implements EffectPreset {

    @Override
    public String getName() {
        return DirectorI18n.translate("gui.director.effect.preset.scifi_assemble.name");
    }

    @Override
    public String getDescription() {
        return DirectorI18n.translate("gui.director.effect.preset.scifi_assemble.desc");
    }

    @Override
    public List<String> getTags() {
        return List.of("sci-fi", "tech", "futuristic");
    }

    @Override
    public void applyTo(ClipAnimationConfig config) {
        if (config == null) return;
        EffectInstance.EffectPhase phase = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT
                ? EffectInstance.EffectPhase.EXIT
                : EffectInstance.EffectPhase.ENTER;

        // 1. 开场扫描闪白
        EffectInstance flash = new EffectInstance(EffectType.FLASH_WHITE);
        flash.setStartOffset(0.0f);
        flash.setDuration(0.18f);
        flash.setEnabled(true);
        flash.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        flash.setPhase(phase);
        IBlockEffect flashImpl = BlockEffectRegistry.get(EffectType.FLASH_WHITE);
        if (flashImpl != null) flash.getParams().putAll(flashImpl.getDefaultParams());
        flash.setFloat("intensity", 1.0f);
        config.addEffect(flash);

        // 2. 高频无雾脉冲
        EffectInstance pulse = new EffectInstance(EffectType.GLOW_PULSE);
        pulse.setStartOffset(0.05f);
        pulse.setDuration(0.80f);
        pulse.setEnabled(true);
        pulse.setTriggerMode(EffectInstance.TriggerMode.CONTINUOUS);
        pulse.setPhase(phase);
        IBlockEffect pulseImpl = BlockEffectRegistry.get(EffectType.GLOW_PULSE);
        if (pulseImpl != null) pulse.getParams().putAll(pulseImpl.getDefaultParams());
        pulse.setFloat("intensity", 0.85f);
        pulse.setFloat("radius", 0.45f);
        pulse.getParams().put("pulseCount", 3);
        pulse.setBoolean("cloud", false);
        config.addEffect(pulse);

        // 3. 轻量科技轨迹
        EffectInstance trail = new EffectInstance(EffectType.MOTION_TRAIL);
        trail.setStartOffset(0.0f);
        trail.setDuration(0.85f);
        trail.setEnabled(true);
        trail.setTriggerMode(EffectInstance.TriggerMode.CONTINUOUS);
        trail.setPhase(phase);
        IBlockEffect trailImpl = BlockEffectRegistry.get(EffectType.MOTION_TRAIL);
        if (trailImpl != null) trail.getParams().putAll(trailImpl.getDefaultParams());
        trail.setFloat("intensity", 0.7f);
        trail.setFloat("density", 0.8f);
        config.addEffect(trail);
    }
}
