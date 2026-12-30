package com.director.core.animation;

import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import net.minecraft.world.biome.ColorResolver;
import net.minecraft.world.chunk.light.LightingProvider;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class WholeContainerRenderViewTest {
    static class World implements BlockRenderView {
        BlockPos sampled;
        public BlockState getBlockState(BlockPos p) { sampled = p; return null; }
        public FluidState getFluidState(BlockPos p) { return null; }
        public BlockEntity getBlockEntity(BlockPos p) { sampled = p; return null; }
        public int getHeight() { return 384; }
        public int getBottomY() { return -64; }
        public float getBrightness(Direction d, boolean shaded) {
            if (!shaded) return 1;
            return d == Direction.UP ? 1 : d == Direction.DOWN ? 0.5f : 0.8f;
        }
        public LightingProvider getLightingProvider() { return null; }
        public int getLightLevel(LightType t, BlockPos p) { sampled = p; return 12; }
        public int getBaseLightLevel(BlockPos p, int darkness) { sampled = p; return 12 - darkness; }
        public int getColor(BlockPos p, ColorResolver r) { sampled = p; return 0x123456; }
    }
    @Test void movingAssemblySamplesLightsBiomeAndExternalNeighborsAtDisplayedPosition() {
        var world = new World();
        var origin = new BlockPos(-20, 30, 40);
        var transform = new Matrix4f().translation(8, -2, 3);
        var view = new WholeContainerRenderView(world, Map.of(), origin, transform);
        transform.identity(); // the render view owns a stable matrix copy
        var source = origin.add(1, 2, 3);
        var displayed = source.add(8, -2, 3);
        assertEquals(displayed, view.displayedPosition(source));
        assertEquals(12, view.getLightLevel(LightType.SKY, source));
        assertEquals(displayed, world.sampled);
        assertEquals(10, view.getBaseLightLevel(source, 2));
        assertEquals(displayed, world.sampled);
        assertEquals(0x123456, view.getColor(source, null));
        assertEquals(displayed, world.sampled);
        view.getBlockState(source);
        assertEquals(displayed, world.sampled);
    }
    @Test void sharedWorldTransformSamplesEveryBlockThroughTheAssemblyPivot() {
        var world = new World();
        var pivot = new net.minecraft.util.math.Vec3d(10, 20, 30);
        var frame = new com.director.core.animation.WholeContainerAnimation.Frame(
                false, true, true, 0.5f, 1, 0, 0, 0, 0, 0, 90);
        var view = WholeContainerRenderView.forWorldTransform(world, Map.of(),
                frame.worldTransform(pivot), true);
        var source = new BlockPos(9, 20, 30);
        assertEquals(new BlockPos(9, 19, 30), view.displayedPosition(source));
        view.getBlockEntity(source);
        assertEquals(new BlockPos(9, 19, 30), world.sampled);
        var normal = view.getNormalTransform().transform(new org.joml.Vector3f(1, 0, 0));
        assertEquals(0, normal.x, 0.000001f);
        assertEquals(1, normal.y, 0.000001f);
        assertEquals(0, normal.z, 0.000001f);
    }

    @Test void identityKeepsNativeShadingAndRotationChangesFaceShadingSmoothly() {
        var world = new World();
        var resting = new WholeContainerRenderView(world, Map.of(), BlockPos.ORIGIN, new Matrix4f());
        for (var direction : Direction.values())
            assertEquals(world.getBrightness(direction, true), resting.getBrightness(direction, true));
        var rotated = new WholeContainerRenderView(world, Map.of(), BlockPos.ORIGIN,
                new Matrix4f().rotateZ((float) Math.PI));
        assertEquals(0.5f, rotated.getBrightness(Direction.UP, true), 0.000001);
        assertEquals(1, rotated.getBrightness(Direction.UP, false));
        var halfTurn = new WholeContainerRenderView(world, Map.of(), BlockPos.ORIGIN,
                new Matrix4f().rotateZ((float) Math.PI / 4));
        assertEquals(0.9f, halfTurn.getBrightness(Direction.UP, true), 0.000001);
    }

    @Test void independentAnimatedBlockSamplesCenterLightInsteadOfAdjacentDarkWall() {
        BlockPos origin = new BlockPos(10, 64, 10);
        BlockPos displayedCenter = new BlockPos(10, 66, 10);
        BlockPos wallAbove = origin.up();
        BlockPos wallSide = origin.west();
        World pitWorld = new World() {
            @Override public int getLightLevel(LightType t, BlockPos p) {
                sampled = p;
                // Only the displayed center is open air (light=15); adjacent solid walls have light=0
                return p.equals(displayedCenter) ? 15 : 0;
            }
        };
        var transform = new Matrix4f().translation(0f, 2f, 0f).rotateY(0.7f);
        var independentView = new WholeContainerRenderView(pitWorld, Map.of(), origin, transform, false);

        assertEquals(15, independentView.getLightLevel(LightType.SKY, wallAbove),
                "Independent animated block must sample center light instead of dark adjacent wall above");
        assertEquals(displayedCenter, pitWorld.sampled);
        assertEquals(15, independentView.getLightLevel(LightType.BLOCK, wallSide),
                "Independent animated block must sample center light instead of dark adjacent wall on side");
        assertEquals(displayedCenter, pitWorld.sampled);

        // Resting/whole-assembly views (cullNeighbors=true) keep per-neighbor world sampling for native AO
        var staticView = new WholeContainerRenderView(pitWorld, Map.of(), origin, new Matrix4f().translation(0f, 2f, 0f), true);
        assertEquals(0, staticView.getLightLevel(LightType.SKY, wallAbove));
        assertEquals(displayedCenter.up(), pitWorld.sampled);
    }
}
