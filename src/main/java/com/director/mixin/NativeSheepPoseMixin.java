package com.director.mixin;

import com.director.actor.preview.NativeActorRenderPoses;
import com.director.actor.preview.NativeMobModelPose;
import com.director.mixin.accessor.NativeQuadrupedModelAccessor;
import net.minecraft.client.render.entity.model.SheepEntityModel;
import net.minecraft.client.render.entity.state.SheepEntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sheep overwrites the head pitch after the quadruped pose, so the sampled head is applied again. */
@Mixin(SheepEntityModel.class)
public abstract class NativeSheepPoseMixin {
    @Inject(method = "setAngles(Lnet/minecraft/client/render/entity/state/SheepEntityRenderState;)V", at = @At("TAIL"))
    private void director$pose(SheepEntityRenderState state, CallbackInfo ci) {
        var pose = NativeActorRenderPoses.get(state);
        if (pose == null) return;
        var model = (NativeQuadrupedModelAccessor) (Object) this;
        NativeMobModelPose.applyQuadruped(
            pose,
            model.director$getBody(),
            model.director$getHead(),
            model.director$getRightHindLeg(),
            model.director$getLeftHindLeg(),
            model.director$getRightFrontLeg(),
            model.director$getLeftFrontLeg()
        );
    }
}
