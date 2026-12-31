package com.director.timeline.model.camera.path;

import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraPathManager;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 用户自定义摄像机路径片段。
 *
 * <p>原先直接挂在摄像机轨道上的 CameraKeyframe 现在由这个片段持有。
 */
public class CustomPathClip extends CameraPathClip {

    /**
     * Phase 2.9-C.2: 路径运动速度模式。
     * - ORIGINAL：原始曲线参数采样（默认，100% 兼容旧工程）
     * - UNIFORM_ARC_LENGTH：区间内近似等弧长采样（消除非线性曲线内部的速度起伏）
     */
    public enum SpeedMode {
        ORIGINAL,
        UNIFORM_ARC_LENGTH
    }

    /**
     * Phase 2.9-C.3: 统一自定义摄像机朝向模式。
     * - KEYFRAMED：使用关键帧旋转插值（默认，完全兼容旧工程）
     * - ALONG_PATH：沿空间路径前向切线朝向（支持可选前视时间）
     * - LOOK_AT_POSITION：始终观察固定世界坐标
     * - LOOK_AT_ACTOR：始终观察指定演员/演员组在当前时间轴上的采样位置（不改变摄像机路径）
     */
    public enum OrientationMode {
        KEYFRAMED,
        ALONG_PATH,
        LOOK_AT_POSITION,
        LOOK_AT_ACTOR
    }

    /**
     * Phase 2.9-C.3: 地平线与横滚控制模式。
     * - KEYFRAMED_ROLL：使用关键帧 Roll 插值（默认）
     * - LEVEL_HORIZON：保持世界地平线水平（roll = 0，不破坏原始关键帧 Roll 数据）
     */
    public enum HorizonMode {
        KEYFRAMED_ROLL,
        LEVEL_HORIZON
    }

    private final List<CameraKeyframe> keyframes = new ArrayList<>();
    private final TimelineCameraPathManager pathManager = new TimelineCameraPathManager();
    private SpeedMode speedMode = SpeedMode.ORIGINAL;
    private OrientationMode orientationMode = OrientationMode.KEYFRAMED;
    private HorizonMode horizonMode = HorizonMode.KEYFRAMED_ROLL;
    private float pathLookAheadSeconds = 0.0f;
    private Vec3d lookAtPosition = null;
    private float lookAtTargetHeightOffset = 0.0f;
    private boolean dirty = true;

    public CustomPathClip(String name, float startTime, float endTime) {
        super(name, startTime, endTime);
    }

    @Override
    public CameraPathType getPathType() {
        return CameraPathType.CUSTOM;
    }

    public List<CameraKeyframe> getKeyframes() {
        return Collections.unmodifiableList(keyframes);
    }

    public boolean hasKeyframes() {
        return !keyframes.isEmpty();
    }

    public boolean containsKeyframe(CameraKeyframe keyframe) {
        if (keyframe == null) {
            return false;
        }
        return keyframes.stream().anyMatch(k -> k != null && keyframe.getId().equals(k.getId()));
    }

    public void addKeyframe(CameraKeyframe keyframe) {
        if (keyframe == null || !Float.isFinite(keyframe.getTime())) {
            return;
        }
        keyframes.removeIf(k -> k != null && keyframe.getId().equals(k.getId()));
        keyframes.add(keyframe);
        sortAndMarkDirty();
    }

    public boolean removeKeyframe(UUID keyframeId) {
        if (keyframeId == null) {
            return false;
        }
        boolean removed = keyframes.removeIf(k -> k != null && keyframeId.equals(k.getId()));
        if (removed) {
            sortAndMarkDirty();
        }
        return removed;
    }

    public CameraKeyframe findKeyframe(UUID keyframeId) {
        if (keyframeId == null) {
            return null;
        }
        for (CameraKeyframe keyframe : keyframes) {
            if (keyframe != null && keyframeId.equals(keyframe.getId())) {
                return keyframe;
            }
        }
        return null;
    }

    public void onKeyframeChanged() {
        sortAndMarkDirty();
    }

    public SpeedMode getSpeedMode() {
        return speedMode != null ? speedMode : SpeedMode.ORIGINAL;
    }

    public void setSpeedMode(SpeedMode speedMode) {
        SpeedMode resolved = speedMode != null ? speedMode : SpeedMode.ORIGINAL;
        if (this.speedMode == resolved) return;
        this.speedMode = resolved;
        pathManager.setUniformArcLength(resolved == SpeedMode.UNIFORM_ARC_LENGTH);
    }

