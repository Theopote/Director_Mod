package com.director.client.gizmo;

import com.director.atmosphere.ParticleEmitterClip;
import com.director.atmosphere.ParticleEmitterConfig;
import com.director.client.gizmo.logic.TransformApplier;
import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.timeline.model.TimelineModel;
import com.director.ui.DirectorScreen;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Vec3i;

/**
 * 定点粒子发生器 3D 平移 Gizmo 控制器。
 *
 * <p>选中 {@link ParticleEmitterClip} 时自动在锚点坐标激活平移 Gizmo，
 * 拖拽时实时更新位置预览，松手提交单条 Undo/Redo 记录，失焦或取消时安全回滚。</p>
 */
public final class ParticleEmitterGizmo extends TransformApplier {

    private final ParticleEmitterClip clip;
    private final TimelineModel model;
    private ParticleEmitterConfig initial;
    private ParticleEmitterConfig pending;
    private Vec3d rawPosition;

    private ParticleEmitterGizmo(ParticleEmitterClip clip, TimelineModel model) {
        super(DirectorServices.get().selection());
        this.clip = clip;
        this.model = model;
    }

    private static ParticleEmitterGizmo current() {
        var gm = GizmoManager.get();
        return gm.isActive() && gm.getController() != null
                && gm.getController().getTransformApplier() instanceof ParticleEmitterGizmo g ? g : null;
    }

    public static boolean capturingMouse() {
        var gm = GizmoManager.get();
        return current() != null && (gm.isHot() || gm.isDraggingHandle());
    }

    public static void stop() {
        var g = current();
        if (g != null) {
            // 若拖拽尚未提交就中断（如失焦、ESC、关闭界面），安全回滚到拖拽前快照
            if (g.pending != null && g.initial != null) {
                g.clip.setConfig(g.initial);
            }
            g.pending = null;
            g.initial = null;
            GizmoManager.get().deactivate();
        }
    }

    public static ParticleEmitterClip selected(TimelineModel model) {
        if (model == null || !DirectorServices.isInitialized()) return null;
        var item = DirectorServices.get().uiSelection().getSelectionPayload();
        if (item instanceof ParticleEmitterClip clip && model.findTrackForClip(clip) != null) {
            return clip;
        }
        if (item instanceof com.director.atmosphere.ParticleClipKeyframe key) {
            for (var track : model.getTracks()) {
                for (var clip : track.getClips()) {
                    if (clip instanceof ParticleEmitterClip emitter && emitter.getClipKeyframes().contains(key)) {
                        return emitter;
                    }
                }
            }
        }
        return null;
    }

    private static Vec3d position(ParticleEmitterConfig cfg) {
        return new Vec3d(cfg.x(), cfg.y(), cfg.z());
    }

    private static Box marker(Vec3d p) {
        return new Box(p, p).expand(0.25);
    }

    private boolean editable() {
        var track = clip.getParentTrack();
        if (track == null || track.isLocked() || !track.isVisible() || track.isMuted()) {
            return false;
        }
        boolean soloOk = track.isSolo() || model.getTracks().stream().noneMatch(
                t -> t != null && t.getType() == track.getType() && t.isVisible() && !t.isMuted() && t.isSolo());
        if (!soloOk) return false;
        return MinecraftClient.getInstance().currentScreen instanceof DirectorScreen
                && !VideoExportManager.getInstance().isExporting()
                && !model.isPlaying()
                && !model.isScrubbing()
                && selected(model) == clip;
    }

    public static boolean update() {
        if (!DirectorServices.isInitialized()) return false;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        var clip = model == null ? null : selected(model);
        var g = current();
        if (g != null && (g.clip != clip || g.model != model || !g.editable())) {
            stop();
            g = null;
        }
        if (clip == null) {
            return false;
        }
        var gm = GizmoManager.get();
        if (g == null) {
            if (gm.isDraggingHandle()) return false;
            g = new ParticleEmitterGizmo(clip, model);
            if (!g.editable()) return false;
            var pos = position(clip.getConfig());
            gm.activate(GizmoType.TRANSFORM, marker(pos), pos);
            gm.getContext().setMode(GizmoMode.TRANSLATE);
            gm.getController().setTransformApplier(g);
        } else if (!gm.isDraggingHandle()) {
            var pos = position(clip.getConfig());
            gm.setTargetBox(marker(pos));
            gm.setPivot(pos);
        }
        return true;
    }

    @Override
    public void beginDragSession() {
        initial = editable() ? clip.getConfig() : null;
        pending = initial;
        rawPosition = initial != null ? position(initial) : null;
    }

    @Override
    public void applyMove(Vec3d delta) {
        if (pending == null || rawPosition == null || delta == null) return;
        if (!Double.isFinite(delta.x) || !Double.isFinite(delta.y) || !Double.isFinite(delta.z)) return;
        Vec3d nextPos = rawPosition.add(delta);
        if (Math.abs(nextPos.x) > 30_000_000 || Math.abs(nextPos.z) > 30_000_000) return;
        double clampedY = Math.clamp(nextPos.y, -2048.0, 4096.0);
        rawPosition = new Vec3d(nextPos.x, clampedY, nextPos.z);
        pending = pending.withPosition(rawPosition.x, rawPosition.y, rawPosition.z);
        clip.setConfig(pending);
        GizmoManager.get().setTargetBox(marker(rawPosition));
        GizmoManager.get().setPivot(rawPosition);
    }

    @Override
    public void resetAccumulators() {
        super.resetAccumulators();
        ParticleEmitterConfig before = initial;
        ParticleEmitterConfig after = pending;
        initial = null;
        pending = null;
        rawPosition = null;

        if (before != null && after != null && current() == this && editable() && !before.equals(after)) {
            TimelineCommandBridge.execute(new StateChangeCommand(
                    model,
                    "移动粒子发生器",
                    () -> clip.setConfig(before),
                    () -> clip.setConfig(after)));
        } else if (before != null && after != null && !before.equals(after)) {
            clip.setConfig(before);
        }
    }

    @Override public void applyResize(Axis axis, double delta) {}
    @Override public void applyResize(Axis axis, boolean max, double delta) {}
    @Override public void applyResize(Vec3d delta) {}
    @Override public void applyResizeFromCorner(Vec3d delta, Vec3i sign) {}
    @Override public void applyRotation(double angle, Axis axis) {}
}
