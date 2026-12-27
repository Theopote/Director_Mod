package com.director.actor.path;

import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.World;

import java.util.OptionalDouble;

/**
 * Stateless, deterministic solid-surface evaluator for actor ground-following movement.
 *
 * <p>Resolves the supporting collision surface Y for a given {@code (x, z, refY)} using
 * Minecraft's real block collision shapes ({@link BlockState#getCollisionShape}), so solid
 * blocks, stairs, slabs, and thick snow support the actor while non-collidable decorations
 * (grass, flowers, torches, vines, banners, open doors) are walked right through.</p>
 *
 * <p>Because it uses a pure spatial 5-point foot kernel without any previous-frame state,
 * playback, scrubbing, reverse seeking, and video export are 100% deterministic.</p>
 */
public final class ActorSurfaceFollowEvaluator {

    /** Maximum upward climb from reference Y (climbs stairs/2-block slopes without snapping indoor actors onto roofs). */
    public static final double DEFAULT_MAX_STEP_UP = 2.5;
    /** Maximum downward drop search from reference Y. */
    public static final double DEFAULT_MAX_DROP_DOWN = 8.0;
    /** Wide rescue upward search when the local window finds no walkable surface (e.g. buried in a hill). */
    public static final double FALLBACK_MAX_STEP_UP = 32.0;
    /** Wide rescue downward search when the local window finds no walkable surface (e.g. floating high above ground). */
    public static final double FALLBACK_MAX_DROP_DOWN = 64.0;
    /** Foot kernel sampling radius for smooth stair/slope transitions. */
    public static final double FOOT_SAMPLE_RADIUS = 0.25;
    /** Max height delta between center and perimeter sample to blend (prevents cliff edges from pulling actor down). */
    private static final double PERIMETER_BLEND_LIMIT = 1.25;

    private ActorSurfaceFollowEvaluator() {
    }

    @FunctionalInterface
    public interface SurfaceQuery {
        OptionalDouble findSurfaceY(double x, double z, double refY, double maxStepUp, double maxDropDown);
    }

    /**
     * Computes a deterministic surface-aligned Y coordinate for {@code (x, z)} near {@code refY}.
     * Falls back to {@code refY} if no solid supporting surface exists within the search window.
     */
    public static double evaluateSurfaceY(double x, double z, double refY, SurfaceQuery query) {
        return evaluateSurfaceY(x, z, refY, DEFAULT_MAX_STEP_UP, DEFAULT_MAX_DROP_DOWN, query);
    }

    public static double evaluateSurfaceY(double x, double z, double refY,
                                          double maxStepUp, double maxDropDown,
                                          SurfaceQuery query) {
        if (query == null || !Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(refY)) {
            return refY;
        }
        OptionalDouble center = query.findSurfaceY(x, z, refY, maxStepUp, maxDropDown);
        double[][] offsets = {
                {FOOT_SAMPLE_RADIUS, 0.0},
                {-FOOT_SAMPLE_RADIUS, 0.0},
                {0.0, FOOT_SAMPLE_RADIUS},
                {0.0, -FOOT_SAMPLE_RADIUS}
        };

        if (center.isEmpty()) {
            // If center is over a narrow gap, fall back to the closest valid perimeter sample.
            double bestY = Double.NaN;
            double bestDist = Double.POSITIVE_INFINITY;
            for (double[] off : offsets) {
                OptionalDouble sample = query.findSurfaceY(x + off[0], z + off[1], refY, maxStepUp, maxDropDown);
                if (sample.isPresent()) {
                    double d = Math.abs(sample.getAsDouble() - refY);
                    if (d < bestDist) {
                        bestDist = d;
                        bestY = sample.getAsDouble();
                    }
                }
            }
            return Double.isFinite(bestY) ? bestY : refY;
        }

        double centerY = center.getAsDouble();
        double weightedSum = centerY * 0.50;
        double totalWeight = 0.50;
        for (double[] off : offsets) {
            OptionalDouble sample = query.findSurfaceY(x + off[0], z + off[1], refY, maxStepUp, maxDropDown);
            if (sample.isPresent()) {
                double sy = sample.getAsDouble();
                if (Math.abs(sy - centerY) <= PERIMETER_BLEND_LIMIT) {
                    weightedSum += sy * 0.125;
                    totalWeight += 0.125;
                }
            }
        }
        return weightedSum / totalWeight;
    }

