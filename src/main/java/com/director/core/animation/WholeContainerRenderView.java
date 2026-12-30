package com.director.core.animation;

import com.director.core.container.visibility.BlockVisualStateManager;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.BlockRenderView;
import net.minecraft.world.LightType;
import net.minecraft.world.World;
import net.minecraft.world.biome.ColorResolver;
import net.minecraft.world.chunk.light.LightingProvider;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.util.Map;

/** Snapshot neighbors for AO/culling, with light and biome sampling at the displayed world position. */
public final class WholeContainerRenderView implements BlockRenderView {
    private final BlockRenderView world;
    private final Object worldInstance;
    private final RegistryKey<World> levelKey;
    private final Map<BlockPos, BlockState> states;
    private final BlockPos origin;
    private final Matrix4f transform;
    private final Matrix3f normalTransform;
    private final boolean cullNeighbors;
    private final boolean worldCoordinates;
    public WholeContainerRenderView(BlockRenderView world, Map<BlockPos, BlockState> states,
            BlockPos origin, Matrix4f transform) {
        this(world, states, origin, transform, true);
    }
    public WholeContainerRenderView(BlockRenderView world, Map<BlockPos, BlockState> states,
            BlockPos origin, Matrix4f transform, boolean cullNeighbors) {
        this(world, states, origin, transform, cullNeighbors, false);
    }
    private WholeContainerRenderView(BlockRenderView world, Map<BlockPos, BlockState> states,
            BlockPos origin, Matrix4f transform, boolean cullNeighbors, boolean worldCoordinates) {
        this.cullNeighbors = cullNeighbors;
        this.world = world; this.states = states; this.origin = origin;
        this.worldInstance = world instanceof World ? world : null;
        this.levelKey = world instanceof World w ? w.getRegistryKey() : null;
        this.transform = new Matrix4f(transform);
        this.normalTransform = new Matrix3f(transform);
        this.worldCoordinates = worldCoordinates;
    }
    /** Shared whole-container pivot transform in absolute world coordinates. */
    public static WholeContainerRenderView forWorldTransform(BlockRenderView world, Map<BlockPos, BlockState> states,
            Matrix4f transform, boolean cullNeighbors) {
        return new WholeContainerRenderView(world, states, null, transform, cullNeighbors, true);
    }
    public boolean cullNeighbors() { return cullNeighbors; }
    public Matrix3f getNormalTransform() { return normalTransform; }
    private boolean isIndependentAnimatedBlock() { return !worldCoordinates && !cullNeighbors && origin != null; }
    public BlockPos displayedPosition(BlockPos pos) {
        if (!worldCoordinates && !cullNeighbors && origin != null) {
            // Independent per-block animation (may include scale/rotation): translate the block center
            // without shrinking neighbor offsets into the block's own interior (which breaks light/AO).
            var center = transform.transformPosition(new Vector3f(0.5f, 0.5f, 0.5f));
            int dx = pos.getX() - origin.getX();
            int dy = pos.getY() - origin.getY();
            int dz = pos.getZ() - origin.getZ();
            return BlockPos.ofFloored(
                    origin.getX() + (double) center.x + dx,
                    origin.getY() + (double) center.y + dy,
                    origin.getZ() + (double) center.z + dz);
        }
        var p = worldCoordinates
                ? transform.transformPosition(new Vector3f(
                        pos.getX() + 0.5f, pos.getY() + 0.5f, pos.getZ() + 0.5f))
                : transform.transformPosition(new Vector3f(
                        pos.getX() - origin.getX() + 0.5f, pos.getY() - origin.getY() + 0.5f,
                        pos.getZ() - origin.getZ() + 0.5f));
        return worldCoordinates
                ? BlockPos.ofFloored(p.x, p.y, p.z)
                : BlockPos.ofFloored(origin.getX() + (double) p.x, origin.getY() + (double) p.y,
                        origin.getZ() + (double) p.z);
    }
    @Override public BlockState getBlockState(BlockPos pos) {
        var state = states.get(pos);
        if (state != null) return state;
        if (isIndependentAnimatedBlock()) {
            // Independent flying/rotating blocks must not receive false grid AO from adjacent terrain blocks.
            return Blocks.AIR.getDefaultState();
        }
        BlockPos worldPos = displayedPosition(pos);
        // Suppressed real blocks are visually hidden and must not occlude or cast AO onto animated meshes.
        if (isSuppressed(worldPos)) return Blocks.AIR.getDefaultState();
        return world.getBlockState(worldPos);
    }
    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    @Override public BlockEntity getBlockEntity(BlockPos pos) { return world.getBlockEntity(displayedPosition(pos)); }
    @Override public int getHeight() { return world.getHeight(); }
    @Override public int getBottomY() { return world.getBottomY(); }
    @Override public float getBrightness(Direction direction, boolean shaded) {
        if (!shaded) return world.getBrightness(direction, false);
        var normal = transform.transformDirection(new Vector3f(
                direction.getOffsetX(), direction.getOffsetY(), direction.getOffsetZ())).normalize();
        // Interpolate face shading continuously as the assembly rotates, matching native shading at rest.
        return normal.x * normal.x * world.getBrightness(normal.x >= 0 ? Direction.EAST : Direction.WEST, true)
                + normal.y * normal.y * world.getBrightness(normal.y >= 0 ? Direction.UP : Direction.DOWN, true)
                + normal.z * normal.z * world.getBrightness(normal.z >= 0 ? Direction.SOUTH : Direction.NORTH, true);
    }
    @Override public LightingProvider getLightingProvider() { return world.getLightingProvider(); }
    @Override public int getLightLevel(LightType type, BlockPos pos) {
        if (isIndependentAnimatedBlock()) {
            BlockPos center = displayedPosition(origin);
            int light = world.getLightLevel(type, center);
            if (light == 0 && (isSuppressed(center) || isOpaqueBlock(center))) {
                return sampleUnsuppressedLight(type, center);
            }
            return light;
        }
        BlockPos worldPos = displayedPosition(pos);
        int light = world.getLightLevel(type, worldPos);
        if (light == 0 && isSuppressed(worldPos)) {
            return sampleUnsuppressedLight(type, worldPos);
        }
        return light;
    }

