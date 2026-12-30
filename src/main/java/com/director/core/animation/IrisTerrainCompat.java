package com.director.core.animation;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gl.RenderPipelines;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/**
 * Optional Iris 1.9.x integration; no Iris classes are required to load Director
 * (Phase 2.6.5.3-B.3-C / B.3-C.1, DIR-063-R01 through R05).
 *
 * <p>Distinguishes absent Iris, shader pack disabled, shader pack active, transient query
 * failure (including recovery-pending between renderer reset and next verified query), and
 * permanent API incompatibility without per-frame reflection lookup or log spam.</p>
 */
public final class IrisTerrainCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger(IrisTerrainCompat.class);
    static final int MAX_RECOVERY_ATTEMPTS = 3;

    public enum CompatState {
        NOT_PRESENT,
        /** Iris is present and bridge discovered, awaiting the first real shader-pack query (DIR-066-01). */
        UNOBSERVED,
        SHADER_DISABLED,
        SHADER_ACTIVE,
        TRANSIENT_QUERY_FAILURE,
        INCOMPATIBLE
    }

    public enum PipelineMappingStatus {
        NOT_ATTEMPTED,
        ALL_MAPPED,
        PARTIAL_MAPPED,
        ALL_FAILED
    }

    public record Diagnostics(
            boolean irisPresent,
            String irisVersion,
            boolean shaderPackActive,
            boolean recoveryPending,
            boolean terrainPipelineMapped,
            boolean shadowPipelineMapped,
            PipelineMappingStatus pipelineMappingStatus,
            CompatState compatibilityState,
            long pipelineMappingSuccesses,
            long pipelineMappingFailures,
            long shaderQueryFailures,
            long compatibilityRecoveries) {}

    private static final boolean IRIS_PRESENT = detectIris();
    private static final String IRIS_VERSION = detectIrisVersion();
    private static final Bridge BRIDGE = discover();

    private static boolean queryFailed;
    private static boolean recoveryPending;
    private static boolean permanentlyIncompatible;
    private static int consecutiveRecoveryAttempts;
    private static boolean hasObservedQuery;
    private static boolean lastObservedShaderPackActive;
    private static long pipelineMappingSuccesses;
    private static long pipelineMappingFailures;
    private static long shaderQueryFailures;
    private static long compatibilityRecoveries;

    private IrisTerrainCompat() {}

    private static boolean detectIris() {
        try {
            return FabricLoader.getInstance().isModLoaded("iris");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String detectIrisVersion() {
        if (!IRIS_PRESENT) return "absent";
        try {
            return FabricLoader.getInstance().getModContainer("iris")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString())
                    .orElse("unknown");
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static Bridge discover() {
        if (!IRIS_PRESENT) return null;
        try {
            return new Bridge(Class.forName("net.irisshaders.iris.api.v0.IrisApi"),
                    Class.forName("net.irisshaders.iris.pipeline.IrisPipelines"));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            permanentlyIncompatible = true;
            LOGGER.warn("[Director] Iris {} terrain integration unavailable; using native translucent pipelines",
                    IRIS_VERSION, e);
            return null;
        }
    }

    /**
     * Maps a custom Director {@link RenderPipeline} (e.g. Gizmo / interaction-hint overlay
     * pipelines with custom {@code DepthTestFunction}) onto the Iris shader program of a
     * matching vanilla source pipeline ({@link RenderPipelines#DEBUG_QUADS} or
     * {@link RenderPipelines#LINES}), preserving Director's blend and depth-test state.
     *
     * <p>When Iris is absent, returns {@code custom} unchanged. If Iris is present but
     * pipeline copying fails, falls back to {@code vanillaSource} so overlays never vanish.</p>
     */
    public static RenderPipeline mapPipeline(RenderPipeline vanillaSource, RenderPipeline custom) {
        if (!IRIS_PRESENT) return custom;
        if (BRIDGE == null) {
            pipelineMappingFailures++;
            LOGGER.warn("[Director] Iris bridge unavailable for overlay pipeline {} (depthTest={}, depthWrite={}, cull={}); "
                            + "degrading to vanilla {}",
                    custom.getLocation(), custom.getDepthTestFunction(), custom.isWriteDepth(), custom.isCull(),
                    vanillaSource.getLocation());
            return vanillaSource;
        }
        return mapPipeline(vanillaSource, custom, BRIDGE);
    }

    /** Package-visible mapping entry for deterministic Iris fallback &amp; semantic verification tests (Phase 2.8-G.3.2). */
    public static RenderPipeline mapPipeline(RenderPipeline vanillaSource, RenderPipeline custom, Bridge bridge) {
        if (bridge == null) {
            pipelineMappingFailures++;
            return vanillaSource;
        }
        try {
            bridge.copy(vanillaSource, custom);
            pipelineMappingSuccesses++;
            return custom;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            pipelineMappingFailures++;
            LOGGER.warn("[Director] Could not map overlay pipeline {} (depthTest={}, depthWrite={}, cull={}) from {} into Iris; "
                            + "degrading to vanilla pipeline (custom depth/cull semantics degraded)",
                    custom.getLocation(), custom.getDepthTestFunction(), custom.isWriteDepth(), custom.isCull(),
                    vanillaSource.getLocation(), e);
            return vanillaSource;
        }
    }

    static RenderPipeline terrain(RenderPipeline pipeline) {
        if (!IRIS_PRESENT) return pipeline;
        if (BRIDGE == null) {
            pipelineMappingFailures++;
            return RenderPipelines.TRANSLUCENT;
        }
        return terrain(pipeline, BRIDGE);
    }

    static RenderPipeline terrain(RenderPipeline pipeline, Bridge bridge) {
        try {
            // Iris 1.9.7's public assignPipeline only assigns the main pass. copyPipeline
            // copies both coreShaderMap (main) and coreShaderMapShadow (shadow) while preserving
            // Director's custom blend/depth state.
            bridge.copy(RenderPipelines.TRANSLUCENT, pipeline);
            pipelineMappingSuccesses++;
            return pipeline;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            pipelineMappingFailures++;
            if (!pipeline.isWriteDepth()) {
                LOGGER.warn("[Director] Could not map {} (depthWrite=false) into Iris; falling back to native "
                                + "TRANSLUCENT (depthWrite=true degraded semantic)",
                        pipeline.getLocation(), e);
            } else {
                LOGGER.warn("[Director] Could not map {} into Iris; using native translucent pipeline",
                        pipeline.getLocation(), e);
            }
            return RenderPipelines.TRANSLUCENT;
        }
    }

    public static boolean shaderPackInUse() {
        if (!IRIS_PRESENT) return false;
        return queryShaderPackInUse(BRIDGE);
    }

    /** Package-visible query entry for deterministic transient-failure and recovery testing. */
    static boolean queryShaderPackInUse(Bridge bridge) {
        if (bridge == null || permanentlyIncompatible || queryFailed) {
            // Conservative rendering policy: disable custom tiled shaders while Iris state is unconfirmed.
            return true;
        }
        try {
            boolean active = bridge.shaderPackInUse();
            if (recoveryPending) {
                compatibilityRecoveries++;
                recoveryPending = false;
            }
            consecutiveRecoveryAttempts = 0;
            hasObservedQuery = true;
            lastObservedShaderPackActive = active;
            return active;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            shaderQueryFailures++;
            queryFailed = true;
            recoveryPending = false;
            if (consecutiveRecoveryAttempts >= MAX_RECOVERY_ATTEMPTS) {
                permanentlyIncompatible = true;
                LOGGER.warn("[Director] Iris shader state query failed after {} recoveries; locking conservative fallback",
                        MAX_RECOVERY_ATTEMPTS, e);
            } else {
                LOGGER.warn("[Director] Could not query Iris shader state (attempt {}/{}); "
                                + "using conservative fallback until next renderer reload/world switch",
                        consecutiveRecoveryAttempts + 1, MAX_RECOVERY_ATTEMPTS + 1, e);
            }
            return true;
        }
    }

    /**
     * Returns {@code true} when Iris is currently executing its shadow-map render pass.
     * Used to prevent editor-only outline chrome from writing into Minecraft's unflushed
     * {@code OutlineVertexConsumerProvider} during Iris shadow passes (which otherwise
     * overflows {@code BufferBuilder} past 16,777,215 vertices).
     */
    public static boolean isRenderingShadowPass() {
        Bridge bridge = BRIDGE;
        if (bridge == null) return false;
        try {
            return bridge.renderingShadowPass();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return false;
        }
    }

    /**
     * DIR-063-R01: Called on verified renderer lifecycle events (F3+R resource reload or world
     * switch) to allow bounded recovery from a transient Iris query failure. Sets
     * {@code recoveryPending} so diagnostics never falsely report {@code SHADER_ACTIVE} before
     * the next actual query succeeds.
     */
    public static void onRendererLifecycleReset() {
        if (queryFailed && !permanentlyIncompatible) {
            if (consecutiveRecoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
                consecutiveRecoveryAttempts++;
                queryFailed = false;
                recoveryPending = true;
            } else {
                permanentlyIncompatible = true;
                recoveryPending = false;
            }
        }
    }

    public static CompatState compatibilityState() {
        if (!IRIS_PRESENT) return CompatState.NOT_PRESENT;
        return computeCompatState(BRIDGE != null);
    }

    static CompatState computeCompatState(boolean bridgePresent) {
        if (!bridgePresent || permanentlyIncompatible) return CompatState.INCOMPATIBLE;
        if (queryFailed || recoveryPending) return CompatState.TRANSIENT_QUERY_FAILURE;
        if (!hasObservedQuery) return CompatState.UNOBSERVED;
        return lastObservedShaderPackActive ? CompatState.SHADER_ACTIVE : CompatState.SHADER_DISABLED;
    }

    static PipelineMappingStatus computePipelineMappingStatus() {
        if (pipelineMappingSuccesses == 0 && pipelineMappingFailures == 0) {
            return PipelineMappingStatus.NOT_ATTEMPTED;
        }
        if (pipelineMappingFailures == 0) {
            return PipelineMappingStatus.ALL_MAPPED;
        }
        if (pipelineMappingSuccesses > 0) {
            return PipelineMappingStatus.PARTIAL_MAPPED;
        }
        return PipelineMappingStatus.ALL_FAILED;
    }

    public static Diagnostics diagnostics() {
        return diagnostics(IRIS_PRESENT, BRIDGE != null);
    }

    /**
     * Package-visible diagnostics snapshot allowing unit tests to exercise Iris-present states
     * (DIR-064-01 / DIR-064-02) without requiring Iris on the test classpath.
     */
    static Diagnostics diagnostics(boolean irisPresent, boolean bridgePresent) {
        PipelineMappingStatus mappingStatus = computePipelineMappingStatus();
        boolean allMapped = mappingStatus == PipelineMappingStatus.ALL_MAPPED;
        CompatState state = irisPresent ? computeCompatState(bridgePresent) : CompatState.NOT_PRESENT;
        boolean confirmedActive = irisPresent && bridgePresent && hasObservedQuery
                && !permanentlyIncompatible && !queryFailed
                && !recoveryPending && lastObservedShaderPackActive;
        return new Diagnostics(
                irisPresent,
                irisPresent ? IRIS_VERSION : "absent",
                confirmedActive,
                recoveryPending,
                allMapped,
                allMapped,
                mappingStatus,
                state,
                pipelineMappingSuccesses,
                pipelineMappingFailures,
                shaderQueryFailures,
                compatibilityRecoveries);
    }

    /** Package-visible query observation flag (DIR-064-01). */
    static boolean hasObservedQuery() {
        return hasObservedQuery;
    }

    /** Test-only reset helper. */
    static void resetStateForTest() {
        queryFailed = false;
        recoveryPending = false;
        permanentlyIncompatible = false;
        consecutiveRecoveryAttempts = 0;
        hasObservedQuery = false;
        lastObservedShaderPackActive = false;
        pipelineMappingSuccesses = 0L;
        pipelineMappingFailures = 0L;
        shaderQueryFailures = 0L;
        compatibilityRecoveries = 0L;
    }

    /** Resolve once; pipeline creation and overlay passes use cached Method.invoke(). */
    static final class Bridge {
        private final Object api;
        private final Method shaderPackInUse;
        private final Method renderingShadowPass;
        private final Method copyPipeline;

        Bridge(Class<?> apiClass, Class<?> pipelinesClass) throws ReflectiveOperationException {
            Method factory = apiClass.getMethod("getInstance");
            if (!java.lang.reflect.Modifier.isStatic(factory.getModifiers()))
                throw new NoSuchMethodException("Iris getInstance must be static");
            api = java.util.Objects.requireNonNull(factory.invoke(null), "Iris API unavailable");
            shaderPackInUse = apiClass.getMethod("isShaderPackInUse");
            Method shadowMethod = null;
            try {
                Method candidate = apiClass.getMethod("isRenderingShadowPass");
                if (candidate.getReturnType() == boolean.class) {
                    shadowMethod = candidate;
                }
            } catch (NoSuchMethodException ignored) {
                // Optional in older Iris versions or minimal test stubs
            }
            renderingShadowPass = shadowMethod;
            copyPipeline = pipelinesClass.getMethod("copyPipeline", RenderPipeline.class, RenderPipeline.class);
            if (!java.lang.reflect.Modifier.isStatic(copyPipeline.getModifiers())
                    || shaderPackInUse.getReturnType() != boolean.class)
                throw new NoSuchMethodException("Unsupported Iris terrain API signature");
        }

        boolean shaderPackInUse() throws ReflectiveOperationException {
            return (boolean) shaderPackInUse.invoke(api);
        }

        boolean renderingShadowPass() throws ReflectiveOperationException {
            return renderingShadowPass != null && (boolean) renderingShadowPass.invoke(api);
        }

        void copy(RenderPipeline source, RenderPipeline target) throws ReflectiveOperationException {
            copyPipeline.invoke(null, source, target);
        }
    }
}
