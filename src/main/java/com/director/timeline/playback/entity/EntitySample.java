package com.director.timeline.playback.entity;

import com.director.actor.action.ActorActionType;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.entity.EntityKeyframe;
import org.joml.Vector3f;

/**
 * EntitySample v1.0
 *
 * <p>由 EntityClipSampler 在某一时间采样得到的实体状态。
 * 用于驱动 Minecraft 世界中实体的位置、旋转、动作、状态等。
 *
 * <p>设计原则：
 * - 所有参数标准化为合理范围，方便插值
 * - 不负责逻辑，纯数据结构
 * - 用于实体控制系统的运行时采样
 *
 * <p>用于：
 * - ActorRuntimeController
 * - 实体渲染系统：位置、旋转、动作、可见性等
 *
 * @author Director
 * @version 1.0
 */
public class EntitySample {

    // ========== 核心实体参数 ==========

    /** 实体位置（世界坐标） */
    public final Vector3f position = new Vector3f(0, 0, 0);

    /** 实体旋转（偏航、俯仰、翻滚，度） */
    public final Vector3f rotation = new Vector3f(0, 0, 0);

    /** 实体缩放（X, Y, Z） */
    public final Vector3f scale = new Vector3f(1, 1, 1);

    /** Standing eye height in blocks before scale. NaN selects the player height when a relation aims. */
    public float standingEyeHeight = Float.NaN;

    /** 当前动作类型 */
    public EntityKeyframe.ActionType actionType = EntityKeyframe.ActionType.IDLE;

    /** 动作速度 [0-2]：0 = 静止，1 = 正常，2 = 快速 */
    public float actionSpeed = 1.0f;

    /** 动作循环：true = 循环播放，false = 播放一次 */
    public boolean actionLoop = true;

    /** 实体可见性 [0-1]：0 = 完全隐藏，1 = 完全可见 */
    public float visibility = 1.0f;

    /** 实体是否激活（是否参与场景） */
    public boolean active = true;

    /** 实体名称标签（显示在实体上方） */
    public String displayName;

    /** 实体是否显示名称标签 */
    public boolean showNameTag = false;

    /** 实体类型预设 */
    public EntityKeyframe.EntityType entityType = EntityKeyframe.EntityType.CUSTOM;

    /** 是否启用实体覆盖（false 表示完全使用原版行为） */
    public boolean enabled = false;

    // ========== Clip 系统扩展字段 ==========

    /** 动画ID（来自 EntityAnimationClip） */
    public String animationId;
    public boolean animationIsPreset;
    /** Lower preset layer retained when the primary animation is the spawn-owned manual layer. */
    public ActorAnimationLayerSample presetAnimation;
    public ActorAnimationLayerSample secondaryPresetAnimation;

    /** 动画源类型（来自 EntityAnimationClip） */
    public EntityKeyframe.EntityType animationSource; // 临时复用，未来可扩展

    /** 动画循环（来自 EntityAnimationClip） */
    public boolean animationLoop = true;

    /** 动画速度（来自 EntityAnimationClip） */
    public float animationSpeed = 1.0f;

    /** 当前片段内的本地时间（秒，尚未应用播放速度） */
    public float animationLocalTime = 0.0f;
    /** Resolved clip-boundary fade; nominal weight remains in animationBlendSettings. */
    public float animationBlendEnvelope = 1.0f;
    public com.director.actor.rig.skeleton.PoseBlendSettings animationBlendSettings = com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT;

    // ========== ActorRelationClip 扩展字段 ==========

    /** 是否启用关系约束 */
    public boolean relationEnabled = false;

    /** 关系类型（ActorRelationClip.RelationType.name()） */
    public String relationType;

    /** 关系目标 Actor ID */
    public java.util.UUID relationTargetActorId;

    /** 关系距离 */
    public float relationDistance = 2.0f;

    /** 关系角度 */
    public float relationAngle = 0f;
    public float relationAngularSpeed = 30f;
    public float relationLocalTime;

    /** 高度偏移 */
    public float relationHeightOffset = 0f;

    /** 是否保持注视目标 */
    public boolean relationMaintainLookAt = true;

    /** 相对关系默认朝向的额外偏航角（度） */
    public float relationFacingOffset = 0f;

