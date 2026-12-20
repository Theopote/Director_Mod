package com.director.compat;

import net.minecraft.client.world.ClientWorld;

/**
 * Duck interface mixed into Sodium's {@code RenderSection} so Director can correlate
 * {@code RenderSectionManager#createRebuildTask} and {@code RenderSection#setLastUploadFrame}
 * with exact {@code (ClientWorld, sectionKey, submitFrame)} identity without Sodium compile
 * dependencies (DIR-062-05).
 */
public interface SodiumRenderSectionAccess {
    int director$getChunkX();

    int director$getChunkY();

    int director$getChunkZ();

    void director$setWorld(ClientWorld world);

    ClientWorld director$getWorld();
}
