package com.director.actor.prop;

import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RuntimeProp v1.0
 *
 * <p>运行时道具：Actor 当前携带的道具实例
 *
 * <p>设计原则：
 * <ul>
 *   <li>✅ 纯客户端视觉对象</li>
 *   <li>✅ 和世界完全解耦</li>
 *   <li>✅ 跟随演员的位置/旋转</li>
 *   <li>❌ 不保存、不同步、不参与 AI</li>
 * </ul>
 *
 * <p>核心特点：
 * <ul>
 *   <li>✅ 绑定到 PreviewActorEntity</li>
 *   <li>✅ 支持局部偏移和旋转</li>
 *   <li>✅ 每帧更新 Transform</li>
 * </ul>
 *
 * @author Director Team
 * @version 1.0
 */
public final class RuntimeProp {
    private boolean gripEnabled;
    public void setGripEnabled(boolean value) { gripEnabled=value; }

    private static final Logger LOGGER = LoggerFactory.getLogger(RuntimeProp.class);

    /** 道具描述符（当 PropRegistry 同 ID 资源更新时可同步刷新） */
    private PropDescriptor descriptor;

    /** 槽位 */
    private ActorPropSlot slot;
    private float visualScale = 1;
    private String itemPose = "FIXED";
    public float getVisualScale() { return visualScale; }
    public String getItemPose() { return itemPose; }
    public void setVisualScale(float scale) {
        if (!Float.isFinite(scale) || scale < .01f || scale > 10) throw new IllegalArgumentException("Invalid prop scale");
        visualScale=scale;
    }
    public void setItemPose(String pose) {
        if (!"FIXED".equals(pose) && !"HAND".equals(pose) && !"HEAD".equals(pose))
            throw new IllegalArgumentException("Invalid item pose");
        itemPose=pose;
    }

    /** 局部偏移（相对于槽位） */
    private final Vector3f localOffset = new Vector3f(0, 0, 0);

    /** 局部旋转（相对于槽位，度） */
    private final Vector3f localRotation = new Vector3f(0, 0, 0);

    /** 渲染对象（可在同视觉资源参数编辑时无闪烁移交，避免重建 DisplayEntity） */
    private ActorPropPreviewVisual visual = new ActorPropPreviewVisual();

    /** 世界位置（用于投掷时的独立位置） */
    private Vec3d worldPosition = null;
    private org.joml.Matrix4f worldTransform;

    public org.joml.Matrix4f getWorldTransform() {
        return worldTransform == null ? null : new org.joml.Matrix4f(worldTransform);
    }

    /** 是否绑定到 Actor（false 表示独立世界位置，如投掷中） */
    private boolean boundToActor = true;

    /**
     * 构造函数
     *
     * @param descriptor 道具描述符
     * @param slot 槽位
     */
    public RuntimeProp(PropDescriptor descriptor, ActorPropSlot slot) {
        this.descriptor = descriptor;
        this.slot = slot;
        LOGGER.debug("[RuntimeProp] 创建道具: {} -> {}", descriptor.getId(), slot);
    }

    // =========================================================
    // Getters and Setters
    // =========================================================

    public PropDescriptor getDescriptor() {
        return descriptor;
    }

    /**
     * In-place update for same-slot prop parameter edits or descriptor refreshes (Phase 2.8-G.2.3),
     * preserving the owned {@link ActorPropPreviewVisual} and its DisplayEntity when visual resource
     * identity is unchanged.
     */
    void applyAttachment(PropDescriptor nextDescriptor, ActorPropSlot nextSlot,
                         ActorPropTimelineSampler.Attachment attachment) {
        if (nextDescriptor != null) {
            this.descriptor = nextDescriptor;
        }
        this.slot = nextSlot;
        setLocalOffset(attachment.x(), attachment.y(), attachment.z());
        setLocalRotation(attachment.rx(), attachment.ry(), attachment.rz());
        setVisualScale(attachment.scale());
        setItemPose(attachment.itemPose());
        setGripEnabled(attachment.grip().enabled());
    }

    ActorPropPreviewVisual visual() {
        return visual;
    }

    /**
     * Detaches this prop's live visual so a replacement {@link RuntimeProp} for the same visual
     * resource can adopt its {@code DisplayEntity} without discard/recreate flicker.
     */
    ActorPropPreviewVisual detachVisualForReuse() {
        ActorPropPreviewVisual handoff = this.visual;
        this.visual = new ActorPropPreviewVisual();
        return handoff;
    }

    void adoptVisual(ActorPropPreviewVisual reused) {
        if (reused == null || reused == this.visual) return;
        this.visual.dispose();
        this.visual = reused;
    }

    public ActorPropSlot getSlot() {
        return slot;
    }

    public void setSlot(ActorPropSlot slot) {
        this.slot = slot;
    }

    public Vector3f getLocalOffset() {
        return localOffset;
    }

    public void setLocalOffset(float x, float y, float z) {
        this.localOffset.set(x, y, z);
    }

    public Vector3f getLocalRotation() {
        return localRotation;
    }

    public void setLocalRotation(float x, float y, float z) {
        this.localRotation.set(x, y, z);
    }

    // =========================================================
    // Transform Update
    // =========================================================

