package com.director.mixin.accessor;

import net.minecraft.client.render.BuiltChunkStorage;
import net.minecraft.client.render.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(WorldRenderer.class)
public interface LightWorldRendererAccessor {
    @Accessor("chunks") BuiltChunkStorage director$getLightChunkStorage();
    @Invoker("scheduleChunkRender") void director$scheduleLightChunkRender(int x, int y, int z, boolean important);
}
