package com.director.core.animation.effect.preset;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.i18n.DirectorI18n;

import java.util.List;

/**
 * 魔法召唤预设包：开场闪白光 + 环绕魔法光焰（MAGIC_FLARE）。
 */
public class MagicSummonPreset implements EffectPreset {

    @Override
    public String getName() {
        return DirectorI18n.translate("gui.director.effect.preset.magic_summon.name");
    }

    @Override
    public String getDescription() {
        return DirectorI18n.translate("gui.director.effect.preset.magic_summon.desc");
    }

    @Override
    public List<String> getTags() {
        return List.of("magic", "fantasy", "summon");
    }

    @Override
    public void applyTo(ClipAnimationConfig config) {
        if (config == null) return;
        EffectInstance.EffectPhase phase = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT
                ? EffectInstance.EffectPhase.EXIT
                : EffectInstance.EffectPhase.ENTER;

        // 1. 开场召唤闪光
        EffectInstance flash = new EffectInstance(EffectType.FLASH_WHITE);
        flash.setStartOffset(0.0f);
        flash.setDuration(0.20f);
        flash.setEnabled(true);
        flash.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        flash.setPhase(phase);
        IBlockEffect flashImpl = BlockEffectRegistry.get(EffectType.FLASH_WHITE);
        if (flashImpl != null) flash.getParams().putAll(flashImpl.getDefaultParams());
        flash.setFloat("intensity", 1.1f);
        config.addEffect(flash);

        // 2. 环绕魔法光焰
        EffectInstance flare = new EffectInstance(EffectType.MAGIC_FLARE);
        flare.setStartOffset(0.05f);
        flare.setDuration(0.80f);
        flare.setEnabled(true);
        flare.setTriggerMode(EffectInstance.TriggerMode.CONTINUOUS);
        flare.setPhase(phase);
        IBlockEffect flareImpl = BlockEffectRegistry.get(EffectType.MAGIC_FLARE);
        if (flareImpl != null) flare.getParams().putAll(flareImpl.getDefaultParams());
        flare.setFloat("intensity", 1.2f);
        flare.setFloat("radius", 0.55f);
        flare.setFloat("spinSpeed", 2.0f);
        config.addEffect(flare);
    }
}
