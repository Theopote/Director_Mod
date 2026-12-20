package com.director.mixin.sodium;

import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.season.WaterFreezeManager;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.Sprite;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * COMPAT-03 + COMPAT-01 (Phase 2.6.5.3-B.3): Optional Sodium fluid-meshing suppression hook.
 *
 * <p>Suppresses Sodium's {@code DefaultFluidRenderer} mesh baking at:
 * <ol>
 *   <li>Active virtual-ice coordinates ({@link WaterFreezeManager#isVirtualIceAt}) so water and
 *       virtual ice do not double-draw under Sodium.</li>
 *   <li>Suppressed container fluid blocks ({@link BlockVisualStateManager#isWorldRenderingSuppressedThreadSafe})
 *       during non-destructive {@code EXPORT} or hiding.</li>
 * </ol>
 * Uses {@code @Coerce Object} for Sodium-internal parameter types so this class compiles with zero
 * Sodium dependency.</p>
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
        if (WaterFreezeManager.get().isVirtualIceAt(pos)) {
            ci.cancel();
            return;
        }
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
