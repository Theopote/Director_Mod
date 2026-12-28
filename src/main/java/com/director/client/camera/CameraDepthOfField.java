package com.director.client.camera;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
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

    private static SimpleFramebuffer colorCopy;
    private static GpuBuffer lensBuffer;
    private static int cachedNearPlane;
    private static int cachedFarPlane;
    private static int cachedFocusDistance;
    private static int cachedAperture;
    private static boolean lensUploaded;

    private CameraDepthOfField() {}

    /**
     * Returns {@code true} when an Iris shader pack is active and owns the G-Buffer/depth
     * post-processing pipeline, so Director's standalone main-framebuffer DoF pass must yield.
     */
    public static boolean isBlockedByIrisShader() {
        return com.director.core.animation.IrisTerrainCompat.shaderPackInUse();
    }

    public static void render(Framebuffer framebuffer) {
        if (isBlockedByIrisShader()) return;
        var state = CameraRenderOverride.get();
        if (!state.isTimelineOwner() || !state.sample().hasValidDepthOfField()
                || framebuffer == null || framebuffer.getDepthAttachmentView() == null) return;
        var sample = state.sample();
        int width = framebuffer.textureWidth;
        int height = framebuffer.textureHeight;
        if (width <= 0 || height <= 0) return;

        var device = RenderSystem.getDevice();
        if (colorCopy == null) colorCopy = new SimpleFramebuffer("Director DOF source", width, height, false);
        else if (colorCopy.textureWidth != width || colorCopy.textureHeight != height) colorCopy.resize(width, height);
        if (lensBuffer == null) {
            lensBuffer = device.createBuffer(() -> "Director DOF lens",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, 16);
            lensUploaded = false;
        }

        var encoder = device.createCommandEncoder();
        int nearPlane = Float.floatToRawIntBits(sample.nearPlane());
        int farPlane = Float.floatToRawIntBits(sample.farPlane());
        int focusDistance = Float.floatToRawIntBits(sample.focusDistance());
        int aperture = Float.floatToRawIntBits(sample.aperture());
        if (!lensUploaded || nearPlane != cachedNearPlane || farPlane != cachedFarPlane
                || focusDistance != cachedFocusDistance || aperture != cachedAperture) {
            try (var memory = MemoryStack.stackPush()) {
                var lens = memory.malloc(16);
                lens.putFloat(sample.nearPlane()).putFloat(sample.farPlane())
                        .putFloat(sample.focusDistance()).putFloat(sample.aperture()).flip();
                encoder.writeToBuffer(lensBuffer.slice(), lens);
            }
            cachedNearPlane = nearPlane;
            cachedFarPlane = farPlane;
            cachedFocusDistance = focusDistance;
            cachedAperture = aperture;
            lensUploaded = true;
        }
        encoder.copyTextureToTexture(framebuffer.getColorAttachment(), colorCopy.getColorAttachment(),
                0, 0, 0, 0, 0, width, height);
        try (var pass = encoder.createRenderPass(() -> "Director depth of field",
                framebuffer.getColorAttachmentView(), OptionalInt.empty())) {
            pass.setPipeline(PIPELINE);
            pass.bindSampler("ColorSampler", colorCopy.getColorAttachmentView());
            pass.bindSampler("DepthSampler", framebuffer.getDepthAttachmentView());
            pass.setUniform("Lens", lensBuffer);
            pass.draw(0, 3);
        }
    }

    public static void close() {
        if (colorCopy != null) {
            colorCopy.delete();
            colorCopy = null;
        }
        if (lensBuffer != null) {
            lensBuffer.close();
            lensBuffer = null;
        }
        lensUploaded = false;
    }
}
