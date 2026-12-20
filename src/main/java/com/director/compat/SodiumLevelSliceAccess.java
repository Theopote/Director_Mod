package com.director.compat;

import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockBox;

/**
 * Duck interface mixed into Sodium's {@code LevelSlice} so background chunk-meshing workers can
 * read the exact {@link ClientWorld} instance and valid {@link BlockBox} volume belonging to the
 * meshing task without touching {@code MinecraftClient.getInstance().world} or catching
 * {@code RuntimeException} for bounds control (DIR-061-02 / DIR-061-05).
 */
public interface SodiumLevelSliceAccess {
    ClientWorld director$getClientWorld();

    BlockBox director$getVolume();
}
