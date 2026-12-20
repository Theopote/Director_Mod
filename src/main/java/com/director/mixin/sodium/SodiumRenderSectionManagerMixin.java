package com.director.mixin.sodium;

import com.director.compat.SodiumRenderCompatState;
import com.director.compat.SodiumRenderSectionAccess;
import com.director.core.animation.WholeContainerRenderSections;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.ChunkSectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * DIR-062-05 / DIR-062-09: Tracks Sodium 0.7.3 {@code RenderSectionManager} task creation
 * ({@code createRebuildTask}), section unload ({@code onSectionRemoved}), and renderer teardown
 * ({@code destroy}) on the render thread so Director correlates exact section generations with
 * GPU upload completion without blocking worker threads.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", remap = false)
public class SodiumRenderSectionManagerMixin {

    @Shadow
    private ClientWorld level;

    @Inject(method = "createRebuildTask", at = @At("RETURN"), require = 0)
    private void director$onSodiumCreateRebuildTask(
            @Coerce Object section,
            int frame,
            CallbackInfoReturnable<Object> cir
    ) {
        SodiumRenderCompatState.confirmSectionManagerExecuted();
        if (cir.getReturnValue() == null || this.level == null) {
            return;
        }
        if (section instanceof SodiumRenderSectionAccess access) {
            access.director$setWorld(this.level);
            long sectionKey = ChunkSectionPos.asLong(
                    access.director$getChunkX(),
                    access.director$getChunkY(),
                    access.director$getChunkZ());
            WholeContainerRenderSections.getInstance().onSodiumMeshTaskCreated(this.level, sectionKey, frame);
        }
    }

    @Inject(method = "onSectionRemoved", at = @At("HEAD"), require = 0)
    private void director$onSodiumSectionRemoved(int x, int y, int z, CallbackInfo ci) {
        if (this.level != null) {
            WholeContainerRenderSections.getInstance().onSodiumSectionUnloaded(
                    this.level, ChunkSectionPos.asLong(x, y, z));
        }
    }

    @Inject(method = "destroy", at = @At("HEAD"), require = 0)
    private void director$onSodiumDestroy(CallbackInfo ci) {
        if (this.level != null) {
            WholeContainerRenderSections.getInstance().onSodiumRendererDestroyed(this.level);
        }
    }
}
