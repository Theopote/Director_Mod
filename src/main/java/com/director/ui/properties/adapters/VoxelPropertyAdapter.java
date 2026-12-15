package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.type.ImInt;
import imgui.type.ImString;

public final class VoxelPropertyAdapter implements IPropertyAdapter<VoxelClip> {
    static String tr(String key) {
        return com.director.i18n.DirectorI18n.translate("gui.director.voxel." + key);
    }

    private final ImInt anchor = new ImInt();
    private final ImString text = new ImString(512);
    private final ImInt height = new ImInt(), depth = new ImInt(), material = new ImInt();
    private final float[][] position = new float[2][3], angleSize = new float[2][2], tilt = new float[2][2];
    private VoxelClip owner;
    private VoxelGraphic original;
    private boolean error;
    private boolean animate;

    @Override public String getAdapterName() { return tr("title"); }
    @Override public Class<VoxelClip> getTargetType() { return VoxelClip.class; }
    @Override public int getPriority() { return 150; }

    private void reset(VoxelClip clip) {
        owner = clip;
        original = clip.graphic();
        error = false;
        text.set(original.text());
        height.set(original.height());
        depth.set(original.depth());
        anchor.set(original.anchor().ordinal());
        material.set(original.material().ordinal());
        animate = !original.from().equals(original.to());
        for (int i = 0; i < 2; i++) {
            var p = i == 0 ? original.from() : original.to();
            position[i] = new float[]{(float)p.x(), (float)p.y(), (float)p.z()};
            tilt[i] = new float[]{p.pitch(), p.roll()};
            angleSize[i] = new float[]{p.yaw(), p.scale()};
        }
    }

    private VoxelGraphic.Pose pose(int i) {
        var xyz = position[i];
        var old = i == 0 ? original.from() : original.to();
        return new VoxelGraphic.Pose(xyz[0] == (float)old.x() ? old.x() : xyz[0],
                xyz[1] == (float)old.y() ? old.y() : xyz[1], xyz[2] == (float)old.z() ? old.z() : xyz[2],
                angleSize[i][0], angleSize[i][1], tilt[i][0], tilt[i][1]);
    }

    private static void select(com.director.timeline.model.TimelineModel model,
                               com.director.timeline.model.clip.ClipKeyframe key) {
        model.setPlaying(false);
        model.setCurrentTime(key.getTime());
        model.selectItem(key, false);
        DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.KEYFRAME, key);
    }

    private static void apply(VoxelClip clip, VoxelGraphic g, String label) {
        clip.setGraphic(g);
        clip.setLabel(label);
    }

    @Override public boolean renderProperties(VoxelClip clip) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || model.findTrackForClip(clip) == null) return false;
        if (owner != clip || original != clip.graphic()) reset(clip);
        var before = original;
        ImGui.beginDisabled(clip.getParentTrack().isLocked() || com.director.export.video.VideoExportManager.getInstance().isExporting());
        ImGui.textUnformatted(before.width()+" × "+before.height()+" × "+before.depth()+"   "+clip.count()+" / "+VoxelGraphic.LIMIT);
        ImGui.inputText(tr("text"), text);
        ImGui.inputInt(tr("height"), height);
        ImGui.inputInt(tr("depth"), depth);
        ImGui.combo(tr("material"), material, tr("colors").split(","));
        ImGui.combo(tr("anchor"), anchor, tr("anchors").split(","));
        if (ImGui.checkbox(tr("animate"), animate)) {
            animate = !animate;
            if (animate) {
                position[1] = position[0].clone();
                tilt[1] = tilt[0].clone();
                angleSize[1] = angleSize[0].clone();
            }
        }
        for (int i = 0; i < (animate ? 2 : 1); i++) {
            ImGui.pushID(i);
            if (animate) ImGui.textUnformatted(tr(i == 0 ? "start" : "end"));
            ImGui.inputFloat3(tr("position"), position[i]);
            ImGui.inputFloat2(tr("angleSize"), angleSize[i]);
            ImGui.inputFloat2(tr("tilt"), tilt[i]);
            ImGui.popID();
        }
        if (ImGui.button(tr("apply"))) {
            try {
                var a = pose(0);
                var b = animate ? pose(1) : a;
                var color = VoxelGraphic.Material.values()[material.get()];
                var shape = before.text().equals(text.get()) && before.height() == height.get()
                        ? new VoxelGraphic(before.text(), before.width(), before.height(), before.mask(), depth.get(), color, a, b)
                        : VoxelGraphic.create(text.get(), height.get(), depth.get(), color, a, b);
                var next = shape.withAnchor(VoxelGraphic.Anchor.values()[anchor.get()]);
                String label = clip.getLabel();
                if (!before.equals(next)) TimelineCommandBridge.execute(new StateChangeCommand(model, tr("apply"),
                        () -> apply(clip, before, label), () -> apply(clip, next, label.equals(before.text()) ? next.text() : label)));
                error = false;
            } catch (IllegalArgumentException ex) { error = true; }
        }
        ImGui.sameLine();
        if (ImGui.button(tr("reset"))) reset(clip);
        if (error) ImGui.textWrapped(tr("invalid"));
        ImGui.separator();
        float time = model.getCurrentTime();
        var at = clip.findKeyframeAt(time, .0001f);
        ImGui.beginDisabled(!clip.containsTime(time));
        if (ImGui.button(tr(at == null ? "addKey" : "editKey"))) {
            model.setPlaying(false);
            if (at == null) {
                at = new com.director.core.voxel.VoxelKeyframe(time, clip.sample(time));
                TimelineCommandBridge.execute(new com.director.ui.timeline.commands.AddClipKeyframeCommand(
                        model, clip.getParentTrack(), clip, at));
            }
            select(model, at);
        }
        ImGui.endDisabled();
        for (var key : clip.getClipKeyframes()) {
            if (ImGui.selectable(String.format(java.util.Locale.ROOT, "%.3f s · %s##%s",
                    key.getTime(), key.getInterpolation().getDisplayName(), key.getId()))) select(model, key);
        }
        ImGui.endDisabled();
        return before != clip.graphic();
    }
}
