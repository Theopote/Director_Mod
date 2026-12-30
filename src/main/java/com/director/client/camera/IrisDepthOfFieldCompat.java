package com.director.client.camera;

import com.director.core.animation.IrisTerrainCompat;
import com.mojang.blaze3d.textures.GpuTexture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gl.Framebuffer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Lightweight, optional Iris 1.9.x compatibility adapter for {@link CameraDepthOfField}.
 * <p>
 * Has zero compile-time dependency on Iris and never fails class loading when Iris is absent.
 * Validates the active Iris pipeline, render targets, depth attachment identity, dimensions,
 * render phase, and frame identity before allowing Director's post-world DoF pass to run after
 * Iris's final composite pass.
 */
public final class IrisDepthOfFieldCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger(IrisDepthOfFieldCompat.class);

    public enum BackendMode {
        NATIVE,
        IRIS_COMPAT,
        IRIS_FALLBACK
    }

    public enum FallbackReason {
        NONE,
        IRIS_BRIDGE_UNAVAILABLE,
        SHADOW_PASS,
        WORLD_RENDERING_ACTIVE,
        PIPELINE_UNAVAILABLE,
        PIPELINE_DESTROYED,
        RENDER_TARGETS_UNAVAILABLE,
        RENDER_TARGETS_DESTROYED,
        MISSING_COLOR,
        MISSING_DEPTH,
        DIMENSION_MISMATCH,
        DEPTH_TARGET_MISMATCH,
        STALE_FRAME,
        DUPLICATE_FRAME_PASS,
        AUXILIARY_PASS,
        GPU_RESOURCE_FAILURE,
        RUNTIME_QUERY_ERROR;

        public String translationKey() {
            return "gui.director.camera.dof.fallback." + name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** Pure-data probe snapshot decoupled from Iris/GL types for deterministic testing. */
    public record ProbeSnapshot(
            boolean irisPresent,
            boolean bridgeAvailable,
            boolean shaderPackInUse,
            boolean shadowPass,
            boolean pipelinePresent,
            boolean pipelineIsIris,
            boolean pipelineDestroyed,
            boolean worldRenderingActive,
            boolean overridingShaders,
            boolean renderTargetsPresent,
            boolean renderTargetsDestroyed,
            int renderTargetWidth,
            int renderTargetHeight,
            long shaderPackRevision,
            boolean depthTexturePresent,
            boolean depthTextureClosed,
            int depthTextureWidth,
            int depthTextureHeight,
            boolean depthMatchesFramebuffer
    ) {
        public static ProbeSnapshot irisAbsent() {
            return new ProbeSnapshot(false, false, false, false, false, false, false, false, false,
                    false, false, 0, 0, 0L, false, false, 0, 0, false);
        }

        public static ProbeSnapshot irisNoShader() {
            return new ProbeSnapshot(true, true, false, false, false, false, false, false, false,
                    false, false, 0, 0, 0L, false, false, 0, 0, false);
        }
    }

    public record ValidationResult(
            boolean allowed,
            BackendMode backendMode,
            FallbackReason reason,
            long shaderPackRevision,
            String detail
    ) {}

    private static final boolean IRIS_PRESENT = detectIris();
    private static final Bridge BRIDGE = discoverBridge();

    private static FallbackReason lastLoggedReason = FallbackReason.NONE;
    private static long lastLoggedRevision = Long.MIN_VALUE;
    private static volatile FallbackReason lastExportFallbackReason = FallbackReason.NONE;

    private IrisDepthOfFieldCompat() {}

    private static boolean detectIris() {
        try {
            return FabricLoader.getInstance().isModLoaded("iris");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Bridge discoverBridge() {
        if (!IRIS_PRESENT) {
            return null;
        }
        try {
            Class<?> irisClass = Class.forName("net.irisshaders.iris.Iris");
            Class<?> pipelineManagerClass = Class.forName("net.irisshaders.iris.pipeline.PipelineManager");
            Class<?> irisPipelineClass = Class.forName("net.irisshaders.iris.pipeline.IrisRenderingPipeline");
            Class<?> renderTargetsClass = Class.forName("net.irisshaders.iris.targets.RenderTargets");
            Class<?> rtExtClass = Class.forName("net.irisshaders.iris.targets.Blaze3dRenderTargetExt");
            return new Bridge(irisClass, pipelineManagerClass, irisPipelineClass, renderTargetsClass, rtExtClass);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            LOGGER.warn("[Director] Iris DoF compatibility bridge unavailable; falling back to safe DoF yield when shaders are active", e);
            return null;
        }
    }

    public static boolean isIrisPresent() {
        return IRIS_PRESENT;
    }

    public static boolean isBridgeAvailable() {
        return BRIDGE != null;
    }

    /**
     * Evaluates whether Director DoF may execute on {@code framebuffer} for the current frame.
     * Never mutates Iris-owned GPU resources.
     */
    public static ValidationResult evaluate(
            Framebuffer framebuffer,
            boolean auxiliaryPass,
            long currentFrameId,
            long lastRenderedFrameId
    ) {
        boolean hasColor = framebuffer != null
                && framebuffer.getColorAttachment() != null
                && !framebuffer.getColorAttachment().isClosed()
                && framebuffer.getColorAttachmentView() != null;
        boolean hasDepth = framebuffer != null
                && framebuffer.getDepthAttachment() != null
                && !framebuffer.getDepthAttachment().isClosed()
                && framebuffer.getDepthAttachmentView() != null;
        int fbWidth = framebuffer != null ? framebuffer.textureWidth : 0;
        int fbHeight = framebuffer != null ? framebuffer.textureHeight : 0;
        if (hasDepth) {
            GpuTexture fbDepth = framebuffer.getDepthAttachment();
            if (fbDepth.getWidth(0) != fbWidth || fbDepth.getHeight(0) != fbHeight) {
                return new ValidationResult(false,
                        IrisTerrainCompat.shaderPackInUse() ? BackendMode.IRIS_FALLBACK : BackendMode.NATIVE,
                        FallbackReason.DIMENSION_MISMATCH, 0L,
                        "Framebuffer depth texture dimensions do not match framebuffer dimensions");
            }
        }

        if (!IRIS_PRESENT) {
            return validate(ProbeSnapshot.irisAbsent(), fbWidth, fbHeight, hasColor, hasDepth,
                    auxiliaryPass, currentFrameId, lastRenderedFrameId);
        }

        boolean shaderInUse = IrisTerrainCompat.shaderPackInUse();
        if (!shaderInUse) {
            return validate(ProbeSnapshot.irisNoShader(), fbWidth, fbHeight, hasColor, hasDepth,
                    auxiliaryPass, currentFrameId, lastRenderedFrameId);
        }

        if (BRIDGE == null) {
            return validate(new ProbeSnapshot(true, false, true, false, false, false, false, false, false,
                            false, false, 0, 0, 0L, false, false, 0, 0, false),
                    fbWidth, fbHeight, hasColor, hasDepth, auxiliaryPass, currentFrameId, lastRenderedFrameId);
        }

        try {
            GpuTexture fbDepth = framebuffer != null ? framebuffer.getDepthAttachment() : null;
            ProbeSnapshot probe = BRIDGE.probe(fbDepth);
            return validate(probe, fbWidth, fbHeight, hasColor, hasDepth,
                    auxiliaryPass, currentFrameId, lastRenderedFrameId);
        } catch (Throwable t) {
            return new ValidationResult(false, BackendMode.IRIS_FALLBACK,
                    FallbackReason.RUNTIME_QUERY_ERROR, 0L,
                    t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    /**
     * Pure-logic validation entry shared by runtime and unit tests.
     */
    public static ValidationResult validate(
            ProbeSnapshot probe,
            int fbWidth,
            int fbHeight,
            boolean hasColor,
            boolean hasDepth,
            boolean auxiliaryPass,
            long currentFrameId,
            long lastRenderedFrameId
    ) {
        if (probe == null) {
            return new ValidationResult(false, BackendMode.IRIS_FALLBACK,
                    FallbackReason.RUNTIME_QUERY_ERROR, 0L, "Null probe snapshot");
        }
        if (auxiliaryPass) {
            BackendMode mode = probe.irisPresent() && probe.shaderPackInUse()
                    ? BackendMode.IRIS_FALLBACK : BackendMode.NATIVE;
            return new ValidationResult(false, mode, FallbackReason.AUXILIARY_PASS,
                    probe.shaderPackRevision(), "Auxiliary export pass skips DoF");
        }

        // Native Vanilla / Sodium / Iris-without-shader path
        if (!probe.irisPresent() || !probe.shaderPackInUse()) {
            if (!hasColor) {
                return new ValidationResult(false, BackendMode.NATIVE, FallbackReason.MISSING_COLOR, 0L,
                        "Missing color attachment");
            }
            if (!hasDepth) {
                return new ValidationResult(false, BackendMode.NATIVE, FallbackReason.MISSING_DEPTH, 0L,
                        "Missing depth attachment");
            }
            if (fbWidth <= 0 || fbHeight <= 0) {
                return new ValidationResult(false, BackendMode.NATIVE, FallbackReason.DIMENSION_MISMATCH, 0L,
                        "Invalid framebuffer dimensions");
            }
            if (currentFrameId < 0L || (currentFrameId > 0L && currentFrameId < lastRenderedFrameId)) {
                return new ValidationResult(false, BackendMode.NATIVE, FallbackReason.STALE_FRAME, 0L,
                        "Stale frame id");
            }
            if (currentFrameId > 0L && currentFrameId == lastRenderedFrameId) {
                return new ValidationResult(false, BackendMode.NATIVE, FallbackReason.DUPLICATE_FRAME_PASS, 0L,
                        "Duplicate DoF pass on same frame");
            }
            return new ValidationResult(true, BackendMode.NATIVE, FallbackReason.NONE, 0L, "");
        }

        // Iris shader-active compatibility validation
        long rev = probe.shaderPackRevision();
        if (!probe.bridgeAvailable()) {
            return fallback(FallbackReason.IRIS_BRIDGE_UNAVAILABLE, rev, "Iris compat bridge unavailable");
        }
        if (probe.shadowPass()) {
            return fallback(FallbackReason.SHADOW_PASS, rev, "Iris shadow pass active");
        }
        if (!probe.pipelinePresent() || !probe.pipelineIsIris()) {
            return fallback(FallbackReason.PIPELINE_UNAVAILABLE, rev, "Active IrisRenderingPipeline unavailable");
        }
        if (probe.pipelineDestroyed()) {
            return fallback(FallbackReason.PIPELINE_DESTROYED, rev, "IrisRenderingPipeline destroyed");
        }
        if (probe.worldRenderingActive() || probe.overridingShaders()) {
            return fallback(FallbackReason.WORLD_RENDERING_ACTIVE, rev,
                    "Iris world rendering / shader override still active");
        }
        if (!probe.renderTargetsPresent()) {
            return fallback(FallbackReason.RENDER_TARGETS_UNAVAILABLE, rev, "Iris RenderTargets unavailable");
        }
        if (probe.renderTargetsDestroyed()) {
            return fallback(FallbackReason.RENDER_TARGETS_DESTROYED, rev, "Iris RenderTargets destroyed");
        }
        if (!hasColor) {
            return fallback(FallbackReason.MISSING_COLOR, rev, "Framebuffer color attachment unavailable");
        }
        if (!hasDepth) {
            return fallback(FallbackReason.MISSING_DEPTH, rev, "Framebuffer depth attachment unavailable");
        }
        if (fbWidth <= 0 || fbHeight <= 0
                || probe.renderTargetWidth() != fbWidth
                || probe.renderTargetHeight() != fbHeight) {
            return fallback(FallbackReason.DIMENSION_MISMATCH, rev,
                    "Iris RenderTargets (" + probe.renderTargetWidth() + "x" + probe.renderTargetHeight()
                            + ") != framebuffer (" + fbWidth + "x" + fbHeight + ")");
        }
        if (probe.depthTexturePresent()) {
            if (probe.depthTextureClosed()) {
                return fallback(FallbackReason.MISSING_DEPTH, rev, "Iris depth texture is closed");
            }
            if (!probe.depthMatchesFramebuffer()) {
                // If Iris's tracked depth texture has the same dimensions as the framebuffer yet is a
                // different texture object, Iris did not rebind this framebuffer's depth attachment
                // (e.g. offscreen export target collided on iris$depthBufferVersion).
                if (probe.depthTextureWidth() == fbWidth && probe.depthTextureHeight() == fbHeight) {
                    return fallback(FallbackReason.DEPTH_TARGET_MISMATCH, rev,
                            "Iris depth texture does not match active framebuffer depth attachment");
                }
            }
        }
        if (currentFrameId < 0L || (currentFrameId > 0L && currentFrameId < lastRenderedFrameId)) {
            return fallback(FallbackReason.STALE_FRAME, rev, "Stale frame id");
        }
        if (currentFrameId > 0L && currentFrameId == lastRenderedFrameId) {
            return fallback(FallbackReason.DUPLICATE_FRAME_PASS, rev, "Duplicate DoF pass on same frame");
        }
        return new ValidationResult(true, BackendMode.IRIS_COMPAT, FallbackReason.NONE, rev, "");
    }

    private static ValidationResult fallback(FallbackReason reason, long revision, String detail) {
        return new ValidationResult(false, BackendMode.IRIS_FALLBACK, reason, revision, detail);
    }

    /**
     * Prevents an Iris 1.9.7 {@code RenderTargets.resizeIfNeeded} edge case during offscreen export
     * where a newly created export {@link Framebuffer} happens to have the exact same
     * {@code iris$depthBufferVersion} as the main window framebuffer.
     * <p>
     * Returns {@code true} if both framebuffers implement Iris's {@code Blaze3dRenderTargetExt}
     * and currently report the exact same depth buffer version.
     */
    public static boolean hasSameIrisDepthVersion(Framebuffer window, Framebuffer exportTarget) {
        if (!IRIS_PRESENT || BRIDGE == null || window == null || exportTarget == null || window == exportTarget) {
            return false;
        }
        try {
            return BRIDGE.depthBufferVersion(window) == BRIDGE.depthBufferVersion(exportTarget);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Logs a fallback reason at most once per (reason, shaderPackRevision) transition. */
    public static void logFallbackOnce(FallbackReason reason, long shaderPackRevision, String detail) {
        if (reason == null || reason == FallbackReason.NONE
                || reason == FallbackReason.AUXILIARY_PASS
                || reason == FallbackReason.DUPLICATE_FRAME_PASS) {
            return;
        }
        if (lastLoggedReason == reason && lastLoggedRevision == shaderPackRevision) {
            return;
        }
        lastLoggedReason = reason;
        lastLoggedRevision = shaderPackRevision;
        LOGGER.warn("[Director] Iris DoF compatibility fell back safely (reason={}): {}", reason, detail);
    }

    /** Resets one-shot log deduplication when DoF recovers or shaders are disabled. */
    public static void resetFallbackLogState() {
        lastLoggedReason = FallbackReason.NONE;
        lastLoggedRevision = Long.MIN_VALUE;
    }

    /** Records an export-time DoF fallback once per export session so export never fails silently. */
    public static void recordExportFallbackNotice(FallbackReason reason) {
        if (reason == null || reason == FallbackReason.NONE || reason == FallbackReason.AUXILIARY_PASS) {
            return;
        }
        if (lastExportFallbackReason != reason) {
            lastExportFallbackReason = reason;
            LOGGER.warn("[VideoExport] Director DoF requested during export but fell back under Iris (reason={}); "
                    + "exported frames will omit Director DoF until resolved.", reason);
        }
    }

    public static FallbackReason lastExportFallbackReason() {
        return lastExportFallbackReason;
    }

    public static void resetExportFallbackNotice() {
        lastExportFallbackReason = FallbackReason.NONE;
    }

    /** Cached reflective bridge to Iris 1.9.x internals (discovered once at startup). */
    private static final class Bridge {
        private final Method getPipelineManager;
        private final Method getPipelineNullable;
        private final Method getVersionCounter;
        private final Class<?> irisPipelineClass;
        private final Method shouldOverrideShaders;
        private final Field renderTargetsField;
        private final Field pipelineDestroyedField;
        private final Field isRenderingWorldField;
        private final Method getDepthTexture;
        private final Method getCurrentWidth;
        private final Method getCurrentHeight;
        private final Field renderTargetsDestroyedField;
        private final Class<?> rtExtClass;
        private final Method getDepthBufferVersion;

        Bridge(
                Class<?> irisClass,
                Class<?> pipelineManagerClass,
                Class<?> irisPipelineClass,
                Class<?> renderTargetsClass,
                Class<?> rtExtClass
        ) throws ReflectiveOperationException {
            this.irisPipelineClass = irisPipelineClass;
            this.rtExtClass = rtExtClass;
            this.getPipelineManager = irisClass.getMethod("getPipelineManager");
            this.getPipelineNullable = pipelineManagerClass.getMethod("getPipelineNullable");
            this.getVersionCounter = pipelineManagerClass.getMethod("getVersionCounterForSodiumShaderReload");
            this.shouldOverrideShaders = irisPipelineClass.getMethod("shouldOverrideShaders");

            this.renderTargetsField = irisPipelineClass.getDeclaredField("renderTargets");
            this.renderTargetsField.setAccessible(true);
            this.pipelineDestroyedField = irisPipelineClass.getDeclaredField("destroyed");
            this.pipelineDestroyedField.setAccessible(true);
            this.isRenderingWorldField = irisPipelineClass.getDeclaredField("isRenderingWorld");
            this.isRenderingWorldField.setAccessible(true);

            this.getDepthTexture = renderTargetsClass.getMethod("getDepthTexture");
            this.getCurrentWidth = renderTargetsClass.getMethod("getCurrentWidth");
            this.getCurrentHeight = renderTargetsClass.getMethod("getCurrentHeight");
            this.renderTargetsDestroyedField = renderTargetsClass.getDeclaredField("destroyed");
            this.renderTargetsDestroyedField.setAccessible(true);

            this.getDepthBufferVersion = rtExtClass.getMethod("iris$getDepthBufferVersion");
        }

        int depthBufferVersion(Framebuffer framebuffer) throws ReflectiveOperationException {
            if (!rtExtClass.isInstance(framebuffer)) {
                return Integer.MIN_VALUE;
            }
            return (int) getDepthBufferVersion.invoke(framebuffer);
        }

        ProbeSnapshot probe(GpuTexture framebufferDepth) throws ReflectiveOperationException {
            boolean shadowPass = IrisTerrainCompat.isRenderingShadowPass();
            Object manager = getPipelineManager.invoke(null);
            if (manager == null) {
                return new ProbeSnapshot(true, true, true, shadowPass, false, false, false, false, false,
                        false, false, 0, 0, 0L, false, false, 0, 0, false);
            }
            int reloadCounter = (int) getVersionCounter.invoke(manager);
            Object pipeline = getPipelineNullable.invoke(manager);
            if (pipeline == null) {
                return new ProbeSnapshot(true, true, true, shadowPass, false, false, false, false, false,
                        false, false, 0, 0, ((long) reloadCounter << 32), false, false, 0, 0, false);
            }
            boolean isIrisPipeline = irisPipelineClass.isInstance(pipeline);
            long revision = (((long) reloadCounter) << 32) | (System.identityHashCode(pipeline) & 0xFFFF_FFFFL);
            if (revision == 0L) {
                revision = 1L;
            }
            if (!isIrisPipeline) {
                return new ProbeSnapshot(true, true, true, shadowPass, true, false, false, false, false,
                        false, false, 0, 0, revision, false, false, 0, 0, false);
            }

            boolean pipelineDestroyed = pipelineDestroyedField.getBoolean(pipeline);
            boolean worldRendering = isRenderingWorldField.getBoolean(pipeline);
            boolean overridingShaders = (boolean) shouldOverrideShaders.invoke(pipeline);
            Object renderTargets = renderTargetsField.get(pipeline);
            if (renderTargets == null) {
                return new ProbeSnapshot(true, true, true, shadowPass, true, true, pipelineDestroyed,
                        worldRendering, overridingShaders, false, false, 0, 0, revision,
                        false, false, 0, 0, false);
            }

            boolean rtDestroyed = renderTargetsDestroyedField.getBoolean(renderTargets);
            int rtWidth = (int) getCurrentWidth.invoke(renderTargets);
            int rtHeight = (int) getCurrentHeight.invoke(renderTargets);
            GpuTexture irisDepth = (GpuTexture) getDepthTexture.invoke(renderTargets);
            boolean depthPresent = irisDepth != null;
            boolean depthClosed = depthPresent && irisDepth.isClosed();
            int depthW = depthPresent && !depthClosed ? irisDepth.getWidth(0) : 0;
            int depthH = depthPresent && !depthClosed ? irisDepth.getHeight(0) : 0;
            boolean depthMatches = depthPresent && framebufferDepth != null && irisDepth == framebufferDepth;

            return new ProbeSnapshot(
                    true, true, true, shadowPass,
                    true, true, pipelineDestroyed, worldRendering, overridingShaders,
                    true, rtDestroyed, rtWidth, rtHeight, revision,
                    depthPresent, depthClosed, depthW, depthH, depthMatches
            );
        }
    }
}
