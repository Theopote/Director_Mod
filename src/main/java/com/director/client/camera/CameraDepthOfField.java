package com.director.client.camera;

import com.director.core.animation.IrisTerrainCompat;
import com.director.export.video.VideoRenderPipeline;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.Framebuffer;
import net.minecraft.client.gl.SimpleFramebuffer;
import net.minecraft.client.gl.UniformType;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.Identifier;
import org.lwjgl.system.MemoryStack;

import java.util.OptionalInt;

/**
 * Applies the timeline's depth-based blur to the completed world color buffer.
 * <p>
 * Supports Vanilla, Sodium, Iris (no shader pack), and Iris with an active shader pack (via
 * {@link IrisDepthOfFieldCompat} after Iris finishes its final composite pass). Director only
 * owns {@code colorCopy} and {@code lensBuffer}; framebuffer depth views are strictly borrowed
 * for the duration of the render pass and are never closed or mutated by Director.
 */
public final class CameraDepthOfField {
    private static final RenderPipeline PIPELINE = RenderPipeline.builder()
            .withLocation(Identifier.of("director", "pipeline/camera_dof"))
            .withVertexShader(Identifier.of("director", "core/camera_dof"))
            .withFragmentShader(Identifier.of("director", "core/camera_dof"))
            .withSampler("ColorSampler").withSampler("DepthSampler")
            .withUniform("Lens", UniformType.UNIFORM_BUFFER)
            .withVertexFormat(VertexFormats.EMPTY, VertexFormat.DrawMode.TRIANGLES)
            .withCull(false).withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false).withoutBlend()
            .build();

    private static final CameraDepthOfFieldLifecycle LIFECYCLE = new CameraDepthOfFieldLifecycle();

    /** Director-owned full-resolution color copy (never Iris-owned). */
    private static SimpleFramebuffer colorCopy;
    /** Director-owned 16-byte Lens UBO (never Iris-owned). */
    private static GpuBuffer lensBuffer;

    /** Monotonic per-main-world-pass frame counter for single-pass & stale-frame verification. */
    private static long currentWorldFrameId = 0L;

    private CameraDepthOfField() {}

    /** Advances the main world frame counter at {@code GameRenderer.renderWorld(HEAD)}. */
    public static void onMainWorldFrameStart() {
        currentWorldFrameId++;
        if (currentWorldFrameId <= 0L) {
            currentWorldFrameId = 1L;
        }
    }

    /**
     * Returns {@code true} when an Iris shader pack is active and Director's DoF cannot safely run
     * in the current shader environment (compat bridge unavailable or latest frame fell back).
     */
    public static boolean isBlockedByIrisShader() {
        if (!IrisTerrainCompat.shaderPackInUse()) {
            return false;
        }
        if (!IrisDepthOfFieldCompat.isBridgeAvailable()) {
            return true;
        }
        return LIFECYCLE.currentBackendMode() == IrisDepthOfFieldCompat.BackendMode.IRIS_FALLBACK;
    }

    /** Returns {@code true} when an Iris shader pack is active and Director DoF is running in Iris-compat mode. */
    public static boolean isIrisCompatActive() {
        return IrisTerrainCompat.shaderPackInUse()
                && IrisDepthOfFieldCompat.isBridgeAvailable()
                && LIFECYCLE.currentBackendMode() != IrisDepthOfFieldCompat.BackendMode.IRIS_FALLBACK;
    }

    public static IrisDepthOfFieldCompat.BackendMode currentBackendMode() {
        return LIFECYCLE.currentBackendMode();
    }

    public static IrisDepthOfFieldCompat.FallbackReason lastFallbackReason() {
        return LIFECYCLE.lastFallbackReason();
    }

    /** Exposes diagnostic lifecycle counters (for tests and diagnostics; zero allocations). */
    public static CameraDepthOfFieldLifecycle.Stats diagnostics() {
        return LIFECYCLE.stats();
    }

    public static void render(Framebuffer framebuffer) {
        var state = CameraRenderOverride.get();
        var sample = state.sample();
        boolean auxiliaryPass = VideoRenderPipeline.getInstance().auxiliaryPass();
        boolean timelineRequestedDoF = state.isTimelineOwner() && sample.hasValidDepthOfField();

        var validation = IrisDepthOfFieldCompat.evaluate(
                framebuffer,
                auxiliaryPass,
                currentWorldFrameId,
                LIFECYCLE.lastRenderedFrameId()
        );

        boolean irisBlocked = !validation.allowed()
                && validation.backendMode() == IrisDepthOfFieldCompat.BackendMode.IRIS_FALLBACK;
        int width = framebuffer != null ? framebuffer.textureWidth : 0;
        int height = framebuffer != null ? framebuffer.textureHeight : 0;
        boolean validDoF = validation.allowed() && sample.hasValidDepthOfField();

        var action = LIFECYCLE.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(
                irisBlocked,
                state.isTimelineOwner(),
                validDoF,
                auxiliaryPass,
                width,
                height,
                System.nanoTime(),
                validation.backendMode(),
                validation.reason(),
                validation.shaderPackRevision(),
                currentWorldFrameId
        ));

        if (irisBlocked && timelineRequestedDoF) {
            IrisDepthOfFieldCompat.logFallbackOnce(
                    validation.reason(), validation.shaderPackRevision(), validation.detail());
            if (VideoRenderPipeline.getInstance().isExportWorldPass()) {
                IrisDepthOfFieldCompat.recordExportFallbackNotice(validation.reason());
            }
        }

        switch (action) {
            case SKIP, KEEP_IDLE_AND_SKIP -> {
                return;
            }
            case RELEASE_AND_SKIP -> {
                close();
                return;
            }
            case CREATE_AND_RENDER, RESIZE_AND_RENDER, RECREATE_AND_RENDER, REUSE_AND_RENDER -> {
                // Proceed below on render thread.
            }
        }

        boolean irisCompatPass = validation.backendMode() == IrisDepthOfFieldCompat.BackendMode.IRIS_COMPAT;
        var device = RenderSystem.getDevice();
        try {
            if (action == CameraDepthOfFieldLifecycle.Action.RECREATE_AND_RENDER) {
                close();
            }
            if (action == CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER
                    || action == CameraDepthOfFieldLifecycle.Action.RECREATE_AND_RENDER
                    || colorCopy == null || lensBuffer == null) {
                if (colorCopy == null) {
                    colorCopy = new SimpleFramebuffer("Director DOF source", width, height, false);
                } else if (colorCopy.textureWidth != width || colorCopy.textureHeight != height) {
                    colorCopy.resize(width, height);
                }
                if (lensBuffer == null) {
                    lensBuffer = device.createBuffer(() -> "Director DOF lens",
                            GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 16);
                }
                LIFECYCLE.onCreated(width, height, validation.shaderPackRevision());
            } else if (action == CameraDepthOfFieldLifecycle.Action.RESIZE_AND_RENDER) {
                colorCopy.resize(width, height);
                LIFECYCLE.onResized(width, height);
            }
        } catch (Throwable t) {
            close();
            if (irisCompatPass) {
                LIFECYCLE.onFallback(IrisDepthOfFieldCompat.FallbackReason.GPU_RESOURCE_FAILURE);
                IrisDepthOfFieldCompat.logFallbackOnce(
                        IrisDepthOfFieldCompat.FallbackReason.GPU_RESOURCE_FAILURE,
                        validation.shaderPackRevision(),
                        t.getClass().getSimpleName() + ": " + t.getMessage());
                if (VideoRenderPipeline.getInstance().isExportWorldPass()) {
                    IrisDepthOfFieldCompat.recordExportFallbackNotice(
                            IrisDepthOfFieldCompat.FallbackReason.GPU_RESOURCE_FAILURE);
                }
                return;
            }
            throw t;
        }

        boolean timingEnabled = com.director.client.debug.DirectorPerformanceDiagnostics.get().isEnabled();
        long submitStart = timingEnabled ? System.nanoTime() : 0L;

        try {
            var encoder = device.createCommandEncoder();
            if (LIFECYCLE.needsLensUpload(sample.nearPlane(), sample.farPlane(),
                    sample.focusDistance(), sample.aperture())) {
                try (var memory = MemoryStack.stackPush()) {
                    var lens = memory.malloc(16);
                    lens.putFloat(sample.nearPlane()).putFloat(sample.farPlane())
                            .putFloat(sample.focusDistance()).putFloat(sample.aperture()).flip();
                    encoder.writeToBuffer(lensBuffer.slice(), lens);
                }
                LIFECYCLE.markLensUploaded(sample.nearPlane(), sample.farPlane(),
                        sample.focusDistance(), sample.aperture());
            }
            encoder.copyTextureToTexture(framebuffer.getColorAttachment(), colorCopy.getColorAttachment(),
                    0, 0, 0, 0, 0, width, height);
            LIFECYCLE.onColorCopied();
            // Borrow framebuffer's depth attachment view read-only; never close or own it.
            try (var pass = encoder.createRenderPass(() -> "Director depth of field",
                    framebuffer.getColorAttachmentView(), OptionalInt.empty())) {
                pass.setPipeline(PIPELINE);
                pass.bindSampler("ColorSampler", colorCopy.getColorAttachmentView());
                pass.bindSampler("DepthSampler", framebuffer.getDepthAttachmentView());
                pass.setUniform("Lens", lensBuffer);
                pass.draw(0, 3);
            }
            IrisDepthOfFieldCompat.resetFallbackLogState();
            if (timingEnabled) {
                LIFECYCLE.onRendered(System.nanoTime() - submitStart, currentWorldFrameId);
            } else {
                LIFECYCLE.onRendered(-1L, currentWorldFrameId);
            }
        } catch (Throwable t) {
            if (irisCompatPass) {
                close();
                LIFECYCLE.onFallback(IrisDepthOfFieldCompat.FallbackReason.GPU_RESOURCE_FAILURE);
                IrisDepthOfFieldCompat.logFallbackOnce(
                        IrisDepthOfFieldCompat.FallbackReason.GPU_RESOURCE_FAILURE,
                        validation.shaderPackRevision(),
                        t.getClass().getSimpleName() + ": " + t.getMessage());
                if (VideoRenderPipeline.getInstance().isExportWorldPass()) {
                    IrisDepthOfFieldCompat.recordExportFallbackNotice(
                            IrisDepthOfFieldCompat.FallbackReason.GPU_RESOURCE_FAILURE);
                }
                return;
            }
            throw t;
        }
    }

    /**
     * Releases cached DoF GPU resources on the render thread when a lifecycle event occurs
     * (e.g. closing Director, disconnecting/switching worlds). Safe to call from any thread
     * and safe when {@code client} is {@code null} (headless tests).
     */
    public static void requestCloseOnRenderThread(MinecraftClient client) {
        if (client == null) {
            return;
        }
        if (client.isOnThread()) {
            close();
        } else {
            long targetEpoch = LIFECYCLE.lifecycleEpoch();
            client.execute(() -> closeIfEpochUnchanged(targetEpoch));
        }
    }

    /** Closes only if no newer create/resize/release has occurred since {@code expectedEpoch}. */
    static boolean closeIfEpochUnchanged(long expectedEpoch) {
        if (!LIFECYCLE.matchesEpoch(expectedEpoch)) {
            return false;
        }
        close();
        return true;
    }

    /**
     * Releases ONLY Director-owned GPU resources ({@code colorCopy} and {@code lensBuffer}).
     * Never touches or releases Iris-owned or Minecraft-owned framebuffer attachments.
     */
    public static void close() {
        SimpleFramebuffer copy = colorCopy;
        colorCopy = null;
        GpuBuffer buffer = lensBuffer;
        lensBuffer = null;
        try {
            if (copy != null) {
                copy.delete();
            }
        } finally {
            try {
                if (buffer != null) {
                    buffer.close();
                }
            } finally {
                LIFECYCLE.onReleased();
            }
        }
    }
}
