package com.director.timeline.model.camera;

import com.director.timeline.model.TimelineSelectable;
import org.joml.Vector3f;

import java.util.UUID;

/**
 * 摄像机关键帧
 * 
 * <p>表示时间线上的一个摄像机关键帧，包含摄像机的位置、旋转、FOV等信息。
 * 
 * <p>设计目标：
 * <ul>
 *   <li>支持摄像机动画路径</li>
 *   <li>可以在时间线上选择和编辑</li>
 *   <li>属性面板可以显示摄像机相关属性</li>
 * </ul>
 * 
 * @author Director Team
 * @version 1.0
 */
public class CameraKeyframe implements TimelineSelectable {
    public enum KeyType {
        STANDARD,   // 菱形
        CORNER,     // 三角形（转折）
        HOLD,       // 方形（停顿/保持）
        SMOOTH,     // 圆形（与 STANDARD 使用相同插值）
        MANUAL_BEZIER // 六边形（手动贝塞尔）
    }

    public enum SegmentPathType {
        DEFAULT,      // 自动选择 Catmull-Rom 或手动 Bezier
        LINEAR,
        CATMULL_ROM,
        BEZIER,
        STEP,
        HOLD          // 等价 STEP（保持）
    }

    public enum HandleMode {
        AUTO,      // 自动平滑
        FREE,      // 独立自由控制
        ALIGNED    // 进出柄对齐（方向一致，长度可同）
    }

    /**
     * 旋转插值类型：控制「旋转」曲线
     * 
     * - DEFAULT   : 跟随 SegmentPathType（Linear/Bezier/CatmullRom → 使用 Slerp；Step/Hold → Step）
     * - LINEAR    : 使用 Quaternion Slerp
     * - BEZIER    : 沿最短旋转弧进行三次贝塞尔缓入缓出
     * - CATMULL_ROM: 使用相邻关键帧的四元数 Squad
     * - STEP      : 旋转不插值（保持上一帧）
     */
    public enum RotationInterpolation {
        DEFAULT,
        LINEAR,
        BEZIER,
        CATMULL_ROM,
        STEP
    }

    /**
     * Phase 2.9-C.2: 独立的时间缓动曲线（仅控制“何时到达”，不改变空间路径几何形状）。
     * 属于区间的起始关键帧 k0，默认 LINEAR 保持旧工程行为不变。
     */
    public enum TimeEasing {
        LINEAR,
        EASE_IN,
        EASE_OUT,
        EASE_IN_OUT;

        public float apply(float t) {
            if (!Float.isFinite(t)) return 0f;
            float u = Math.max(0f, Math.min(1f, t));
            return switch (this) {
                case LINEAR -> u;
                case EASE_IN -> u * u;
                case EASE_OUT -> 1f - (1f - u) * (1f - u);
                case EASE_IN_OUT -> u * u * (3f - 2f * u);
            };
        }
    }

    private final UUID id;
    private String name;
    private float time;
    private Vector3f position;
    private Vector3f rotation; // 俯仰(x=Pitch)、偏航(y=Yaw)、翻滚(z=Roll)（度）
    private float fov;
    private float nearPlane;
    private float farPlane;
    private KeyType keyType = KeyType.STANDARD;
    private SegmentPathType segmentType = SegmentPathType.DEFAULT;
    private RotationInterpolation rotationInterpolation = RotationInterpolation.DEFAULT;
    private TimeEasing timeEasing = TimeEasing.LINEAR;
    private Vector3f bezierInHandle = new Vector3f(0, 0, 0);
    private Vector3f bezierOutHandle = new Vector3f(0, 0, 0);
    private HandleMode handleMode = HandleMode.AUTO;
    
    // 摄像机特效
    private boolean depthOfFieldEnabled;
    private float focusDistance;
    private float aperture;
    
    public CameraKeyframe(String name, float time) {
        this(UUID.randomUUID(), name, time);
    }

    /** Persistence / restore entry — keeps a stable identity across save/load. */
    public CameraKeyframe(UUID id, String name, float time) {
        this.id = id != null ? id : UUID.randomUUID();
        this.name = name;
        this.time = time;
        this.position = new Vector3f(0, 0, 0);
        this.rotation = new Vector3f(0, 0, 0);
        this.fov = 70.0f;
        this.nearPlane = 0.1f;
        this.farPlane = 1000.0f;
        this.depthOfFieldEnabled = false;
        this.focusDistance = 10.0f;
        this.aperture = 2.8f;
    }
    
