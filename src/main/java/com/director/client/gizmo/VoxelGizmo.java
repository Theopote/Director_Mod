package com.director.client.gizmo;

import com.director.client.gizmo.logic.TransformApplier;
import com.director.core.DirectorServices;
import com.director.core.voxel.*;
import com.director.core.voxel.VoxelGraphic.Pose;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.ui.DirectorScreen;
import com.director.ui.properties.adapters.VoxelAnimationPreview;
import com.director.ui.timeline.commands.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.*;

/** A live drag only changes the preview. Commit one command on release. */
public final class VoxelGizmo extends TransformApplier {
    private final VoxelClip clip;
    private final TimelineModel model;
    private static GizmoMode mode = GizmoMode.TRANSLATE;
    private Pose pending, initial;
    private Vec3d rawPosition;
    private final org.joml.Vector3d rawScale=new org.joml.Vector3d();
    private VoxelGrid initialGrid;
    private VoxelAnimationPreview.DraftDrag draft;

    private boolean accept(Pose value) {
        if (draft != null) {
            if (!draft.apply(value)) return false;
            value=VoxelAnimationPreview.renderPose(clip,time,true);
        } else {
            try { value=initialGrid.snap(initialGraphic,value); }
            catch (IllegalArgumentException outside) { return false; }
        }
        pending = value;
        return true;
    }
    private VoxelGraphic initialGraphic;
    private VoxelEffects initialEffects;

    private boolean unchanged() {
        return time == model.getCurrentTime() && initialGraphic == clip.graphic() && initialGrid.equals(clip.grid())
                && initialEffects == clip.effects() && (draft != null ? draft.valid()
                : VoxelAnimationPreview.geometryFor(clip) == null && initial.equals(clip.sample(time)));
    }

    public static GizmoMode mode() { return mode; }
    public static void mode(GizmoMode next) {
        if (GizmoManager.get().isDraggingHandle()) return;
        mode = next;
        if (current() != null) GizmoManager.get().setMode(next);
    }
    private float time;

    private VoxelGizmo(VoxelClip clip, TimelineModel model) {
        super(DirectorServices.get().selection());
        this.clip = clip;
        this.model = model;
    }

    private static VoxelGizmo current() {
        var gm = GizmoManager.get();
        return gm.isActive() && gm.getController() != null
                && gm.getController().getTransformApplier() instanceof VoxelGizmo g ? g : null;
    }

    public static boolean capturingMouse() {
        var gm = GizmoManager.get();
        return current() != null && (gm.isHot() || gm.isDraggingHandle());
    }

    public static void stop() {
        var g = current();
        if (g != null) {
            if (g.draft != null) g.draft.cancel();
            g.draft = null;
            g.pending = null;
            GizmoManager.get().deactivate();
        }
    }

    public static VoxelClip selected(TimelineModel model) {
        var item = DirectorServices.get().uiSelection().getSelectionPayload();
        if (item instanceof VoxelClip clip && model.findTrackForClip(clip) != null) return clip;
        if (item instanceof VoxelKeyframe key) {
            for (var track : model.getTracks()) for (var clip : track.getClips())
                if (clip instanceof VoxelClip voxel && voxel.getClipKeyframes().contains(key)) return voxel;
        }
        return null;
    }

