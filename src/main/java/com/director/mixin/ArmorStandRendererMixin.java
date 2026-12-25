package com.director.mixin;

import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.preview.PreviewActorEntity;
import com.director.actor.skin.ActorSkinTextureManager;
import com.director.bridge.DirectorActorIdHolder;
import com.director.bridge.DirectorActorScaleHolder;
import com.director.bridge.DirectorActorBoneScaleHolder;
import com.director.actor.rig.skeleton.HumanoidRig;
import net.minecraft.client.render.entity.ArmorStandEntityRenderer;
import net.minecraft.client.render.entity.state.ArmorStandEntityRenderState;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.util.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.UUID;

/**
 * ArmorStandRendererMixin
 *
 * <p>为 PreviewActorEntity 应用自定义皮肤纹理。
 */
@Mixin(ArmorStandEntityRenderer.class)
public abstract class ArmorStandRendererMixin {

    @Inject(method = "updateRenderState(Lnet/minecraft/entity/decoration/ArmorStandEntity;Lnet/minecraft/client/render/entity/state/ArmorStandEntityRenderState;F)V",
            at = @At("TAIL"))
    private void director$storeActorIdInRenderState(ArmorStandEntity entity, ArmorStandEntityRenderState state, float tickDelta, CallbackInfo ci) {
        if (state instanceof DirectorActorIdHolder holder) {
            if (entity instanceof PreviewActorEntity) {
                UUID actorId = ActorPreviewManager.getInstance().getActorId(entity);
                holder.director$setActorId(actorId);
            } else {
                holder.director$setActorId(null);
            }
        }
        if (state instanceof DirectorActorScaleHolder scaleHolder) {
            if (entity instanceof PreviewActorEntity preview) {
                var pose = preview.getFinalRigPose();
                var scale = preview.getActorTransformScale();
                if (pose != null && com.director.actor.rig.skeleton.HumanoidTopology.matches(pose.rig()))
                    scale.mul(pose.localTransform(HumanoidRig.ROOT).scale());
                scaleHolder.director$setActorScale(scale.x, scale.y, scale.z);
            } else {
                scaleHolder.director$setActorScale(1f, 1f, 1f);
            }
        }
        if (state instanceof DirectorActorBoneScaleHolder boneScaleHolder) {
            var pose = entity instanceof PreviewActorEntity preview ? preview.getFinalRigPose() : null;
            boolean humanoid = pose != null && com.director.actor.rig.skeleton.HumanoidTopology.matches(pose.rig());
            String[] bones = { HumanoidRig.BODY, HumanoidRig.HEAD, HumanoidRig.LEFT_ARM,
                    HumanoidRig.RIGHT_ARM, HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG };
            for (String bone : bones) {
                var scale = !humanoid ? new org.joml.Vector3f(1f) : pose.localTransform(bone).scale();
                boneScaleHolder.director$setBoneScale(bone, scale.x, scale.y, scale.z);
            }
        }
    }

    @Inject(method = "getTexture(Lnet/minecraft/client/render/entity/state/ArmorStandEntityRenderState;)Lnet/minecraft/util/Identifier;",
            at = @At("HEAD"),
            cancellable = true)
    private void director$overridePreviewSkin(ArmorStandEntityRenderState state, CallbackInfoReturnable<Identifier> cir) {
        UUID actorId = null;
        if (state instanceof DirectorActorIdHolder holder) {
            actorId = holder.director$getActorId();
        }
        if (actorId == null) {
            return;
        }
        Identifier skin = ActorSkinTextureManager.getOrLoad(actorId);
        if (skin != null) {
            cir.setReturnValue(skin);
        }
    }
}
