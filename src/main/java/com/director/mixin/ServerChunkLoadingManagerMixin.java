package com.director.mixin;

import com.director.export.video.ExportCameraChunkStreamer;
import net.minecraft.server.network.ChunkFilter;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerChunkLoadingManager;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * DIR-069-04: Prevents Vanilla's per-tick {@code tickEntityMovement() -> sendWatchPackets(player)}
 * from overwriting Director's active export-camera {@link ChunkFilter} back to the stationary
 * player's chunk during singleplayer video export.
 *
 * <p>Strictly scoped to the exact {@link ServerWorld} and {@link ServerPlayerEntity} owned by the
 * active export session; zero-cost no-op outside export or after {@code release()}.</p>
 */
@Mixin(ServerChunkLoadingManager.class)
public abstract class ServerChunkLoadingManagerMixin {
    @Shadow
    @Final
    ServerWorld world;

    @Shadow
    abstract int getViewDistance(ServerPlayerEntity player);

    @Shadow
    private void sendWatchPackets(ServerPlayerEntity player, ChunkFilter chunkFilter) {
        throw new AssertionError();
    }

    @Inject(
            method = "sendWatchPackets(Lnet/minecraft/server/network/ServerPlayerEntity;)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void director$preserveExportCameraWatchFilter(ServerPlayerEntity player, CallbackInfo ci) {
        if (player == null) {
            return;
        }
        ExportCameraChunkStreamer.ChunkCoord override = ExportCameraChunkStreamer.getInstance()
                .resolveActiveWatchOverride(this.world, player.getUuid());
        if (override == null) {
            return;
        }
        ChunkPos center = new ChunkPos(override.x(), override.z());
        int viewDistance = this.getViewDistance(player);
        ChunkFilter current = player.getChunkFilter();
        if (current instanceof ChunkFilter.Cylindrical cylindrical
                && cylindrical.center().equals(center)
                && cylindrical.viewDistance() == viewDistance) {
            ci.cancel();
            return;
        }
        this.sendWatchPackets(player, ChunkFilter.cylindrical(center, viewDistance));
        ci.cancel();
    }
}
