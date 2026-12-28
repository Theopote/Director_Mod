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

    private final List<CameraKeyframe> keyframes = new ArrayList<>();
    private final TimelineCameraPathManager pathManager = new TimelineCameraPathManager();
    private SpeedMode speedMode = SpeedMode.ORIGINAL;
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

    public float measureSegmentArcLength(int segmentIndex, CameraKeyframe.SegmentPathType defaultInterpolation) {
        rebuildIfDirty();
        pathManager.setDefaultInterpolation(defaultInterpolation != null
                ? defaultInterpolation : CameraKeyframe.SegmentPathType.CATMULL_ROM);
        return pathManager.measureSegmentArcLength(segmentIndex);
    }

    public CameraSample sampleCamera(float timeSeconds) {
        return sampleCamera(timeSeconds, CameraKeyframe.SegmentPathType.CATMULL_ROM);
    }

    public CameraSample sampleCamera(float timeSeconds, CameraKeyframe.SegmentPathType interpolation) {
        rebuildIfDirty();
        pathManager.setDefaultInterpolation(interpolation);
        pathManager.setUniformArcLength(getSpeedMode() == SpeedMode.UNIFORM_ARC_LENGTH);
        return pathManager.sample(timeSeconds).orElse(null);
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
        copy.setLookAtActorId(getLookAtActorId());
        if (getLookAtGroupId() != null) copy.setLookAtGroupId(getLookAtGroupId());
        copy.setFollowActorMovement(isFollowActorMovement());
        copy.setFovOverride(getFovOverride());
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
