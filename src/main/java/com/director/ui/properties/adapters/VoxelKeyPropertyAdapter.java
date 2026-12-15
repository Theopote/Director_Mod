package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.core.voxel.*;
import com.director.timeline.model.TimelineInterpolation;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.timeline.commands.*;
import imgui.ImGui;
import imgui.type.ImInt;
import static com.director.ui.properties.adapters.VoxelPropertyAdapter.tr;

public final class VoxelKeyPropertyAdapter implements IPropertyAdapter<VoxelKeyframe> {
    private VoxelKeyframe owner;
    private VoxelGraphic.Pose before;
    private TimelineInterpolation interpolation;
    private final ImInt mode = new ImInt();
    private float[] xyz, angle, tilt;
    private boolean error;

    @Override public String getAdapterName() { return tr("editKey"); }
    @Override public Class<VoxelKeyframe> getTargetType() { return VoxelKeyframe.class; }
    @Override public int getPriority() { return 160; }

    @Override public boolean renderProperties(VoxelKeyframe key) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return false;
        var clip = com.director.client.gizmo.VoxelGizmo.selected(model);
        if (clip == null || clip.getClipKeyframes().stream().noneMatch(k -> k == key)) return false;
        if (owner != key || before != key.value() || interpolation != key.getInterpolation()) {
            owner = key;
            before = key.value();
            interpolation = key.getInterpolation();
            mode.set(interpolation.ordinal());
            xyz = new float[]{(float)before.x(), (float)before.y(), (float)before.z()};
            angle = new float[]{before.yaw(), before.scale()};
            tilt = new float[]{before.pitch(), before.roll()};
            error = false;
        }
        ImGui.beginDisabled(clip.getParentTrack().isLocked() || com.director.export.video.VideoExportManager.getInstance().isExporting());
        VoxelPropertyAdapter.gizmoMode();
        ImGui.textUnformatted(key.getTime()+" s");
        ImGui.inputFloat3(tr("position"), xyz);
        ImGui.inputFloat2(tr("angleSize"), angle);
        ImGui.inputFloat2(tr("tilt"), tilt);
        ImGui.combo(tr("interpolation"), mode, java.util.Arrays.stream(TimelineInterpolation.values())
                .map(TimelineInterpolation::getDisplayName).toArray(String[]::new));
        boolean changed = false;
        if (ImGui.button(tr("apply"))) {
            try {
                var old = before;
                var oldMode = interpolation;
                var nextMode = TimelineInterpolation.values()[mode.get()];
                var next = new VoxelGraphic.Pose(xyz[0] == (float)old.x() ? old.x() : xyz[0],
                        xyz[1] == (float)old.y() ? old.y() : xyz[1], xyz[2] == (float)old.z() ? old.z() : xyz[2],
                        angle[0], angle[1], tilt[0], tilt[1]);
                changed = !old.equals(next) || nextMode != oldMode;
                if (changed) TimelineCommandBridge.execute(new EditVoxelKeyCommand(model, clip, key, next, nextMode));
                error = false;
            } catch (IllegalArgumentException e) { error = true; }
        }
        if (error) ImGui.textWrapped(tr("invalid"));
        boolean remove = ImGui.button(tr("removeKey"));
        if (remove) TimelineCommandBridge.execute(new RemoveClipKeyframeCommand(model, clip.getParentTrack(), clip, key));
        ImGui.endDisabled();
        if (remove || ImGui.button(tr("back"))) {
            model.selectItem(clip, false);
            DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.CLIP, clip);
        }
        return remove || changed;
    }
}
