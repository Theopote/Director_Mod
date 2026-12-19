package com.director.mixin;

import com.director.client.DirectorClientController;
import com.director.export.video.VideoExportManager;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.WanderingTraderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Suppress natural wandering-trader spawns while Director mode is active or a video
 * export is running (integrated server / singleplayer).
 */
@Mixin(WanderingTraderManager.class)
public class WanderingTraderManagerMixin {

    @Inject(method = "trySpawn", at = @At("HEAD"), cancellable = true)
    private void director$blockTraderSpawn(ServerWorld world, CallbackInfoReturnable<Boolean> cir) {
        if (DirectorClientController.getInstance().isDirectorModeActive()
                || VideoExportManager.getInstance().isExporting()) {
            cir.setReturnValue(false);
        }
    }
}
