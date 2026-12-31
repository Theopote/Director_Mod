package com.director.timeline.model.entity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * EntityAnimationClip v1.0
 *
 * <p>Animation：动作播放片段。
 *
 * <p>控制"演什么动作"，而不是"怎么动"。
 *
 * <p>v1.1 新增：AnimationEvent 支持
 * <ul>
 *   <li>✅ 在动画播放到某个归一化时间点时，触发 Action</li>
 *   <li>✅ 支持多个事件（如投掷动画在 0.62 位置触发 THROW_PROP）</li>
 *   <li>✅ 不影响已有 AnimationClip 行为（events 是可选的）</li>
 * </ul>
 *
 * @author Director Team
 * @version 1.1
 */
public class EntityAnimationClip extends EntityClip {
    private com.director.actor.rig.skeleton.PoseBlendSettings blendSettings = com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT;
    public com.director.actor.rig.skeleton.PoseBlendSettings getBlendSettings() { return blendSettings; }
    public void setBlendSettings(com.director.actor.rig.skeleton.PoseBlendSettings settings) { blendSettings = java.util.Objects.requireNonNull(settings); samplingChanged(); }


    /** Original casting controls. Member count detects partially deleted batches. */
    public record CrowdSetup(String scene,int seed,float delay,float variation,float speed,int repeats,
                             boolean mix,float origin,int members,boolean gaze,Formation formation) {}
    public record Formation(String shape,float spacing,float clearance,int seed,double x,double y,double z,
                            float yaw,boolean faceCenter,float entrance,float exit,float stagger,boolean avoidance) {
        public Formation(String shape,float spacing,float clearance,int seed,double x,double y,double z,
                         float yaw,boolean faceCenter,float entrance,float exit,float stagger) {
            this(shape,spacing,clearance,seed,x,y,z,yaw,faceCenter,entrance,exit,stagger,false);
        }
        public Formation(String shape,float spacing,float clearance,int seed,double x,double y,double z,
                         float yaw,boolean faceCenter) {
            this(shape,spacing,clearance,seed,x,y,z,yaw,faceCenter,0,0,0);
        }
    }
    private CrowdSetup crowdSetup;
    public CrowdSetup getCrowdSetup() { return crowdSetup; }
    public void setCrowdSetup(CrowdSetup setup) { crowdSetup=setup; samplingChanged(); }

    public enum AnimationSource {
        BUILT_IN,
        CUSTOM
    }

    private AnimationSource source = AnimationSource.BUILT_IN;

    /** 动画 id：例如 "walk" / "attack" / "mymod:wave" */
    private String animationId = "";

    private boolean loop = true;
    private float speed = 1.0f;

    /** 动画事件列表（可选，不影响已有行为） */
    private final List<AnimationEvent> events = new ArrayList<>();

    /**
     * 构造函数
     *
     * @param name 片段名称
     * @param startTime 开始时间（秒）
     * @param endTime 结束时间（秒）
     */
    public EntityAnimationClip(String name, float startTime, float endTime) {
        this(java.util.UUID.randomUUID(), name, startTime, endTime);
    }

    public EntityAnimationClip(java.util.UUID id, String name, float startTime, float endTime) {
        super(id, name, startTime, endTime);
    }

    @Override
    public EntityClipType getClipType() {
        return EntityClipType.ANIMATION;
    }

    // ========== Getters and Setters ==========

    public AnimationSource getSource() {
        return source;
    }

    public void setSource(AnimationSource source) {
        this.source = source != null ? source : AnimationSource.BUILT_IN;
        samplingChanged();
    }

    public String getAnimationId() {
        return animationId;
    }

    public void setAnimationId(String animationId) {
        this.animationId = animationId == null || animationId.isBlank() ? "" : animationId;
        samplingChanged();
    }

    public boolean hasAnimation() { return !animationId.isEmpty(); }

    public boolean isLoop() {
        return loop;
    }

    public void setLoop(boolean loop) {
        this.loop = loop;
        samplingChanged();
    }

    public float getSpeed() {
        return speed;
    }

    public void setSpeed(float speed) {
        this.speed = Math.clamp(Float.isFinite(speed)?speed:1f, 0.01f, 4.0f);
        samplingChanged();
    }

    // ========== Animation Events ==========

    /**
     * 获取动画事件列表（只读）
     *
     * @return 动画事件列表
     */
    public List<AnimationEvent> getEvents() {
        return Collections.unmodifiableList(events);
    }

    /**
     * 添加动画事件
     *
     * @param event 动画事件
     */
    public void addEvent(AnimationEvent event) {
        if (event != null) {
            event.bindSamplingTouch(this::samplingChanged);
            events.add(event);
            // 按归一化时间排序
            events.sort((a, b) -> Float.compare(a.getNormalizedTime(), b.getNormalizedTime()));
            samplingChanged();
        }
    }

    /**
     * 移除动画事件
     *
     * @param event 动画事件
     * @return 如果成功移除则返回 true
     */
    public boolean removeEvent(AnimationEvent event) {
        boolean removed = events.remove(event);
        if (removed) samplingChanged();
        return removed;
    }

    /**
     * 清空所有动画事件
     */
    public void clearEvents() {
        if (!events.isEmpty()) {
            events.clear();
            samplingChanged();
        }
    }

    /**
     * 检查是否有动画事件
     *
     * @return 如果有事件则返回 true
     */
    public boolean hasEvents() {
        return !events.isEmpty();
    }
}

