package com.director.ui.lighting;

import com.director.lighting.LightEffect;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.PropertyRow;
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
        PropertyRow.field(LightsPanel.tr("effect_mode"));
        ImGui.combo("##light_effect_mode",mode,new String[]{LightsPanel.tr("effect_none"),
                LightsPanel.tr("effect_flicker"),LightsPanel.tr("effect_breath"),LightsPanel.tr("effect_pulse")});
        LightEffect.Mode selectedMode = LightEffect.Mode.values()[Math.max(0, Math.min(mode.get(), LightEffect.Mode.values().length - 1))];
        if (selectedMode != LightEffect.Mode.NONE) {
            PropertyRow.field(LightsPanel.tr("effect_depth"));
            ImGui.sliderFloat("##light_effect_depth",depth,0,1,"%.2f");
            PropertyRow.field(LightsPanel.tr("effect_frequency"));
            ImGui.sliderFloat("##light_effect_frequency",frequency,.05f,10,"%.2f");
            PropertyRow.field(LightsPanel.tr("effect_seed"));
            ImGui.inputInt("##light_effect_seed",seed);
        }
        return new LightEffect(selectedMode,depth[0],frequency[0],seed.get());
    }
}
