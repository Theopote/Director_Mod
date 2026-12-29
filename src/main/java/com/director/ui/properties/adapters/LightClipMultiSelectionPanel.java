package com.director.ui.properties.adapters;

import com.director.lighting.*;
import com.director.timeline.model.TimelineModel;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.UITheme;
import imgui.ImGui;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Dedicated batch inspector for multi-selected {@link LightTimelineClip} items on the timeline.
 * Prevents falling through to a misleading single-clip inspector while providing safe, atomic-Undo
 * batch fade, effect clear, base enabled toggle, and group management aligned with LightsPanel multi-select.
 */
public final class LightClipMultiSelectionPanel {
    private static final LightGroupControls GROUP_CONTROLS = new LightGroupControls();
    private static TimelineModel lastOwner;
    private static final float[] batchFadeIn = {0f};
    private static final float[] batchFadeOut = {0f};
    private static int lastClipCount;
    private static LightTimelineClip lastFirstClip;

    private LightClipMultiSelectionPanel() {}

    public static void render(TimelineModel model, List<LightTimelineClip> clips) {
        if (model == null || clips == null || clips.size() < 2) return;
        if (lastOwner != model) {
            lastOwner = model;
            GROUP_CONTROLS.resetForProjectChange();
            lastClipCount = 0;
            lastFirstClip = null;
        }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean anyClipLocked = LightClipBatchOperations.isAnyClipLocked(model, clips);
        List<PointLight> linkedLights = LightClipBatchOperations.resolveLinkedLights(model, clips);
        Set<UUID> linkedIds = new LinkedHashSet<>();
        for (PointLight l : linkedLights) linkedIds.add(l.id());

        // Seed fade inputs once when selection changes
        LightTimelineClip firstClip = clips.getFirst();
        if (clips.size() != lastClipCount || firstClip != lastFirstClip) {
            lastClipCount = clips.size();
            lastFirstClip = firstClip;
            batchFadeIn[0] = firstClip.fadeIn();
            batchFadeOut[0] = firstClip.fadeOut();
        }

        ImGui.textDisabled(LightsPanel.tr("clip_batch_summary", clips.size(), linkedLights.size()));
        if (exporting) {
            com.director.ui.feedback.InlineNotice.drawReason(LightsPanel.tr("exporting_locked"));
        } else if (anyClipLocked) {
            com.director.ui.feedback.InlineNotice.drawReason(LightsPanel.tr("clip_batch_locked_reason"));
        }

        // Card 1: Batch Clip Fade & Effects
        boolean clipCardOpen = Card.begin("light.clip.batch_ops", LightsPanel.tr("clip_batch_card_title", clips.size()));
        try {
            if (clipCardOpen) {
                ImGui.beginDisabled(exporting || anyClipLocked);
                try {
                    float maxFade = 10f;
                    for (LightTimelineClip c : clips) {
                        maxFade = Math.max(maxFade, c.getLength());
                    }
                    PropertyRow.field(LightsPanel.tr("fade_in"));
                    ImGui.dragFloat("##batch_clip_fade_in", batchFadeIn, 0.02f, 0f, maxFade, "%.2fs");
                    if (!exporting && !anyClipLocked) {
                        LightParameterControls.resetOnRightClick(batchFadeIn, 0f);
                    }
                    PropertyRow.field(LightsPanel.tr("fade_out"));
                    ImGui.dragFloat("##batch_clip_fade_out", batchFadeOut, 0.02f, 0f, maxFade, "%.2fs");
                    if (!exporting && !anyClipLocked) {
                        LightParameterControls.resetOnRightClick(batchFadeOut, 0f);
                    }
                    float btnH = UITheme.Spacing.BUTTON_HEIGHT;
                    if (ImGui.button(LightsPanel.tr("clip_batch_apply_fade", clips.size()) + "##batch_apply_fade", -1f, btnH)) {
                        LightClipBatchOperations.applyBatchFade(model, clips, batchFadeIn[0], batchFadeOut[0]);
                    }

                    boolean anyEffect = clips.stream().anyMatch(c -> c.effect().mode() != LightEffect.Mode.NONE);
                    if (anyEffect) {
                        if (ImGui.button(LightsPanel.tr("clip_batch_clear_effects") + "##batch_clr_fx", -1f, btnH)) {
                            LightClipBatchOperations.clearBatchEffects(model, clips);
                        }
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
        } finally {
            Card.end();
        }

        // Card 2: Linked Lights Batch Enable/Disable & Group Management
        if (!linkedLights.isEmpty()) {
            boolean anyGroupLocked = linkedLights.stream().anyMatch(l -> LightEditContext.isLightGroupLocked(model, l));
            boolean anyEnabled = linkedLights.stream().anyMatch(PointLight::enabled);
            boolean anyDisabled = linkedLights.stream().anyMatch(l -> !l.enabled());
            boolean anyKeyed = clips.stream().anyMatch(c -> !c.getClipKeyframes().isEmpty());

            boolean lightsCardOpen = Card.begin("light.clip.batch_lights",
                    LightsPanel.tr("clip_batch_linked_lights", linkedLights.size()));
            try {
                if (lightsCardOpen) {
                    ImGui.beginDisabled(exporting);
                    try {
                        float spx = ImGui.getStyle().getItemSpacing().x;
                        float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                        ImGui.beginDisabled(anyGroupLocked || !anyDisabled);
                        try {
                            if (ImGui.button(LightsPanel.tr("enable_selected", linkedLights.size()) + "##clip_batch_en", halfW, btnH)) {
                                PointLightController.get().cancelDrag();
                                PointLightEditor.setLightsEnabled(model, linkedIds, true);
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                        ImGui.sameLine();
                        ImGui.beginDisabled(anyGroupLocked || !anyEnabled);
                        try {
                            if (ImGui.button(LightsPanel.tr("disable_selected", linkedLights.size()) + "##clip_batch_dis", halfW, btnH)) {
                                PointLightController.get().cancelDrag();
                                PointLightEditor.setLightsEnabled(model, linkedIds, false);
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                        if (anyKeyed) {
                            ImGui.textDisabled(LightsPanel.tr("base_enabled_keyframe_note"));
                        }

                        ImGui.separator();
                        GROUP_CONTROLS.renderGroupAssignmentInline(model, linkedLights, exporting);
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            } finally {
                Card.end();
            }

            var groupInfo = LightSelectionScope.resolveGroupSelection(model, linkedLights);
            if (groupInfo.showsGroupSettings()) {
                GROUP_CONTROLS.renderGroupSettingsCards(model, groupInfo, linkedLights.getFirst(), exporting);
            }
        }
    }
}
