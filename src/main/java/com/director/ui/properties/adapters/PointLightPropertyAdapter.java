package com.director.ui.properties.adapters;

import com.director.lighting.LightEditContext;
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
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class PointLightPropertyAdapter implements IPropertyAdapter<PointLight> {
    private final LightParameterControls controls = new LightParameterControls();
    private final LightRigControls rigControls = new LightRigControls();
    private final ImString batchGroupName = new ImString(128);
    private boolean confirmBatchDelete;

    @Override public Class<PointLight> getTargetType() { return PointLight.class; }
    @Override public String getAdapterName() { return LightsPanel.tr("properties"); }

    @Override
    public boolean renderProperties(PointLight target) {
        TimelineModel model = PointLightEditor.model();
        if (model == null) return false;
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();

        // Phase 2.10-B: Multi-selection shows safe batch actions only (never misleading single-light sliders)
        Set<UUID> selectedIds = PointLightEditor.selectedIds(model);
        if (selectedIds.size() > 1) {
            PointLightParameterEditing.finish();
            renderMultiSelection(model, selectedIds, exporting);
            return false;
        }
        confirmBatchDelete = false;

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
        List<PointLight> selectedLights = new ArrayList<>();
        boolean anyDeleteBlocked = false;
        int totalClips = 0;
        for (UUID id : selectedIds) {
            PointLight l = model.getPointLight(id);
            if (l != null) {
                selectedLights.add(l);
                if (LightEditContext.isDeletionBlocked(model, id)) anyDeleteBlocked = true;
                totalClips += LightEditContext.findReferencingClips(model, id).size();
            }
        }
        var ctx = LightEditContext.resolveEditContext(model, null, null, model.getCurrentTime(), selectedLights.size());
        UITheme.title(Icons.LIGHTBULB + " 已选中 " + selectedLights.size() + " 个灯光");
        LightParameterControls.renderEditContextLine(ctx);
        if (exporting) {
            com.director.ui.feedback.InlineNotice.drawReason("视频导出进行中，当前不可编辑");
        }
        boolean batchOpen = Card.begin("light.multi.batch", "批量操作");
        try {
            if (batchOpen) {
                ImGui.beginDisabled(exporting);
                try {
                    ImGui.textWrapped("多选状态下仅提供安全的批量管理操作，避免混合参数误覆盖。");
                    ImGui.setNextItemWidth(-1f);
                    boolean batchEnter = ImGui.inputTextWithHint(
                            "##batch_light_group", "组名（留空将自动命名为「灯光组 N」）", batchGroupName,
                            imgui.flag.ImGuiInputTextFlags.EnterReturnsTrue);
                    float spx = ImGui.getStyle().getItemSpacing().x;
                    float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                    float btnH = UITheme.Spacing.BUTTON_HEIGHT;
                    String gName = batchGroupName.get().strip();
                    String batchLabel = gName.isEmpty() ? "成组##batch_assign_grp" : "加入分组##batch_assign_grp";
                    if (batchEnter || ImGui.button(batchLabel, halfW, btnH)) {
                        PointLightController.get().cancelDrag();
                        String resolved = gName.isEmpty() ? PointLightEditor.nextDefaultGroupName(model) : gName;
                        if (PointLightEditor.assignGroup(model, selectedLights, resolved)) {
                            batchGroupName.set("");
                        }
                    }
                    ImGui.sameLine();
                    if (ImGui.button("移出分组##batch_ungroup", halfW, btnH)) {
                        PointLightController.get().cancelDrag();
                        PointLightEditor.assignGroup(model, selectedLights, "");
                    }
                    ImGui.separator();
                    if (anyDeleteBlocked) {
                        com.director.ui.feedback.InlineNotice.drawReason("选中项包含受锁定轨道或锁定分组保护的灯光，无法批量删除");
                    }
                    ImGui.beginDisabled(anyDeleteBlocked);
                    try {
                        if (!confirmBatchDelete) {
                            if (ImGui.button("批量删除 (" + selectedLights.size() + ")##batch_del_req", -1f, btnH)) {
                                confirmBatchDelete = true;
                            }
                        } else {
                            if (totalClips > 0) {
                                ImGui.textWrapped("将同时删除 " + totalClips + " 个关联的时间线灯光片段（支持撤销）。");
                            }
                            float[] danger = UITheme.toFloatArrayPublic(UITheme.Semantic.DANGER);
                            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
                            try {
                                if (ImGui.button("确认删除##batch_del_ok", halfW, btnH)) {
                                    confirmBatchDelete = false;
                                    PointLightController.get().cancelDrag();
                                    PointLightEditor.deleteLights(model, selectedIds);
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
                } finally {
                    ImGui.endDisabled();
                }
            }
        } finally {
            Card.end();
        }
    }
}
