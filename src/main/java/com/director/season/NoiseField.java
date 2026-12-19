package com.director.season;

import net.minecraft.util.math.BlockPos;

/**
 * DIR-040-03: Stable multi-scale spatial value noise anchored to world X/Z coordinates
 * and fixed seeds — never camera-dependent, scan-order-dependent, or per-frame random.
 *
 * <p>Three-octave mix:
 * <pre>
 *   N(p) = 0.55 * N_low(p) + 0.30 * N_mid(p) + 0.15 * N_high(p)
 * </pre>
 * with scales 48 blocks (low), 12 blocks (mid), and 3 blocks (high).
 */
public final class NoiseField {
    private static final long SNOW_SEED = 12345L;
    private static final long ICE_SEED = 67890L;

    // Internal tuning parameters (not exposed to UI per DIR-040 section 8).
    public static final double SNOW_LOW_SCALE = 48.0;
    public static final double SNOW_MID_SCALE = 12.0;
    public static final double SNOW_HIGH_SCALE = 3.0;

    public static final double SNOW_LOW_WEIGHT = 0.55;
    public static final double SNOW_MID_WEIGHT = 0.30;
    public static final double SNOW_HIGH_WEIGHT = 0.15;

    public static final float DEFAULT_TRANSITION_WIDTH = 0.14f;

    private NoiseField() {}

    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    /**
     * Deterministic, spatially uncorrelated hash key for world X/Z coordinates.
     * Used to break linear / HashMap-bucket stripes when scheduling budgeted work.
     */
    public static long spatialOrderKey(int x, int z) {
        return mix(SNOW_SEED ^ mix((long) x * 0x9e3779b97f4a7c15L) ^ mix((long) z * 0xd1b54a32d192ed03L));
    }

    private static double lattice(int x, int z, long seed) {
        long hash = mix(seed ^ mix((long) x * 0x9e3779b97f4a7c15L) ^ mix((long) z * 0xd1b54a32d192ed03L));
        return (hash >>> 11) * 0x1.0p-53;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    private static double valueNoise(double x, double z, double scale, long seed) {
        x /= scale;
        z /= scale;
        int ix = (int) Math.floor(x);
        int iz = (int) Math.floor(z);
        double u = fade(x - ix);
        double v = fade(z - iz);
        double a = lattice(ix, iz, seed);
        double b = lattice(ix + 1, iz, seed);
        double c = lattice(ix, iz + 1, seed);
        double d = lattice(ix + 1, iz + 1, seed);
        return (a + (b - a) * u) * (1.0 - v) + (c + (d - c) * u) * v;
    }

    /** Three-octave snow field: 0.55 low (48b) + 0.30 mid (12b) + 0.15 high (3b). */
    static double multiScaleSnowField(double x, double z, long seed) {
        double n1 = valueNoise(x, z, SNOW_LOW_SCALE, seed);
        double n2 = valueNoise(x, z, SNOW_MID_SCALE, seed + 1L);
        double n3 = valueNoise(x, z, SNOW_HIGH_SCALE, seed + 2L);
        return SNOW_LOW_WEIGHT * n1 + SNOW_MID_WEIGHT * n2 + SNOW_HIGH_WEIGHT * n3;
    }

    private static double field(double x, double z, long seed, double scale) {
        return SNOW_LOW_WEIGHT * valueNoise(x, z, scale, seed)
                + SNOW_MID_WEIGHT * valueNoise(x, z, scale * 0.25, seed + 1L)
                + SNOW_HIGH_WEIGHT * valueNoise(x, z, scale * 0.0625, seed + 2L);
    }

    /** Approximate CDF spreads the central multi-scale noise distribution across [0, 1]. */
    private static float rank(double value) {
        double x = (value - 0.5) / (0.145 * Math.sqrt(2.0));
        double sign = x < 0 ? -1.0 : 1.0;
        x = Math.abs(x);
        double t = 1.0 / (1.0 + 0.3275911 * x);
        double erf = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t
                - 0.284496736) * t + 0.254829592) * t * Math.exp(-x * x);
        return (float) Math.max(0.0, Math.min(1.0, 0.5 * (1.0 + sign * erf)));
    }

    public static float noise2D(float x, float z, long seed) {
        return Float.isFinite(x) && Float.isFinite(z) ? rank(multiScaleSnowField(x, z, seed)) : 0.5f;
    }

    /**
     * Fixed spatial snow appearance threshold in [0, 1].
     * Lower values are covered first; forms large snow fields with irregular organic patches and edges.
     */
    public static float snowCoverage(BlockPos pos) {
        return snowCoverage(pos.getX(), pos.getZ());
    }

    public static float snowCoverage(int x, int z) {
        return rank(multiScaleSnowField(x, z, SNOW_SEED));
    }

    /** Ice has broader sheets with finer irregular edges. */
    public static float iceCoverage(BlockPos pos) {
        return rank(field(pos.getX(), pos.getZ(), ICE_SEED, 44.0));
    }

    /** Coherent drift variation in [-1, 1], independent of the coverage field. */
    public static float snowThickness(BlockPos pos) {
        return snowThickness(pos.getX(), pos.getZ());
    }

    public static float snowThickness(int x, int z) {
        return (float) (2.0 * field(x, z, SNOW_SEED + 100L, 28.0) - 1.0);
    }

    public static boolean shouldCover(BlockPos pos, float coverage, float noise) {
        return Float.isFinite(coverage) && Float.isFinite(noise) && noise < Math.max(0f, Math.min(1f, coverage));
    }

    /**
     * Smoothstep-based continuous layer calculation.
     * Thin edges build up smoothly toward a patch interior, then quantize to vanilla layers (0..8).
     */
    public static int snowLayers(int thickness, float drift, float threshold, float noise, boolean leaf) {
        if (thickness <= 0 || noise >= threshold) {
            return 0;
        }
        float edge = smoothstep(0f, DEFAULT_TRANSITION_WIDTH, threshold - noise);
        int layers = Math.max(1, Math.min(8, Math.round((1f + (thickness - 1f) * edge) * (1f + 0.35f * drift))));
        return leaf ? 1 : layers;
    }

    public static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) {
            return x >= edge1 ? 1f : 0f;
        }
        float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }
}
