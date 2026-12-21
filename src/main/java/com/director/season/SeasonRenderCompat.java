package com.director.season;

import com.director.compat.SodiumRenderCompatState;
import com.director.core.animation.IrisTerrainCompat;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * R4.5.4 / R4.6.4 / Phase 2.6.5.3-B.3-D: season rendering compatibility inventory for Sodium / Iris.
 *
 * <p>Does not disable shaders and does not add per-shader-pack branches. Reports actual
 * Sodium fluid/block adapter state ({@link SodiumRenderCompatState}) and Iris terrain bridge
 * diagnostics ({@link IrisTerrainCompat#diagnostics()}) so supported and degraded paths are
 * explicit rather than silent.</p>
 *
 * <h2>Evidence (B.3-A / B.3-C.1 / B.3-D)</h2>
 * <ul>
 *   <li>Target: Minecraft {@code 1.21.10}, Fabric API {@code 0.138.4+}, Yarn {@code 1.21.10+build.3}.</li>
 *   <li>Vanilla water &amp; container fluid suppression: {@code BlockRenderManagerMixin#renderFluid}
 *       cancels when {@link WaterFreezeManager#isVirtualIceAt(net.minecraft.world.World, net.minecraft.util.math.BlockPos)}
 *       or {@code BlockVisualStateManager.isWorldRenderingSuppressedThreadSafe(...)} is true.</li>
 *   <li>Sodium {@code 0.7.x} fluid suppression: {@code SodiumDefaultFluidRendererMixin} (with
 *       {@code SodiumLevelSliceMixin}) intercepts {@code DefaultFluidRenderer#render} for both
 *       world-qualified virtual ice and container-suppressed fluids, tracked through
 *       {@link WaterSuppressStatus} ({@code SODIUM_PENDING} → {@code SODIUM_MIXIN_APPLIED} →
 *       {@code SODIUM_MIXIN_CONFIRMED}, or {@code SODIUM_UNVERIFIED_GAP} on failure/unsupported version).</li>
 *   <li>Iris: optional {@link IrisTerrainCompat} bridge for Director translucent pipelines;
 *       season overlays reuse {@code BlockAnimationRenderer} / faded layers. Diagnostics are
 *       read directly from {@link IrisTerrainCompat#diagnostics()} without triggering reflection
 *       or per-pack branches. Final GPU visual verification with shader packs remains manual.</li>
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
        return formatSummaryLine(IrisTerrainCompat.diagnostics());
    }

    /**
     * DIR-065-02: Reuse {@link IrisTerrainCompat.Diagnostics} directly without triggering
     * reflection or altering render switches. Package-visible helper for deterministic testing.
     */
    static String formatSummaryLine(IrisTerrainCompat.Diagnostics irisDiag) {
        IrisTerrainCompat.Diagnostics diag = irisDiag != null ? irisDiag : IrisTerrainCompat.diagnostics();
        return String.format(
                "mc=1.21.10 sodium=%s(%s) iris=%s(%s) waterSuppress=%s compatStatus=%s "
                        + "irisTerrainBridge=%s irisState=%s irisRecoveryPending=%s irisPipelineMapping=%s "
                        + "virtualOverlay=%s sodiumAdapter=%s confirmed=%s",
                SodiumRenderCompatState.isSodiumLoaded(),
                SodiumRenderCompatState.sodiumVersion(),
                diag.irisPresent(),
                diag.irisVersion(),
                waterSuppressStatus(),
                SodiumRenderCompatState.status(),
                formatIrisBridgeLabel(diag),
                diag.compatibilityState(),
                diag.recoveryPending(),
                diag.pipelineMappingStatus(),
                "SeasonOverlayRenderer+BlockAnimationRenderer",
                SodiumRenderCompatState.adapterSummary(),
                SodiumRenderCompatState.confirmedSummary());
    }

    private static String formatIrisBridgeLabel(IrisTerrainCompat.Diagnostics diag) {
        if (!diag.irisPresent()) {
            return "n/a";
        }
        return switch (diag.compatibilityState()) {
            case NOT_PRESENT -> "n/a";
            case UNOBSERVED -> "unobserved";
            case SHADER_ACTIVE -> "active";
            case SHADER_DISABLED -> "ready-disabled";
            case TRANSIENT_QUERY_FAILURE -> diag.recoveryPending() ? "recovering" : "degraded-transient";
            case INCOMPATIBLE -> "incompatible";
        };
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
