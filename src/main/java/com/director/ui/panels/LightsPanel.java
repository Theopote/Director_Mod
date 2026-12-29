package com.director.ui.panels;

import com.director.client.focus.WorldFocusService;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.lighting.*;
import com.director.timeline.model.TimelineModel;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.lighting.LightEffectControls;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.lighting.StaggerLightCommand;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiTreeNodeFlags;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Phase 2.10-B: Compact lighting object & group management panel with
 * Ctrl/Shift multi-selection, inline rename, world locate, group lock, and context menus.
 */
public final class LightsPanel extends AbstractPanel {
    private final ImString groupName = new ImString(128);
    private final ImInt order = new ImInt();
    private final ImInt seed = new ImInt();
    private final ImBoolean smooth = new ImBoolean(true);
    private final float[] duration = {3};
    private TimelineModel owner;
    private long revision;
    private final ImString search = new ImString(256);

    // Inline rename state (editor-only, zero Dirty until committed)
    private UUID renamingLightId;
    private String renamingGroupName;
    private final ImString renameBuffer = new ImString(128);
    private boolean focusRenameInput;

    // Delete confirmation state
    private UUID confirmDeleteLightId;
    private boolean confirmBatchDelete;

    // Live group controls state (separate gain vs effect drag transactions so sliders never spam Undo)
    private final ImBoolean groupEnabled = new ImBoolean(true);
    private final float[] groupGain = {1};
    private LightGroup groupSource;
    private String editedGroup;
    private LightGroup groupGainDragBefore;
    private LightGroup groupEffectDragBefore;
    private LightEffectControls groupEffects = new LightEffectControls();

    public LightsPanel() { initDefaultVisible(false); }
    @Override public String getPanelName() { return PanelId.LIGHTS; }
    @Override public String getWindowName() { return PanelWindows.lights(); }
    @Override public int getPriority() { return 146; }

    @Override
    protected void onContentUnavailable() {
        PointLightController.get().stop();
        PointLightEditor.clearMultiSelection();
        owner = null;
        renamingLightId = null;
        renamingGroupName = null;
        confirmDeleteLightId = null;
        confirmBatchDelete = false;
        groupGainDragBefore = null;
        groupEffectDragBefore = null;
    }

    @Override
    protected void doRender() {
        var model = PointLightEditor.model();
        if (model == null) return;
        if (owner != model || revision != model.getActorEditContextRevision()) {
            owner = model;
            revision = model.getActorEditContextRevision();
            PointLightEditor.clearMultiSelection();
            groupName.set("");
            groupSource = null;
            groupGainDragBefore = null;
            groupEffectDragBefore = null;
            renamingLightId = null;
            renamingGroupName = null;
            confirmDeleteLightId = null;
            confirmBatchDelete = false;
        }

        var controller = PointLightController.get();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            com.director.ui.feedback.InlineNotice.drawReason("视频导出进行中，当前不可编辑");
        }
        ImGui.beginDisabled(exporting);

        // Top creation toolbar (2x2: Point / Spotlight, Line / Area)
        float topSpx = ImGui.getStyle().getItemSpacing().x;
        float topBtnW = Math.max(UITheme.scaled(64f), (ImGui.getContentRegionAvailX() - topSpx) * 0.5f);
        float topBtnH = UITheme.Spacing.BUTTON_HEIGHT;
        if (ImGui.button(tr("place") + "##light_place_point", topBtnW, topBtnH)) controller.startPlacement(LightType.POINT);
        ImGui.sameLine();
        if (ImGui.button(tr("place_spotlight") + "##light_place_spot", topBtnW, topBtnH)) controller.startSpotlightPlacement();
        if (ImGui.button(tr("place_line") + "##light_place_line", topBtnW, topBtnH)) controller.startPlacement(LightType.LINE);
        ImGui.sameLine();
        if (ImGui.button(tr("place_area") + "##light_place_area", topBtnW, topBtnH)) controller.startPlacement(LightType.AREA);
        if (controller.isActive()) {
            ImGui.textWrapped(controller.isAimPicking()
                    ? "左键点击世界中的目标方块以瞄准聚光灯，右键或 ESC 取消"
                    : tr(controller.isPlacing()
                    ? (controller.placementType() == LightType.LINE ? "line_hint" : "placement_hint") : "selection_hint"));
        }
        ImGui.separator();