    /**
     * 更新道具的 Transform（每帧调用）
     * <p>让道具跟随演员的位置、旋转
     *
     * @param actor Entity
     */
    public void updateTransform(Entity actor) {
        if (!boundToActor) {
            // 如果已解绑（如投掷中），不更新 Transform
            return;
        }

        if (actor == null) {
            return;
        }

        if (!(actor instanceof com.director.actor.preview.ActorPosePreview preview)) {
            worldPosition = null; worldTransform = null; return;
        }
        var pose = preview.getFinalRigPose();
        if (pose != null && pose.rig().findBoneIndex(com.director.actor.rig.skeleton.HumanoidRig.ROOT) >= 0) {
            // The host position already includes the animation root translation.
            var root = pose.localTransform(com.director.actor.rig.skeleton.HumanoidRig.ROOT);
            pose.setLocalTransform(com.director.actor.rig.skeleton.HumanoidRig.ROOT,
                    new com.director.actor.rig.skeleton.BoneTransform(new Vector3f(),root.rotation(),root.scale()));
        }
        if(pose==null) {worldPosition=null;worldTransform=null;return;}
        var world=com.director.actor.runtime.ActorWorldPoseEvaluator.resolve(pose, preview);
        updateSocketTransform(world,actor instanceof com.director.actor.preview.PreviewPlayerActorEntity);
    }

    /** Pure matrix update, also usable without a Minecraft preview entity. */
    public void updateSocketTransform(com.director.actor.rig.skeleton.RigPose pose, org.joml.Matrix4f actorWorld) {
        if (!boundToActor) return;
        var matrix = gripEnabled && slot==ActorPropSlot.BOTH_HANDS
                ?ActorPropSocketResolver.gripSocket(com.director.actor.rig.skeleton.RigWorldPose.resolve(pose,actorWorld),false,localOffset,localRotation)
                :ActorPropSocketResolver.resolve(pose,actorWorld,slot,localOffset,localRotation);
        setSocketResult(matrix);
    }
    public void updateSocketTransform(com.director.actor.rig.skeleton.RigWorldPose world,boolean player) {
        if(!boundToActor) return;
        setSocketResult(gripEnabled && slot==ActorPropSlot.BOTH_HANDS?ActorPropSocketResolver.gripSocket(world,player,localOffset,localRotation)
                :ActorPropSocketResolver.resolve(world,player,slot,localOffset,localRotation));
    }
    private void setSocketResult(java.util.Optional<org.joml.Matrix4f> matrix) {
        worldTransform = matrix.orElse(null);
        if (worldTransform == null) { worldPosition=null; return; }
        var position=worldTransform.getTranslation(new Vector3f());
        worldPosition=new Vec3d(position.x,position.y,position.z);
    }

    /**
     * 设置世界位置（用于投掷时的独立位置）
     * <p>调用此方法后，道具将不再跟随 Actor
     *
     * @param pos 世界位置
     */
    /** Preserve launch orientation/scale/shear, replacing only position while in flight. */
    public void setWorldMatrix(org.joml.Matrix4f matrix) {
        if (matrix==null || !matrix.isFinite()) throw new IllegalArgumentException("Invalid prop world matrix");
        worldTransform=new org.joml.Matrix4f(matrix);
        var position=matrix.getTranslation(new Vector3f());
        worldPosition=new Vec3d(position.x,position.y,position.z); boundToActor=false;
    }

    public void setWorldTransform(Vec3d pos) {
        this.worldPosition = pos;
        this.boundToActor = false;
        if (worldTransform == null) worldTransform = new org.joml.Matrix4f().rotateXYZ(
                (float)Math.toRadians(localRotation.x),(float)Math.toRadians(localRotation.y),(float)Math.toRadians(localRotation.z));
        worldTransform.setTranslation((float)pos.x,(float)pos.y,(float)pos.z);
        // TODO: 更新 renderObject 的位置
        LOGGER.trace("[RuntimeProp] 设置世界位置: {} -> ({}, {}, {})",
                descriptor.getId(), pos.x, pos.y, pos.z);
    }

    /**
     * 获取当前世界位置
     *
     * @return 世界位置，如果未设置则返回 null
     */
    public Vec3d getWorldPosition() {
        return worldPosition;
    }

    /**
     * 检查是否绑定到 Actor
     *
     * @return 如果绑定到 Actor 则返回 true
     */
    public boolean isBoundToActor() {
        return boundToActor;
    }

    // =========================================================
    // Lifecycle
    // =========================================================

    /**
     * 清理资源
     */
    public void syncVisual(net.minecraft.client.world.ClientWorld world, boolean visible) {
        visual.sync(world,descriptor,worldTransform,visible,visualScale,itemPose,slot);
    }

    public com.director.actor.runtime.ActorDiagnosticReason previewFailure(boolean visible) {
        if(!visible) return null;
        if(worldTransform==null || !worldTransform.isFinite()) return com.director.actor.runtime.ActorDiagnosticReason.PROP_SOCKET;
        if(visual.isUnavailable()) return descriptor.getVisualType()==PropVisualType.CUSTOM
                ? com.director.actor.runtime.ActorDiagnosticReason.PROP_CUSTOM : com.director.actor.runtime.ActorDiagnosticReason.PROP_ASSET;
        return null;
    }
    public void dispose() {
        visual.dispose();
        LOGGER.debug("[RuntimeProp] 清理道具: {}", descriptor.getId());
    }
}