    public OrientationMode getOrientationMode() {
        return orientationMode != null ? orientationMode : OrientationMode.KEYFRAMED;
    }

    public void setOrientationMode(OrientationMode mode) {
        this.orientationMode = mode != null ? mode : OrientationMode.KEYFRAMED;
    }

    public HorizonMode getHorizonMode() {
        return horizonMode != null ? horizonMode : HorizonMode.KEYFRAMED_ROLL;
    }

    public void setHorizonMode(HorizonMode mode) {
        this.horizonMode = mode != null ? mode : HorizonMode.KEYFRAMED_ROLL;
    }

    public float getPathLookAheadSeconds() {
        return Float.isFinite(pathLookAheadSeconds) ? Math.max(0f, Math.min(5f, pathLookAheadSeconds)) : 0f;
    }

    public void setPathLookAheadSeconds(float seconds) {
        this.pathLookAheadSeconds = Float.isFinite(seconds) ? Math.max(0f, Math.min(5f, seconds)) : 0f;
    }

    public Vec3d getLookAtPosition() {
        return lookAtPosition;
    }

    public void setLookAtPosition(Vec3d pos) {
        if (pos == null || !Double.isFinite(pos.x) || !Double.isFinite(pos.y) || !Double.isFinite(pos.z)) {
            this.lookAtPosition = null;
        } else {
            this.lookAtPosition = pos;
        }
    }

    public float getLookAtTargetHeightOffset() {
        return Float.isFinite(lookAtTargetHeightOffset) ? Math.max(-5f, Math.min(10f, lookAtTargetHeightOffset)) : 0f;
    }

    public void setLookAtTargetHeightOffset(float offset) {
        this.lookAtTargetHeightOffset = Float.isFinite(offset) ? Math.max(-5f, Math.min(10f, offset)) : 0f;
    }

    /**
     * Phase 2.9-C.3: 将观察方向安全转换为 (yaw, pitch)，处理退化向量与接近 ±90° 垂直观察。
     * 不依赖上一帧旋转状态，确保正放/倒放/随机跳转/导出完全一致。
     */
    public static float[] directionToYawPitch(Vec3d direction, float fallbackYaw, float fallbackPitch) {
        float safeFallbackYaw = Float.isFinite(fallbackYaw) ? fallbackYaw : 0f;
        float safeFallbackPitch = Float.isFinite(fallbackPitch) ? Math.clamp(fallbackPitch, -89.5f, 89.5f) : 0f;
        if (direction == null || !Double.isFinite(direction.x) || !Double.isFinite(direction.y) || !Double.isFinite(direction.z)) {
            return new float[]{safeFallbackYaw, safeFallbackPitch};
        }
        double lenSq = direction.lengthSquared();
        if (!Double.isFinite(lenSq) || lenSq < 1e-10) {
            return new float[]{safeFallbackYaw, safeFallbackPitch};
        }
        double horizontal = Math.hypot(direction.x, direction.z);
        if (horizontal < 1e-5) {
            // 垂直向上/向下观察：俯仰角安全钳制至 ±89.5°，航向使用确定性回退角避免奇点翻转
            float pitch = Math.copySign(89.5f, (float) -direction.y);
            return new float[]{safeFallbackYaw, pitch};
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
        float pitch = Math.clamp((float) Math.toDegrees(Math.atan2(-direction.y, horizontal)), -89.5f, 89.5f);
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return new float[]{safeFallbackYaw, safeFallbackPitch};
        }
        return new float[]{yaw, pitch};
    }

    public float measureSegmentArcLength(int segmentIndex, CameraKeyframe.SegmentPathType defaultInterpolation) {
        rebuildIfDirty();
        pathManager.setDefaultInterpolation(defaultInterpolation != null
                ? defaultInterpolation : CameraKeyframe.SegmentPathType.CATMULL_ROM);
        return pathManager.measureSegmentArcLength(segmentIndex);
    }

    /** Test/diagnostics helper: number of arc-length LUT builds performed by this clip's path manager. */
    public int getArcLengthBuildCount() {
        return pathManager.getArcLengthBuildCount();
    }

    public CameraSample sampleCamera(float timeSeconds) {
        return sampleCamera(timeSeconds, CameraKeyframe.SegmentPathType.CATMULL_ROM, null);
    }

