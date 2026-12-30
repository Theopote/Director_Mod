package com.director.client.camera;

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

/** Applies the timeline's depth-based blur to the completed world color buffer. */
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

    private static SimpleFramebuffer colorCopy;
    private static GpuBuffer lensBuffer;

    private CameraDepthOfField() {}

    /**
     * Returns {@code true} when an Iris shader pack is active and owns the G-Buffer/depth
     * post-processing pipeline, so Director's standalone main-framebuffer DoF pass must yield.
     */
    public static boolean isBlockedByIrisShader() {
        return com.director.core.animation.IrisTerrainCompat.shaderPackInUse();
    }

    /** Exposes diagnostic lifecycle counters (for tests and diagnostics; zero allocations). */
    public static CameraDepthOfFieldLifecycle.Stats diagnostics() {
        return LIFECYCLE.stats();
    }

    public static void render(Framebuffer framebuffer) {
        boolean irisBlocked = isBlockedByIrisShader();
        var state = CameraRenderOverride.get();
        var sample = state.sample();
        boolean hasAttachments = framebuffer != null
                && framebuffer.getColorAttachment() != null
                && framebuffer.getColorAttachmentView() != null
                && framebuffer.getDepthAttachmentView() != null;
        int width = framebuffer != null ? framebuffer.textureWidth : 0;
        int height = framebuffer != null ? framebuffer.textureHeight : 0;
        boolean validDoF = hasAttachments && sample.hasValidDepthOfField();

        var action = LIFECYCLE.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(
                irisBlocked,
                state.isTimelineOwner(),
                validDoF,
                false,
                width,
                height,
                System.nanoTime()
        ));

        switch (action) {
            case SKIP, KEEP_IDLE_AND_SKIP -> {
                return;
            }
            case RELEASE_AND_SKIP -> {
                close();
                return;
            }
            case CREATE_AND_RENDER, RESIZE_AND_RENDER, REUSE_AND_RENDER -> {
                // Proceed below on render thread.
            }
        }

        var device = RenderSystem.getDevice();
        try {
            if (action == CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER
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
                LIFECYCLE.onCreated(width, height);
            } else if (action == CameraDepthOfFieldLifecycle.Action.RESIZE_AND_RENDER) {
                colorCopy.resize(width, height);
                LIFECYCLE.onResized(width, height);
            }
        } catch (Throwable t) {
            close();
            throw t;
        }

        boolean timingEnabled = com.director.client.debug.DirectorPerformanceDiagnostics.get().isEnabled();
        long submitStart = timingEnabled ? System.nanoTime() : 0L;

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
        try (var pass = encoder.createRenderPass(() -> "Director depth of field",
                framebuffer.getColorAttachmentView(), OptionalInt.empty())) {
            pass.setPipeline(PIPELINE);
            pass.bindSampler("ColorSampler", colorCopy.getColorAttachmentView());
            pass.bindSampler("DepthSampler", framebuffer.getDepthAttachmentView());
            pass.setUniform("Lens", lensBuffer);
            pass.draw(0, 3);
        }
        if (timingEnabled) {
            LIFECYCLE.onRendered(System.nanoTime() - submitStart);
        } else {
            LIFECYCLE.onRendered();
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
