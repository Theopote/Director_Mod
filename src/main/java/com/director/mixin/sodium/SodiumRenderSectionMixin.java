package com.director.mixin.sodium;

import com.director.compat.SodiumRenderCompatState;
import com.director.compat.SodiumRenderSectionAccess;
import com.director.core.animation.WholeContainerRenderSections;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.ChunkSectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * DIR-062-05: Observes {@code RenderSection#setLastUploadFrame(int)} which Sodium 0.7.3 invokes
 * on the render thread inside {@code RenderSectionManager#processChunkBuildResults} strictly AFTER
 * {@code RenderRegionManager#uploadResults} and {@code updateSectionInfo} have completed (covering
 * both non-empty and empty demolished meshes).
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.RenderSection", remap = false)
public class SodiumRenderSectionMixin implements SodiumRenderSectionAccess {
    @Shadow private int chunkX;
    @Shadow private int chunkY;
    @Shadow private int chunkZ;

    @Unique
    private ClientWorld director$world;

    @Override public int director$getChunkX() { return this.chunkX; }
    @Override public int director$getChunkY() { return this.chunkY; }
    @Override public int director$getChunkZ() { return this.chunkZ; }
    @Override public void director$setWorld(ClientWorld world) { this.director$world = world; }
    @Override public ClientWorld director$getWorld() { return this.director$world; }

    @Inject(method = "setLastUploadFrame", at = @At("TAIL"), require = 0)
    private void director$onSodiumSetLastUploadFrame(int frame, CallbackInfo ci) {
        SodiumRenderCompatState.confirmUploadAckExecuted();
        ClientWorld w = this.director$world;
        if (w == null) {
            return;
        }
        long sectionKey = ChunkSectionPos.asLong(this.chunkX, this.chunkY, this.chunkZ);
        WholeContainerRenderSections.getInstance().onSodiumSectionUploaded(w, sectionKey, frame);
    }

    @Inject(method = "delete", at = @At("HEAD"), require = 0)
    private void director$onSodiumSectionDelete(CallbackInfo ci) {
        this.director$world = null;
    }
}
