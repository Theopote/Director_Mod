package com.director.compat;

/**
 * Runtime status of optional Sodium rendering compatibility mixins (Phase 2.6.5.3-B.3).
 *
 * <p>Updated by {@code DirectorMixinPlugin#postApply} when Sodium is installed and the target
 * classes are transformed. Safe to load when Sodium is absent (zero Sodium class references).</p>
 */
public final class SodiumRenderCompatState {
    private static volatile boolean blockRendererApplied;
    private static volatile boolean occlusionCacheApplied;
    private static volatile boolean fluidRendererApplied;
    private static volatile boolean lightDataAccessApplied;

    private SodiumRenderCompatState() {}

    public static void markBlockRendererApplied() {
        blockRendererApplied = true;
    }

    public static void markOcclusionCacheApplied() {
        occlusionCacheApplied = true;
    }

    public static void markFluidRendererApplied() {
        fluidRendererApplied = true;
    }

    public static void markLightDataAccessApplied() {
        lightDataAccessApplied = true;
    }

    public static boolean isBlockRendererApplied() {
        return blockRendererApplied;
    }

    public static boolean isOcclusionCacheApplied() {
        return occlusionCacheApplied;
    }

    public static boolean isFluidRendererApplied() {
        return fluidRendererApplied;
    }

    public static boolean isLightDataAccessApplied() {
        return lightDataAccessApplied;
    }

    public static boolean isAnyAdapterApplied() {
        return blockRendererApplied || occlusionCacheApplied || fluidRendererApplied || lightDataAccessApplied;
    }

    public static String adapterSummary() {
        if (!isAnyAdapterApplied()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder();
        if (blockRendererApplied) sb.append("block");
        if (occlusionCacheApplied) {
            if (!sb.isEmpty()) sb.append('+');
            sb.append("occlusion");
        }
        if (fluidRendererApplied) {
            if (!sb.isEmpty()) sb.append('+');
            sb.append("fluid");
        }
        if (lightDataAccessApplied) {
            if (!sb.isEmpty()) sb.append('+');
            sb.append("light");
        }
        return sb.toString();
    }

    /** Test-only reset helper. */
    public static void resetForTest() {
        blockRendererApplied = false;
        occlusionCacheApplied = false;
        fluidRendererApplied = false;
        lightDataAccessApplied = false;
    }
}
