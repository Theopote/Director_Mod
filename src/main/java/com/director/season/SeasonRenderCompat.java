package com.director.season;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * R4.5.4: runtime inventory of season rendering compatibility with Sodium / Iris.
 *
 * <p>Does not disable shaders and does not add per-shader-pack branches. Reports known
 * pipeline assumptions so unsupported combinations are explicit rather than silent.</p>
 */
public final class SeasonRenderCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonRenderCompat.class);
    private static final boolean SODIUM = FabricLoader.getInstance().isModLoaded("sodium");
    private static final boolean IRIS = FabricLoader.getInstance().isModLoaded("iris");
    private static boolean logged;

    private SeasonRenderCompat() {}

    public static boolean sodiumPresent() {
        return SODIUM;
    }

    public static boolean irisPresent() {
        return IRIS;
    }

    /**
     * Vanilla water suppression for virtual ice is implemented via
     * {@code BlockRenderManagerMixin#renderFluid}. Sodium's chunk mesher may bypass that
     * entry point; until a dedicated Sodium fluid mixin is validated, treat water-mesh
     * suppression under Sodium as <b>unverified</b>.
     */
    public static boolean vanillaWaterSuppressionAssumed() {
        return !SODIUM;
    }

    /** One-time client log of the season/render compatibility matrix. */
    public static void logOnce() {
        if (logged) {
            return;
        }
        logged = true;
        LOGGER.info("[SeasonRenderCompat] {}", summaryLine());
        if (SODIUM && !vanillaWaterSuppressionAssumed()) {
            LOGGER.warn("[SeasonRenderCompat] Sodium detected: virtual-ice vanilla water suppression "
                    + "via BlockRenderManager.renderFluid is unverified. Expect possible water/ice "
                    + "double-draw or missing suppression until a Sodium fluid path is validated.");
        }
    }

    public static String summaryLine() {
        return String.format(
                "sodium=%s iris=%s vanillaWaterSuppress=%s irisTerrainBridge=%s virtualOverlay=%s",
                SODIUM,
                IRIS,
                vanillaWaterSuppressionAssumed() ? "assumed" : "unverified",
                IRIS ? "optional-bridge" : "n/a",
                "SeasonOverlayRenderer+BlockAnimationRenderer");
    }

    /** Test helper. */
    static void resetLoggedForTest() {
        logged = false;
    }
}