    public static boolean showBounds(VoxelClip clip) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        return MinecraftClient.getInstance().currentScreen instanceof DirectorScreen
                && !VideoExportManager.getInstance().isExporting() && !model.isPlaying() && selected(model) == clip;
    }

    public static Pose preview(VoxelClip clip, float time) {
        var g = current();
        if (g != null && g.clip == clip && g.pending != null && g.time == time && showBounds(clip)) return g.pending;
        return clip.sample(time);
    }

    private static Vec3d position(Pose p) { return new Vec3d(p.x(), p.y(), p.z()); }
    private static Box marker(Vec3d p) { return new Box(p, p).expand(.15); }

    private boolean editable() {
        var track = clip.getParentTrack();
        return track != null && !clip.hidden() && VoxelAnimationPreview.forClip(clip)==null
                && VoxelAnimationPreview.canTransform(clip)
                && (track.isSolo() || model.getTracks().stream().noneMatch(t ->
                t.getType() == track.getType() && t.isVisible() && !t.isMuted() && t.isSolo()))
                && !track.isLocked() && track.isVisible() && !track.isMuted()
                && model.getCurrentTime() >= clip.getStartTime() && model.getCurrentTime() < clip.getEndTime()
                && !model.isScrubbing() && !VoxelMorph.active(clip, model.getCurrentTime()) && showBounds(clip);
    }

    public static boolean update() {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        var clip = model == null ? null : selected(model);
        var g = current();
        if (g != null && (g.clip != clip || g.model != model || !g.editable()
                || g.pending != null && !g.unchanged())) {
            stop();
            g = null;
        }
        if (clip == null)
            return false;
        var gm = GizmoManager.get();
        if (g == null) {
            if (gm.isDraggingHandle()) return false;
            g = new VoxelGizmo(clip, model);
            if (!g.editable()) return false;
            var pos = position(VoxelAnimationPreview.renderPose(clip,model.getCurrentTime(),true));
            gm.activate(GizmoType.TRANSFORM, marker(pos), pos);
            gm.getContext().setMode(mode);
            gm.getController().setTransformApplier(g);
        } else if (!gm.isDraggingHandle()) {
            var pos = position(VoxelAnimationPreview.renderPose(clip,model.getCurrentTime(),true));
            gm.setTargetBox(marker(pos));
            gm.setPivot(pos);
        }
        return true;
    }

    @Override public void beginDragSession() {
        time = model.getCurrentTime();
        initialGraphic = clip.graphic();
        initialGrid=clip.grid();
        initialEffects = clip.effects();
        draft = VoxelAnimationPreview.beginDraftDrag(clip, time);
        pending = initial = editable() ? VoxelAnimationPreview.renderPose(clip,time,true) : null;
        if (initial!=null) {
            rawPosition=position(initial);
            rawScale.set(initial.factors());
        }
    }

    @Override public void applyMove(Vec3d delta) {
        if (pending == null || delta == null) return;
        var p = rawPosition.add(delta);
        if (!(Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z))) <= 30_000_000)) return;
        rawPosition=p;
        if (!accept(new Pose(p.x, p.y, p.z, pending.yaw(), pending.scale(), pending.pitch(), pending.roll(),pending.scaleY(),pending.scaleZ()))) return;
        p=position(pending);
        GizmoManager.get().setTargetBox(marker(p));
        GizmoManager.get().setPivot(p);
    }

    @Override public void resetAccumulators() {
        super.resetAccumulators();
        var value = pending;
        pending = null;
        if (draft != null) {
            if (current() != this || !unchanged() || !editable()) draft.cancel();
            draft = null;
            return;
        }
        if (value != null && current() == this && unchanged() && editable()
                && !value.equals(initial)) TimelineCommandBridge.execute(edit(model, clip, time, value));
    }

    public static TimelineCommand edit(TimelineModel model, VoxelClip clip, float time, Pose value) {
        var graphic = clip.graphic();
        var sampled=clip.sample(time);
        boolean position=sampled.x()!=value.x() || sampled.y()!=value.y() || sampled.z()!=value.z();
        boolean rotation=sampled.yaw()!=value.yaw() || sampled.pitch()!=value.pitch() || sampled.roll()!=value.roll();
        boolean scale=sampled.scale()!=value.scale() || sampled.scaleY()!=value.scaleY() || sampled.scaleZ()!=value.scaleZ();
        if (clip.findKeyframeAt(time, .0001f) instanceof VoxelKeyframe key) {
            var channels=key.channels();
            if (channels.position()==null && position) channels=channels.with(0,VoxelChannels.DEFAULT);
            if (channels.rotation()==null && rotation) channels=channels.with(1,VoxelChannels.DEFAULT);
            if (channels.scale()==null && scale) channels=channels.with(2,VoxelChannels.DEFAULT);
            return new EditVoxelKeyCommand(model,clip,key,value,key.getInterpolation(),channels);
        }
        if (clip.getClipKeyframes().isEmpty() && graphic.from().equals(graphic.to())) {
            var next = graphic.withPoses(value, value);
            return new StateChangeCommand(model, clip.getLabel(), () -> clip.setGraphic(graphic), () -> clip.setGraphic(next));
        }
        var key=new VoxelKeyframe(time,value);
        if (position || rotation || scale)
            key.setChannels(new VoxelChannels(position ? VoxelChannels.DEFAULT : null,
                    rotation ? VoxelChannels.DEFAULT : null,scale ? VoxelChannels.DEFAULT : null));
        return new AddClipKeyframeCommand(model,clip.getParentTrack(),clip,key);
    }

    @Override public void applyResize(Axis axis, double delta) {
        applyResize(new Vec3d(axis==Axis.X ? delta : 0,axis==Axis.Y ? delta : 0,axis==Axis.Z ? delta : 0));
    }
    @Override public void applyResize(Axis axis, boolean max, double delta) {}
    @Override public void applyResize(Vec3d delta) {
        if (pending == null || !Double.isFinite(delta.x + delta.y + delta.z)) return;
        rawScale.x=Math.clamp(rawScale.x+delta.x*initial.scale(),.001,64);
        rawScale.y=Math.clamp(rawScale.y+delta.y*initial.scaleY(),.001,64);
        rawScale.z=Math.clamp(rawScale.z+delta.z*initial.scaleZ(),.001,64);
        accept(new Pose(initial.x(),initial.y(),initial.z(),initial.yaw(),(float)rawScale.x,
                initial.pitch(),initial.roll(),(float)rawScale.y,(float)rawScale.z));
    }
    @Override public void applyResizeFromCorner(Vec3d delta, Vec3i sign) {}
    @Override public void applyRotation(double angle, Axis axis) {
        if (pending == null || !Double.isFinite(angle)) return;
        float degrees = (float)Math.toDegrees(angle);
        accept(new Pose(initial.x(), initial.y(), initial.z(),
                Math.clamp(initial.yaw() + (axis == Axis.Y ? degrees : 0), -36000f, 36000f), initial.scale(),
                Math.clamp(initial.pitch() + (axis == Axis.X ? degrees : 0), -36000f, 36000f),
                Math.clamp(initial.roll() + (axis == Axis.Z ? degrees : 0), -36000f, 36000f),initial.scaleY(),initial.scaleZ()));
    }
}
