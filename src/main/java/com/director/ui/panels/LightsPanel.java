package com.director.ui.panels;

import com.director.client.focus.WorldFocusService;
import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.lighting.*;
import com.director.timeline.model.TimelineModel;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiTreeNodeFlags;
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Phase 2.10-E.2: Compact Outliner-style lighting object & group management panel.
 * Detailed group parameters (gain, effects, stagger) and batch forms are consolidated in
 * {@link com.director.ui.properties.adapters.PointLightPropertyAdapter}.
 */
public final class LightsPanel extends AbstractPanel {
    private TimelineModel owner;
    private long revision;
    private final ImString search = new ImString(256);

    // Inline rename state (editor-only, zero Dirty until committed)
    private UUID renamingLightId;
    private String renamingGroupName;
    private final ImString renameBuffer = new ImString(128);
    private boolean focusRenameInput;

    // On-demand delete confirmation state (triggered from context menu)
    private UUID confirmDeleteLightId;

    // Phase 2.10-E.2 (E2-05): One-shot reverse-locate state when selection changes externally (timeline / world)
    private UUID lastObservedPrimaryId;
    private UUID pendingScrollLightId;
    private String pendingExpandGroup;
    private boolean internalSelectionClick;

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
        lastObservedPrimaryId = null;
        pendingScrollLightId = null;
        pendingExpandGroup = null;
        internalSelectionClick = false;
    }

    @Override
    protected void doRender() {
        var model = PointLightEditor.model();
        if (model == null) return;
        if (owner != model || revision != model.getActorEditContextRevision()) {
            owner = model;
            revision = model.getActorEditContextRevision();
            PointLightEditor.clearMultiSelection();
            search.set("");
            PointLightEditor.setSearchFilter(model, "");
            renamingLightId = null;
            renamingGroupName = null;
            confirmDeleteLightId = null;
            lastObservedPrimaryId = null;
            pendingScrollLightId = null;
            pendingExpandGroup = null;
            internalSelectionClick = false;
        }

        var controller = PointLightController.get();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            com.director.ui.feedback.InlineNotice.drawReason("视频导出进行中，当前不可编辑");
        }

        ImGui.beginDisabled(exporting);
        try {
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

            // Search bar (zero Dirty; shared with Properties panel for E2-03 safety)
            boolean hasSearch = !search.get().isEmpty();
            ImGui.setNextItemWidth(hasSearch ? Math.max(UITheme.scaled(40f), ImGui.getContentRegionAvailX() - topBtnH - topSpx) : -1f);
            ImGui.inputTextWithHint("##light_search", tr("search"), search);
            if (hasSearch) {
                ImGui.sameLine();
                if (ImGui.button(Icons.CLOSE + "##clear_light_search", topBtnH, topBtnH)) {
                    search.set("");
                }
                if (ImGui.isItemHovered()) ImGui.setTooltip(tr("clear_search"));
            }
            String activeQuery = search.get();
            PointLightEditor.setSearchFilter(model, activeQuery);

            Set<UUID> selectedIds = PointLightEditor.selectedIds(model);
            var scope = LightSelectionScope.resolve(model, selectedIds, activeQuery);

            // E2-05: Detect external selection change (from timeline / world) and arm one-shot expand + scroll
            PointLight primarySelected = PointLightEditor.selected();
            UUID primaryId = primarySelected != null ? primarySelected.id() : null;
            if (!Objects.equals(primaryId, lastObservedPrimaryId)) {
                lastObservedPrimaryId = primaryId;
                if (!internalSelectionClick && primaryId != null) {
                    PointLight primaryLight = model.getPointLight(primaryId);
                    if (primaryLight != null && LightSelectionScope.matchesSearch(primaryLight, activeQuery)) {
                        pendingExpandGroup = primaryLight.group();
                        pendingScrollLightId = primaryId;
                    }
                }
            }
            internalSelectionClick = false;

            // E2-03 & E2-05: Search-filter hidden selection feedback bar (never silently clears user search)
            if (scope.hasHiddenSelected()) {
                if (scope.allSelected().size() == 1) {
                    ImGui.textDisabled(tr("selected_hidden_by_search"));
                    if (ImGui.smallButton(tr("clear_search") + "##clear_hidden_single")) {
                        search.set("");
                        PointLightEditor.setSearchFilter(model, "");
                        PointLight only = scope.allSelected().getFirst();
                        pendingExpandGroup = only.group();
                        pendingScrollLightId = only.id();
                    }
                } else {
                    com.director.ui.feedback.InlineNotice.draw(
                            com.director.ui.feedback.InlineNotice.Level.WARNING,
                            tr("search_hidden_warning",
                                    scope.allSelected().size(),
                                    scope.visibleSelected().size(),
                                    scope.hiddenSelected().size()));
                    if (ImGui.smallButton(tr("keep_visible_selection") + "##list_keep_vis")) {
                        PointLightEditor.keepOnlyVisibleSelection(model, activeQuery);
                    }
                    ImGui.sameLine();
                    if (ImGui.smallButton(tr("clear_search") + "##list_clear_srch")) {
                        search.set("");
                        PointLightEditor.setSearchFilter(model, "");
                    }
                }
            }

            // On-demand inline rename / delete confirmation bars (hidden when idle so list gets max vertical space)
            renderInlineRenameBar(model);
            renderContextDeleteConfirmation(model, controller);

            // Main Outliner list occupying remaining vertical space above compact footer
            float footerReserve = UITheme.scaled(54f);
            float listHeight = Math.max(UITheme.scaled(120f), ImGui.getContentRegionAvailY() - footerReserve);
            boolean childOpen = ImGui.beginChild("##lights_list_scroll", 0f, listHeight, true);
            try {
                if (childOpen) {
                    renderGroups(model, controller, PointLightEditor.selectedIds(model), scope);
                }
            } finally {
                ImGui.endChild();
            }
            // Clear one-shot locate flags after rendering list so user can freely collapse/scroll
            pendingExpandGroup = null;
            pendingScrollLightId = null;

            // Compact footer summary + diagnostics
            ImGui.separator();
            int groupCount = countDistinctGroups(model);
            ImGui.textDisabled(String.format(Locale.ROOT, "%d 个灯光 · %d 个分组 · %d 个选中",
                    model.getPointLights().size(), groupCount, PointLightEditor.selectedIds(model).size()));
            var stats = PointLightRuntime.diagnostics();
            ImGui.pushTextWrapPos(0f);
            try {
                ImGui.textDisabled(tr("diagnostics", stats.lights(), stats.sections(), stats.sampleMillis(), stats.pendingMillis()));
            } finally {
                ImGui.popTextWrapPos();
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    private static int countDistinctGroups(TimelineModel model) {
        Set<String> names = new LinkedHashSet<>();
        for (var l : model.getPointLights()) {
            if (!l.group().isEmpty()) names.add(l.group());
        }
        return names.size();
    }

    private void renderGroups(
            TimelineModel model,
            PointLightController controller,
            Set<UUID> selectedIds,
            LightSelectionScope.SelectionScope scope) {
        Map<String, List<PointLight>> groups = new TreeMap<>();
        String query = search.get();
        List<PointLight> orderedVisible = new ArrayList<>();
        for (var light : List.copyOf(model.getPointLights())) {
            if (!LightSelectionScope.matchesSearch(light, query)) continue;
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
                boolean forceExpandOnce = pendingExpandGroup != null && pendingExpandGroup.equals(rawGroup);
                boolean open;
                if (isUngrouped) {
                    if (forceExpandOnce) ImGui.setNextItemOpen(true, ImGuiCond.Always);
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
                            if (forceExpandOnce) ImGui.setNextItemOpen(true, ImGuiCond.Always);
                            open = ImGui.collapsingHeader(
                                    label + " (" + entry.getValue().size() + ")" + lockTag + "###lights",
                                    ImGuiTreeNodeFlags.DefaultOpen);
                            if (ImGui.beginPopupContextItem("##group_ctx")) {
                                try {
                                    if (ImGui.menuItem("全选组成员")) {
                                        internalSelectionClick = true;
                                        PointLightEditor.selectGroup(model, rawGroup);
                                    }
                                    if (ImGui.menuItem(locked ? "解锁分组" : "锁定分组")) {
                                        PointLightEditor.toggleGroupLock(model, rawGroup);
                                    }
                                    ImGui.beginDisabled(locked);
                                    try {
                                        if (ImGui.menuItem("重命名分组")) {
                                            renamingLightId = null;
                                            renamingGroupName = rawGroup;
                                            renameBuffer.set(rawGroup);
                                            focusRenameInput = true;
                                        }
                                        if (ImGui.menuItem("解散分组（保留灯光）")) {
                                            PointLightEditor.deleteGroup(model, rawGroup);
                                        }
                                    } finally {
                                        ImGui.endDisabled();
                                    }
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
                        renderLightRow(model, light, selectedIds, orderedVisible, controller, scope);
                    }
                }
            } finally {
                ImGui.popID();
            }
        }
    }

    private void renderLightRow(
            TimelineModel model,
            PointLight light,
            Set<UUID> selectedIds,
            List<PointLight> orderedVisible,
            PointLightController controller,
            LightSelectionScope.SelectionScope scope) {
        ImGui.pushID(light.id().toString());
        try {
            boolean isSelected = selectedIds.contains(light.id());
            if (light.id().equals(pendingScrollLightId)) {
                ImGui.setScrollHereY(0.5f);
                pendingScrollLightId = null;
            }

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
                internalSelectionClick = true;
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

            // Context menu for light row (E2-04 quick enable/disable + E2-03 search-scope safety)
            if (ImGui.beginPopupContextItem("##light_ctx")) {
                try {
                    if (!isSelected) {
                        internalSelectionClick = true;
                        controller.select(light);
                    }
                    boolean multiCtx = isSelected && selectedIds.size() > 1;
                    // E2-03: Context-menu batch actions NEVER silently mutate search-hidden lights
                    List<PointLight> safeBatch = multiCtx ? scope.effectiveBatchTargets(false) : List.of(light);
                    Set<UUID> safeBatchIds = multiCtx ? scope.effectiveBatchTargetIds(false) : Set.of(light.id());
                    boolean groupLocked = LightEditContext.isLightGroupLocked(model, light);
                    boolean anyBatchGroupLocked = safeBatch.stream().anyMatch(l -> LightEditContext.isLightGroupLocked(model, l));
                    boolean deleteBlocked = LightEditContext.isDeletionBlocked(model, light.id());

                    if (ImGui.menuItem("在世界中定位")) {
                        locateLight(model, light);
                    }
                    if (!multiCtx) {
                        ImGui.beginDisabled(groupLocked);
                        try {
                            if (ImGui.menuItem(light.enabled() ? tr("disable_light") : tr("enable_light"))) {
                                controller.cancelDrag();
                                PointLightEditor.setLightsEnabled(model, List.of(light.id()), !light.enabled());
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                    } else {
                        boolean anyOff = safeBatch.stream().anyMatch(l -> !l.enabled());
                        boolean anyOn = safeBatch.stream().anyMatch(PointLight::enabled);
                        ImGui.beginDisabled(anyBatchGroupLocked || !anyOff);
                        try {
                            if (ImGui.menuItem(tr("enable_selected", safeBatch.size()))) {
                                controller.cancelDrag();
                                PointLightEditor.setLightsEnabled(model, safeBatchIds, true);
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                        ImGui.beginDisabled(anyBatchGroupLocked || !anyOn);
                        try {
                            if (ImGui.menuItem(tr("disable_selected", safeBatch.size()))) {
                                controller.cancelDrag();
                                PointLightEditor.setLightsEnabled(model, safeBatchIds, false);
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                    }
                    if (ImGui.menuItem("新增时间线片段（当前播放头）")) {
                        controller.cancelDrag();
                        PointLightEditor.scheduleLightOnTimeline(model, light);
                    }
                    ImGui.beginDisabled(groupLocked);
                    try {
                        if (ImGui.menuItem("重命名")) {
                            renamingGroupName = null;
                            renamingLightId = light.id();
                            renameBuffer.set(light.name());
                            focusRenameInput = true;
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                    if (ImGui.menuItem("复制灯光对象")) {
                        controller.cancelDrag();
                        PointLight copy = PointLightEditor.duplicateLight(model, light, tr("copy"));
                        if (copy != null) {
                            internalSelectionClick = true;
                            controller.select(copy);
                        }
                    }
                    if (!light.group().isEmpty()) {
                        ImGui.beginDisabled(groupLocked);
                        try {
                            if (ImGui.menuItem("移出分组")) {
                                PointLightEditor.assignGroup(model, List.of(light), "");
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                    }
                    ImGui.separator();
                    ImGui.beginDisabled(deleteBlocked);
                    try {
                        if (ImGui.menuItem(deleteBlocked ? "删除（已锁定）" : "删除灯光")) {
                            confirmDeleteLightId = light.id();
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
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

    private void renderContextDeleteConfirmation(TimelineModel model, PointLightController controller) {
        if (confirmDeleteLightId == null) return;
        PointLight target = model.getPointLight(confirmDeleteLightId);
        if (target == null || LightEditContext.isDeletionBlocked(model, target.id())) {
            confirmDeleteLightId = null;
            return;
        }
        ImGui.separator();
        int clipCount = LightEditContext.findReferencingClips(model, target.id()).size();
        ImGui.textWrapped("确认删除「" + visibleLabel(target.name()) + "」"
                + (clipCount > 0 ? "及关联的 " + clipCount + " 个时间线片段？" : "？"));
        float spx = ImGui.getStyle().getItemSpacing().x;
        float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;
        float[] danger = UITheme.toFloatArrayPublic(UITheme.Semantic.DANGER);
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
        try {
            if (ImGui.button("确认删除##light_del_confirm", halfW, btnH)) {
                UUID id = confirmDeleteLightId;
                confirmDeleteLightId = null;
                controller.cancelDrag();
                PointLightEditor.deleteLights(model, List.of(id));
            }
        } finally {
            ImGui.popStyleColor();
        }
        ImGui.sameLine();
        if (ImGui.button("取消##light_del_cancel", halfW, btnH)) {
            confirmDeleteLightId = null;
        }
    }

    private static String visibleLabel(String text) { return text.replace("##", "#\u200b#"); }

    public static String tr(String key, Object... args) {
        return DirectorI18n.translate("gui.director.light." + key, args);
    }
}
