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
        }
        checked.removeIf(id -> model.getPointLight(id) == null);
        var controller = PointLightController.get();
        ImGui.beginDisabled(VideoExportManager.getInstance().isExporting());
        if (ImGui.button(tr("place"))) controller.startPlacement(LightType.POINT);
        if (ImGui.button(tr("place_line"))) controller.startPlacement(LightType.LINE);
        ImGui.sameLine();
        if (ImGui.button(tr("place_area"))) controller.startPlacement(LightType.AREA);
        if (controller.isActive()) {
            ImGui.textWrapped(tr(controller.isPlacing()
                    ? (controller.placementType() == LightType.LINE ? "line_hint" : "placement_hint") : "selection_hint"));
        }
        ImGui.separator();
        renderGroups(model, controller);
        var selected = PointLightEditor.selected();
        var base = selected == null ? null : model.getPointLight(selected.id());
        renderGroupAssignment(model, base);
        if (base != null && ImGui.button(tr("delete"))) {
            controller.cancelDrag();
            PointLightEditor.change(model, model.getPointLight(base.id()), null);
            checked.remove(base.id());
        } else if (base != null && !base.group().isEmpty()) {
            renderStagger(model, base);
        }
        ImGui.endDisabled();
    }

    private void renderGroups(TimelineModel model, PointLightController controller) {
        var selected = PointLightEditor.selected();
        Map<String, List<PointLight>> groups = new TreeMap<>();
        for (var light : model.getPointLights()) {
            groups.computeIfAbsent(light.group(), name -> new ArrayList<>()).add(light);
        }
        for (var entry : groups.entrySet()) {
            String name = entry.getKey().isEmpty() ? tr("ungrouped") : visibleLabel(entry.getKey());
            ImGui.pushID(entry.getKey().isEmpty() ? "ungrouped" : "group:" + name);
            if (ImGui.collapsingHeader(name + " (" + entry.getValue().size() + ")###lights", ImGuiTreeNodeFlags.DefaultOpen)) {
                for (var light : entry.getValue()) renderLight(light, selected, controller);
            }
            ImGui.popID();
        }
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
        ImGui.separator();
        ImGui.textWrapped(tr("stagger_group", origin.group()));
        var modes = StaggerLightCommand.Order.values();
        ImGui.combo(tr("stagger_order"), order,
                new String[] {tr("order_distance"), tr("order_shuffle"), tr("order_height")});
        if (modes[order.get()] == StaggerLightCommand.Order.SHUFFLE) ImGui.inputInt(tr("stagger_seed"), seed);
        ImGui.dragFloat(tr("stagger_duration"), duration, .1f, .1f, 120, "%.1f");
        ImGui.checkbox(tr("stagger_fade"), smooth);

        float time = model.getCurrentTime();
        var targets = StaggerLightCommand.targetsAt(model, origin.group(), time);
        var enabled = targets.stream().filter(target -> target.light().enabled()).toList();
        boolean fits = StaggerLightCommand.fits(enabled, time, duration[0]);
        ImGui.textWrapped(tr("stagger_hint"));
        if (enabled.isEmpty()) ImGui.textDisabled(tr("stagger_no_targets"));
        else if (!fits) ImGui.textWrapped(tr("stagger_does_not_fit"));
        ImGui.beginDisabled(!fits);
        if (ImGui.button(tr("apply_stagger", enabled.size()))) {
            PointLightParameterEditing.finish();
            model.setPlaying(false);
            TimelineCommandBridge.execute(StaggerLightCommand.apply(
                    model, enabled, origin, time, duration[0], modes[order.get()], seed.get(), smooth.get()));
        }
        ImGui.endDisabled();
        if (targets.stream().anyMatch(target -> target.clip().turnOn() != null)
                && ImGui.button(tr("clear_stagger"))) {
            PointLightParameterEditing.finish();
            TimelineCommandBridge.execute(StaggerLightCommand.clear(model, targets));
        }
    }

    private static String visibleLabel(String text) { return text.replace("##", "#\u200b#"); }

    public static String tr(String key, Object... args) {
        return DirectorI18n.translate("gui.director.light." + key, args);
    }
}
