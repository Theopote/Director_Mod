package com.director.mixin;

import com.director.client.camera.PlayerCameraRecorder;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keep walking and looking around under vanilla control, without editing the set. */
@Mixin(MinecraftClient.class)
public abstract class RecordedCameraInputMixin {
    @Inject(method = "doAttack", at = @At("HEAD"), cancellable = true)
    private void director$recordAttack(CallbackInfoReturnable<Boolean> ci) {
        if (PlayerCameraRecorder.active()) ci.setReturnValue(false);
    }

    @Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true)
    private void director$recordUse(CallbackInfo ci) {
        if (PlayerCameraRecorder.active()) ci.cancel();
    }

    @Inject(method = "handleBlockBreaking", at = @At("HEAD"), cancellable = true)
    private void director$recordBreak(boolean breaking, CallbackInfo ci) {
        if (breaking && PlayerCameraRecorder.active()) ci.cancel();
    }
}
