package com.director.ui.properties.adapters;

import com.director.lighting.LightEditContext;
import com.director.lighting.LightSelectionScope;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineModel;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.type.ImBoolean;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class PointLightPropertyAdapter implements IPropertyAdapter<PointLight> {
    private final LightParameterControls controls = new LightParameterControls();
    private final LightRigControls rigControls = new LightRigControls();
    private final LightGroupControls groupControls = new LightGroupControls();
    private final ImBoolean includeHiddenTargets = new ImBoolean(false);
    private boolean confirmBatchDelete;
    private TimelineModel lastOwner;

    @Override public Class<PointLight> getTargetType() { return PointLight.class; }
    @Override public String getAdapterName() { return LightsPanel.tr("properties"); }

    @Override
    public boolean renderProperties(PointLight target) {
        TimelineModel model = PointLightEditor.model();
        if (model == null) return false;
        if (lastOwner != model) {
            lastOwner = model;
            groupControls.resetForProjectChange();
            includeHiddenTargets.set(false);
            confirmBatchDelete = false;
        }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();

        // Phase 2.10-B / E.2: Multi-selection shows safe batch actions + same-group settings
        Set<UUID> selectedIds = PointLightEditor.selectedIds(model);
        if (selectedIds.size() > 1) {
            PointLightParameterEditing.finish();
            renderMultiSelection(model, selectedIds, exporting);
            return false;
        }
        confirmBatchDelete = false;
        includeHiddenTargets.set(false);

        PointLight current = model.getPointLight(target.id());
        if (current == null) {
            PointLightParameterEditing.finish();
            return false;
        }
        boolean gizmoDragging = com.director.client.gizmo.GizmoManager.get().isDraggingHandle();
        boolean groupLocked = LightEditContext.isLightGroupLocked(model, current);
        boolean locked = gizmoDragging || exporting || groupLocked;

        var ctx = LightEditContext.resolveEditContext(model, current.id(), current, model.getCurrentTime(), 1);
        UITheme.title(Icons.LIGHTBULB + " " + current.name());
        LightParameterControls.renderEditContextLine(ctx);
        if (locked) {
            com.director.ui.feedback.InlineNotice.drawReason(exporting ? "视频导出进行中，当前不可编辑"
                    : groupLocked ? "所属灯光分组已锁定，当前不可编辑"
                    : "正在拖拽场景 Gizmo 手柄");
        }
        renderBaseCards(model, current, locked);

        // Phase 2.10-E.2 (E2-02): Group membership & whole-group settings consolidated in Properties panel
        var groupInfo = LightSelectionScope.resolveGroupSelection(model, List.of(current));
        boolean grpAssignOpen = Card.begin("prop.light.group_membership",
                current.group().isEmpty() ? "加入分组" : ("分组 · " + current.group()), false);
        try {
            if (grpAssignOpen) {
                groupControls.renderGroupAssignmentInline(model, List.of(current), exporting);
            }
        } finally {
            Card.end();
        }
        if (groupInfo.showsGroupSettings()) {
            groupControls.renderGroupSettingsCards(model, groupInfo, current, exporting);
        }
        return false;
    }

    /**
     * Phase 2.10-E.1 (E1-02): Titleless base light parameter & rig cards reused by
     * {@link LightTimelineClipPropertyAdapter} for unkeyed clips without duplicating title or lock notices.
     * Caller-supplied {@code locked} enforces track lock, group lock, Gizmo drag, and video export protection.
     */
    void renderBaseCards(TimelineModel model, PointLight current, boolean locked) {
        if (model == null || current == null) return;
        boolean paramsOpen = Card.begin("light.point.params", LightsPanel.tr("properties"));
        try {
            if (paramsOpen) {
                controls.render(current, locked,
                        value -> PointLightParameterEditing.preview(model, value),
                        PointLightParameterEditing::finishParameterEdits);
            }
        } finally {
            Card.end();
        }
        boolean rigOpen = Card.begin("light.point.rig", "装备与绑定", false);
        try {
            if (rigOpen) {
                rigControls.render(model.getPointLight(current.id()), locked);
            }
        } finally {
            Card.end();
        }
    }

    private void renderMultiSelection(TimelineModel model, Set<UUID> selectedIds, boolean exporting) {
        String activeFilter = PointLightEditor.getSearchFilter(model);
        var scope = LightSelectionScope.resolve(model, selectedIds, activeFilter);
        if (!scope.hasHiddenSelected()) {
            includeHiddenTargets.set(false);
        }
        List<PointLight> effectiveTargets = scope.effectiveBatchTargets(includeHiddenTargets.get());
        Set<UUID> effectiveIds = scope.effectiveBatchTargetIds(includeHiddenTargets.get());

        var ctx = LightEditContext.resolveEditContext(model, null, null, model.getCurrentTime(), scope.allSelected().size());
        UITheme.title(Icons.LIGHTBULB + " 已选中 " + scope.allSelected().size() + " 个灯光");
        LightParameterControls.renderEditContextLine(ctx);
        if (exporting) {
            com.director.ui.feedback.InlineNotice.drawReason("视频导出进行中，当前不可编辑");
        }

        // Phase 2.10-E.2 (E2-03): Search-filter hidden selection safety guard
        if (scope.hasHiddenSelected()) {
            com.director.ui.feedback.InlineNotice.draw(
                    com.director.ui.feedback.InlineNotice.Level.WARNING,
                    LightsPanel.tr("search_hidden_warning",
                            scope.allSelected().size(),
                            scope.visibleSelected().size(),
                            scope.hiddenSelected().size()));
            if (ImGui.button(LightsPanel.tr("keep_visible_selection") + "##prop_keep_visible", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                confirmBatchDelete = false;
                includeHiddenTargets.set(false);
                PointLightEditor.keepOnlyVisibleSelection(model, activeFilter);
                return;
            }
            ImGui.checkbox(LightsPanel.tr("include_hidden_targets", scope.hiddenSelected().size()) + "##prop_inc_hidden",
                    includeHiddenTargets);
        }

        boolean anyDeleteBlocked = false;
        boolean anyGroupLocked = false;
        boolean anyEnabled = false;
        boolean anyDisabled = false;
        boolean anyAnimated = false;
        int totalClips = 0;
        for (PointLight l : effectiveTargets) {
            if (LightEditContext.isDeletionBlocked(model, l.id())) anyDeleteBlocked = true;
            if (LightEditContext.isLightGroupLocked(model, l)) anyGroupLocked = true;
            if (l.enabled()) anyEnabled = true; else anyDisabled = true;
            var refs = LightEditContext.findReferencingClips(model, l.id());
            totalClips += refs.size();
            if (!anyAnimated && refs.stream().anyMatch(r -> !r.clip().getClipKeyframes().isEmpty())) {
                anyAnimated = true;
            }
        }

        boolean batchOpen = Card.begin("light.multi.batch", "批量管理 (" + effectiveTargets.size() + ")");
        try {
            if (batchOpen) {
                ImGui.beginDisabled(exporting);
                try {
                    if (effectiveTargets.isEmpty()) {
                        ImGui.textDisabled("当前筛选结果中没有已选灯光。请勾选包含隐藏项或清空搜索。");
                    } else {
                        float spx = ImGui.getStyle().getItemSpacing().x;
                        float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

                        // E2-04: Batch quick base enabled toggle
                        ImGui.beginDisabled(anyGroupLocked || !anyDisabled);
                        try {
                            if (ImGui.button(LightsPanel.tr("enable_selected", effectiveTargets.size()) + "##batch_en", halfW, btnH)) {
                                PointLightController.get().cancelDrag();
                                PointLightEditor.setLightsEnabled(model, effectiveIds, true);
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                        ImGui.sameLine();
                        ImGui.beginDisabled(anyGroupLocked || !anyEnabled);
                        try {
                            if (ImGui.button(LightsPanel.tr("disable_selected", effectiveTargets.size()) + "##batch_dis", halfW, btnH)) {
                                PointLightController.get().cancelDrag();
                                PointLightEditor.setLightsEnabled(model, effectiveIds, false);
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                        if (anyAnimated) {
                            ImGui.textDisabled(LightsPanel.tr("base_enabled_keyframe_note"));
                        }

                        ImGui.separator();
                        groupControls.renderGroupAssignmentInline(model, effectiveTargets, exporting);

                        ImGui.separator();
                        if (anyDeleteBlocked) {
                            com.director.ui.feedback.InlineNotice.drawReason("目标包含受锁定轨道或锁定分组保护的灯光，无法批量删除");
                        }
                        ImGui.beginDisabled(anyDeleteBlocked);
                        try {
                            if (!confirmBatchDelete) {
                                if (ImGui.button("批量删除 (" + effectiveTargets.size() + ")##batch_del_req", -1f, btnH)) {
                                    confirmBatchDelete = true;
                                }
                            } else {
                                if (totalClips > 0) {
                                    ImGui.textWrapped("将同时删除 " + totalClips + " 个关联的时间线灯光片段（支持撤销）。");
                                }
                                float[] danger = UITheme.toFloatArrayPublic(UITheme.Semantic.DANGER);
                                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
                                try {
                                    if (ImGui.button("确认删除 (" + effectiveTargets.size() + ")##batch_del_ok", halfW, btnH)) {
                                        confirmBatchDelete = false;
                                        PointLightController.get().cancelDrag();
                                        PointLightEditor.deleteLights(model, effectiveIds);
                                    }
                                } finally {
                                    ImGui.popStyleColor();
                                }
                                ImGui.sameLine();
                                if (ImGui.button("取消##batch_del_cancel", halfW, btnH)) {
                                    confirmBatchDelete = false;
                                }
                            }
                        } finally {
                            ImGui.endDisabled();
                        }
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
        } finally {
            Card.end();
        }

        // E2-02: Whole-group settings visible ONLY when all effective targets share a single non-empty group
        var groupInfo = LightSelectionScope.resolveGroupSelection(model, effectiveTargets);
        if (groupInfo.showsGroupSettings()) {
            groupControls.renderGroupSettingsCards(model, groupInfo, effectiveTargets.getFirst(), exporting);
        }
    }
}