        // Search bar (zero Dirty)
        boolean hasSearch = !search.get().isEmpty();
        ImGui.setNextItemWidth(hasSearch ? Math.max(UITheme.scaled(40f), ImGui.getContentRegionAvailX() - topBtnH - topSpx) : -1f);
        ImGui.inputTextWithHint("##light_search", tr("search"), search);
        if (hasSearch) {
            ImGui.sameLine();
            if (ImGui.button(Icons.CLOSE + "##clear_light_search", topBtnH, topBtnH)) {
                search.set("");
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip("清空搜索");
        }

        // Light list grouped by LightGroup
        Set<UUID> selectedIds = PointLightEditor.selectedIds(model);
        int groupCount = countDistinctGroups(model);
        boolean scrollLights = model.getPointLights().size() > 6;
        if (!scrollLights || ImGui.beginChild("##lights_list_scroll", 0f, UITheme.scaled(220f), true)) {
            renderGroups(model, controller, selectedIds);
        }
        if (scrollLights) ImGui.endChild();

        // Inline rename bar (when triggered from context menu)
        renderInlineRenameBar(model);

        // Quick group assignment & batch/single action bar
        selectedIds = PointLightEditor.selectedIds(model);
        var selected = PointLightEditor.selected();
        var base = selected == null ? null : model.getPointLight(selected.id());
        if (base == null || !base.id().equals(confirmDeleteLightId)) {
            confirmDeleteLightId = null;
        }
        if (selectedIds.size() <= 1) {
            confirmBatchDelete = false;
        }

        renderGroupAssignment(model, selectedIds);

        boolean deleted = false;
        if (selectedIds.size() > 1) {
            deleted = renderBatchDeleteRow(model, controller, selectedIds);
        } else if (base != null) {
            deleted = renderSingleActionRow(model, controller, base);
        }

        if (!deleted && selectedIds.size() <= 1 && base != null && !base.group().isEmpty()) {
            renderGroupControls(model, base.group());
            renderStagger(model, base);
        }

        // Compact footer summary + diagnostics
        ImGui.separator();
        ImGui.textDisabled(String.format(Locale.ROOT, "%d 个灯光 · %d 个分组 · %d 个选中",
                model.getPointLights().size(), groupCount, PointLightEditor.selectedIds(model).size()));
        var stats = PointLightRuntime.diagnostics();
        ImGui.pushTextWrapPos(0f);
        ImGui.textDisabled(tr("diagnostics", stats.lights(), stats.sections(), stats.sampleMillis(), stats.pendingMillis()));
        ImGui.popTextWrapPos();
        ImGui.endDisabled();
    }

    private static int countDistinctGroups(TimelineModel model) {
        Set<String> names = new LinkedHashSet<>();
        for (var l : model.getPointLights()) {
            if (!l.group().isEmpty()) names.add(l.group());
        }
        return names.size();
    }

