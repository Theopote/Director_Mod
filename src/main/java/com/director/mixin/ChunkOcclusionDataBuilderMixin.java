package com.director.mixin;

import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.client.render.chunk.ChunkOcclusionDataBuilder;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Prevents both Vanilla and Sodium chunk-graph occlusion culling from treating world-rendering-suppressed
 * solid blocks (e.g. a large mountain/building container hidden during non-destructive {@code EXPORT})
 * as opaque walls that cull entire 16x16x16 chunk sections behind them (causing rectangular sky holes).
 */
@Mixin(ChunkOcclusionDataBuilder.class)
public class ChunkOcclusionDataBuilderMixin {

    @Inject(method = "markClosed(Lnet/minecraft/util/math/BlockPos;)V", at = @At("HEAD"), cancellable = true)
    private void director$onMarkClosed(BlockPos pos, CallbackInfo ci) {
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        if (BlockVisualStateManager.isWorldRenderingSuppressedActiveWorldThreadSafe(pos)) {
            ci.cancel();
        }
    }
}
