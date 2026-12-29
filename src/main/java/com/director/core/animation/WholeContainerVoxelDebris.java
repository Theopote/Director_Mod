package com.director.core.animation;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

/**
 * Pure, analytical, 100% deterministic 3D voxel debris physics sampler for whole-container animations (Plan B).
 * <p>
 * Unlike vanilla particles, every shard's world position, 3D tumble rotation, ground bounces, and
 * end-of-life shrink-out are computed directly as a closed-form function of {@code currentTime - triggerTime}.
 * Consequently, 3D debris supports forward playback, backward scrubbing, arbitrary timeline seeking,
 * and frame-accurate offline video export at any FPS with zero drift.
 */
public final class WholeContainerVoxelDebris {

    public static final int MAX_SHARDS = 72;
    private static final double GRAVITY = 22.0;
    private static final double BOUNCE_RESTITUTION = 0.42;
    private static final double BOUNCE_FRICTION = 0.68;
    private static final double SPIN_DAMPING = 0.55;

    public record ShardPose(
            BlockPos sourcePos,
            double x, double y, double z,
            float rotX, float rotY, float rotZ,
            float scale) {}

    private record Edge(BlockPos source, Direction direction) {}

    private WholeContainerVoxelDebris() {}

    /**
     * Analytically samples all visible 3D debris shards at {@code currentTime}.
     * Returns an empty list if outside {@code [triggerTime, triggerTime + effectDuration]} or disabled.
     */
    public static List<ShardPose> sample(
            List<BlockPos> blocks,
            WholeContainerAnimationConfig settings,
            long seed,
            float triggerTime,
            float currentTime) {
        if (blocks == null || blocks.isEmpty() || settings == null
                || !settings.isDebris3dEnabled()
                || settings.getDebrisRatio() <= 0f
                || !Float.isFinite(triggerTime) || !Float.isFinite(currentTime)) {
            return List.of();
        }
        float duration = settings.getEffectDuration();
        double elapsed = currentTime - triggerTime;
        if (elapsed < 0.0 || elapsed > duration + 1e-4) {
            return List.of();
        }

        List<BlockPos> sorted = blocks.stream()
                .sorted(Comparator.comparingLong(BlockPos::asLong))
                .toList();
        var occupied = new HashSet<>(sorted);

        int bottomY = Integer.MAX_VALUE;
        for (BlockPos p : sorted) {
            if (p.getY() < bottomY) bottomY = p.getY();
        }

        List<Edge> exteriorEdges = new ArrayList<>();
        int footprintSize = 0;
        for (BlockPos p : sorted) {
            if (p.getY() == bottomY) footprintSize++;
            for (Direction dir : Direction.Type.HORIZONTAL) {
                if (!occupied.contains(p.offset(dir))) {
                    exteriorEdges.add(new Edge(p, dir));
                }
            }
        }
        if (exteriorEdges.isEmpty()) {
            for (BlockPos p : sorted) exteriorEdges.add(new Edge(p, Direction.NORTH));
        }

        float volumeScale = WholeContainerCinematicBurst.computeVolumeScale(sorted.size(), footprintSize);
        // Allow standalone 3D debris even when dustIntensity is turned down to 0 to silence vanilla smoke
        float intensity = settings.getDustIntensity() > 0f ? settings.getDustIntensity() : 1.5f;
        double spread = Math.max(0.35, settings.getDustSpread());
        float debrisWeight = Math.max(0.25f, settings.getDebrisRatio());

        int count = Math.clamp(
                (int) Math.round(9.0 * Math.sqrt(Math.max(1, exteriorEdges.size())) * Math.min(2.5f, intensity * 0.65f) * debrisWeight),
                10, MAX_SHARDS);

        Random rng = new Random(seed ^ 0x517CC1B727220A95L);
        List<ShardPose> poses = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            Edge e = exteriorEdges.get(rng.nextInt(exteriorEdges.size()));
            BlockPos src = e.source();

            // Slight staggered launch within first 10% of duration for natural explosion feel
            double launchDelay = rng.nextDouble() * Math.min(0.14, duration * 0.12);
            double shardLife = duration * (0.72 + rng.nextDouble() * 0.28) - launchDelay;
            double baseScale = Math.clamp((0.24 + rng.nextDouble() * 0.28) * Math.min(1.35, 0.85 + volumeScale * 0.22), 0.20, 0.66);

            double outDir = 0.7 + rng.nextDouble() * 0.8;
            double tanDir = (rng.nextDouble() - 0.5) * 1.4;
            double dirX = e.direction().getOffsetX() * outDir + e.direction().getOffsetZ() * tanDir;
            double dirZ = e.direction().getOffsetZ() * outDir + e.direction().getOffsetX() * tanDir;
            double dirLen = Math.hypot(dirX, dirZ);
            if (dirLen > 1e-4) {
                dirX /= dirLen;
                dirZ /= dirLen;
            }

            double horizSpeed = (2.4 + rng.nextDouble() * 4.8) * Math.sqrt(spread) * Math.min(1.6, volumeScale * 0.85);
            double vx0 = dirX * horizSpeed;
            double vz0 = dirZ * horizSpeed;
            double vy0 = (4.2 + rng.nextDouble() * 6.8) * Math.min(1.55, 0.85 + volumeScale * 0.35);

            double startX = src.getX() + 0.5 + dirX * 0.35;
            double startY = Math.max(bottomY + baseScale * 0.55, src.getY() + 0.25 + rng.nextDouble() * 0.65);
            double startZ = src.getZ() + 0.5 + dirZ * 0.35;

            double spinX = (rng.nextDouble() - 0.5) * 720.0;
            double spinY = (rng.nextDouble() - 0.5) * 720.0;
            double spinZ = (rng.nextDouble() - 0.5) * 720.0;
            double initRotX = rng.nextDouble() * 360.0;
            double initRotY = rng.nextDouble() * 360.0;
            double initRotZ = rng.nextDouble() * 360.0;

            double t = elapsed - launchDelay;
            if (t < 0.0 || shardLife <= 0.05 || t > shardLife) {
                continue;
            }

            // Smooth shrink-out during final 25% of each shard's lifetime
            double lifeProgress = t / shardLife;
            float fadeScale = 1.0f;
            if (lifeProgress > 0.75) {
                double u = Math.clamp((lifeProgress - 0.75) / 0.25, 0.0, 1.0);
                fadeScale = (float) (1.0 - (u * u * (3.0 - 2.0 * u)));
            }
            float finalScale = (float) (baseScale * fadeScale);
            if (finalScale <= 0.01f) {
                continue;
            }

            double floorY = bottomY + finalScale * 0.5;
            ShardPose pose = evaluateBallisticPose(
                    src, startX, startY, startZ, floorY,
                    vx0, vy0, vz0,
                    initRotX, initRotY, initRotZ,
                    spinX, spinY, spinZ,
                    t, finalScale);
            poses.add(pose);
        }

