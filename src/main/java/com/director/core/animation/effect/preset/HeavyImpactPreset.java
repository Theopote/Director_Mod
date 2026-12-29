package com.director.core.animation.effect.preset;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.i18n.DirectorI18n;

import java.util.List;

/**
 * 重型砸落预设包：强力扬尘 + 地面冲击涟漪，自动适配入场落位 / 拆除起爆时机。
 */
public class HeavyImpactPreset implements EffectPreset {

    @Override
    public String getName() {
        return DirectorI18n.translate("gui.director.effect.preset.heavy_impact.name");
    }

    @Override
    public String getDescription() {
        return DirectorI18n.translate("gui.director.effect.preset.heavy_impact.desc");
    }

    @Override
    public List<String> getTags() {
        return List.of("heavy", "land", "impact", "physical");
    }

    @Override
    public void applyTo(ClipAnimationConfig config) {
        if (config == null) return;
        boolean exit = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT;
        EffectInstance.EffectPhase phase = exit
                ? EffectInstance.EffectPhase.EXIT
                : EffectInstance.EffectPhase.ENTER;
        float triggerOffset = exit ? 0.02f : 0.95f;

        EffectInstance dust = new EffectInstance(EffectType.DUST_BURST);
        dust.setStartOffset(triggerOffset);
        dust.setDuration(0.30f);
        dust.setEnabled(true);
        dust.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        dust.setPhase(phase);
        IBlockEffect dustImpl = BlockEffectRegistry.get(EffectType.DUST_BURST);
        if (dustImpl != null) dust.getParams().putAll(dustImpl.getDefaultParams());
        dust.setFloat("intensity", 2.5f);
        dust.setFloat("radius", 1.2f);
        config.addEffect(dust);

        EffectInstance ripple = new EffectInstance(EffectType.IMPACT_RIPPLE);
        ripple.setStartOffset(triggerOffset);
        ripple.setDuration(0.40f);
        ripple.setEnabled(true);
        ripple.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        ripple.setPhase(phase);
        IBlockEffect rippleImpl = BlockEffectRegistry.get(EffectType.IMPACT_RIPPLE);
        if (rippleImpl != null) ripple.getParams().putAll(rippleImpl.getDefaultParams());
        ripple.setFloat("radius", 2.0f);
        ripple.setFloat("intensity", 1.5f);
        config.addEffect(ripple);
    }
}
