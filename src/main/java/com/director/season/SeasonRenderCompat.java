package com.director.season;

import com.director.compat.SodiumRenderCompatState;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * R4.5.4 / R4.6.4: season rendering compatibility inventory for Sodium / Iris.
 *
 * <p>Does not disable shaders and does not add per-shader-pack branches. Reports known
 * pipeline assumptions so unsupported combinations are explicit rather than silent.</p>
 *
 * <h2>Evidence (R4.6.4)</h2>
 * <ul>
 *   <li>Target: Minecraft {@code 1.21.10}, Fabric API {@code 0.138.4+}, Yarn {@code 1.21.10+build.3}.</li>
 *   <li>Vanilla water suppression: {@code BlockRenderManagerMixin#renderFluid} cancels when
 *       {@link WaterFreezeManager#isVirtualIceAt} is true.</li>
 *   <li>Sodium 0.6+ fabric fluid path uses {@code FluidRendererImpl} → {@code DefaultFluidRenderer}
 *       and bypasses {@code BlockRenderManager.renderFluid} for chunk meshing (CaffeineMC docs /
 *       Sodium source). Therefore the vanilla mixin does <b>not</b> guarantee water suppression
 *       under Sodium.</li>
 *   <li>No Sodium compile dependency and no validated GPU environment in this phase — a dedicated
 *       Sodium fluid mixin / Fabric {@code FluidRenderHandler} wrap is <b>not</b> shipped here
 *       (DIR-044-02: diagnosis ≠ fix; do not submit unverified high-risk mixins).</li>
 *   <li>Iris: optional {@code IrisTerrainCompat} bridge for Director translucent pipelines;
 *       season overlays reuse {@code BlockAnimationRenderer} / faded layers. No per-pack branches.</li>
 * </ul>
 */
public final class SeasonRenderCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonRenderCompat.class);
    private static final boolean SODIUM = FabricLoader.getInstance().isModLoaded("sodium");
    private static final boolean IRIS = FabricLoader.getInstance().isModLoaded("iris");
    private static boolean logged;

    public enum WaterSuppressStatus {
        /** Vanilla BlockRenderManager.renderFluid mixin is the active path. */
        VANILLA_MIXIN_ASSUMED,
        /** Optional Sodium DefaultFluidRenderer mixin is active (Phase 2.6.5.3-B.3). */
        SODIUM_MIXIN_ACTIVE,
        /**
         * Sodium present, but the optional DefaultFluidRenderer mixin did not apply.
         */
        SODIUM_UNVERIFIED_GAP
    }

    private SeasonRenderCompat() {}

    public static boolean sodiumPresent() {
        return SODIUM;
    }

    public static boolean irisPresent() {
        return IRIS;
    }

    public static WaterSuppressStatus waterSuppressStatus() {
        if (!SODIUM) {
            return WaterSuppressStatus.VANILLA_MIXIN_ASSUMED;
        }
        return SodiumRenderCompatState.isFluidRendererApplied()
                ? WaterSuppressStatus.SODIUM_MIXIN_ACTIVE
                : WaterSuppressStatus.SODIUM_UNVERIFIED_GAP;
    }

    /**
     * @deprecated use {@link #waterSuppressStatus()}; kept for R4.5 callers.
     */
    @Deprecated
    public static boolean vanillaWaterSuppressionAssumed() {
        return waterSuppressStatus() == WaterSuppressStatus.VANILLA_MIXIN_ASSUMED;
    }

    /** One-time client log of the season/render compatibility matrix. */
    public static void logOnce() {
        if (logged) {
            return;
        }
        logged = true;
        LOGGER.info("[SeasonRenderCompat] {}", summaryLine());
        if (waterSuppressStatus() == WaterSuppressStatus.SODIUM_UNVERIFIED_GAP) {
            LOGGER.warn("[SeasonRenderCompat] Sodium detected: virtual-ice water-mesh suppression via "
                    + "BlockRenderManager.renderFluid is an unverified gap (Sodium DefaultFluidRenderer "
                    + "bypasses that entry). Overlay snow/ice may still draw; water/ice double-draw is "
                    + "possible. No Sodium fluid adapter is shipped until GPU-validated.");
        }
    }

    public static String summaryLine() {
        return String.format(
                "mc=1.21.10 sodium=%s iris=%s waterSuppress=%s irisTerrainBridge=%s virtualOverlay=%s sodiumAdapter=%s",
                SODIUM,
                IRIS,
                waterSuppressStatus(),
                IRIS ? "optional-bridge" : "n/a",
                "SeasonOverlayRenderer+BlockAnimationRenderer",
                SodiumRenderCompatState.adapterSummary());
    }

    /** Safe when Sodium is absent: class loads without Sodium types on the classpath. */
    public static boolean safeWithoutSodiumClasses() {
        return !SODIUM || FabricLoader.getInstance().isModLoaded("sodium");
    }

    /** Test helper. */
    static void resetLoggedForTest() {
        logged = false;
    }
}