    private boolean isOpaqueBlock(BlockPos worldPos) {
        BlockState worldState = world.getBlockState(worldPos);
        return worldState != null && worldState.isOpaqueFullCube();
    }

    private boolean isSuppressed(BlockPos worldPos) {
        return BlockVisualStateManager.hasAnyWorldSuppressedFast()
                && BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(worldInstance, levelKey, worldPos);
    }

    private int sampleUnsuppressedLight(LightType type, BlockPos center) {
        BlockPos.Mutable probe = new BlockPos.Mutable();
        AnimationLightSampler.LightSample sample = AnimationLightSampler.sampleCompensatedLight(
                new AnimationLightSampler.LightGrid() {
                    @Override
                    public boolean inBounds(int px, int py, int pz) {
                        return py >= world.getBottomY() && py < world.getTopYInclusive() + 1;
                    }

                    @Override
                    public boolean isSuppressed(int px, int py, int pz) {
                        return BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(worldInstance, levelKey, px, py, pz);
                    }

                    @Override
                    public boolean isOpaqueOccluder(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return world.getBlockState(probe).isOpaqueFullCube();
                    }

                    @Override
                    public int getBlockLight(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return world.getLightLevel(LightType.BLOCK, probe);
                    }

                    @Override
                    public int getSkyLight(int px, int py, int pz) {
                        probe.set(px, py, pz);
                        return world.getLightLevel(LightType.SKY, probe);
                    }
                },
                center.getX(), center.getY(), center.getZ(), 0, AnimationLightSampler.DEFAULT_MAX_UP_SCAN,
                world instanceof World w && w.getDimension().hasSkyLight());
        return type == LightType.SKY ? sample.skyLight() : sample.blockLight();
    }
    @Override public int getBaseLightLevel(BlockPos pos, int darkness) { return world.getBaseLightLevel(displayedPosition(pos), darkness); }
    @Override public int getColor(BlockPos pos, ColorResolver resolver) { return world.getColor(displayedPosition(pos), resolver); }
}