    /** 注视目标身体高度系数（1.0=眼睛, 0.65=胸口/手部, 0.1=脚部） */
    public float relationLookAtHeightFactor = 1.0f;

    /** LookAt 目标模式（来自 EntityLookAtClip） */
    public String lookAtMode; // "WORLD_POINT", "ENTITY_UUID", "CAMERA"

    /** LookAt 世界坐标点（来自 EntityLookAtClip） */
    public final Vector3f lookAtPoint = new Vector3f();

    /** LookAt 目标实体UUID（来自 EntityLookAtClip） */
    public java.util.UUID lookAtEntityUuid;

    /** LookAt 是否启用（来自 EntityLookAtClip） */
    public boolean lookAtEnabled = false;

    /** LookAt 强度（来自 EntityLookAtClip） */
    public float lookAtStrength = 0.0f;
    public com.director.actor.runtime.ActorGazeSettings gazeSettings=com.director.actor.runtime.ActorGazeSettings.DEFAULT;

    /** Legacy state metadata; preview posing is driven by action/animation layers, not this flag. */
    public boolean sneaking = false;

    /** Legacy state metadata; locomotion speed and the action layer determine the visual gait. */
    public boolean sprinting = false;

    /** 状态：发光（来自 EntityStateClip） */
    public boolean glowing = false;

    /** Legacy state metadata; client-only preview entities are always protected from gameplay damage. */
    public boolean invulnerable = false;

    /** Action 事件列表（本帧触发的事件） */
    public final java.util.List<EntityActionEvent> actionEvents = new java.util.ArrayList<>();
    public final java.util.List<ActorEventSources.Occurrence> actionOccurrences = new java.util.ArrayList<>();

    // ========== ActorActionClip 扩展字段 ==========

    /** 动作语义类型（来自 ActorActionClip） */
    public ActorActionType action = ActorActionType.IDLE;

    /** 动作强度（来自 ActorActionClip）[0.0-1.0] */
    public float actionIntensity = 1.0f;

    /** Explicit IDLE must suppress automatic locomotion too. */
    public boolean actionExplicit;

    /** Explicit semantic action local time; independent of route and animation clocks. */
    public float actionLocalTime;
    /** Selected route local time; written only by route sampling. */
    public float routeLocalTime;
    /** Automatic movement clock (scene/spawn/transform/route), never changed by action clips. */
    public float motionLocalTime;

    // ========== ActorPoseClip 扩展字段 ==========

    public boolean poseOverrideEnabled = false;
    public boolean poseOverrideBody = false;
    public boolean poseOverrideHead = false;
    public boolean poseOverrideArms = false;
    public boolean poseOverrideLegs = false;
    public float poseBodyPitch = 0f;
    public float poseBodyYaw = 0f;
    public float poseBodyRoll = 0f;
    public float poseHeadPitch = 0f;
    public float poseHeadYaw = 0f;
    public float poseLeftArmPitch = 0f;
    public float poseRightArmPitch = 0f;
    public float poseLeftArmYaw = 0f;
    public float poseLeftArmRoll = 0f;
    public float poseRightArmYaw = 0f;
    public float poseRightArmRoll = 0f;
    public float poseLeftLegPitch = 0f;
    public float poseRightLegPitch = 0f;

    // ========== 速度计算（用于自动动作推断）==========

    /** 移动速度（单位：blocks/second，只读给 Runtime） */
    public float speed = 0.0f;
    /** Segment-level ground-following flag set by EntityClipSampler when prev keyframe uses GROUND_FOLLOW. */
    public boolean segmentGroundFollow = false;
    /** True when the active baked NAVIGATE polyline sub-segment is vertically climbing a wall. */
    public boolean segmentClimbing = false;
    /** Effective route only; a Transform clip clears this because it takes precedence. */
    public com.director.timeline.model.entity.ActorRouteClip routeClip;

    /**
     * Who last wrote world position/yaw in the sample pipeline (before runtime relation).
     * Runtime may promote to {@link RootControl#RELATION} after {@code ActorRelationTimeResolver}.
     */
    public enum RootControl { SPAWN, ROUTE, TRANSFORM, RELATION }
    public RootControl rootControl = RootControl.SPAWN;

    // ==========================================================
    // 工具方法
    // ==========================================================

