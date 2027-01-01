package com.director.ui.camera.path;

import com.director.client.gizmo.GizmoManager;
import com.director.client.gizmo.logic.TransformApplier;
import com.director.core.DirectorServices;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/**
 * 将 Gizmo 平移应用到正交相机路径：
 * <ul>
 *   <li>选中单个关键帧的目标端（TARGET）：仅移动该关键帧的 targetCenter；</li>
 *   <li>选中单个关键帧的相机端（CAMERA）：保持该关键帧 targetCenter 不动，单独移动相机端（更新该关键帧 Yaw/Pitch）；</li>
 *   <li>选中静态正交片段（无关键帧）的相机端（CAMERA）：保持 targetCenter 不动，单独移动相机端（更新 Yaw/Pitch/Pullback）；</li>
 *   <li>选中整条路径线段（kf == null 且为 TARGET 或多关键帧路径线）：整体平移整条路径。</li>
 * </ul>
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
                                  CameraPathEditController.OrthoGizmoAnchor anchor,
                                  Vec3d delta, Integer worldBottomY, Integer worldTopY) {
        if (clip == null || delta == null || delta.lengthSquared() < 1.0e-12) {
            return Vec3d.ZERO;
        }
        if (kf != null) {
            OrthoPathClip.OrthoKeyframe liveKf = clip.findKeyframeById(kf.getId());
            if (liveKf == null) {
                return Vec3d.ZERO;
            }
            if (anchor == CameraPathEditController.OrthoGizmoAnchor.CAMERA) {
                Vec3d oldCam = clip.sampleState(liveKf.getTime()).cameraPosition();
                Vec3d desiredCam = oldCam.add(delta);
                Vec3d toTarget = liveKf.getTargetCenter().subtract(desiredCam);
                if (toTarget.lengthSquared() > 1.0e-4) {
                    float[] yp = CustomPathClip.directionToYawPitch(toTarget, liveKf.getYaw(), liveKf.getPitch());
                    liveKf.setYaw(yp[0]);
                    liveKf.setPitch(Math.clamp(yp[1], -89.9f, 89.9f));
                }
                Vec3d newCam = clip.sampleState(liveKf.getTime()).cameraPosition();
                return newCam.subtract(oldCam);
            }
            Vec3d oldCenter = liveKf.getTargetCenter();
            Vec3d nextCenter = clampCenter(oldCenter.add(delta), worldBottomY, worldTopY);
            liveKf.setTargetCenter(nextCenter);
            return nextCenter.subtract(oldCenter);
        }

        // 静态正交片段（无关键帧）且拖的是相机端锚点：固定 targetCenter，单独移动相机端（更新 Yaw/Pitch/Pullback）
        if (!clip.hasKeyframes() && anchor == CameraPathEditController.OrthoGizmoAnchor.CAMERA) {
            Vec3d oldCam = clip.sampleState(clip.getStartTime()).cameraPosition();
            Vec3d desiredCam = oldCam.add(delta);
            Vec3d toTarget = clip.getTargetCenter().subtract(desiredCam);
            double dist = toTarget.length();
            if (dist > 1.0e-3) {
                float[] yp = CustomPathClip.directionToYawPitch(toTarget, clip.getYaw(), clip.getPitch());
                clip.setYaw(yp[0]);
                clip.setPitch(Math.clamp(yp[1], -89.9f, 89.9f));
                clip.setPullbackDistance((float) Math.clamp(dist, 16.0, 4096.0));
            }
            Vec3d newCam = clip.sampleState(clip.getStartTime()).cameraPosition();
            return newCam.subtract(oldCam);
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
        CameraPathEditController.OrthoGizmoAnchor anchor = controller.getSelectedOrthoAnchor();

        MinecraftClient mc = MinecraftClient.getInstance();
        Integer bottomY = (mc != null && mc.world != null) ? mc.world.getBottomY() : null;
        Integer topY = (mc != null && mc.world != null) ? mc.world.getTopYInclusive() : null;
        Vec3d appliedDelta = applyTranslation(clip, kf, anchor, delta, bottomY, topY);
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
