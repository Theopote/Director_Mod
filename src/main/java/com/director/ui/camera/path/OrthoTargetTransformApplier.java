package com.director.ui.camera.path;

import com.director.client.gizmo.GizmoManager;
import com.director.client.gizmo.logic.TransformApplier;
import com.director.core.DirectorServices;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * 将 Gizmo 平移应用到正交相机片段或选中正交关键帧的观察目标中心（targetCenter）。
 */
final class OrthoTargetTransformApplier extends TransformApplier {

    private final CameraPathEditController controller;

    OrthoTargetTransformApplier(CameraPathEditController controller) {
        super(DirectorServices.get().selection());
        this.controller = controller;
    }

    @Override public void beginDragSession() { controller.beginGizmoUndoTransaction(); }
    @Override public void endDragSession() { controller.commitGizmoUndoTransaction(); }

    @Override
    public void applyMove(Vec3d delta) {
        if (controller.isActiveTrackLocked() || delta == null || delta.lengthSquared() < 1.0e-12) {
            return;
        }
        OrthoPathClip clip = controller.getSelectedOrthoClip();
        OrthoPathClip.OrthoKeyframe kf = controller.getSelectedOrthoKeyframe();
        if (clip == null) {
            return;
        }

        Vec3d oldCenter = kf != null ? kf.getTargetCenter() : clip.getTargetCenter();
        Vec3d rawNext = oldCenter.add(delta);
        MinecraftClient mc = MinecraftClient.getInstance();
        double clampedY = (mc != null && mc.world != null)
                ? OrthoPathClip.clampTargetYForWorld(rawNext.y, mc.world.getBottomY(), mc.world.getTopYInclusive())
                : OrthoPathClip.clampTargetY(rawNext.y);
        Vec3d nextCenter = OrthoPathClip.sanitizeTargetCenter(new Vec3d(rawNext.x, clampedY, rawNext.z));
        Vec3d appliedDelta = nextCenter.subtract(oldCenter);

        if (kf != null) {
            kf.setTargetCenter(nextCenter);
        } else {
            clip.setTargetCenter(nextCenter);
        }
        TimelineCameraController.getInstance().onKeyframeChanged();

        Box currentBox = GizmoManager.get().getTargetBox();
        Vec3d currentPivot = GizmoManager.get().getPivot();
        if (currentBox != null) {
            GizmoManager.get().setTargetBox(currentBox.offset(appliedDelta));
        }
        if (currentPivot != null) {
            GizmoManager.get().setPivot(currentPivot.add(appliedDelta));
        }
    }
}
