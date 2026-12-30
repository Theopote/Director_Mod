package com.director.client.renderer;

import java.util.Map;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import net.minecraft.world.biome.ColorResolver;
import net.minecraft.world.chunk.light.LightingProvider;

/** Only substitute planned states. Lighting stays on the real world until the server commits. */
record ReplacementRenderView(BlockRenderView world, Map<BlockPos,BlockState> targets) implements BlockRenderView {
    @Override public BlockState getBlockState(BlockPos pos) {
        var target=targets.get(pos);
        return target!=null ? target : world.getBlockState(pos);
    }
    @Override public FluidState getFluidState(BlockPos pos) {
        var target=targets.get(pos);
        return target!=null ? target.getFluidState() : world.getFluidState(pos);
    }
    @Override public BlockEntity getBlockEntity(BlockPos pos) {
        return targets.containsKey(pos) ? null : world.getBlockEntity(pos);
    }
    @Override public int getHeight() { return world.getHeight(); }
    @Override public int getBottomY() { return world.getBottomY(); }
    @Override public float getBrightness(Direction side,boolean shaded) { return world.getBrightness(side,shaded); }
    @Override public LightingProvider getLightingProvider() { return world.getLightingProvider(); }
    @Override public int getLightLevel(LightType type,BlockPos pos) { return world.getLightLevel(type,pos); }
    @Override public int getBaseLightLevel(BlockPos pos,int darkness) { return world.getBaseLightLevel(pos,darkness); }
    @Override public int getColor(BlockPos pos,ColorResolver resolver) { return world.getColor(pos,resolver); }
}
