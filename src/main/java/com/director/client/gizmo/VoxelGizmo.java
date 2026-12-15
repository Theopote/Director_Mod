package com.director.client.gizmo;

import com.director.client.gizmo.logic.TransformApplier;
import com.director.core.DirectorServices;
import com.director.core.voxel.*;
import com.director.core.voxel.VoxelGraphic.Pose;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.ui.DirectorScreen;
import com.director.ui.timeline.commands.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.*;

/** A live drag only changes the preview. Commit one command on release. */
public final class VoxelGizmo extends TransformApplier {
    private final VoxelClip clip;
    private final TimelineModel model;
    private static GizmoMode mode = GizmoMode.TRANSLATE;
    private Pose pending, initial;
    private VoxelGraphic initialGraphic;
    private VoxelEffects initialEffects;

    private boolean unchanged() {
        return time == model.getCurrentTime() && initialGraphic == clip.graphic()
                && initialEffects == clip.effects() && initial.equals(clip.sample(time));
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
        return track != null && com.director.ui.properties.adapters.VoxelAnimationPreview.forClip(clip)==null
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
        if (clip == null) return false;
        var gm = GizmoManager.get();
        if (g == null) {
            if (gm.isDraggingHandle()) return false;
            g = new VoxelGizmo(clip, model);
            if (!g.editable()) return false;
            var pos = position(clip.sample(model.getCurrentTime()));
            gm.activate(GizmoType.TRANSFORM, marker(pos), pos);
            gm.getContext().setMode(mode);
            gm.getController().setTransformApplier(g);
        } else if (!gm.isDraggingHandle()) {
            var pos = position(clip.sample(model.getCurrentTime()));
            gm.setTargetBox(marker(pos));
            gm.setPivot(pos);
        }
        return true;
    }

    @Override public void beginDragSession() {
        time = model.getCurrentTime();
        initialGraphic = clip.graphic();
        initialEffects = clip.effects();
        pending = initial = editable() ? clip.sample(time) : null;
    }

    @Override public void applyMove(Vec3d delta) {
        if (pending == null || delta == null) return;
        var p = position(pending).add(delta);
        if (!(Math.max(Math.abs(p.x), Math.max(Math.abs(p.y), Math.abs(p.z))) <= 30_000_000)) return;
        pending = new Pose(p.x, p.y, p.z, pending.yaw(), pending.scale(), pending.pitch(), pending.roll());
        GizmoManager.get().setTargetBox(marker(p));
        GizmoManager.get().setPivot(p);
    }

    @Override public void resetAccumulators() {
        super.resetAccumulators();
        var value = pending;
        pending = null;
        if (value != null && current() == this && unchanged() && editable()
                && !value.equals(initial)) TimelineCommandBridge.execute(edit(model, clip, time, value));
    }

    public static TimelineCommand edit(TimelineModel model, VoxelClip clip, float time, Pose value) {
        var graphic = clip.graphic();
        if (clip.findKeyframeAt(time, .0001f) instanceof VoxelKeyframe key) {
            return new EditVoxelKeyCommand(model, clip, key, value, key.getInterpolation());
        }
        if (clip.getClipKeyframes().isEmpty() && graphic.from().equals(graphic.to())) {
            var next = graphic.withPoses(value, value);
            return new StateChangeCommand(model, clip.getLabel(), () -> clip.setGraphic(graphic), () -> clip.setGraphic(next));
        }
        return new AddClipKeyframeCommand(model, clip.getParentTrack(), clip, new VoxelKeyframe(time, value));
    }

    @Override public void applyResize(Axis axis, double delta) {}
    @Override public void applyResize(Axis axis, boolean max, double delta) {}
    @Override public void applyResize(Vec3d delta) {
        if (pending == null) return;
        double amount = delta.x + delta.y + delta.z;
        if (delta.x == delta.y && delta.y == delta.z) amount = delta.x;
        float size = (float)Math.clamp(pending.scale() + amount * initial.scale(), .001, 64);
        pending = new Pose(initial.x(), initial.y(), initial.z(), initial.yaw(), size, initial.pitch(), initial.roll());
    }
    @Override public void applyResizeFromCorner(Vec3d delta, Vec3i sign) {}
    @Override public void applyRotation(double angle, Axis axis) {
        if (pending == null || !Double.isFinite(angle)) return;
        float degrees = (float)Math.toDegrees(angle);
        pending = new Pose(initial.x(), initial.y(), initial.z(),
                Math.clamp(initial.yaw() + (axis == Axis.Y ? degrees : 0), -36000f, 36000f), initial.scale(),
                Math.clamp(initial.pitch() + (axis == Axis.X ? degrees : 0), -36000f, 36000f),
                Math.clamp(initial.roll() + (axis == Axis.Z ? degrees : 0), -36000f, 36000f));
    }
}
