package com.director.ui.lighting;

import com.director.lighting.LightEffect;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.PropertyRow;
import imgui.ImGui;
import imgui.flag.ImGuiMouseButton;
import imgui.type.ImInt;

import java.util.function.Consumer;

/** Live-previewable light effect controls with right-click reset to defaults. */
public final class LightEffectControls {
    private LightEffect source;
    private final ImInt mode=new ImInt(),seed=new ImInt();
    private final float[] depth={0},frequency={1};

    private void syncFrom(LightEffect current) {
        if(!current.equals(source)) {
            source=current;mode.set(current.mode().ordinal());seed.set(current.seed());
            depth[0]=current.depth();frequency[0]=current.frequency();
        }
    }

    public LightEffect render(LightEffect current) {
        syncFrom(current);
        PropertyRow.field(LightsPanel.tr("effect_mode"));
        ImGui.combo("##light_effect_mode",mode,new String[]{LightsPanel.tr("effect_none"),
                LightsPanel.tr("effect_flicker"),LightsPanel.tr("effect_breath"),LightsPanel.tr("effect_pulse")});
        LightEffect.Mode selectedMode = LightEffect.Mode.values()[Math.max(0, Math.min(mode.get(), LightEffect.Mode.values().length - 1))];
        if (selectedMode != LightEffect.Mode.NONE) {
            PropertyRow.field(LightsPanel.tr("effect_depth"));
            ImGui.sliderFloat("##light_effect_depth",depth,0,1,"%.2f");
            if (ImGui.isItemHovered() && ImGui.isMouseClicked(ImGuiMouseButton.Right)) depth[0] = 0.5f;
            PropertyRow.field(LightsPanel.tr("effect_frequency"));
            ImGui.sliderFloat("##light_effect_frequency",frequency,.05f,10,"%.2f");
            if (ImGui.isItemHovered() && ImGui.isMouseClicked(ImGuiMouseButton.Right)) frequency[0] = 1f;
            PropertyRow.field(LightsPanel.tr("effect_seed"));
            ImGui.inputInt("##light_effect_seed",seed);
            if (ImGui.isItemHovered() && ImGui.isMouseClicked(ImGuiMouseButton.Right)) seed.set(0);
        }
        float d = Float.isFinite(depth[0]) ? Math.max(0f, Math.min(1f, depth[0])) : 0f;
        float f = Float.isFinite(frequency[0]) ? Math.max(0.05f, Math.min(10f, frequency[0])) : 1f;
        return new LightEffect(selectedMode, d, f, seed.get());
    }

    /**
     * Live-preview mode: drags call {@code onPreview} immediately and commit one atomic Undo via {@code onCommit} on release.
     */
    public void renderLive(LightEffect current, boolean locked, Consumer<LightEffect> onPreview, Runnable onCommit) {
        syncFrom(current);
        boolean changed = false;
        boolean active = false;
        boolean finished = false;

        PropertyRow.field(LightsPanel.tr("effect_mode"));
        if (ImGui.combo("##light_effect_mode", mode, new String[]{LightsPanel.tr("effect_none"),
                LightsPanel.tr("effect_flicker"), LightsPanel.tr("effect_breath"), LightsPanel.tr("effect_pulse")})) {
            changed = true;
            finished = true;
            // Give a sensible default depth when switching from NONE so the user sees the effect immediately
            if (current.mode() == LightEffect.Mode.NONE && mode.get() != 0 && depth[0] <= 1e-4f) {
                depth[0] = 0.5f;
            }
        }
        LightEffect.Mode selectedMode = LightEffect.Mode.values()[Math.max(0, Math.min(mode.get(), LightEffect.Mode.values().length - 1))];
        if (selectedMode != LightEffect.Mode.NONE) {
            PropertyRow.field(LightsPanel.tr("effect_depth"));
            changed |= ImGui.sliderFloat("##light_effect_depth", depth, 0, 1, "%.2f");
            active |= ImGui.isItemActive();
            finished |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && ImGui.isItemHovered() && ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                depth[0] = 0.5f; changed = true; finished = true;
            }

            PropertyRow.field(LightsPanel.tr("effect_frequency"));
            changed |= ImGui.sliderFloat("##light_effect_frequency", frequency, .05f, 10, "%.2f");
            active |= ImGui.isItemActive();
            finished |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && ImGui.isItemHovered() && ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                frequency[0] = 1f; changed = true; finished = true;
            }

            PropertyRow.field(LightsPanel.tr("effect_seed"));
            changed |= ImGui.inputInt("##light_effect_seed", seed);
            active |= ImGui.isItemActive();
            finished |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && ImGui.isItemHovered() && ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                seed.set(0); changed = true; finished = true;
            }
        }

        if (changed && !locked) {
            float d = Float.isFinite(depth[0]) ? Math.max(0f, Math.min(1f, depth[0])) : current.depth();
            float f = Float.isFinite(frequency[0]) ? Math.max(0.05f, Math.min(10f, frequency[0])) : current.frequency();
            LightEffect next = new LightEffect(selectedMode, d, f, seed.get());
            source = next;
            onPreview.accept(next);
        }
        if (finished || !active) {
            onCommit.run();
        }
    }
}
