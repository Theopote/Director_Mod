package com.director.mixin.sodium;

import com.director.compat.SodiumLevelSliceAccess;
import com.director.compat.SodiumRenderCompatState;
import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * COMPAT-01 companion (Phase 2.6.5.3-B.3-A): Prevents Sodium's {@code BlockOcclusionCache} from
 * culling faces of adjacent real terrain blocks bordering a suppressed container block.
 * Bound to the task's {@link ClientWorld} instance via {@link SodiumLevelSliceAccess} (DIR-061-02).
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
        SodiumRenderCompatState.confirmOcclusionCacheExecuted();
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        if (!(view instanceof SodiumLevelSliceAccess sliceAccess)) {
            return;
        }
        ClientWorld taskWorld = sliceAccess.director$getClientWorld();
        if (taskWorld == null) {
            return;
        }
        int adjX = pos.getX() + facing.getOffsetX();
        int adjY = pos.getY() + facing.getOffsetY();
        int adjZ = pos.getZ() + facing.getOffsetZ();
        if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(
                taskWorld, taskWorld.getRegistryKey(), adjX, adjY, adjZ)) {
            cir.setReturnValue(true);
        }
    }
}