    @Override
    public UUID getId() {
        return id;
    }
    
    @Override
    public String getName() {
        return name;
    }
    
    public void setName(String name) {
        this.name = name;
    }
    
    @Override
    public float getStartTime() {
        return time;
    }
    
    @Override
    public float getEndTime() {
        return time; // 关键帧是瞬时点，开始和结束时间相同
    }
    
    @Override
    public String getType() {
        return "CameraKeyframe";
    }
    
    // Getters and Setters
    public float getTime() { return time; }
    public void setTime(float time) {
        if (Float.isFinite(time)) {
            this.time = Math.max(0f, time);
        }
    }
    
    public Vector3f getPosition() { return position; }
    public void setPosition(Vector3f position) {
        this.position = position != null ? new Vector3f(position) : new Vector3f(0, 0, 0);
    }
    
    public Vector3f getRotation() { return rotation; }
    public void setRotation(Vector3f rotation) {
        this.rotation = rotation != null ? new Vector3f(rotation) : new Vector3f(0, 0, 0);
    }
    
    public float getFov() { return fov; }
    public void setFov(float fov) {
        if (Float.isFinite(fov)) {
            this.fov = Math.clamp(fov, 5.0f, 170.0f);
        }
    }
    
    public float getNearPlane() { return nearPlane; }
    public void setNearPlane(float nearPlane) {
        if (Float.isFinite(nearPlane)) {
            this.nearPlane = Math.max(0.001f, nearPlane);
        }
    }
    
    public float getFarPlane() { return farPlane; }
    public void setFarPlane(float farPlane) {
        if (Float.isFinite(farPlane)) {
            this.farPlane = Math.max(0.1f, farPlane);
        }
    }

    public KeyType getKeyType() {
        return keyType;
    }

    public void setKeyType(KeyType keyType) {
        this.keyType = keyType == null ? KeyType.STANDARD : keyType;
    }

    public SegmentPathType getSegmentType() {
        return segmentType;
    }

    public void setSegmentType(SegmentPathType segmentType) {
        this.segmentType = segmentType == null ? SegmentPathType.DEFAULT : segmentType;
    }

    // === v2.0 兼容别名 ===
    public SegmentPathType getSegmentPathType() {
        return getSegmentType();
    }

    public void setSegmentPathType(SegmentPathType segmentPathType) {
        setSegmentType(segmentPathType);
    }

    public RotationInterpolation getRotationInterpolation() {
        return rotationInterpolation;
    }

    public void setRotationInterpolation(RotationInterpolation rotationInterpolation) {
        this.rotationInterpolation = rotationInterpolation == null ? RotationInterpolation.DEFAULT : rotationInterpolation;
    }

    public Vector3f getBezierIn() {
        return bezierInHandle;
    }

    public Vector3f getBezierOut() {
        return bezierOutHandle;
    }

    public Vector3f getBezierInHandle() {
        return bezierInHandle;
    }

    public Vector3f getBezierOutHandle() {
        return bezierOutHandle;
    }

    public void setBezierIn(Vector3f v) {
        if (v != null) {
            this.bezierInHandle = new Vector3f(v);
        }
    }

    public void setBezierOut(Vector3f v) {
        if (v != null) {
            this.bezierOutHandle = new Vector3f(v);
        }
    }

    public void setBezierInHandle(Vector3f v) {
        setBezierIn(v);
    }

    public void setBezierOutHandle(Vector3f v) {
        setBezierOut(v);
    }

    public HandleMode getHandleMode() {
        return handleMode;
    }

    public void setHandleMode(HandleMode mode) {
        this.handleMode = mode == null ? HandleMode.AUTO : mode;
    }

    // === v2.0 辅助判断 ===
    public boolean isManualBezier() {
        return keyType == KeyType.MANUAL_BEZIER || segmentType == SegmentPathType.BEZIER;
    }

