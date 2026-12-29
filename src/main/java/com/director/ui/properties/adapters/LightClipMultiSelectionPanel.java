package com.director.ui.properties.adapters;

import com.director.lighting.*;
import com.director.timeline.model.TimelineModel;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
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
 * <p>
 * Phase 2.10-E.R hardening:
 * - ER-01: Preserves user-requested fade values without per-clip truncation.
 * - ER-02: Draft state bound to exact `(model, clipSet, fadeSignature)` + transaction hook cleanup.
 * - ER-03: Clearly distinguishes timeline clip selection from LightsPanel selection and warns when linked lights are shared.
 * - ER-04: Enforces track lock + group lock + export + Gizmo lock consistently with E.1 single-clip rules.
 * - ER-06: Explicitly surfaces mixed fade values across selected clips before applying overwrite.
 */
public final class LightClipMultiSelectionPanel {
    private static final LightGroupControls GROUP_CONTROLS = new LightGroupControls();
    private static final LightClipBatchOperations.BatchDraftTracker DRAFT_TRACKER =
            new LightClipBatchOperations.BatchDraftTracker();
    private static TimelineModel lastOwner;
    private static final float[] batchFadeIn = {0f};
    private static final float[] batchFadeOut = {0f};

    static {
        PointLightParameterEditing.registerTransactionHook(revertOnly -> DRAFT_TRACKER.clear());
    }

    private LightClipMultiSelectionPanel() {}

    public static void render(TimelineModel model, List<LightTimelineClip> clips) {
        if (model == null || clips == null || clips.size() < 2) {
            DRAFT_TRACKER.clear();
            return;
        }
        if (lastOwner != model) {
            lastOwner = model;
            GROUP_CONTROLS.resetForProjectChange();
            DRAFT_TRACKER.clear();
        }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        boolean gizmoDragging = com.director.client.gizmo.GizmoManager.get().isDraggingHandle();
        boolean anyClipLocked = LightClipBatchOperations.isAnyClipLocked(model, clips);
        // ER-04: Match E.1 single-clip permission boundary — track lock, group lock, export, or Gizmo drag locks all edits here
        boolean locked = exporting || gizmoDragging || anyClipLocked;
        if (exporting) {
            DRAFT_TRACKER.clear();
        }

        List<PointLight> linkedLights = LightClipBatchOperations.resolveLinkedLights(model, clips);
        Set<UUID> linkedIds = new LinkedHashSet<>();
        for (PointLight l : linkedLights) linkedIds.add(l.id());

        // ER-02 & ER-06: Re-sync draft inputs only when model, exact clip set, or underlying fade values change
        var fadeSummary = LightClipBatchOperations.summarizeFade(clips);
        if (DRAFT_TRACKER.shouldSync(model, clips)) {
            batchFadeIn[0] = fadeSummary.initialFadeIn();
            batchFadeOut[0] = fadeSummary.initialFadeOut();
        }

        ImGui.textDisabled(LightsPanel.tr("clip_batch_summary", clips.size(), linkedLights.size()));
        if (exporting) {
            com.director.ui.feedback.InlineNotice.drawReason(LightsPanel.tr("exporting_locked"));
        } else if (gizmoDragging) {
            com.director.ui.feedback.InlineNotice.drawReason(LightsPanel.tr("gizmo_dragging_reason"));
        } else if (anyClipLocked) {
            com.director.ui.feedback.InlineNotice.drawReason(LightsPanel.tr("clip_batch_locked_reason"));
        }

        // Card 1: Batch Clip Fade & Effects
        boolean clipCardOpen = Card.begin("light.clip.batch_ops", LightsPanel.tr("clip_batch_card_title", clips.size()));
        try {
            if (clipCardOpen) {
                if (fadeSummary.isMixed()) {
                    ImGui.textDisabled(LightsPanel.tr("clip_batch_mixed_fade_hint"));
                }
                ImGui.beginDisabled(locked);
                try {
                    float maxFade = 60f;
                    for (LightTimelineClip c : clips) {
                        maxFade = Math.max(maxFade, c.getLength());
                    }
                    PropertyRow.field(LightsPanel.tr("fade_in"));
                    ImGui.dragFloat("##batch_clip_fade_in", batchFadeIn, 0.02f, 0f, maxFade, "%.2fs");
                    if (!locked) {
                        LightParameterControls.resetOnRightClick(batchFadeIn, 0f);
                    }
                    PropertyRow.field(LightsPanel.tr("fade_out"));
                    ImGui.dragFloat("##batch_clip_fade_out", batchFadeOut, 0.02f, 0f, maxFade, "%.2fs");
                    if (!locked) {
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

        // Card 2: Linked Lights Batch Enable/Disable & Group Management (respects unified lock boundary ER-04)
        if (!linkedLights.isEmpty()) {
            boolean anyEnabled = linkedLights.stream().anyMatch(PointLight::enabled);
            boolean anyDisabled = linkedLights.stream().anyMatch(l -> !l.enabled());
            boolean anyKeyed = clips.stream().anyMatch(c -> !c.getClipKeyframes().isEmpty());
            boolean hasExternalRefs = LightClipBatchOperations.hasExternalClipReferences(model, clips);

            boolean lightsCardOpen = Card.begin("light.clip.batch_lights",
                    LightsPanel.tr("clip_batch_linked_lights", linkedLights.size()));
            try {
                if (lightsCardOpen) {
                    if (hasExternalRefs) {
                        ImGui.textDisabled(LightsPanel.tr("clip_batch_shared_light_hint"));
                    }
                    ImGui.beginDisabled(locked);
                    try {
                        float spx = ImGui.getStyle().getItemSpacing().x;
                        float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                        ImGui.beginDisabled(!anyDisabled);
                        try {
                            if (ImGui.button(LightsPanel.tr("enable_selected", linkedLights.size()) + "##clip_batch_en", halfW, btnH)) {
                                PointLightController.get().cancelDrag();
                                PointLightEditor.setLightsEnabled(model, linkedIds, true);
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                        ImGui.sameLine();
                        ImGui.beginDisabled(!anyEnabled);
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
                        GROUP_CONTROLS.renderGroupAssignmentInline(model, linkedLights, locked);
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            } finally {
                Card.end();
            }

            var groupInfo = LightSelectionScope.resolveGroupSelection(model, linkedLights);
            if (groupInfo.showsGroupSettings()) {
                GROUP_CONTROLS.renderGroupSettingsCards(model, groupInfo, linkedLights.getFirst(), locked);
            }
        }
    }
}
