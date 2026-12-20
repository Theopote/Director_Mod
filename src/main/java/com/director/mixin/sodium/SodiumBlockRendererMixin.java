package com.director.mixin.sodium;

import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.model.BlockStateModel;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * COMPAT-01 (Phase 2.6.5.3-B.3): Optional Sodium block-meshing suppression hook.
 *
 * <p>Sodium's {@code BlockRenderer} bypasses Vanilla {@code BlockRenderManager.renderBlock}.
 * Without this hook, non-destructive video export ({@code TimelineSamplingContext.EXPORT}),
 * demolition hiding, and occlusion fading cannot hide real solid blocks when Sodium is active.
 * Runs on Sodium's background chunk-meshing worker threads and therefore uses ONLY the
 * lock-free {@link BlockVisualStateManager#isWorldRenderingSuppressedThreadSafe} fast-path.</p>
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.compile.pipeline.BlockRenderer", remap = false)
public class SodiumBlockRendererMixin {

    @Inject(method = "renderModel", at = @At("HEAD"), cancellable = true, require = 0)
    private void director$onSodiumRenderModel(
            BlockStateModel model,
            BlockState state,
            BlockPos pos,
            BlockPos origin,
            CallbackInfo ci
    ) {
        if (!BlockVisualStateManager.hasAnyWorldSuppressedFast()) {
            return;
        }
        var client = MinecraftClient.getInstance();
        var clientWorld = client != null ? client.world : null;
        if (clientWorld == null) {
            return;
        }
        if (BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(clientWorld.getRegistryKey(), pos)) {
            ci.cancel();
        }
    }
}
