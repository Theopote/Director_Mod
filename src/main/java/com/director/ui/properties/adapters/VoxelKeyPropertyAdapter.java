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
    private VoxelChannels channels;
    private final ImInt[] choices={new ImInt(),new ImInt(),new ImInt()};
    private static final String[] LABELS={"posChannel","rotChannel","scaleChannel"};

    private VoxelChannels.Curve curve(int i) {
        int choice=choices[i].get();
        if (choice==0) return null;
        var value=choice==1 ? null : TimelineInterpolation.values()[choice-2];
        var old=channels.get(i);
        return old!=null && value==old.mode() ? old : new VoxelChannels.Curve(value,0,1);
    }

    @Override public String getAdapterName() { return tr("editKey"); }
    @Override public Class<VoxelKeyframe> getTargetType() { return VoxelKeyframe.class; }
    @Override public int getPriority() { return 160; }

    @Override public boolean renderProperties(VoxelKeyframe key) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return false;
        var clip = com.director.client.gizmo.VoxelGizmo.selected(model);
        if (clip == null || clip.getClipKeyframes().stream().noneMatch(k -> k == key)) return false;
        if (owner != key || channels!=key.channels() || before != key.value() || interpolation != key.getInterpolation()) {
            owner = key;
            channels=key.channels();
            for (int i=0;i<3;i++) {
                var curve=channels.get(i);
                choices[i].set(curve==null ? 0 : curve.mode()==null ? 1 : curve.mode().ordinal()+2);
            }
            before = key.value();
            interpolation = key.getInterpolation();
            mode.set(interpolation.ordinal());
            xyz = new float[]{(float)before.x(), (float)before.y(), (float)before.z()};
            angle = new float[]{before.yaw(), before.scale(),before.scaleY(),before.scaleZ()};
            tilt = new float[]{before.pitch(), before.roll()};
            error = false;
        }
        ImGui.beginDisabled(clip.getParentTrack().isLocked() || com.director.export.video.VideoExportManager.getInstance().isExporting());
        VoxelPropertyAdapter.gizmoMode();
        ImGui.textUnformatted(key.getTime()+" s");
        ImGui.combo(tr("interpolation"), mode, java.util.Arrays.stream(TimelineInterpolation.values())
                .map(TimelineInterpolation::getDisplayName).toArray(String[]::new));
        String[] options=new String[TimelineInterpolation.values().length+2];
        options[0]=tr("skipChannel");
        options[1]=tr("defaultChannel");
        for (var value:TimelineInterpolation.values()) options[value.ordinal()+2]=value.getDisplayName();
        for (int i=0;i<3;i++) {
            ImGui.combo(tr(LABELS[i]),choices[i],options);
            if (choices[i].get()==0) continue;
            switch (i) {
                case 0 -> VoxelNumericFields.position(xyz,before);
                case 1 -> VoxelNumericFields.rotation(angle,tilt);
                case 2 -> VoxelNumericFields.scaling(angle);
            }
        }
        boolean empty=choices[0].get()==0 && choices[1].get()==0 && choices[2].get()==0;
        if (empty) ImGui.textWrapped(tr("needChannel"));
        boolean changed = false;
        ImGui.beginDisabled(empty);
        if (ImGui.button(tr("apply"))) {
            try {
                var old = before;
                var oldMode = interpolation;
                var nextMode = TimelineInterpolation.values()[mode.get()];
                var next = new VoxelGraphic.Pose(xyz[0] == (float)old.x() ? old.x() : xyz[0],
                        xyz[1] == (float)old.y() ? old.y() : xyz[1], xyz[2] == (float)old.z() ? old.z() : xyz[2],
                        angle[0], angle[1], tilt[0], tilt[1],angle[2],angle[3]);
                next=clip.grid().snap(clip.graphic(),next);
                var edited=new VoxelChannels(curve(0),curve(1),curve(2));
                changed = !old.equals(next) || nextMode != oldMode || !channels.equals(edited);
                if (changed) TimelineCommandBridge.execute(new EditVoxelKeyCommand(model, clip, key, next, nextMode,edited));
                else owner=null;
                error = false;
            } catch (IllegalArgumentException e) { error = true; }
        }
        ImGui.endDisabled();
        if (error) ImGui.textWrapped(tr("transformInvalid"));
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
