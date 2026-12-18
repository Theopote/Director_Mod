package com.director.ui.panels;

import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.lighting.LightType;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineModel;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.lighting.StaggerLightCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.lighting.LightEffectControls;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.lighting.*;
import imgui.ImGui;
import imgui.flag.ImGuiTreeNodeFlags;
import imgui.type.ImBoolean;
import imgui.type.ImInt;
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

public final class LightsPanel extends AbstractPanel {
    private final Set<UUID> checked = new HashSet<>();
    private final ImString groupName = new ImString(256);
    private final ImInt order = new ImInt();
    private final ImInt seed = new ImInt();
    private final ImBoolean smooth = new ImBoolean(true);
    private final float[] duration = {3};
    private TimelineModel owner;
    private long revision;
    private final ImString search=new ImString(256);
    private final ImBoolean groupEnabled=new ImBoolean(true);
    private final float[] groupGain={1};
    private LightGroup groupSource;
    private String editedGroup;
    private UUID confirmDeleteLightId;
    private LightEffectControls groupEffects=new LightEffectControls();

    public LightsPanel() { setVisible(false); }
    @Override public String getPanelName() { return PanelId.LIGHTS; }
    @Override public String getWindowName() { return PanelWindows.lights(); }
    @Override public int getPriority() { return 146; }
    @Override protected void onContentUnavailable() {
        PointLightController.get().stop();
        owner = null;
        checked.clear();
    }

    @Override protected void doRender() {
        var model = PointLightEditor.model();
        if (model == null) return;
        if (owner != model || revision != model.getActorEditContextRevision()) {
            owner = model;
            revision = model.getActorEditContextRevision();
            checked.clear();
            groupName.set("");
            groupSource=null;
        }
        checked.removeIf(id -> model.getPointLight(id) == null);
        var controller = PointLightController.get();
        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            com.director.ui.feedback.InlineNotice.drawReason("视频导出进行中，当前不可编辑");
        }
        ImGui.beginDisabled(exporting);
        float topSpx = ImGui.getStyle().getItemSpacing().x;
        float topBtnW = Math.max(com.director.ui.theme.UITheme.scaled(48f), (ImGui.getContentRegionAvailX() - topSpx * 2f) / 3f);
        float topBtnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
        if (ImGui.button(tr("place") + "##light_place_point", topBtnW, topBtnH)) controller.startPlacement(LightType.POINT);
        ImGui.sameLine();
        if (ImGui.button(tr("place_line") + "##light_place_line", topBtnW, topBtnH)) controller.startPlacement(LightType.LINE);
        ImGui.sameLine();
        if (ImGui.button(tr("place_area") + "##light_place_area", topBtnW, topBtnH)) controller.startPlacement(LightType.AREA);
        if (controller.isActive()) {
            ImGui.textWrapped(tr(controller.isPlacing()
                    ? (controller.placementType() == LightType.LINE ? "line_hint" : "placement_hint") : "selection_hint"));
        }
        ImGui.separator();
        boolean hasSearch = !search.get().isEmpty();
        ImGui.setNextItemWidth(hasSearch ? Math.max(com.director.ui.theme.UITheme.scaled(40f), ImGui.getContentRegionAvailX() - topBtnH - topSpx) : -1f);
        ImGui.inputTextWithHint("##light_search",tr("search"),search);
        if (hasSearch) {
            ImGui.sameLine();
            if (ImGui.button(com.director.ui.theme.Icons.CLOSE + "##clear_light_search", topBtnH, topBtnH)) {
                search.set("");
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip("清空搜索");
        }
        boolean scrollLights = model.getPointLights().size() > 6;
        if (!scrollLights || ImGui.beginChild("##lights_list_scroll", 0f, com.director.ui.theme.UITheme.scaled(220f), true)) {
            renderGroups(model, controller);
        }
        if (scrollLights) ImGui.endChild();
        var selected = PointLightEditor.selected();
        var base = selected == null ? null : model.getPointLight(selected.id());
        if (base == null || !base.id().equals(confirmDeleteLightId)) {
            confirmDeleteLightId = null;
        }
        renderGroupAssignment(model, base);
        boolean deleted = false;
        if (base != null) {
            float spx = ImGui.getStyle().getItemSpacing().x;
            float halfW = Math.max(com.director.ui.theme.UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
            float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
            if (confirmDeleteLightId == null) {
                if (ImGui.button(tr("duplicate") + "##light_dup", halfW, btnH)) {
                    controller.cancelDrag();
                    var copy=new PointLight(UUID.randomUUID(),base.name()+" "+tr("copy"),base.x()+1,base.y(),base.z(),
                            base.brightness(),base.range(),base.falloff(),base.enabled(),base.type(),base.anchors(),
                            base.width(),base.height(),base.yaw(),base.pitch(),base.group(),base.rig());
                    PointLightEditor.change(model,null,copy);
                    controller.select(copy);
                }
                ImGui.sameLine();
                if (ImGui.button(tr("delete") + "##light_del", halfW, btnH)) {
                    confirmDeleteLightId = base.id();
                }
            } else {
                float[] danger = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.Semantic.DANGER);
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
                try {
                    if (ImGui.button("确认删除##light_del_confirm", halfW, btnH)) {
                        confirmDeleteLightId = null;
                        controller.cancelDrag();
                        PointLightEditor.change(model, model.getPointLight(base.id()), null);
                        checked.remove(base.id());
                        deleted = true;
                    }
                } finally {
                    ImGui.popStyleColor();
                }
                ImGui.sameLine();
                if (ImGui.button("取消##light_del_cancel", halfW, btnH)) {
                    confirmDeleteLightId = null;
                }
            }
        }
        if (!deleted && base != null && !base.group().isEmpty()) {
            renderGroupControls(model,base.group());
            renderStagger(model, base);
        }
        var stats=PointLightRuntime.diagnostics();
        ImGui.pushTextWrapPos(0f);
        ImGui.textDisabled(tr("diagnostics",stats.lights(),stats.sections(),stats.sampleMillis(),stats.pendingMillis()));
        ImGui.popTextWrapPos();
        ImGui.endDisabled();
    }

