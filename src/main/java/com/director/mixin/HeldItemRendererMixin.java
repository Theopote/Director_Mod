package com.director.mixin;

import com.director.client.DirectorClientController;
import com.director.client.camera.PlayerCameraRecorder;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.command.OrderedRenderCommandQueue;
import net.minecraft.client.render.item.HeldItemRenderer;
import net.minecraft.client.util.math.MatrixStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Backup suppression for first-person arms/items when Director or export wants F1-like hide.
 * Complements {@link GameRendererMixin}'s wrap on the same call and {@code options.hudHidden}.
 */
@Mixin(HeldItemRenderer.class)
public class HeldItemRendererMixin {

    @Inject(
            method = "renderItem(FLnet/minecraft/client/util/math/MatrixStack;"
                    + "Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;"
                    + "Lnet/minecraft/client/network/ClientPlayerEntity;I)V",
            at = @At("HEAD"),
            cancellable = true)
    private void director$hideFirstPersonHands(
            float tickProgress,
            MatrixStack matrices,
            OrderedRenderCommandQueue queue,
            ClientPlayerEntity player,
            int light,
            CallbackInfo ci) {
        if (PlayerCameraRecorder.active()
                || DirectorClientController.getInstance().shouldHideVanillaHud()) {
            ci.cancel();
        }
    }
}
