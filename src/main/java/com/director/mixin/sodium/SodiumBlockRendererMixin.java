package com.director.mixin.sodium;

import com.director.compat.SodiumLevelSliceAccess;
import com.director.compat.SodiumRenderCompatState;
import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.block.BlockState;
import net.minecraft.client.render.model.BlockStateModel;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * COMPAT-01 (Phase 2.6.5.3-B.3-A): Optional Sodium block-meshing suppression hook.
 *
 * <p>Captures the meshing task's {@code LevelSlice} in {@code BlockRenderer#prepare} (and clears
 * it in {@code release}) instead of shadowing superclass fields, so stale worker tasks from a
 * previous world/save never read the new world's suppression index (DIR-061-02).</p>
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
public class SodiumBlockRendererMixin {

    @Unique
    private SodiumLevelSliceAccess director$activeSlice;

    @Inject(method = "prepare", at = @At("HEAD"), require = 0)
    private void director$onSodiumPrepare(
            @Coerce Object buffers,
            @Coerce Object level,
            @Coerce Object collector,
            CallbackInfo ci
    ) {
        this.director$activeSlice = (level instanceof SodiumLevelSliceAccess slice) ? slice : null;
    }

    @Inject(method = "release", at = @At("HEAD"), require = 0)
    private void director$onSodiumRelease(CallbackInfo ci) {
        this.director$activeSlice = null;
    }

    @Inject(method = "renderModel", at = @At("HEAD"), cancellable = true, require = 0)
    private void director$onSodiumRenderModel(
            BlockStateModel model,
            BlockState state,
            BlockPos pos,
            BlockPos origin,
            CallbackInfo ci
    ) {
        SodiumRenderCompatState.confirmBlockRendererExecuted();
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        SodiumLevelSliceAccess sliceAccess = this.director$activeSlice;
        if (sliceAccess == null) {
            return;
        }
        ClientWorld taskWorld = sliceAccess.director$getClientWorld();
        if (taskWorld == null) {
            return;
        }
        if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(
                taskWorld, taskWorld.getRegistryKey(), pos)) {
            ci.cancel();
        }
    }
}