        return List.copyOf(poses);
    }

    private static ShardPose evaluateBallisticPose(
            BlockPos src,
            double x0, double y0, double z0, double floorY,
            double vx, double vy, double vz,
            double rx, double ry, double rz,
            double sx, double sy, double sz,
            double t, float scale) {

        double x = x0;
        double y = Math.max(floorY, y0);
        double z = z0;
        double rem = t;

        // Up to 2 realistic ground bounces
        for (int bounce = 0; bounce < 3; bounce++) {
            double h = Math.max(0.0, y - floorY);
            double disc = vy * vy + 2.0 * GRAVITY * h;
            double tHit = (vy + Math.sqrt(Math.max(0.0, disc))) / GRAVITY;

            if (rem <= tHit || bounce == 2) {
                double dt = Math.min(rem, tHit);
                x += vx * dt;
                z += vz * dt;
                y = Math.max(floorY, y + vy * dt - 0.5 * GRAVITY * dt * dt);
                rx += sx * dt;
                ry += sy * dt;
                rz += sz * dt;

                // After final impact, settle on ground with decaying slide
                if (bounce == 2 && rem > tHit) {
                    double slideT = rem - tHit;
                    double damp = (1.0 - Math.exp(-5.0 * slideT)) / 5.0;
                    x += vx * 0.45 * damp;
                    z += vz * 0.45 * damp;
                    y = floorY;
                }
                break;
            }

            // Advance to impact point
            x += vx * tHit;
            z += vz * tHit;
            y = floorY;
            rx += sx * tHit;
            ry += sy * tHit;
            rz += sz * tHit;
            rem -= tHit;

            double impactSpeed = Math.abs(vy - GRAVITY * tHit);
            vy = impactSpeed * BOUNCE_RESTITUTION;
            vx *= BOUNCE_FRICTION;
            vz *= BOUNCE_FRICTION;
            sx *= SPIN_DAMPING;
            sy *= SPIN_DAMPING;
            sz *= SPIN_DAMPING;
            if (vy < 0.6) {
                // Too slow to bounce again: slide & rest on ground
                double damp = (1.0 - Math.exp(-5.0 * rem)) / 5.0;
                x += vx * damp;
                z += vz * damp;
                y = floorY;
                break;
            }
        }

        return new ShardPose(src, x, y, z, (float) rx, (float) ry, (float) rz, scale);
    }
}
