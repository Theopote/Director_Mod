package com.director.timeline.playback.camera;

import com.director.timeline.model.camera.CameraProjectionMode;
import net.minecraft.util.math.Vec3d;

/**
 * 摄像机状态快照（位置/旋转/FOV/DOF/正交投影等）。
 * 
 * <p>⭐ 单一摄像机系统：用于存储游戏摄像机的状态快照。
 * <p>v2.0: 扩展了 DOF/光圈等参数，方便后期渲染或导出。
 * <p>v3.0: 扩展了 {@link CameraProjectionMode} 与 {@code orthoHalfHeight} 支持正交投影相机。
 */
public record CameraSample(
    Vec3d position,
    float yaw,
    float pitch,
    float roll,
    float fov,
    float nearPlane,
    float farPlane,
    boolean depthOfFieldEnabled,
    float focusDistance,
    float aperture,
    CameraProjectionMode projectionMode,
    float orthoHalfHeight
) {
    /** 向后兼容的 10 参数透视构造器。 */
    public CameraSample(
        Vec3d position,
        float yaw,
        float pitch,
        float roll,
        float fov,
        float nearPlane,
        float farPlane,
        boolean depthOfFieldEnabled,
        float focusDistance,
        float aperture
    ) {
        this(position, yaw, pitch, roll, fov, nearPlane, farPlane,
                depthOfFieldEnabled, focusDistance, aperture,
                CameraProjectionMode.PERSPECTIVE, 0.0f);
    }

    public CameraSample {
        if (projectionMode == null) {
            projectionMode = CameraProjectionMode.PERSPECTIVE;
        }
    }

    /** Phase 2.13-B.1: 派生新位姿（位置与旋转），完整保留 FOV、裁切面、景深与投影模式/正交尺寸等全部扩展字段。 */
    public CameraSample withPose(Vec3d newPosition, float newYaw, float newPitch, float newRoll) {
        return new CameraSample(
                newPosition, newYaw, newPitch, newRoll,
                fov, nearPlane, farPlane,
                depthOfFieldEnabled, focusDistance, aperture,
                projectionMode, orthoHalfHeight);
    }

    /** Phase 2.13-B.1: 派生新旋转，完整保留位置、FOV、裁切面、景深与投影模式/正交尺寸等全部扩展字段。 */
    public CameraSample withRotation(float newYaw, float newPitch, float newRoll) {
        return withPose(position, newYaw, newPitch, newRoll);
    }

    public boolean isTrueOrthographic() {
        return projectionMode == CameraProjectionMode.TRUE_ORTHO;
    }

    public boolean hasValidOrthographic() {
        return isTrueOrthographic() && hasValidClippingPlanes()
                && Float.isFinite(orthoHalfHeight) && orthoHalfHeight > 0.0f;
    }

    public boolean hasValidClippingPlanes() {
        return Float.isFinite(nearPlane) && Float.isFinite(farPlane) && nearPlane > 0f && farPlane > nearPlane;
    }

    public boolean hasValidDepthOfField() {
        // 真正交模式下深度非线性还原公式不适用，自动跳过内置景深
        if (isTrueOrthographic()) {
            return false;
        }
        return depthOfFieldEnabled && hasValidClippingPlanes()
                && Float.isFinite(focusDistance) && focusDistance >= 0f
                && Float.isFinite(aperture) && aperture > 0f;
    }

    public static final CameraSample EMPTY = new CameraSample(
        Vec3d.ZERO,
        0.0f,
        0.0f,
        0.0f,
        70.0f,
        0.1f,
        1_000.0f,
        false,
        10.0f,
        2.8f,
        CameraProjectionMode.PERSPECTIVE,
        0.0f
    );
}