    /**
     * 在两个采样之间插值。
     * 
     * @param a 起始采样
     * @param b 结束采样
     * @param t 插值系数 [0,1]
     * @param interpolation 插值类型
     */
    public void lerpFrom(EntitySample a, EntitySample b, float t, TimelineInterpolation interpolation) {
        if (a == null || !a.enabled) {
            if (b != null && b.enabled) {
                copyFrom(b);
            } else {
                copyFrom(disabled());
            }
            return;
        }
        if (b == null || !b.enabled) {
            copyFrom(a);
            return;
        }

        if (interpolation == TimelineInterpolation.STEP) {
            copyFrom(t < 0.5f ? a : b);
            return;
        }

        if (interpolation == TimelineInterpolation.SMOOTH) {
            // Smoothstep
            t = t * t * (3f - 2f * t);
        }

        // 位置插值（线性）
        position.x = lerp(a.position.x, b.position.x, t);
        position.y = lerp(a.position.y, b.position.y, t);
        position.z = lerp(a.position.z, b.position.z, t);

        // 旋转插值（角度插值，处理 360° 环绕）
        rotation.x = lerpAngle(a.rotation.x, b.rotation.x, t);
        rotation.y = lerpAngle(a.rotation.y, b.rotation.y, t);
        rotation.z = lerpAngle(a.rotation.z, b.rotation.z, t);

        // 缩放插值（线性）
        scale.x = lerp(a.scale.x, b.scale.x, t);
        scale.y = lerp(a.scale.y, b.scale.y, t);
        scale.z = lerp(a.scale.z, b.scale.z, t);

        // 动作速度插值
        actionSpeed = lerp(a.actionSpeed, b.actionSpeed, t);

        // 可见性插值
        visibility = lerp(a.visibility, b.visibility, t);

        // 枚举类型：根据 t 选择
        actionType = (t < 0.5f) ? a.actionType : b.actionType;
        entityType = (t < 0.5f) ? a.entityType : b.entityType;
        action = (t < 0.5f) ? a.action : b.action;
        actionExplicit = (t < 0.5f) ? a.actionExplicit : b.actionExplicit;
        actionLocalTime = lerp(a.actionLocalTime, b.actionLocalTime, t);
        routeLocalTime = lerp(a.routeLocalTime, b.routeLocalTime, t);
        motionLocalTime = lerp(a.motionLocalTime, b.motionLocalTime, t);

        // 动作强度插值
        actionIntensity = lerp(a.actionIntensity, b.actionIntensity, t);

        // 速度插值（线性）
        speed = lerp(a.speed, b.speed, t);
        routeClip = t < 0.5f ? a.routeClip : b.routeClip;
        rootControl = t < 0.5f ? a.rootControl : b.rootControl;

        // 布尔值：取最近关键帧的值（不插值）
        actionLoop = (t < 0.5f) ? a.actionLoop : b.actionLoop;
        active = (t < 0.5f) ? a.active : b.active;
        showNameTag = (t < 0.5f) ? a.showNameTag : b.showNameTag;

        // 字符串：取最近关键帧的值
        displayName = (t < 0.5f) ? a.displayName : b.displayName;

        enabled = true;
    }

