package com.director.timeline.model.entity;

import com.director.timeline.model.TimelineInterpolation;
import org.joml.Vector3f;

/**
 * EntityTransformClip v1.0
 *
 * <p>Transform：位移/旋转/缩放片段。
 *
 * <p>你后面一定会要"路径"，所以这里我先给两层：
 * <ul>
 *   <li>v1：from/to + 插值</li>
 *   <li>v2：可扩展 pathId（复用 CameraPath）</li>
 * </ul>
 *
 * <p>特点：
 * <ul>
 *   <li>不依赖 Minecraft AI（可控、可复现）</li>
 *   <li>支持路径插值（Linear, Bezier, CatmullRom）</li>
 *   <li>可复用 Camera Path 系统</li>
 * </ul>
 *
 * @author Director Team
 * @version 1.0
 */
public class EntityTransformClip extends EntityClip {

    /** Frozen authoring values let batch edits detect manual repositioning after a save. */
    public record CrowdPosition(float x,float y,float z,float yaw,float pitch,float roll,
                                float sx,float sy,float sz,java.util.List<CrowdKey> keys) {
        public CrowdPosition { keys=keys==null?java.util.List.of():java.util.List.copyOf(keys); }
    }
    public record CrowdKey(float time,float x,float y,float z,float yaw,float pitch,float roll,
                           int channels,TimelineInterpolation interpolation,EntityClipKeyframe.SegmentMotionMode mode) {
        static CrowdKey of(EntityClipKeyframe key) {
            var p=key.getPosition();
            var r=key.getRotation();
            return new CrowdKey(key.getTime(),p.x,p.y,p.z,r.x,r.y,r.z,key.getChannels(),
                    key.getInterpolation(),key.getSegmentMotionMode());
        }
    }
    public record EnsemblePosition(com.director.actor.animation.pack.EnsembleTemplate.Formation formation,
                                   float heading,float start,float end,CrowdPosition original) {}
    private EnsemblePosition ensemblePosition;
    public EnsemblePosition getEnsemblePosition() { return ensemblePosition; }
    public void setEnsemblePosition(EnsemblePosition position) { ensemblePosition=position; samplingChanged(); }

    private CrowdPosition crowdPosition;
    public CrowdPosition getCrowdPosition() { return crowdPosition; }
    public void setCrowdPosition(CrowdPosition position) { crowdPosition=position; }
    public CrowdPosition currentPosition() {
        return new CrowdPosition(fromPos.x,fromPos.y,fromPos.z,fromRot.x,fromRot.y,fromRot.z,
                fromScale.x,fromScale.y,fromScale.z,getKeyframes().stream().map(CrowdKey::of).toList());
    }

    private TimelineInterpolation interpolation = TimelineInterpolation.SMOOTH;

    private final Vector3f fromPos = new Vector3f();
    private final Vector3f toPos = new Vector3f();

    private final Vector3f fromRot = new Vector3f(); // yaw,pitch,roll
    private final Vector3f toRot = new Vector3f();

    private final Vector3f fromScale = new Vector3f(1, 1, 1);
    private final Vector3f toScale = new Vector3f(1, 1, 1);

    /** 预留：复用相机路径/实体路径 */
    private String pathId = null;
    private boolean followPath = false;

    /**
     * 构造函数
     *
     * @param name 片段名称
     * @param startTime 开始时间（秒）
     * @param endTime 结束时间（秒）
     */
    public EntityTransformClip(String name, float startTime, float endTime) {
        this(java.util.UUID.randomUUID(), name, startTime, endTime);
    }

    public EntityTransformClip(java.util.UUID id, String name, float startTime, float endTime) {
        super(id, name, startTime, endTime);
    }

    @Override
    public EntityClipType getClipType() {
        return EntityClipType.TRANSFORM;
    }

    // ========== Getters and Setters ==========

    public TimelineInterpolation getInterpolation() {
        return interpolation;
    }

    public void setInterpolation(TimelineInterpolation interpolation) {
        this.interpolation = interpolation != null ? interpolation : TimelineInterpolation.SMOOTH;
        samplingChanged();
    }

    public Vector3f getFromPos() {
        return new Vector3f(fromPos);
    }

    public Vector3f getToPos() {
        return new Vector3f(toPos);
    }

    public void setFromPos(float x, float y, float z) {
        fromPos.set(x, y, z);
        samplingChanged();
    }

    public void setToPos(float x, float y, float z) {
        toPos.set(x, y, z);
        samplingChanged();
    }

    public Vector3f getFromRot() {
        return new Vector3f(fromRot);
    }

    public Vector3f getToRot() {
        return new Vector3f(toRot);
    }

    public void setFromRot(float yaw, float pitch, float roll) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(roll)) return;
        fromRot.set(yaw, pitch, roll);
        samplingChanged();
    }

    public void setToRot(float yaw, float pitch, float roll) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(roll)) return;
        toRot.set(yaw, pitch, roll);
        samplingChanged();
    }

    public Vector3f getFromScale() {
        return new Vector3f(fromScale);
    }

    public Vector3f getToScale() {
        return new Vector3f(toScale);
    }

    public void setFromScale(float x, float y, float z) {
        fromScale.set(x, y, z);
        samplingChanged();
    }

    public void setToScale(float x, float y, float z) {
        toScale.set(x, y, z);
        samplingChanged();
    }

    public String getPathId() {
        return pathId;
    }

    public void setPathId(String pathId) {
        this.pathId = pathId;
        samplingChanged();
    }

    public boolean isFollowPath() {
        return followPath;
    }

    public void setFollowPath(boolean followPath) {
        this.followPath = followPath;
        samplingChanged();
    }
}

