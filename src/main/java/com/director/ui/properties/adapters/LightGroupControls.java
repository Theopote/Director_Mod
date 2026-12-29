package com.director.ui.properties.adapters;

import com.director.lighting.*;
import com.director.timeline.model.TimelineModel;
import com.director.ui.lighting.LightEffectControls;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.lighting.StaggerLightCommand;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Phase 2.10-E.2 (E2-01 / E2-02): Consolidated group membership, whole-group lighting controls,
 * and stagger turn-on UI hosted in the Properties panel (single unified group input, zero duplication with LightsPanel).
 */
final class LightGroupControls {
    private final ImString groupName = new ImString(128);
    private final ImBoolean groupEnabled = new ImBoolean(true);
    private final float[] groupGain = {1f};
    private LightGroup groupSource;
    private String editedGroup;
    private LightGroup groupGainDragBefore;
    private LightGroup groupEffectDragBefore;
    private LightEffectControls groupEffects = new LightEffectControls();

    private final ImInt staggerOrder = new ImInt();
    private final ImInt staggerSeed = new ImInt();
    private final ImBoolean staggerSmooth = new ImBoolean(true);
    private final float[] staggerDuration = {3f};

    void resetForProjectChange() {
        groupName.set("");
        groupSource = null;
        editedGroup = null;
        groupGainDragBefore = null;
        groupEffectDragBefore = null;
    }

