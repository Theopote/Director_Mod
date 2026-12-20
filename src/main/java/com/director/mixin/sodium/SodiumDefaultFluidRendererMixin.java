package com.director.mixin.sodium;

import com.director.compat.SodiumLevelSliceAccess;
import com.director.compat.SodiumRenderCompatState;
import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.season.WaterFreezeManager;
import net.minecraft.block.BlockState;
import net.minecraft.client.texture.Sprite;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * COMPAT-03 + COMPAT-01 (Phase 2.6.5.3-B.3-A): Optional Sodium fluid-meshing suppression hook.
 *
 * <p>Uses the meshing task's {@code LevelSlice} {@link ClientWorld} instance (via
 * {@link SodiumLevelSliceAccess}) for both world-qualified virtual-ice queries
 * ({@link WaterFreezeManager#isVirtualIceAt(net.minecraft.world.World, BlockPos)}) and
 * container fluid suppression (DIR-061-02 / DIR-061-07).</p>
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.DefaultFluidRenderer", remap = false)
public class SodiumDefaultFluidRendererMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0)
    private void director$onSodiumRenderFluid(
            @Coerce Object level,
            BlockState blockState,
            FluidState fluidState,
            BlockPos pos,
            BlockPos offset,
            @Coerce Object collector,
            @Coerce Object meshBuilder,
            @Coerce Object material,
            @Coerce Object colorProvider,
            Sprite[] sprites,
            CallbackInfo ci
    ) {
        SodiumRenderCompatState.confirmFluidRendererExecuted();
        if (!(level instanceof SodiumLevelSliceAccess sliceAccess)) {
            return;
        }
        ClientWorld taskWorld = sliceAccess.director$getClientWorld();
        if (taskWorld == null) {
            return;
        }
        if (WaterFreezeManager.get().isVirtualIceAt(taskWorld, pos)) {
            ci.cancel();
            return;
        }
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(
                taskWorld, taskWorld.getRegistryKey(), pos)) {
            ci.cancel();
        }
    }
}