    /**
     * Two-stage column search: first checks {@code [refY - maxDropDown, refY + maxStepUp]} so indoor
     * actors stay on their floor instead of snapping onto roofs; if no walkable surface exists in that
     * local window (e.g. actor is floating high above ground or buried inside a tall hill during large-group
     * placement/dragging), falls back to a wide rescue window {@code [refY - 64, refY + 32]}.
     */
    static OptionalDouble findSurfaceWithFallback(double x, double z, double refY,
                                                  double maxStepUp, double maxDropDown,
                                                  SurfaceQuery windowQuery) {
        OptionalDouble local = windowQuery.findSurfaceY(x, z, refY, maxStepUp, maxDropDown);
        if (local.isPresent()) return local;
        double wideUp = Math.max(maxStepUp, FALLBACK_MAX_STEP_UP);
        double wideDown = Math.max(maxDropDown, FALLBACK_MAX_DROP_DOWN);
        if (wideUp <= maxStepUp && wideDown <= maxDropDown) return OptionalDouble.empty();
        return windowQuery.findSurfaceY(x, z, refY, wideUp, wideDown);
    }

    /** Creates a {@link SurfaceQuery} backed by a live Minecraft {@link World}'s block collision shapes. */
    public static SurfaceQuery worldQuery(World world) {
        if (world == null) return null;
        SurfaceQuery singleWindow = (x, z, refY, maxStepUp, maxDropDown) -> {
            int bx = (int) Math.floor(x);
            int bz = (int) Math.floor(z);
            int topY = Math.min(world.getTopYInclusive(), (int) Math.floor(refY + maxStepUp));
            int bottomY = Math.max(world.getBottomY(), (int) Math.floor(refY - maxDropDown));
            if (topY < bottomY) return OptionalDouble.empty();

            BlockPos.Mutable pos = new BlockPos.Mutable();
            BlockPos.Mutable headPos = new BlockPos.Mutable();
            double bestY = Double.NaN;
            double bestDist = Double.POSITIVE_INFINITY;

            for (int by = topY; by >= bottomY; by--) {
                pos.set(bx, by, bz);
                BlockState state = world.getBlockState(pos);
                VoxelShape shape = state.getCollisionShape(world, pos);
                if (shape.isEmpty()) continue; // Grass, flowers, torches, vines, banners, air -> walk through

                double maxY = shape.getMax(Direction.Axis.Y);
                if (!Double.isFinite(maxY) || maxY <= 0.0) continue;
                double surfaceY = by + maxY;
                if (surfaceY > refY + maxStepUp || surfaceY < refY - maxDropDown) continue;

                // Ensure standing headroom above surfaceY so we never snap inside solid walls or 1-block crawlspaces
                if (!hasHeadroom(world, bx, bz, by, surfaceY, headPos)) continue;

                double dist = Math.abs(surfaceY - refY);
                if (dist < bestDist - 1e-4 || (Math.abs(dist - bestDist) <= 1e-4 && surfaceY > bestY)) {
                    bestDist = dist;
                    bestY = surfaceY;
                }
            }
            return Double.isFinite(bestY) ? OptionalDouble.of(bestY) : OptionalDouble.empty();
        };
        return (x, z, refY, maxStepUp, maxDropDown) ->
                findSurfaceWithFallback(x, z, refY, maxStepUp, maxDropDown, singleWindow);
    }

    private static boolean hasHeadroom(World world, int bx, int bz, int supportBy, double surfaceY, BlockPos.Mutable tmp) {
        int footBlockY = (int) Math.floor(surfaceY + 0.15);
        int headBlockY = (int) Math.floor(surfaceY + 1.15);
        if (footBlockY != supportBy && isSolidBlocking(world, tmp.set(bx, footBlockY, bz))) {
            return false;
        }
        if (headBlockY != supportBy && headBlockY != footBlockY && isSolidBlocking(world, tmp.set(bx, headBlockY, bz))) {
            return false;
        }
        return true;
    }

    private static boolean isSolidBlocking(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        VoxelShape shape = state.getCollisionShape(world, pos);
        if (shape.isEmpty()) return false;
        double thickness = shape.getMax(Direction.Axis.Y) - shape.getMin(Direction.Axis.Y);
        return thickness >= 0.85;
    }

    /** Computes route jump arc height at {@code time}, or 0 if not currently jumping. */
    public static double sampleRouteJumpOffset(com.director.timeline.model.entity.ActorRouteClip route, float time) {
        if (route == null || route.getJumpDuration() <= 0f || route.getJumpHeight() <= 0f) return 0.0;
        float rel = time - route.getStartTime() - route.getJumpStart();
        if (rel <= 0f || rel >= route.getJumpDuration()) return 0.0;
        double u = rel / route.getJumpDuration();
        return 4.0 * u * (1.0 - u) * route.getJumpHeight();
    }
}
