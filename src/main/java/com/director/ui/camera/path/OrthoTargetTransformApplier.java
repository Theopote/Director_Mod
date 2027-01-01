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
 * 将 Gizmo 平移应用到正交相机片段（整体移动含全部关键帧）或单个选中正交关键帧。
 */
final class OrthoTargetTransformApplier extends TransformApplier {

    private final CameraPathEditController controller;

    OrthoTargetTransformApplier(CameraPathEditController controller) {
        super(DirectorServices.get().selection());
        this.controller = controller;
    }

    @Override public void beginDragSession() { controller.beginGizmoUndoTransaction(); }
    @Override public void endDragSession() { controller.commitGizmoUndoTransaction(); }

    static Vec3d applyTranslation(OrthoPathClip clip, OrthoPathClip.OrthoKeyframe kf,
                                  Vec3d delta, Integer worldBottomY, Integer worldTopY) {
        if (clip == null || delta == null || delta.lengthSquared() < 1.0e-12) {
            return Vec3d.ZERO;
        }
        if (kf != null) {
            OrthoPathClip.OrthoKeyframe liveKf = clip.findKeyframeById(kf.getId());
            if (liveKf == null) {
                return Vec3d.ZERO;
            }
            Vec3d oldCenter = liveKf.getTargetCenter();
            Vec3d nextCenter = clampCenter(oldCenter.add(delta), worldBottomY, worldTopY);
            liveKf.setTargetCenter(nextCenter);
            return nextCenter.subtract(oldCenter);
        }

        // 整体平移：同时平移 clip.targetCenter 与全部 OrthoKeyframe，确保带关键帧的正交路径整体移动
        Vec3d oldBase = clip.getTargetCenter();
        Vec3d nextBase = clampCenter(oldBase.add(delta), worldBottomY, worldTopY);
        Vec3d applied = nextBase.subtract(oldBase);
        clip.setTargetCenter(nextBase);
        for (OrthoPathClip.OrthoKeyframe item : clip.getKeyframes()) {
            Vec3d nextKf = clampCenter(item.getTargetCenter().add(applied), worldBottomY, worldTopY);
            item.setTargetCenter(nextKf);
        }
        return applied;
    }

    private static Vec3d clampCenter(Vec3d raw, Integer worldBottomY, Integer worldTopY) {
        double clampedY = (worldBottomY != null && worldTopY != null)
                ? OrthoPathClip.clampTargetYForWorld(raw.y, worldBottomY, worldTopY)
                : OrthoPathClip.clampTargetY(raw.y);
        return OrthoPathClip.sanitizeTargetCenter(new Vec3d(raw.x, clampedY, raw.z));
    }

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

        MinecraftClient mc = MinecraftClient.getInstance();
        Integer bottomY = (mc != null && mc.world != null) ? mc.world.getBottomY() : null;
        Integer topY = (mc != null && mc.world != null) ? mc.world.getTopYInclusive() : null;
        Vec3d appliedDelta = applyTranslation(clip, kf, delta, bottomY, topY);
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
