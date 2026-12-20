package com.director.mixin.sodium;

import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * COMPAT-01 companion (Phase 2.6.5.3-B.3): Prevents Sodium's {@code BlockOcclusionCache} from
 * culling faces of adjacent real terrain blocks that border a suppressed (hidden/demolished/faded)
 * container block while its real {@code BlockState} is still solid (e.g. during non-destructive
 * {@code EXPORT}). Uses zero-allocation coordinate lookup on the lock-free suppression index.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockOcclusionCache", remap = false)
public class SodiumBlockOcclusionCacheMixin {

    @Inject(method = "shouldDrawSide", at = @At("HEAD"), cancellable = true, require = 0)
    private void director$onSodiumShouldDrawSide(
            BlockState selfState,
            BlockView view,
            BlockPos pos,
            Direction facing,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        if (view instanceof com.director.core.animation.WholeContainerRenderView) {
            return;
        }
        var client = MinecraftClient.getInstance();
        var clientWorld = client != null ? client.world : null;
        if (clientWorld == null) {
            return;
        }
        int adjX = pos.getX() + facing.getOffsetX();
        int adjY = pos.getY() + facing.getOffsetY();
        int adjZ = pos.getZ() + facing.getOffsetZ();
        if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(
                clientWorld.getRegistryKey(), adjX, adjY, adjZ)) {
            cir.setReturnValue(true);
        }
    }
}
