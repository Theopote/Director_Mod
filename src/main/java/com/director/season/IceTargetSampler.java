package com.director.season;

import net.minecraft.util.math.BlockPos;

/**
 * DIR-041-02: Unified, stateless, deterministic water-freeze target sampler shared by
 * normal playback, scrubbing/seeking, reverse playback, and video export.
 *
 * <p>Combines bounded shore distance (shore freezes first, expanding toward open water)
 * with fixed multi-scale world-coordinate noise from {@link NoiseField#iceCoverage(BlockPos)}.
 */
public final class IceTargetSampler {

    /** Matches legacy WaterFreezeManager maximum effective freeze coverage (0.92). */
    public static final float MAX_EFFECTIVE_FREEZE = 0.92f;

    /** Minimum active freezeStrength below which all virtual ice completely disappears. */
    public static final float MIN_ACTIVE_FREEZE = 0.01f;

    /** Bounded local search radius (blocks) for shore-distance estimation. */
    public static final int MAX_SHORE_SEARCH_RADIUS = 8;

    // Internal tuning weights (not exposed to UI per R4.4 section 11).
    static final float SHORE_WEIGHT = 0.45f;
    static final float NOISE_WEIGHT = 0.55f;

    public record IceTarget(boolean frozen, float threshold, float effectiveFreeze) {
        public static final IceTarget UNFROZEN = new IceTarget(false, 1.0f, 0.0f);
    }

    private IceTargetSampler() {}

    /**
     * Convenience overload that computes fixed spatial noise directly from {@link NoiseField}.
     */
    public static IceTarget sample(BlockPos pos,
                                   float freezeStrength,
                                   int shoreDistance,
                                   boolean validWaterSurface) {
        if (pos == null) {
            return IceTarget.UNFROZEN;
        }
        return sample(pos, freezeStrength, NoiseField.iceCoverage(pos), shoreDistance, validWaterSurface);
    }

    /**
     * Core deterministic freeze sampling function using precomputed spatial noise and
     * bounded shore distance.
     *
     * @param pos               world coordinate of the water surface block
     * @param freezeStrength    timeline freeze strength in [0, 1]
     * @param iceNoise          fixed spatial noise in [0, 1] from {@link NoiseField#iceCoverage(BlockPos)}
     * @param shoreDistance     bounded distance to nearest shore (>= 1; 1 = adjacent to shore)
     * @param validWaterSurface true only for exposed, valid water surface cells
     */
    public static IceTarget sample(BlockPos pos,
                                   float freezeStrength,
                                   float iceNoise,
                                   int shoreDistance,
                                   boolean validWaterSurface) {
        if (pos == null || !validWaterSurface) {
            return IceTarget.UNFROZEN;
        }
        float effective = applyFreezeLimit(freezeStrength);
        if (effective <= MIN_ACTIVE_FREEZE || !Float.isFinite(iceNoise)) {
            return IceTarget.UNFROZEN;
        }
        float threshold = computeThreshold(iceNoise, shoreDistance);
        boolean frozen = effective > threshold;
        return new IceTarget(frozen, threshold, effective);
    }

    /**
     * Deterministic per-cell freeze threshold in [0, 0.98].
     * Shore cells (shoreDistance == 1) have lower thresholds so ice forms along shores first
     * and expands irregularly toward the center of lakes/rivers.
     */
    public static float computeThreshold(float iceNoise, int shoreDistance) {
        float clampedNoise = Math.max(0f, Math.min(1f, Float.isFinite(iceNoise) ? iceNoise : 0.5f));
        int clampedDist = Math.max(1, Math.min(MAX_SHORE_SEARCH_RADIUS + 1, shoreDistance));
        float shoreFactor = (clampedDist - 1) / (float) MAX_SHORE_SEARCH_RADIUS;
        float combined = SHORE_WEIGHT * shoreFactor + NOISE_WEIGHT * clampedNoise;
        return Math.max(0f, Math.min(0.98f, combined));
    }

    public static float applyFreezeLimit(float freezeStrength) {
        if (!Float.isFinite(freezeStrength) || freezeStrength <= MIN_ACTIVE_FREEZE) {
            return 0f;
        }
        return Math.max(0f, Math.min(MAX_EFFECTIVE_FREEZE, freezeStrength));
    }
}