    /**
     * Renders group membership assignment controls for {@code targets} (selected lights only).
     * Respects source group lock, target group lock, and export lock.
     */
    void renderGroupAssignmentInline(TimelineModel model, List<PointLight> targets, boolean exporting) {
        if (model == null || targets == null || targets.isEmpty()) return;
        boolean anySourceLocked = targets.stream().anyMatch(l -> LightEditContext.isLightGroupLocked(model, l));
        if (anySourceLocked) {
            com.director.ui.feedback.InlineNotice.drawReason(LightsPanel.tr("source_group_locked_reason"));
        }
        ImGui.beginDisabled(exporting || anySourceLocked);
        try {
            ImGui.setNextItemWidth(-1f);
            boolean enterPressed = ImGui.inputTextWithHint(
                    "##prop_group_name", LightsPanel.tr("group_name_hint"), groupName,
                    imgui.flag.ImGuiInputTextFlags.EnterReturnsTrue);
            String typedGroup = groupName.get().strip();
            boolean targetLocked = !typedGroup.isEmpty() && LightEditContext.isGroupLocked(model, typedGroup);
            float spx = ImGui.getStyle().getItemSpacing().x;
            float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;

            ImGui.beginDisabled(targetLocked);
            try {
                String label = typedGroup.isEmpty()
                        ? (LightsPanel.tr("create_group_count", targets.size()) + "##prop_assign_grp")
                        : (LightsPanel.tr("join_group_count", targets.size()) + "##prop_assign_grp");
                if ((enterPressed && !targetLocked) || ImGui.button(label, halfW, btnH)) {
                    PointLightController.get().cancelDrag();
                    String resolved = typedGroup.isEmpty() ? PointLightEditor.nextDefaultGroupName(model) : typedGroup;
                    if (PointLightEditor.assignGroup(model, targets, resolved)) {
                        groupName.set("");
                    }
                }
                if (targetLocked && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip(LightsPanel.tr("target_group_locked_tip"));
                }
            } finally {
                ImGui.endDisabled();
            }

            ImGui.sameLine();
            boolean anyGrouped = targets.stream().anyMatch(l -> !l.group().isEmpty());
            ImGui.beginDisabled(!anyGrouped);
            try {
                if (ImGui.button(LightsPanel.tr("remove_from_group") + "##prop_ungroup", halfW, btnH)) {
                    PointLightController.get().cancelDrag();
                    PointLightEditor.assignGroup(model, targets, "");
                }
            } finally {
                ImGui.endDisabled();
            }

            List<String> existingGroups = new ArrayList<>(new TreeSet<>(
                    model.getPointLights().stream()
                            .map(PointLight::group)
                            .filter(g -> !g.isEmpty() && !LightEditContext.isGroupLocked(model, g))
                            .toList()));
            if (!existingGroups.isEmpty()) {
                ImGui.textDisabled(LightsPanel.tr("quick_join_groups"));
                float wrapX = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
                for (int i = 0; i < existingGroups.size(); i++) {
                    String g = existingGroups.get(i);
                    ImGui.pushID("prop_qgrp_" + i);
                    try {
                        if (ImGui.smallButton(visibleLabel(g))) {
                            PointLightController.get().cancelDrag();
                            PointLightEditor.assignGroup(model, targets, g);
                        }
                        if (i + 1 < existingGroups.size()) {
                            float lastX = ImGui.getItemRectMaxX();
                            if (lastX + UITheme.scaled(60f) < wrapX) ImGui.sameLine();
                        }
                    } finally {
                        ImGui.popID();
                    }
                }
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    /**
     * Renders whole-group lighting controls (enabled, gain, group effect) and stagger turn-on
     * for {@code groupInfo.commonGroup()}. Only called for {@code SINGLE_GROUPED} and {@code MULTI_SAME_GROUP}.
     */
    void renderGroupSettingsCards(
            TimelineModel model,
            LightSelectionScope.GroupSelectionInfo groupInfo,
            PointLight staggerOrigin,
            boolean exporting) {
        if (model == null || groupInfo == null || !groupInfo.showsGroupSettings()) return;
        String group = groupInfo.commonGroup();
        LightGroup current = model.getLightGroup(group);
        if (!group.equals(editedGroup) || !current.equals(groupSource)) {
            editedGroup = group;
            groupSource = current;
            groupEnabled.set(current.enabled());
            groupGain[0] = current.gain();
            groupEffects = new LightEffectControls();
            groupGainDragBefore = null;
            groupEffectDragBefore = null;
        }
        boolean locked = current.locked() || exporting;

        boolean ctrlOpen = Card.begin("prop.light.group_controls",
                LightsPanel.tr("group_controls") + " · " + visibleLabel(group), false);
        try {
            if (ctrlOpen) {
                ImGui.pushID("prop_group_controls");
                try {
                    ImGui.textWrapped(LightsPanel.tr("group_scope_notice", visibleLabel(group), groupInfo.totalGroupMembers()));
                    ImGui.beginDisabled(exporting);
                    try {
                        if (ImGui.smallButton((current.locked() ? LightsPanel.tr("unlock_group") : LightsPanel.tr("lock_group")) + "##prop_grp_lock")) {
                            PointLightEditor.toggleGroupLock(model, group);
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                    if (current.locked()) {
                        ImGui.sameLine();
                        ImGui.textDisabled(LightsPanel.tr("lock_playback_unaffected"));
                    }

                    ImGui.beginDisabled(locked);
                    try {
                        boolean changed = false;
                        boolean gainActive = false;
                        boolean gainCommit = false;
                        PropertyRow.label(LightsPanel.tr("enabled"));
                        if (ImGui.checkbox("##prop_group_enabled", groupEnabled)) {
                            changed = true;
                            gainCommit = true;
                        }
                        PropertyRow.field(LightsPanel.tr("group_gain"));
                        changed |= ImGui.sliderFloat("##prop_group_gain", groupGain, 0, 2, "%.2f");
                        gainActive |= ImGui.isItemActive();
                        gainCommit |= ImGui.isItemDeactivatedAfterEdit();
                        if (!locked && ImGui.isItemHovered() && ImGui.isMouseClicked(imgui.flag.ImGuiMouseButton.Right)) {
                            groupGain[0] = 1f;
                            changed = true;
                            gainCommit = true;
                        }
                        if (changed && !locked) {
                            float safeGain = Float.isFinite(groupGain[0])
                                    ? Math.max(0f, Math.min(2f, groupGain[0])) : current.gain();
                            if (groupGainDragBefore == null) groupGainDragBefore = current;
                            LightGroup next = new LightGroup(groupEnabled.get(), safeGain, current.effect(), current.locked());
                            if (!next.equals(current)) {
                                model.setLightGroup(group, next);
                                PointLightRuntime.invalidateLogicCache();
                                PointLightRuntime.update(model);
                                groupSource = next;
                            }
                        }
                        if ((gainCommit || !gainActive) && groupGainDragBefore != null) {
                            LightGroup before = groupGainDragBefore;
                            LightGroup after = model.getLightGroup(group);
                            groupGainDragBefore = null;
                            if (!before.equals(after)) {
                                TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit light group",
                                        () -> { model.setLightGroup(group, before); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                                        () -> { model.setLightGroup(group, after); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
                            }
                        }
                        groupEffects.renderLive(model.getLightGroup(group).effect(), locked,
                                nextEffect -> {
                                    LightGroup cur = model.getLightGroup(group);
                                    if (groupEffectDragBefore == null) groupEffectDragBefore = cur;
                                    LightGroup next = new LightGroup(cur.enabled(), cur.gain(), nextEffect, cur.locked());
                                    if (!next.equals(cur)) {
                                        model.setLightGroup(group, next);
                                        PointLightRuntime.invalidateLogicCache();
                                        PointLightRuntime.update(model);
                                        groupSource = next;
                                    }
                                },
                                () -> {
                                    if (groupEffectDragBefore != null) {
                                        LightGroup before = groupEffectDragBefore;
                                        LightGroup after = model.getLightGroup(group);
                                        groupEffectDragBefore = null;
                                        if (!before.equals(after)) {
                                            TimelineCommandBridge.execute(new StateChangeCommand(model, "Edit light group effect",
                                                    () -> { model.setLightGroup(group, before); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); },
                                                    () -> { model.setLightGroup(group, after); PointLightRuntime.invalidateLogicCache(); PointLightRuntime.update(model); }));
                                        }
                                    }
                                });
                    } finally {
                        ImGui.endDisabled();
                    }
                } finally {
                    ImGui.popID();
                }
            }
        } finally {
            Card.end();
        }

        if (staggerOrigin == null) return;
        boolean staggerOpen = Card.begin("prop.light.stagger",
                LightsPanel.tr("stagger_group", visibleLabel(group)), false);
        try {
            if (staggerOpen) {
                ImGui.textWrapped(LightsPanel.tr("group_scope_notice", visibleLabel(group), groupInfo.totalGroupMembers()));
                ImGui.beginDisabled(locked);
                try {
                    var modes = StaggerLightCommand.Order.values();
                    PropertyRow.field(LightsPanel.tr("stagger_order"));
                    ImGui.combo("##prop_stagger_order", staggerOrder,
                            new String[] {LightsPanel.tr("order_distance"), LightsPanel.tr("order_shuffle"), LightsPanel.tr("order_height")});
                    if (modes[staggerOrder.get()] == StaggerLightCommand.Order.SHUFFLE) {
                        PropertyRow.field(LightsPanel.tr("stagger_seed"));
                        ImGui.inputInt("##prop_stagger_seed", staggerSeed);
                    }
                    PropertyRow.field(LightsPanel.tr("stagger_duration"));
                    ImGui.dragFloat("##prop_stagger_duration", staggerDuration, .1f, .1f, 120, "%.1fs");
                    PropertyRow.label(LightsPanel.tr("stagger_fade"));
                    ImGui.checkbox("##prop_stagger_fade", staggerSmooth);

                    float time = model.getCurrentTime();
                    var targets = StaggerLightCommand.targetsAt(model, group, time);
                    var enabled = targets.stream().filter(t -> t.light().enabled()).toList();
                    boolean fits = StaggerLightCommand.fits(enabled, time, staggerDuration[0]);
                    ImGui.textWrapped(LightsPanel.tr("stagger_hint"));
                    if (enabled.isEmpty()) ImGui.textDisabled(LightsPanel.tr("stagger_no_targets"));
                    else if (!fits) com.director.ui.feedback.InlineNotice.draw(
                            com.director.ui.feedback.InlineNotice.Level.WARNING, LightsPanel.tr("stagger_does_not_fit"));

                    ImGui.beginDisabled(!fits);
                    try {
                        if (ImGui.button(LightsPanel.tr("apply_stagger", enabled.size()), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                            PointLightParameterEditing.finish();
                            model.setPlaying(false);
                            TimelineCommandBridge.execute(StaggerLightCommand.apply(
                                    model, enabled, staggerOrigin, time, staggerDuration[0],
                                    modes[staggerOrder.get()], staggerSeed.get(), staggerSmooth.get()));
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                    if (targets.stream().anyMatch(t -> t.clip().turnOn() != null)
                            && ImGui.button(LightsPanel.tr("clear_stagger"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        PointLightParameterEditing.finish();
                        TimelineCommandBridge.execute(StaggerLightCommand.clear(model, targets));
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
        } finally {
            Card.end();
        }
    }

    private static String visibleLabel(String text) {
        return text.replace("##", "#\u200b#");
    }
}
