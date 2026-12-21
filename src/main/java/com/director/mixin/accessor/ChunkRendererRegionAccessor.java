package com.director.mixin.accessor;

import net.minecraft.client.render.chunk.ChunkRendererRegion;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * DIR-066-03: Exposes {@link ChunkRendererRegion}'s immutable task-bound {@link World}
 * so Vanilla background chunk-meshing hooks never read a stale or switched
 * {@code MinecraftClient.getInstance().world}.
 */
@Mixin(ChunkRendererRegion.class)
public interface ChunkRendererRegionAccessor {
    @Accessor("world")
    World director$getWorld();
}
