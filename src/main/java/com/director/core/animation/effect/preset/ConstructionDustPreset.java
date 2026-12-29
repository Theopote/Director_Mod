package com.director.core.animation.effect.preset;

import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.IBlockEffect;
import com.director.i18n.DirectorI18n;

import java.util.List;

/**
 * 建筑落尘预设包：写实克制的方块落位/起飞烟尘。
 */
public class ConstructionDustPreset implements EffectPreset {

    @Override
    public String getName() {
        return DirectorI18n.translate("gui.director.effect.preset.construction_dust.name");
    }

    @Override
    public String getDescription() {
        return DirectorI18n.translate("gui.director.effect.preset.construction_dust.desc");
    }

    @Override
    public List<String> getTags() {
        return List.of("construction", "realistic", "building");
    }

    @Override
    public void applyTo(ClipAnimationConfig config) {
        if (config == null) return;
        boolean exit = config.getPhase() == ClipAnimationConfig.AnimationPhase.EXIT;
        EffectInstance burst = new EffectInstance(EffectType.DUST_BURST);
        burst.setStartOffset(exit ? 0.05f : 0.95f);
        burst.setDuration(0.20f);
        burst.setEnabled(true);
        burst.setTriggerMode(EffectInstance.TriggerMode.ONE_SHOT);
        burst.setPhase(exit ? EffectInstance.EffectPhase.EXIT : EffectInstance.EffectPhase.ENTER);
        IBlockEffect impl = BlockEffectRegistry.get(EffectType.DUST_BURST);
        if (impl != null) burst.getParams().putAll(impl.getDefaultParams());
        burst.setFloat("intensity", 1.0f);
        burst.setFloat("radius", 0.45f);
        config.addEffect(burst);
    }
}
