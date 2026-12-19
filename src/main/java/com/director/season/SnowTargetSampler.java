package com.director.season;

import net.minecraft.util.math.BlockPos;

/**
 * DIR-040-04: Unified, stateless, deterministic snow target sampler shared by
 * normal playback, scrubbing/seeking, reverse playback, and video export.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Same world position + same timeline parameters + same valid surface ALWAYS produce the exact same {@link SnowTarget}.</li>
 *   <li>Zero dependency on frame order, playback direction, scan order, or per-tick budget.</li>
 *   <li>Zero temporary snow when {@code seasonCoverage <= 0} or {@code seasonThickness <= 0} or surface is invalid.</li>
 *   <li>Monotonic organic patch growth as coverage rises, and monotonic thinning/shrinking as coverage falls.</li>
 * </ul>
 */
public final class SnowTargetSampler {

    public static final int MAX_LAYERS = 8;
    public static final float MAX_EFFECTIVE_COVERAGE = 0.97f;
    public static final float DEFAULT_TRANSITION_WIDTH = NoiseField.DEFAULT_TRANSITION_WIDTH;

    public enum SurfaceType {
        /** Flat solid ground or flat roof: full coverage and full layer range. */
        SOLID_FLAT(0.0f, MAX_LAYERS),
        /** Stairs, slabs, or sloped surfaces: irregular edges and moderate max depth. */
        SLOPE_OR_STAIR(0.06f, 4),
        /** Tree canopy / leaves: sparse, single-layer snow. */
        LEAVES(0.04f, 1),
        /** Invalid or interior surface: never accumulates snow. */
        NONE(1.0f, 0);

        final float thresholdOffset;
        final int maxLayers;

        SurfaceType(float thresholdOffset, int maxLayers) {
            this.thresholdOffset = thresholdOffset;
            this.maxLayers = maxLayers;
        }
    }

    public record SnowTarget(boolean present, int targetLayers, float localCoverage, float snowHeight) {
        public static final SnowTarget NONE = new SnowTarget(false, 0, 0f, 0f);
    }

    private SnowTargetSampler() {}

    /**
     * Convenience overload that evaluates {@link NoiseField} directly from world coordinates.
     */
    public static SnowTarget sample(BlockPos pos,
                                    float seasonCoverage,
                                    int seasonThickness,
                                    float snowlineHeight,
                                    SurfaceType surfaceType,
                                    boolean validSurface) {
        if (pos == null) {
            return SnowTarget.NONE;
        }
        return sample(
                pos,
                seasonCoverage,
                seasonThickness,
                snowlineHeight,
                NoiseField.snowCoverage(pos),
                NoiseField.snowThickness(pos),
                surfaceType,
                validSurface);
    }

    /**
     * Core deterministic snow sampling function using precomputed spatial noise values.
     */
    public static SnowTarget sample(BlockPos pos,
                                    float seasonCoverage,
                                    int seasonThickness,
                                    float snowlineHeight,
                                    float coverageNoise,
                                    float thicknessNoise,
                                    SurfaceType surfaceType,
                                    boolean validSurface) {
        if (pos == null || !validSurface || surfaceType == null || surfaceType == SurfaceType.NONE) {
            return SnowTarget.NONE;
        }
        if (!Float.isFinite(seasonCoverage) || seasonCoverage <= 0.001f || seasonThickness <= 0) {
            return SnowTarget.NONE;
        }
        if (!Float.isFinite(coverageNoise) || !Float.isFinite(thicknessNoise)) {
            return SnowTarget.NONE;
        }

        float clampedCoverage = applyCoverageLimit(seasonCoverage);
        float altitudeFactor = altitudeFactor(pos.getY(), snowlineHeight);
        float effectiveCoverage = clampedCoverage * altitudeFactor;
        if (effectiveCoverage <= 0.001f) {
            return SnowTarget.NONE;
        }

        float threshold = Math.max(0f, Math.min(0.99f, coverageNoise + surfaceType.thresholdOffset));
        if (effectiveCoverage <= threshold) {
            return SnowTarget.NONE;
        }

        float localCoverage = NoiseField.smoothstep(
                threshold, threshold + DEFAULT_TRANSITION_WIDTH, effectiveCoverage);
        if (localCoverage <= 0f) {
            return SnowTarget.NONE;
        }

        float localThickness = Math.max(0.55f, Math.min(1.35f, 1.0f + 0.35f * thicknessNoise));
        float clampedSeasonThickness = Math.max(1, Math.min(MAX_LAYERS, seasonThickness));
        float snowHeight = Math.max(0f, Math.min(1f,
                localCoverage * (clampedSeasonThickness / (float) MAX_LAYERS) * localThickness));

        int maxAllowed = Math.min(surfaceType.maxLayers, MAX_LAYERS);
        int layers;
        if (maxAllowed <= 1) {
            layers = 1;
        } else {
            // Smoothly ramp from 1 layer at patch edge up to full local thickness in patch interior.
            float continuousLayers = 1.0f + (clampedSeasonThickness - 1.0f) * localCoverage;
            int scaled = Math.round(continuousLayers * localThickness);
            layers = Math.max(1, Math.min(maxAllowed, scaled));
        }

        return new SnowTarget(true, layers, localCoverage, snowHeight);
    }

    public static float applyCoverageLimit(float coverage) {
        if (!Float.isFinite(coverage) || coverage <= 0f) {
            return 0f;
        }
        return Math.min(MAX_EFFECTIVE_COVERAGE, Math.min(1f, coverage));
    }

    /**
     * Smooth altitude transition around snowlineHeight (±12 blocks).
     * Peaks above snowline accumulate earlier and thicker; foothills below snowline appear later.
     */
    public static float altitudeFactor(int y, float snowlineHeight) {
        if (!Float.isFinite(snowlineHeight)) {
            return 1f;
        }
        return NoiseField.smoothstep(snowlineHeight - 12f, snowlineHeight + 12f, y);
    }
}