    private void renderGroups(TimelineModel model, PointLightController controller, Set<UUID> selectedIds) {
        Map<String, List<PointLight>> groups = new TreeMap<>();
        String query = search.get().strip().toLowerCase(Locale.ROOT);
        List<PointLight> orderedVisible = new ArrayList<>();
        for (var light : model.getPointLights()) {
            if (!query.isEmpty() && !(light.name() + " " + light.group()).toLowerCase(Locale.ROOT).contains(query)) {
                continue;
            }
            groups.computeIfAbsent(light.group(), name -> new ArrayList<>()).add(light);
        }
        for (var list : groups.values()) orderedVisible.addAll(list);

        if (orderedVisible.isEmpty()) {
            ImGui.textDisabled(model.getPointLights().isEmpty() ? "暂无灯光，点击上方按钮放置" : "无匹配灯光");
            return;
        }

        for (var entry : groups.entrySet()) {
            String rawGroup = entry.getKey();
            boolean isUngrouped = rawGroup.isEmpty();
            String label = isUngrouped ? tr("ungrouped") : visibleLabel(rawGroup);
            boolean locked = !isUngrouped && LightEditContext.isGroupLocked(model, rawGroup);
            String lockTag = locked ? " [已锁定]" : "";

            ImGui.pushID(isUngrouped ? "ungrouped" : "group:" + rawGroup);
            try {
                boolean open;
                if (isUngrouped) {
                    open = ImGui.collapsingHeader(
                            label + " (" + entry.getValue().size() + ")###lights",
                            ImGuiTreeNodeFlags.DefaultOpen);
                } else {
                    float lockBtnW = UITheme.scaled(24f);
                    if (ImGui.beginTable("##grp_hdr_tbl", 2, imgui.flag.ImGuiTableFlags.SizingFixedFit)) {
                        try {
                            ImGui.tableSetupColumn("name", imgui.flag.ImGuiTableColumnFlags.WidthStretch);
                            ImGui.tableSetupColumn("lock", imgui.flag.ImGuiTableColumnFlags.WidthFixed, lockBtnW);
                            ImGui.tableNextRow();
                            ImGui.tableSetColumnIndex(0);
                            open = ImGui.collapsingHeader(
                                    label + " (" + entry.getValue().size() + ")" + lockTag + "###lights",
                                    ImGuiTreeNodeFlags.DefaultOpen);
                            if (ImGui.beginPopupContextItem("##group_ctx")) {
                                try {
                                    if (ImGui.menuItem("全选组成员")) {
                                        PointLightEditor.selectGroup(model, rawGroup);
                                    }
                                    if (ImGui.menuItem(locked ? "解锁分组" : "锁定分组")) {
                                        PointLightEditor.toggleGroupLock(model, rawGroup);
                                    }
                                    ImGui.beginDisabled(locked);
                                    if (ImGui.menuItem("重命名分组")) {
                                        renamingLightId = null;
                                        renamingGroupName = rawGroup;
                                        renameBuffer.set(rawGroup);
                                        focusRenameInput = true;
                                    }
                                    if (ImGui.menuItem("解散分组（保留灯光）")) {
                                        PointLightEditor.deleteGroup(model, rawGroup);
                                    }
                                    ImGui.endDisabled();
                                } finally {
                                    ImGui.endPopup();
                                }
                            }
                            ImGui.tableSetColumnIndex(1);
                            if (locked) {
                                float[] warn = UITheme.toFloatArrayPublic(UITheme.Semantic.WARNING);
                                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, warn[0], warn[1], warn[2], warn[3]);
                            }
                            try {
                                if (ImGui.smallButton((locked ? Icons.LOCK : Icons.UNLOCK) + "##grp_hdr_lock")) {
                                    PointLightEditor.toggleGroupLock(model, rawGroup);
                                }
                            } finally {
                                if (locked) ImGui.popStyleColor();
                            }
                            if (ImGui.isItemHovered()) {
                                ImGui.setTooltip(locked ? "点击解锁分组" : "点击锁定分组（禁止编辑，不影响播放）");
                            }
                        } finally {
                            ImGui.endTable();
                        }
                    } else {
                        open = true;
                    }
                }

                if (open) {
                    for (var light : entry.getValue()) {
                        renderLightRow(model, light, selectedIds, orderedVisible, controller);
                    }
                }
            } finally {
                ImGui.popID();
            }
        }
    }

    private void renderLightRow(
            TimelineModel model, PointLight light, Set<UUID> selectedIds,
            List<PointLight> orderedVisible, PointLightController controller) {
        ImGui.pushID(light.id().toString());
        try {
            boolean isSelected = selectedIds.contains(light.id());
            String typeTag = light.rig().spotlight() && light.type() != LightType.LINE
                    ? "Spot"
                    : switch (light.type()) {
                        case POINT -> "Point";
                        case LINE -> "Line";
                        case AREA -> "Area";
                    };
            String lockMark = LightEditContext.isLightGroupLocked(model, light) ? " [锁]" : "";
            String offMark = !light.enabled() ? " [关]" : "";
            String rowLabel = Icons.LIGHTBULB + " " + visibleLabel(light.name()) + "  [" + typeTag + "]" + offMark + lockMark;

            float locateW = ImGui.calcTextSize("定位").x + ImGui.getStyle().getFramePaddingX() * 2f + UITheme.scaled(8f);
            float avail = ImGui.getContentRegionAvailX();
            float selWidth = Math.max(UITheme.scaled(64f), avail - locateW - ImGui.getStyle().getItemSpacing().x);

            if (ImGui.selectable(rowLabel + "##light_sel", isSelected, 0, selWidth, 0f)) {
                boolean ctrl = ImGui.getIO().getKeyCtrl();
                boolean shift = ImGui.getIO().getKeyShift();
                if (shift) {
                    PointLightEditor.selectRange(model, orderedVisible, light);
                } else if (ctrl) {
                    PointLightEditor.toggleMultiSelect(model, light);
                } else {
                    controller.select(light);
                }
            }

            // Context menu for light row
            if (ImGui.beginPopupContextItem("##light_ctx")) {
                try {
                    if (!isSelected) controller.select(light);
                    boolean groupLocked = LightEditContext.isLightGroupLocked(model, light);
                    boolean deleteBlocked = LightEditContext.isDeletionBlocked(model, light.id());
                    if (ImGui.menuItem("在世界中定位")) {
                        locateLight(model, light);
                    }
                    if (ImGui.menuItem("新增时间线片段（当前播放头）")) {
                        controller.cancelDrag();
                        PointLightEditor.scheduleLightOnTimeline(model, light);
                    }
                    ImGui.beginDisabled(groupLocked);
                    if (ImGui.menuItem("重命名")) {
                        renamingGroupName = null;
                        renamingLightId = light.id();
                        renameBuffer.set(light.name());
                        focusRenameInput = true;
                    }
                    ImGui.endDisabled();
                    if (ImGui.menuItem("复制灯光对象")) {
                        controller.cancelDrag();
                        PointLight copy = PointLightEditor.duplicateLight(model, light, tr("copy"));
                        if (copy != null) controller.select(copy);
                    }
                    if (!light.group().isEmpty()) {
                        ImGui.beginDisabled(groupLocked);
                        if (ImGui.menuItem("移出分组")) {
                            PointLightEditor.assignGroup(model, List.of(light), "");
                        }
                        ImGui.endDisabled();
                    }
                    ImGui.separator();
                    ImGui.beginDisabled(deleteBlocked);
                    if (ImGui.menuItem(deleteBlocked ? "删除（已锁定）" : "删除灯光")) {
                        confirmDeleteLightId = light.id();
                    }
                    ImGui.endDisabled();
                } finally {
                    ImGui.endPopup();
                }
            }

            // Inline compact World Locate button
            ImGui.sameLine();
            if (ImGui.smallButton("定位##loc")) {
                locateLight(model, light);
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip("在世界中定位此灯光（不产生工程修改）");
        } finally {
            ImGui.popID();
        }
    }

    private static void locateLight(TimelineModel model, PointLight light) {
        Object selPayload = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().uiSelection().getSelectionPayload() : null;
        PointLight effective = LightEditContext.resolveEffectiveLight(model, light.id(), selPayload, model.getCurrentTime());
        WorldFocusService.getInstance().focusLight(model, effective != null ? effective : light);
    }

    private void renderInlineRenameBar(TimelineModel model) {
        if (renamingLightId == null && renamingGroupName == null) return;
        ImGui.separator();
        ImGui.text(renamingLightId != null ? "重命名灯光:" : "重命名分组:");
        if (focusRenameInput) {
            ImGui.setKeyboardFocusHere();
            focusRenameInput = false;
        }
        ImGui.setNextItemWidth(-1f);
        boolean enter = ImGui.inputText("##light_inline_rename", renameBuffer, imgui.flag.ImGuiInputTextFlags.EnterReturnsTrue);
        float spx = ImGui.getStyle().getItemSpacing().x;
        float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;
        if (enter || ImGui.button("确认##rename_ok", halfW, btnH)) {
            String nextName = renameBuffer.get().strip();
            if (!nextName.isEmpty()) {
                if (renamingLightId != null) PointLightEditor.renameLight(model, renamingLightId, nextName);
                else PointLightEditor.renameGroup(model, renamingGroupName, nextName);
            }
            renamingLightId = null;
            renamingGroupName = null;
        }
        ImGui.sameLine();
        if (ImGui.button("取消##rename_cancel", halfW, btnH)) {
            renamingLightId = null;
            renamingGroupName = null;
        }
    }

    private void renderGroupAssignment(TimelineModel model, Set<UUID> selectedIds) {
        if (selectedIds.isEmpty()) return;
        List<PointLight> targets = new ArrayList<>();
        for (UUID id : selectedIds) {
            PointLight l = model.getPointLight(id);
            if (l != null) targets.add(l);
        }
        if (targets.isEmpty()) return;
        ImGui.separator();
        boolean anySourceLocked = targets.stream().anyMatch(l -> LightEditContext.isLightGroupLocked(model, l));
        if (anySourceLocked) {
            com.director.ui.feedback.InlineNotice.drawReason("选中灯光属于已锁定分组，请先解锁分组后再调整成员");
        }
        ImGui.beginDisabled(anySourceLocked);
        try {
            ImGui.setNextItemWidth(-1f);
            boolean enterPressed = ImGui.inputTextWithHint(
                    "##group_name", "组名（留空将自动命名为「灯光组 N」）", groupName,
                    imgui.flag.ImGuiInputTextFlags.EnterReturnsTrue);
            String typedGroup = groupName.get().strip();
            boolean targetLocked = !typedGroup.isEmpty() && LightEditContext.isGroupLocked(model, typedGroup);
            float spx = ImGui.getStyle().getItemSpacing().x;
            float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;
            ImGui.beginDisabled(targetLocked);
            try {
                String groupBtnLabel = typedGroup.isEmpty()
                        ? ("成组 (" + targets.size() + ")##assign_grp_btn")
                        : ("加入分组 (" + targets.size() + ")##assign_grp_btn");
                if ((enterPressed && !targetLocked) || ImGui.button(groupBtnLabel, halfW, btnH)) {
                    PointLightController.get().cancelDrag();
                    String resolvedGroup = typedGroup.isEmpty() ? PointLightEditor.nextDefaultGroupName(model) : typedGroup;
                    if (PointLightEditor.assignGroup(model, targets, resolvedGroup)) {
                        groupName.set("");
                    }
                }
                if (targetLocked && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip("目标分组已锁定，请先解锁");
                }
            } finally {
                ImGui.endDisabled();
            }
            ImGui.sameLine();
            boolean anyGrouped = targets.stream().anyMatch(l -> !l.group().isEmpty());
            ImGui.beginDisabled(!anyGrouped);
            try {
                if (ImGui.button("移出分组##ungroup_btn", halfW, btnH)) {
                    PointLightController.get().cancelDrag();
                    PointLightEditor.assignGroup(model, targets, "");
                }
            } finally {
                ImGui.endDisabled();
            }

            // Quick 1-click chips for existing unlocked groups
            List<String> existingGroups = new ArrayList<>(new java.util.TreeSet<>(
                    model.getPointLights().stream()
                            .map(PointLight::group)
                            .filter(g -> !g.isEmpty() && !LightEditContext.isGroupLocked(model, g))
                            .toList()));
            if (!existingGroups.isEmpty()) {
                ImGui.textDisabled("快速加入已有分组:");
                float wrapX = ImGui.getWindowPosX() + ImGui.getWindowContentRegionMaxX();
                for (int i = 0; i < existingGroups.size(); i++) {
                    String g = existingGroups.get(i);
                    ImGui.pushID("qgrp_" + i);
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

    private boolean renderSingleActionRow(TimelineModel model, PointLightController controller, PointLight base) {
        float spx = ImGui.getStyle().getItemSpacing().x;
        float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;
        boolean deleteBlocked = LightEditContext.isDeletionBlocked(model, base.id());
        if (confirmDeleteLightId == null) {
            if (ImGui.button(tr("duplicate") + "##light_dup", halfW, btnH)) {
                controller.cancelDrag();
                PointLight copy = PointLightEditor.duplicateLight(model, base, tr("copy"));
                if (copy != null) controller.select(copy);
            }
            ImGui.sameLine();
            ImGui.beginDisabled(deleteBlocked);
            if (ImGui.button(tr("delete") + "##light_del", halfW, btnH)) {
                confirmDeleteLightId = base.id();
            }
            if (deleteBlocked && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip("存在受锁定轨道或锁定分组保护的引用，无法删除");
            }
            ImGui.endDisabled();
            return false;
        }
        int clipCount = LightEditContext.findReferencingClips(model, base.id()).size();
        if (clipCount > 0) {
            ImGui.textWrapped("将同时删除 " + clipCount + " 个关联的时间线灯光片段（支持撤销）。");
        }
        float[] danger = UITheme.toFloatArrayPublic(UITheme.Semantic.DANGER);
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
        try {
            if (ImGui.button("确认删除##light_del_confirm", halfW, btnH)) {
                confirmDeleteLightId = null;
                controller.cancelDrag();
                return PointLightEditor.deleteLights(model, List.of(base.id()));
            }
        } finally {
            ImGui.popStyleColor();
        }
        ImGui.sameLine();
        if (ImGui.button("取消##light_del_cancel", halfW, btnH)) {
            confirmDeleteLightId = null;
        }
        return false;
    }

    private boolean renderBatchDeleteRow(TimelineModel model, PointLightController controller, Set<UUID> selectedIds) {
        float spx = ImGui.getStyle().getItemSpacing().x;
        float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;
        boolean anyBlocked = selectedIds.stream().anyMatch(id -> LightEditContext.isDeletionBlocked(model, id));
        if (!confirmBatchDelete) {
            ImGui.beginDisabled(anyBlocked);
            if (ImGui.button("批量删除 (" + selectedIds.size() + ")##lights_batch_del", -1f, btnH)) {
                confirmBatchDelete = true;
            }
            if (anyBlocked && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip("选中项包含受锁定轨道或锁定分组保护的灯光，无法批量删除");
            }
            ImGui.endDisabled();
            return false;
        }
        int totalClips = selectedIds.stream().mapToInt(id -> LightEditContext.findReferencingClips(model, id).size()).sum();
        if (totalClips > 0) {
            ImGui.textWrapped("将同时删除 " + totalClips + " 个关联的时间线灯光片段（支持撤销）。");
        }
        float[] danger = UITheme.toFloatArrayPublic(UITheme.Semantic.DANGER);
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
        try {
            if (ImGui.button("确认删除##lights_batch_ok", halfW, btnH)) {
                confirmBatchDelete = false;
                controller.cancelDrag();
                return PointLightEditor.deleteLights(model, selectedIds);
            }
        } finally {
            ImGui.popStyleColor();
        }
        ImGui.sameLine();
        if (ImGui.button("取消##lights_batch_cancel", halfW, btnH)) {
            confirmBatchDelete = false;
        }
        return false;
    }

    private void renderGroupControls(TimelineModel model, String group) {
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
        boolean locked = current.locked();
        if (Card.begin("lights.group_controls", tr("group_controls") + " · " + visibleLabel(group), false)) {
            ImGui.pushID("group_controls");
            try {
                if (ImGui.smallButton(locked ? "解锁分组##grp_lock" : "锁定分组##grp_lock")) {
                    PointLightEditor.toggleGroupLock(model, group);
                }
                if (locked) {
                    ImGui.sameLine();
                    ImGui.textDisabled("（仅限制编辑，不影响播放）");
                }
                ImGui.beginDisabled(locked);
                try {
                    boolean changed = false;
                    boolean gainActive = false;
                    boolean gainCommit = false;
                    PropertyRow.label(tr("enabled"));
                    if (ImGui.checkbox("##group_enabled", groupEnabled)) { changed = true; gainCommit = true; }
                    PropertyRow.field(tr("group_gain"));
                    changed |= ImGui.sliderFloat("##group_gain", groupGain, 0, 2, "%.2f");
                    gainActive |= ImGui.isItemActive();
                    gainCommit |= ImGui.isItemDeactivatedAfterEdit();
                    if (!locked && ImGui.isItemHovered() && ImGui.isMouseClicked(imgui.flag.ImGuiMouseButton.Right)) {
                        groupGain[0] = 1f; changed = true; gainCommit = true;
                    }
                    if (changed && !locked) {
                        float safeGain = Float.isFinite(groupGain[0]) ? Math.max(0f, Math.min(2f, groupGain[0])) : current.gain();
                        if (groupGainDragBefore == null) groupGainDragBefore = current;
                        LightGroup next = new LightGroup(groupEnabled.get(), safeGain, current.effect(), locked);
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
        Card.end();
    }

    private void renderStagger(TimelineModel model, PointLight origin) {
        boolean groupLocked = LightEditContext.isGroupLocked(model, origin.group());
        if (Card.begin("lights.stagger", tr("stagger_group", origin.group()), false)) {
            ImGui.beginDisabled(groupLocked);
            var modes = StaggerLightCommand.Order.values();
            PropertyRow.field(tr("stagger_order"));
            ImGui.combo("##stagger_order", order,
                    new String[] {tr("order_distance"), tr("order_shuffle"), tr("order_height")});
            if (modes[order.get()] == StaggerLightCommand.Order.SHUFFLE) {
                PropertyRow.field(tr("stagger_seed"));
                ImGui.inputInt("##stagger_seed", seed);
            }
            PropertyRow.field(tr("stagger_duration"));
            ImGui.dragFloat("##stagger_duration", duration, .1f, .1f, 120, "%.1fs");
            PropertyRow.label(tr("stagger_fade"));
            ImGui.checkbox("##stagger_fade", smooth);

            float time = model.getCurrentTime();
            var targets = StaggerLightCommand.targetsAt(model, origin.group(), time);
            var enabled = targets.stream().filter(target -> target.light().enabled()).toList();
            boolean fits = StaggerLightCommand.fits(enabled, time, duration[0]);
            ImGui.textWrapped(tr("stagger_hint"));
            if (enabled.isEmpty()) ImGui.textDisabled(tr("stagger_no_targets"));
            else if (!fits) com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.WARNING, tr("stagger_does_not_fit"));
            ImGui.beginDisabled(!fits);
            if (ImGui.button(tr("apply_stagger", enabled.size()), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                PointLightParameterEditing.finish();
                model.setPlaying(false);
                TimelineCommandBridge.execute(StaggerLightCommand.apply(
                        model, enabled, origin, time, duration[0], modes[order.get()], seed.get(), smooth.get()));
            }
            ImGui.endDisabled();
            if (targets.stream().anyMatch(target -> target.clip().turnOn() != null)
                    && ImGui.button(tr("clear_stagger"), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                PointLightParameterEditing.finish();
                TimelineCommandBridge.execute(StaggerLightCommand.clear(model, targets));
            }
            ImGui.endDisabled();
        }
        Card.end();
    }

    private static String visibleLabel(String text) { return text.replace("##", "#\u200b#"); }

    public static String tr(String key, Object... args) {
        return DirectorI18n.translate("gui.director.light." + key, args);
    }
}
