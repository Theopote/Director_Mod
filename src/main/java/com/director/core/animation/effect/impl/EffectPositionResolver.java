package com.director.core.animation.effect.impl;

import com.director.core.animation.BlockAnimationSnapshot;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.Random;

/**
 * Shared spatial &amp; deterministic-RNG helper for per-block visual effects.
 * <p>
 * Phase 2.10-F.2 (F0-P1-03, F0-P2-03):
 * <ul>
 *   <li>Computes the animated virtual block's visual center from {@link BlockAnimationSnapshot#getTransform()}
 *       with a safe fallback to {@link BlockAnimationSnapshot#getPos()} when no transform is present or
 *       when matrix values are non-finite.</li>
 *   <li>Provides a unified deterministic seed ({@code pos.asLong() ^ (long) (t * 1_000_000L)}) across
 *       all 6 block effects so preview and export emit consistent spatial patterns.</li>
 * </ul>
 */
public final class EffectPositionResolver {

    private EffectPositionResolver() {}

    /**
     * Resolves the animated block's visual center in world coordinates.
     */
    public static Vec3d resolveBlockCenter(BlockAnimationSnapshot snapshot) {
        if (snapshot == null || snapshot.getPos() == null) {
            return Vec3d.ZERO;
        }
        BlockPos basePos = snapshot.getPos();
        Matrix4f shared = snapshot.getSharedWorldTransform();
        if (shared != null) {
            Vector4f worldCenter = new Vector4f(
                    basePos.getX() + 0.5f,
                    basePos.getY() + 0.5f,
                    basePos.getZ() + 0.5f,
                    1.0f);
            worldCenter.mul(shared);
            if (Double.isFinite(worldCenter.x()) && Double.isFinite(worldCenter.y()) && Double.isFinite(worldCenter.z())) {
                return new Vec3d(worldCenter.x(), worldCenter.y(), worldCenter.z());
            }
        }
        MatrixStack transform = snapshot.getTransform();
        if (transform != null) {
            Matrix4f matrix = transform.peek().getPositionMatrix();
            Vector4f center = new Vector4f(0.5f, 0.5f, 0.5f, 1.0f);
            center.mul(matrix);
            double wx = basePos.getX() + center.x();
            double wy = basePos.getY() + center.y();
            double wz = basePos.getZ() + center.z();
            if (Double.isFinite(wx) && Double.isFinite(wy) && Double.isFinite(wz)) {
                return new Vec3d(wx, wy, wz);
            }
        }
        return new Vec3d(basePos.getX() + 0.5, basePos.getY() + 0.5, basePos.getZ() + 0.5);
    }

    /**
     * Resolves the animated block's bottom-center anchor in world coordinates plus a world-up {@code yOffset}.
     * Using {@code center.y - 0.5 + yOffset} ensures ground-plane effects (dust, ripple) track translating
     * blocks accurately without tilting or flipping when the block rotates around its center.
     */
    public static Vec3d resolveBlockBase(BlockAnimationSnapshot snapshot, double yOffset) {
        Vec3d center = resolveBlockCenter(snapshot);
        double safeOffset = Double.isFinite(yOffset) ? yOffset : 0.0;
        return new Vec3d(center.x, center.y - 0.5 + safeOffset, center.z);
    }

    /**
     * Computes the unified deterministic RNG seed for a block effect at normalized effect progress {@code t}.
     */
    public static long deterministicSeed(BlockPos pos, float t) {
        long posBits = pos != null ? pos.asLong() : 0L;
        long timeBits = Float.isFinite(t) ? (long) (t * 1_000_000L) : 0L;
        return posBits ^ timeBits;
    }

    /**
     * Creates a deterministic {@link Random} for the given block position and effect progress {@code t}.
     */
    public static Random deterministicRandom(BlockPos pos, float t) {
        return new Random(deterministicSeed(pos, t));
    }
}