    public CameraSample sampleCamera(float timeSeconds, CameraKeyframe.SegmentPathType interpolation) {
        return sampleCamera(timeSeconds, interpolation, null);
    }

    public CameraSample sampleCamera(float timeSeconds, CameraKeyframe.SegmentPathType interpolation,
                                     Vec3d dynamicActorTarget) {
        rebuildIfDirty();
        pathManager.setDefaultInterpolation(interpolation);
        pathManager.setUniformArcLength(getSpeedMode() == SpeedMode.UNIFORM_ARC_LENGTH);
        CameraSample base = pathManager.sample(timeSeconds).orElse(null);
        if (base == null) {
            return null;
        }
        return applyOrientationAndHorizon(pathManager, base, timeSeconds, dynamicActorTarget);
    }

    /**
     * Phase 2.9-C.3: 无副作用的离线/快照采样入口（用于成片预览与视频导出，不污染实时缓存）。
     */
    public CameraSample sampleCameraDetached(float timeSeconds, CameraKeyframe.SegmentPathType interpolation,
                                             Vec3d dynamicActorTarget) {
        if (keyframes.isEmpty()) {
            return null;
        }
        TimelineCameraPathManager detached = new TimelineCameraPathManager();
        detached.setDefaultInterpolation(interpolation);
        detached.setUniformArcLength(getSpeedMode() == SpeedMode.UNIFORM_ARC_LENGTH);
        detached.setKeyframes(keyframes.stream().map(CustomPathClip::copyKeyframe).toList());
        CameraSample base = detached.sample(timeSeconds).orElse(null);
        if (base == null) {
            return null;
        }
        return applyOrientationAndHorizon(detached, base, timeSeconds, dynamicActorTarget);
    }

    private CameraSample applyOrientationAndHorizon(TimelineCameraPathManager mgr, CameraSample base,
                                                    float timeSeconds, Vec3d dynamicActorTarget) {
        float yaw = base.yaw();
        float pitch = base.pitch();
        float roll = getHorizonMode() == HorizonMode.LEVEL_HORIZON ? 0f : base.roll();

        OrientationMode mode = getOrientationMode();
        if (mode == OrientationMode.ALONG_PATH) {
            Vec3d tangent = mgr.samplePathTangent(timeSeconds, getPathLookAheadSeconds());
            float[] yp = directionToYawPitch(tangent, yaw, pitch);
            yaw = yp[0];
            pitch = yp[1];
        } else if (mode == OrientationMode.LOOK_AT_POSITION) {
            Vec3d target = getLookAtPosition();
            if (target != null) {
                Vec3d dir = target.subtract(base.position());
                float[] yp = directionToYawPitch(dir, yaw, pitch);
                yaw = yp[0];
                pitch = yp[1];
            }
        } else if (mode == OrientationMode.LOOK_AT_ACTOR) {
            if (dynamicActorTarget != null && Double.isFinite(dynamicActorTarget.lengthSquared())) {
                float yOff = getLookAtTargetHeightOffset();
                Vec3d target = Math.abs(yOff) > 1e-5f
                        ? new Vec3d(dynamicActorTarget.x, dynamicActorTarget.y + yOff, dynamicActorTarget.z)
                        : dynamicActorTarget;
                Vec3d dir = target.subtract(base.position());
                float[] yp = directionToYawPitch(dir, yaw, pitch);
                yaw = yp[0];
                pitch = yp[1];
            }
        } else if (mode == OrientationMode.KEYFRAMED && hasLookAtTarget()
                && dynamicActorTarget != null && Double.isFinite(dynamicActorTarget.lengthSquared())) {
            // 兼容旧工程：仅绑定了 lookAtActorId 但未显式设置 orientationMode
            Vec3d dir = dynamicActorTarget.subtract(base.position());
            float[] yp = directionToYawPitch(dir, yaw, pitch);
            yaw = yp[0];
            pitch = yp[1];
        }

        if (yaw == base.yaw() && pitch == base.pitch() && roll == base.roll()) {
            return base;
        }
        return new CameraSample(base.position(), yaw, pitch, roll, base.fov(),
                base.nearPlane(), base.farPlane(),
                base.depthOfFieldEnabled(), base.focusDistance(), base.aperture());
    }

