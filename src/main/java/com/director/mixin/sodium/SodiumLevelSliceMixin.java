package com.director.mixin.sodium;

import com.director.compat.SodiumLevelSliceAccess;
import com.director.compat.SodiumRenderCompatState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;

/**
 * DIR-061-02 / DIR-061-05: Exposes Sodium {@code LevelSlice}'s immutable task-bound
 * {@code ClientWorld} reference and valid {@code BlockBox} volume to Director's worker-thread
 * suppression and light mixins.
 */
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.world.LevelSlice", remap = false)
public class SodiumLevelSliceMixin implements SodiumLevelSliceAccess {
    @Shadow
    private ClientWorld level;

    @Shadow
    private BlockBox volume;

    @Override
    public ClientWorld director$getClientWorld() {
        SodiumRenderCompatState.confirmLevelSliceExecuted();
        return this.level;
    }

    @Override
    public BlockBox director$getVolume() {
        return this.volume;
    }
}