    private void renderGroups(TimelineModel model, PointLightController controller) {
        var selected = PointLightEditor.selected();
        Map<String, List<PointLight>> groups = new TreeMap<>();
        for (var light : model.getPointLights()) {
            String query=search.get().strip().toLowerCase(Locale.ROOT);
            if(!query.isEmpty() && !(light.name()+" "+light.group()).toLowerCase(Locale.ROOT).contains(query)) continue;
            groups.computeIfAbsent(light.group(), name -> new ArrayList<>()).add(light);
        }
        for (var entry : groups.entrySet()) {
            String name = entry.getKey().isEmpty() ? tr("ungrouped") : visibleLabel(entry.getKey());
            ImGui.pushID(entry.getKey().isEmpty() ? "ungrouped" : "group:" + name);
            if (ImGui.collapsingHeader(name + " (" + entry.getValue().size() + ")###lights", ImGuiTreeNodeFlags.DefaultOpen)) {
                if(ImGui.smallButton(tr("check_group"))) entry.getValue().forEach(light -> checked.add(light.id()));
                for (var light : entry.getValue()) renderLight(light, selected, controller);
            }
            ImGui.popID();
        }
    }
    private void renderGroupControls(TimelineModel model,String group) {
        LightGroup current=model.getLightGroup(group);
        if(!group.equals(editedGroup) || !current.equals(groupSource)) {
            editedGroup=group;groupSource=current;groupEnabled.set(current.enabled());groupGain[0]=current.gain();
            groupEffects=new LightEffectControls();
        }
        if (Card.begin("lights.group_controls", tr("group_controls"), false)) {
            ImGui.pushID("group_controls");
            PropertyRow.label(tr("enabled"));
            ImGui.checkbox("##group_enabled",groupEnabled);
            PropertyRow.field(tr("group_gain"));
            ImGui.sliderFloat("##group_gain",groupGain,0,2,"%.2f");
            var effect=groupEffects.render(current.effect());
            var next=new LightGroup(groupEnabled.get(),groupGain[0],effect);
            boolean hasPending = !next.equals(current);
            ImGui.beginDisabled(!hasPending);
            if (hasPending) {
                float[] accent = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.DarkTheme.TAB_ACTIVE);
                ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, accent[0], accent[1], accent[2], accent[3]);
            }
            try {
                if(ImGui.button(tr("apply_group"), -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT) && hasPending) {
                    PointLightParameterEditing.finish();
                    TimelineCommandBridge.execute(new StateChangeCommand(model,"Edit light group",
                            () -> {model.setLightGroup(group,current);PointLightRuntime.update(model);},
                            () -> {model.setLightGroup(group,next);PointLightRuntime.update(model);}));
                }
            } finally {
                if (hasPending) ImGui.popStyleColor();
                ImGui.endDisabled();
            }
            ImGui.popID();
        }
        Card.end();
    }

    private void renderLight(PointLight light, PointLight selected, PointLightController controller) {
        ImGui.pushID(light.id().toString());
        boolean marked = checked.contains(light.id());
        if (ImGui.checkbox("##assign_group", marked)) {
            if (marked) checked.remove(light.id());
            else checked.add(light.id());
        }
        ImGui.sameLine();
        String label = tr(light.type().name().toLowerCase(Locale.ROOT)) + " · " + visibleLabel(light.name());
        if (ImGui.selectable(label, selected != null && selected.id().equals(light.id()))) controller.select(light);
        ImGui.popID();
    }

    private void renderGroupAssignment(TimelineModel model, PointLight selected) {
        List<PointLight> targets = checked.isEmpty()
                ? (selected == null ? List.of() : List.of(selected))
                : model.getPointLights().stream().filter(light -> checked.contains(light.id())).toList();
        if (targets.isEmpty()) return;
        ImGui.separator();
        ImGui.inputTextWithHint("##group_name", tr("group_name_hint"), groupName);
        if (ImGui.button(tr("assign_group", targets.size()))) {
            PointLightController.get().cancelDrag();
            PointLightEditor.assignGroup(model, targets, groupName.get().strip());
            checked.clear();
        }
    }

    private void renderStagger(TimelineModel model, PointLight origin) {
        if (Card.begin("lights.stagger", tr("stagger_group", origin.group()), false)) {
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
            if (ImGui.button(tr("apply_stagger", enabled.size()), -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                PointLightParameterEditing.finish();
                model.setPlaying(false);
                TimelineCommandBridge.execute(StaggerLightCommand.apply(
                        model, enabled, origin, time, duration[0], modes[order.get()], seed.get(), smooth.get()));
            }
            ImGui.endDisabled();
            if (targets.stream().anyMatch(target -> target.clip().turnOn() != null)
                    && ImGui.button(tr("clear_stagger"), -1f, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
                PointLightParameterEditing.finish();
                TimelineCommandBridge.execute(StaggerLightCommand.clear(model, targets));
            }
        }
        Card.end();
    }

    private static String visibleLabel(String text) { return text.replace("##", "#\u200b#"); }

    public static String tr(String key, Object... args) {
        return DirectorI18n.translate("gui.director.light." + key, args);
    }
}