    /** 复制所有字段 */
    public void copyFrom(EntitySample s) {
        if (s == null) {
            copyFrom(disabled());
            return;
        }

        enabled = s.enabled;
        position.set(s.position);
        rotation.set(s.rotation);
        scale.set(s.scale);
        standingEyeHeight = s.standingEyeHeight;
        actionType = s.actionType;
        actionSpeed = s.actionSpeed;
        actionLoop = s.actionLoop;
        visibility = s.visibility;
        active = s.active;
        displayName = s.displayName;
        showNameTag = s.showNameTag;
        entityType = s.entityType;

        // Clip 系统扩展字段
        animationId = s.animationId;
        animationIsPreset = s.animationIsPreset;
        presetAnimation = s.presetAnimation;
        secondaryPresetAnimation = s.secondaryPresetAnimation;
        animationSource = s.animationSource;
        animationLoop = s.animationLoop;
        animationSpeed = s.animationSpeed;
        animationLocalTime = s.animationLocalTime;
        animationBlendEnvelope = s.animationBlendEnvelope;
        animationBlendSettings = s.animationBlendSettings;
        relationEnabled = s.relationEnabled;
        relationType = s.relationType;
        relationTargetActorId = s.relationTargetActorId;
        relationDistance = s.relationDistance;
        relationAngle = s.relationAngle;
        relationAngularSpeed = s.relationAngularSpeed;
        relationLocalTime = s.relationLocalTime;
        relationHeightOffset = s.relationHeightOffset;
        relationMaintainLookAt = s.relationMaintainLookAt;
        relationFacingOffset = s.relationFacingOffset;
        relationLookAtHeightFactor = s.relationLookAtHeightFactor;
        lookAtMode = s.lookAtMode;
        lookAtPoint.set(s.lookAtPoint);
        lookAtEntityUuid = s.lookAtEntityUuid;
        lookAtEnabled = s.lookAtEnabled;
        lookAtStrength = s.lookAtStrength;
        gazeSettings=s.gazeSettings;
        sneaking = s.sneaking;
        sprinting = s.sprinting;
        glowing = s.glowing;
        invulnerable = s.invulnerable;
        actionEvents.clear();
        actionEvents.addAll(s.actionEvents);
        actionOccurrences.clear();
        actionOccurrences.addAll(s.actionOccurrences);

        // ActorActionClip 扩展字段
        action = s.action;
        actionExplicit = s.actionExplicit;
        actionLocalTime = s.actionLocalTime;
        routeLocalTime = s.routeLocalTime;
        motionLocalTime = s.motionLocalTime;
        actionIntensity = s.actionIntensity;

        // ActorPoseClip 扩展字段
        poseOverrideEnabled = s.poseOverrideEnabled;
        poseOverrideBody = s.poseOverrideBody;
        poseOverrideHead = s.poseOverrideHead;
        poseOverrideArms = s.poseOverrideArms;
        poseOverrideLegs = s.poseOverrideLegs;
        poseBodyPitch = s.poseBodyPitch;
        poseBodyYaw = s.poseBodyYaw;
        poseBodyRoll = s.poseBodyRoll;
        poseHeadPitch = s.poseHeadPitch;
        poseHeadYaw = s.poseHeadYaw;
        poseLeftArmPitch = s.poseLeftArmPitch;
        poseRightArmPitch = s.poseRightArmPitch;
        poseLeftArmYaw = s.poseLeftArmYaw;
        poseLeftArmRoll = s.poseLeftArmRoll;
        poseRightArmYaw = s.poseRightArmYaw;
        poseRightArmRoll = s.poseRightArmRoll;
        poseLeftLegPitch = s.poseLeftLegPitch;
        poseRightLegPitch = s.poseRightLegPitch;

        // 速度
        speed = s.speed;
        segmentGroundFollow = s.segmentGroundFollow;
        segmentClimbing = s.segmentClimbing;
        routeClip = s.routeClip;
        rootControl = s.rootControl;
    }

    private float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    /**
     * 角度插值（处理 360° 环绕，选择最短路径）。
     * 例如：350° 到 10° 会插值到 0° 而不是 180°
     */
    static float lerpAngle(float from, float to, float t) {
        float a = normalizeAngle(from);
        float b = normalizeAngle(to);
        float delta = b - a;
        if (delta > 180f) delta -= 360f;
        if (delta < -180f) delta += 360f;
        return normalizeAngle((double) a + delta * (double) t);
    }

    private static float normalizeAngle(double degrees) {
        if (!Double.isFinite(degrees)) return 0f;
        double wrapped = degrees % 360;
        float result = (float) (wrapped < 0 ? wrapped + 360 : wrapped);
        return result >= 360f ? 0f : result;
    }

    /**
     * 创建一个禁用状态的采样（不应用任何实体效果）。
     */
    public static EntitySample disabled() {
        EntitySample s = new EntitySample();
        s.enabled = false;
        return s;
    }

    /**
     * 深拷贝当前采样。
     */
    public EntitySample copy() {
        EntitySample s = new EntitySample();
        s.copyFrom(this);
        return s;
    }

    @Override
    public String toString() {
        return "EntitySample{" +
                "enabled=" + enabled +
                ", position=" + position +
                ", rotation=" + rotation +
                ", scale=" + scale +
                ", actionType=" + actionType +
                ", actionSpeed=" + actionSpeed +
                ", visibility=" + visibility +
                ", active=" + active +
                ", entityType=" + entityType +
                '}';
    }
}

