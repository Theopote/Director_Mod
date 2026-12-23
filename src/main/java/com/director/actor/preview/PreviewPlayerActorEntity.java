package com.director.actor.preview;

import com.director.actor.Actor;
import com.director.actor.rig.Pose;
import com.director.actor.rig.skeleton.*;
import com.director.actor.runtime.ActorRuntime;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.network.OtherClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.server.world.ServerWorld;
import org.joml.Vector3f;

/** Client-only player silhouette. Timeline is the only source of motion. */
public final class PreviewPlayerActorEntity extends OtherClientPlayerEntity implements ActorPosePreview {
    private final Actor actor;
    private ActorRuntime runtime;
    private Pose pose;
    private RigPose rigPose;
    private final Vector3f scale=new Vector3f(1);
    public PreviewPlayerActorEntity(ClientWorld world,Actor actor) {
        super(world,new GameProfile(actor.getActorId(),"DirectorActor")); this.actor=actor;
    }

    /** Logical Actor identity bound to this preview (same UUID ≠ same Java instance). */
    public Actor getActor() {
        return actor;
    }
    @Override public net.minecraft.entity.player.SkinTextures getSkin() {
        var texture=com.director.actor.skin.ActorSkinTextureManager.getOrLoad(actor.getActorId());
        var fallback=super.getSkin();
        var model = switch (actor.getPlayerModel()) {
            case SLIM -> net.minecraft.entity.player.PlayerSkinType.SLIM;
            case WIDE -> net.minecraft.entity.player.PlayerSkinType.WIDE;
            case DEFAULT -> texture == null ? fallback.model() : net.minecraft.entity.player.PlayerSkinType.WIDE;
        };
        return texture == null
                ? new net.minecraft.entity.player.SkinTextures(fallback.body(), fallback.cape(), fallback.elytra(), model, fallback.secure())
                : net.minecraft.entity.player.SkinTextures.create(
                    new net.minecraft.util.AssetInfo.TextureAssetInfo(texture, texture), null, null, model);
    }
    @Override public void tick() {} // No vanilla movement, body control, or network interpolation.
    @Override public void tickMovement() {}
    @Override public boolean damage(ServerWorld world, DamageSource source, float amount) {
        return PreviewEntityGuards.damage(world, source, amount);
    }
    @Override public boolean collidesWith(Entity other) { return PreviewEntityGuards.collidesWith(other); }
    @Override public boolean isAttackable() { return PreviewEntityGuards.isAttackable(); }
    @Override public boolean isPushable() { return PreviewEntityGuards.isPushable(); }
    @Override public boolean canBeHitByProjectile() { return PreviewEntityGuards.canBeHitByProjectile(); }
    @Override public boolean shouldRender(double distance) { return PreviewEntityGuards.shouldRender(distance); }
    @Override public void setActorRuntime(ActorRuntime value) { runtime=value; }
    @Override public ActorRuntime getActorRuntime() { return runtime; }
    @Override public void setFinalPose(Pose value) { pose=value; setFinalRigPose(value==null ? null : LegacyHumanoidPoseAdapter.convert(value, com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION)); }
    @Override public Pose getFinalPose() { return pose; }
    @Override public void setFinalRigPose(RigPose value) { rigPose=value==null ? null : value.copy(); if(rigPose!=null) rigPose.setLimbBendMode(actor.getLimbBendMode()); }
    @Override public RigPose getFinalRigPose() { return rigPose==null ? null : rigPose.copy(); }
    @Override public void setActorTransformScale(Vector3f value) { if(value!=null && value.isFinite()) scale.set(value); }
    @Override public Vector3f getActorTransformScale() { return new Vector3f(scale); }
}