    @Override
    public void offsetTime(float deltaSeconds) {
        if (!Float.isFinite(deltaSeconds) || Math.abs(deltaSeconds) < 1e-6f) {
            return;
        }
        super.offsetTime(deltaSeconds);
        offsetKeyframes(deltaSeconds);
    }

    public void offsetKeyframes(float deltaSeconds) {
        if (!Float.isFinite(deltaSeconds) || Math.abs(deltaSeconds) < 1e-6f) {
            return;
        }
        for (CameraKeyframe keyframe : keyframes) {
            if (keyframe != null) {
                keyframe.setTime(keyframe.getTime() + deltaSeconds);
            }
        }
        sortAndMarkDirty();
    }

    public void remapKeyframes(float oldStart, float oldEnd, float newStart, float newEnd) {
        float oldDuration = oldEnd - oldStart;
        float newDuration = newEnd - newStart;
        for (CameraKeyframe keyframe : keyframes) {
            if (keyframe == null) {
                continue;
            }
            float normalized = oldDuration > 0.0001f
                    ? (keyframe.getTime() - oldStart) / oldDuration
                    : 0f;
            normalized = Math.max(0f, Math.min(1f, normalized));
            keyframe.setTime(newStart + normalized * Math.max(0f, newDuration));
        }
        sortAndMarkDirty();
    }

    @Override
    public CameraPathSample sample(float timeSeconds) {
        CameraSample sample = sampleCamera(timeSeconds);
        if (sample == null) {
            return null;
        }

        Vec3d position = sample.position();
        double yawRad = Math.toRadians(sample.yaw());
        double pitchRad = Math.toRadians(sample.pitch());
        Vec3d forward = new Vec3d(
                -Math.sin(yawRad) * Math.cos(pitchRad),
                -Math.sin(pitchRad),
                Math.cos(yawRad) * Math.cos(pitchRad)
        );
        return new CameraPathSample(position, position.add(forward));
    }

    @Override
    public CameraPathClip copy() {
        CustomPathClip copy = new CustomPathClip(getName() + " (Copy)", getStartTime(), getEndTime());
        for (CameraKeyframe keyframe : keyframes) {
            copy.addKeyframe(copyKeyframe(keyframe));
        }
        copy.setEnabled(isEnabled());
        copy.setSpeedMode(getSpeedMode());
        copy.setOrientationMode(getOrientationMode());
        copy.setHorizonMode(getHorizonMode());
        copy.setPathLookAheadSeconds(getPathLookAheadSeconds());
        copy.setLookAtPosition(getLookAtPosition());
        copy.setLookAtTargetHeightOffset(getLookAtTargetHeightOffset());
        copy.setLookAtActorId(getLookAtActorId());
        if (getLookAtGroupId() != null) copy.setLookAtGroupId(getLookAtGroupId());
        copy.setFollowActorMovement(isFollowActorMovement());
        copy.setFovOverride(getFovOverride());
        copyProjectionTo(copy);
        return copy;
    }

    private void sortAndMarkDirty() {
        keyframes.sort(Comparator.comparing(CameraKeyframe::getTime));
        dirty = true;
    }

    private void rebuildIfDirty() {
        if (!dirty) {
            return;
        }
        pathManager.setKeyframes(keyframes);
        dirty = false;
    }

    private static CameraKeyframe copyKeyframe(CameraKeyframe source) {
        CameraKeyframe copy = new CameraKeyframe(source.getName(), source.getTime());
        copy.setPosition(new org.joml.Vector3f(source.getPosition()));
        copy.setRotation(new org.joml.Vector3f(source.getRotation()));
        copy.setFov(source.getFov());
        copy.setNearPlane(source.getNearPlane());
        copy.setFarPlane(source.getFarPlane());
        copy.setKeyType(source.getKeyType());
        copy.setSegmentPathType(source.getSegmentPathType());
        copy.setRotationInterpolation(source.getRotationInterpolation());
        copy.setTimeEasing(source.getTimeEasing());
        copy.setBezierInHandle(source.getBezierInHandle());
        copy.setBezierOutHandle(source.getBezierOutHandle());
        copy.setHandleMode(source.getHandleMode());
        copy.setDepthOfFieldEnabled(source.isDepthOfFieldEnabled());
        copy.setFocusDistance(source.getFocusDistance());
        copy.setAperture(source.getAperture());
        return copy;
    }
}
