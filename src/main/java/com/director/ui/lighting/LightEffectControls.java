package com.director.ui.lighting;

import com.director.lighting.LightEffect;
import com.director.ui.panels.LightsPanel;
import imgui.ImGui;
import imgui.type.ImInt;

/** Explicit apply keeps several related controls in one undoable edit. */
public final class LightEffectControls {
    private LightEffect source;
    private final ImInt mode=new ImInt(),seed=new ImInt();
    private final float[] depth={0},frequency={1};
    public LightEffect render(LightEffect current) {
        if(!current.equals(source)) {
            source=current;mode.set(current.mode().ordinal());seed.set(current.seed());
            depth[0]=current.depth();frequency[0]=current.frequency();
        }
        ImGui.combo(LightsPanel.tr("effect_mode"),mode,new String[]{LightsPanel.tr("effect_none"),
                LightsPanel.tr("effect_flicker"),LightsPanel.tr("effect_breath"),LightsPanel.tr("effect_pulse")});
        ImGui.sliderFloat(LightsPanel.tr("effect_depth"),depth,0,1);
        ImGui.sliderFloat(LightsPanel.tr("effect_frequency"),frequency,.05f,10);
        ImGui.inputInt(LightsPanel.tr("effect_seed"),seed);
        return new LightEffect(LightEffect.Mode.values()[mode.get()],depth[0],frequency[0],seed.get());
    }
}
