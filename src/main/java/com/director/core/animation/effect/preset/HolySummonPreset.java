package com.director.core.animation.effect.preset;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.i18n.DirectorI18n;

import java.util.List;

/**
 * 神圣降临预设包：开场强闪白 + 环绕魔法光焰 + 带雾神圣脉冲。
 */
public class HolySummonPreset implements EffectPreset {

    @Override
    public String getName() {
        return DirectorI18n.translate("gui.director.effect.preset.holy_summon.name");
    }

    @Override
    public String getDescription() {
        return DirectorI18n.translate("gui.director.effect.preset.holy_summon.desc");
    }

    @Override
    public List<String> getTags() {
        return List.of("magic", "holy", "energy", "bright");
    }

    @Override
    public void applyTo(ClipAnimationConfig config) {
        if (config == null) return;
        EffectInstance.EffectPhase phase = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT
                ? EffectInstance.EffectPhase.EXIT
                : EffectInstance.EffectPhase.ENTER;

        // 1. 开场强光（补齐默认参数）
        EffectInstance flash = new EffectInstance(EffectType.FLASH_WHITE);
        flash.setStartOffset(0.0f);
        flash.setDuration(0.22f);
        flash.setEnabled(true);
        flash.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        flash.setPhase(phase);
        IBlockEffect flashImpl = BlockEffectRegistry.get(EffectType.FLASH_WHITE);
        if (flashImpl != null) flash.getParams().putAll(flashImpl.getDefaultParams());
        flash.setFloat("intensity", 1.6f);
        config.addEffect(flash);

        // 2. 持续魔法光焰
        EffectInstance flare = new EffectInstance(EffectType.MAGIC_FLARE);
        flare.setStartOffset(0.08f);
        flare.setDuration(0.80f);
        flare.setEnabled(true);
        flare.setTriggerMode(EffectInstance.TriggerMode.CONTINUOUS);
        flare.setPhase(phase);
        IBlockEffect flareImpl = BlockEffectRegistry.get(EffectType.MAGIC_FLARE);
        if (flareImpl != null) flare.getParams().putAll(flareImpl.getDefaultParams());
        flare.setFloat("intensity", 1.5f);
        flare.setFloat("spinSpeed", 2.5f);
        config.addEffect(flare);

        // 3. 柔和带雾脉冲
        EffectInstance pulse = new EffectInstance(EffectType.GLOW_PULSE);
        pulse.setStartOffset(0.0f);
        pulse.setDuration(0.90f);
        pulse.setEnabled(true);
        pulse.setTriggerMode(EffectInstance.TriggerMode.CONTINUOUS);
        pulse.setPhase(phase);
        IBlockEffect pulseImpl = BlockEffectRegistry.get(EffectType.GLOW_PULSE);
        if (pulseImpl != null) pulse.getParams().putAll(pulseImpl.getDefaultParams());
        pulse.setFloat("intensity", 0.8f);
        pulse.setBoolean("cloud", true);
        config.addEffect(pulse);
    }
}
