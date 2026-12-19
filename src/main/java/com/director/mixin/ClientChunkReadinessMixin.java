package com.director.mixin;

import com.director.core.container.visibility.ClientSectionInvalidation;
import net.minecraft.block.BlockState;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Observe actual chunk writes, including network updates that bypass ClientWorld#setBlockState. */
@Mixin(WorldChunk.class)
public abstract class ClientChunkReadinessMixin {
    @Inject(method = "setBlockState(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/BlockState;I)Lnet/minecraft/block/BlockState;",
            at = @At("RETURN"))
    private void director$invalidateReadiness(BlockPos pos, BlockState state, int flags,
            CallbackInfoReturnable<BlockState> cir) {
        var world = ((WorldChunk) (Object) this).getWorld();
        if (world instanceof ClientWorld && cir.getReturnValue() != null) {
            ClientSectionInvalidation.getInstance().invalidateBlock(world, pos);
            // DIR-036: never run season invalidate from the hot setBlockState path.
            // Per-write hooks re-entered during season/container restore, orphaned snow ownership
            // in container regions, and could ConcurrentModification during close.
            // Terrain invalidation is deferred/coalesced via SeasonWorldEffects.
            com.director.season.SeasonWorldEffects.noteExternalBlockWrite(pos);
        }
    }
}
