package com.director.mixin;

import com.director.actor.preview.*;
import net.minecraft.client.render.entity.PlayerEntityRenderer;
import net.minecraft.client.render.entity.state.PlayerEntityRenderState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerEntityRenderer.class)
public abstract class PlayerActorRendererMixin {
    @Inject(method="updateRenderState(Lnet/minecraft/entity/PlayerLikeEntity;Lnet/minecraft/client/render/entity/state/PlayerEntityRenderState;F)V",at=@At("TAIL"))
    private void director$pose(net.minecraft.entity.PlayerLikeEntity entity,PlayerEntityRenderState state,float delta,CallbackInfo ci) {
        if (entity instanceof PreviewPlayerActorEntity preview) {
            PlayerActorRenderPoses.put(state, preview.getFinalRigPose());
            var actor = preview.getActor();
            if (actor != null) {
                if (!actor.isShowNameTag()) {
                    state.displayName = null;
                } else if (actor.getName() != null && !actor.getName().isBlank()) {
                    state.displayName = net.minecraft.text.Text.literal(actor.getName());
                }
            }
        } else {
            PlayerActorRenderPoses.put(state, null);
        }
    }
}
