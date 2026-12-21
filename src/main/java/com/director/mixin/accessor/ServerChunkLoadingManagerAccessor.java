package com.director.mixin.accessor;

import net.minecraft.server.network.ChunkFilter;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerChunkLoadingManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes integrated-server chunk watch streaming for singleplayer video exports so
 * distant chunks around a moving timeline camera load and stream to the client without
 * moving the player entity.
 */
@Mixin(ServerChunkLoadingManager.class)
public interface ServerChunkLoadingManagerAccessor {
    @Invoker("getViewDistance")
    int director$getViewDistance(ServerPlayerEntity player);

    @Invoker("sendWatchPackets")
    void director$sendWatchPackets(ServerPlayerEntity player, ChunkFilter chunkFilter);

    @Invoker("sendWatchPackets")
    void director$sendWatchPackets(ServerPlayerEntity player);
}
