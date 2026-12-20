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
        /** Sodium is present; DefaultFluidRenderer has not been class-loaded yet. */
        SODIUM_PENDING,
        /** Optional Sodium DefaultFluidRenderer mixin injected into target bytecode; awaiting runtime confirmation. */
        SODIUM_MIXIN_APPLIED,
        /** Optional Sodium DefaultFluidRenderer mixin applied AND confirmed executing at runtime. */
        SODIUM_MIXIN_CONFIRMED,
        /**
         * Sodium present, and the optional DefaultFluidRenderer mixin failed injection or version is unsupported.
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
        if (!SodiumRenderCompatState.isSodiumLoaded()) {
            return WaterSuppressStatus.VANILLA_MIXIN_ASSUMED;
        }
        if (SodiumRenderCompatState.isFluidRendererConfirmed()) {
            return WaterSuppressStatus.SODIUM_MIXIN_CONFIRMED;
        }
        if (SodiumRenderCompatState.isFluidRendererApplied()) {
            return WaterSuppressStatus.SODIUM_MIXIN_APPLIED;
        }
        SodiumRenderCompatState.CompatStatus compatStatus = SodiumRenderCompatState.status();
        if (compatStatus == SodiumRenderCompatState.CompatStatus.PENDING) {
            return WaterSuppressStatus.SODIUM_PENDING;
        }
        return WaterSuppressStatus.SODIUM_UNVERIFIED_GAP;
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
        WaterSuppressStatus ws = waterSuppressStatus();
        if (ws == WaterSuppressStatus.SODIUM_PENDING) {
            LOGGER.info("[SeasonRenderCompat] Sodium {} detected: fluid/block compatibility mixins are armed and "
                            + "will verify on first world chunk build (status={}).",
                    SodiumRenderCompatState.sodiumVersion(), SodiumRenderCompatState.status());
        } else if (ws == WaterSuppressStatus.SODIUM_UNVERIFIED_GAP) {
            LOGGER.warn("[SeasonRenderCompat] Sodium {} detected but fluid-mesh suppression adapter is NOT active "
                            + "(status={}, applied={}): virtual-ice water/ice double-draw is possible.",
                    SodiumRenderCompatState.sodiumVersion(), SodiumRenderCompatState.status(),
                    SodiumRenderCompatState.adapterSummary());
        }
    }

    public static String summaryLine() {
        return String.format(
                "mc=1.21.10 sodium=%s(%s) iris=%s waterSuppress=%s compatStatus=%s irisTerrainBridge=%s virtualOverlay=%s sodiumAdapter=%s confirmed=%s",
                SodiumRenderCompatState.isSodiumLoaded(),
                SodiumRenderCompatState.sodiumVersion(),
                IRIS,
                waterSuppressStatus(),
                SodiumRenderCompatState.status(),
                IRIS ? "optional-bridge" : "n/a",
                "SeasonOverlayRenderer+BlockAnimationRenderer",
                SodiumRenderCompatState.adapterSummary(),
                SodiumRenderCompatState.confirmedSummary());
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