    public boolean hasControlHandles() {
        return bezierInHandle.lengthSquared() > 1e-6f || bezierOutHandle.lengthSquared() > 1e-6f;
    }
    
    public TimeEasing getTimeEasing() {
        return timeEasing != null ? timeEasing : TimeEasing.LINEAR;
    }

    public void setTimeEasing(TimeEasing timeEasing) {
        this.timeEasing = timeEasing != null ? timeEasing : TimeEasing.LINEAR;
    }

    public boolean isDepthOfFieldEnabled() { return depthOfFieldEnabled; }
    public void setDepthOfFieldEnabled(boolean enabled) { this.depthOfFieldEnabled = enabled; }
    
    public float getFocusDistance() { return focusDistance; }
    public void setFocusDistance(float distance) {
        if (Float.isFinite(distance)) {
            this.focusDistance = Math.max(0f, distance);
        }
    }
    
    public float getAperture() { return aperture; }
    public void setAperture(float aperture) {
        if (Float.isFinite(aperture)) {
            this.aperture = Math.clamp(aperture, 0.01f, 64.0f);
        }
    }

    /**
     * Copies optical parameters (FOV, clipping planes, and DoF) from a runtime
     * {@link com.director.timeline.playback.camera.CameraSample} into this persistent keyframe,
     * ensuring synthetic fade-in/fade-out temporary apertures ({@code aperture / smooth}) never
     * leak outside the authored f-stop range {@code [1.4, 22.0]} into saved keyframes.
     */
    public void copyOpticalFrom(com.director.timeline.playback.camera.CameraSample sample) {
        if (sample == null) return;
        setFov(Float.isFinite(sample.fov()) ? sample.fov() : 70f);
        setNearPlane(sample.nearPlane());
        setFarPlane(sample.farPlane());
        setFocusDistance(sample.focusDistance());
        // Apertures >= 240 produce radius <= 0.05 in camera_dof.fsh (visually sharp / effectively OFF).
        if (!sample.depthOfFieldEnabled() || !Float.isFinite(sample.aperture()) || sample.aperture() >= 240.0f) {
            setDepthOfFieldEnabled(false);
        } else {
            setDepthOfFieldEnabled(true);
            setAperture(Math.clamp(sample.aperture(), 1.4f, 22.0f));
        }
    }
    /** Copies all mutable fields from another snapshot (used for Undo/Redo). */
    public void copyFrom(CameraKeyframe other) {
        if (other == null) return;
        this.name = other.name;
        this.time = other.time;
        this.position = new Vector3f(other.position);
        this.rotation = new Vector3f(other.rotation);
        this.fov = other.fov;
        this.nearPlane = other.nearPlane;
        this.farPlane = other.farPlane;
        this.keyType = other.keyType;
        this.segmentType = other.segmentType;
        this.rotationInterpolation = other.rotationInterpolation;
        this.timeEasing = other.timeEasing != null ? other.timeEasing : TimeEasing.LINEAR;
        this.bezierInHandle = new Vector3f(other.bezierInHandle);
        this.bezierOutHandle = new Vector3f(other.bezierOutHandle);
        this.handleMode = other.handleMode;
        this.depthOfFieldEnabled = other.depthOfFieldEnabled;
        this.focusDistance = other.focusDistance;
        this.aperture = other.aperture;
    }
    /** Detached authoring snapshot used by non-playback queries. */
    public CameraKeyframe copy() {
        CameraKeyframe copy=new CameraKeyframe(getName(),getTime());
        copy.setPosition(new org.joml.Vector3f(getPosition()));copy.setRotation(new org.joml.Vector3f(getRotation()));
        copy.setFov(getFov());copy.setNearPlane(getNearPlane());copy.setFarPlane(getFarPlane());
        copy.setKeyType(getKeyType());copy.setSegmentPathType(getSegmentPathType());copy.setRotationInterpolation(getRotationInterpolation());
        copy.setTimeEasing(getTimeEasing());
        copy.setBezierInHandle(getBezierInHandle());copy.setBezierOutHandle(getBezierOutHandle());copy.setHandleMode(getHandleMode());
        copy.setDepthOfFieldEnabled(isDepthOfFieldEnabled());copy.setFocusDistance(getFocusDistance());copy.setAperture(getAperture());
        return copy;
    }
}

