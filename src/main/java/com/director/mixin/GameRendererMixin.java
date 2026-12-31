package com.director.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.joml.Matrix4f;
import com.director.client.DirectorClientController;
import com.director.client.camera.CameraRenderOverride;
import com.director.export.video.VideoRenderPipeline;
import com.director.timeline.playback.camera.CameraSample;
import com.director.ui.DirectorScreen;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.client.render.RenderTickCounter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * GameRendererMixin — camera overrides + preview playback clock entry.
 * <p>
 * Preview timeline advancement runs in {@code renderWorld} HEAD via
 * {@link com.director.ui.coordinator.UIPlaybackBridge#tickFromRenderWorldHead} so the same
 * frame's world render samples an up-to-date playhead. Do not reintroduce a second UIManager
 * wall-clock driver.
 * <p>
 * Also keeps hand/player hide behaviour and timeline FOV override when owner=TIMELINE.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @WrapMethod(method = "renderWorld")
    private void director$exportRenderTarget(RenderTickCounter ticks, Operation<Void> original) {
        VideoRenderPipeline.getInstance().renderWorld(ticks, () -> original.call(ticks));
    }

    /**
     * Skip first-person held items/arms only — do not cancel the whole {@code renderHand}
     * (it also flushes deferred entity draws after the depth clear).
     */
    @WrapOperation(
            method = "renderHand",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/render/item/HeldItemRenderer;renderItem(F"
                            + "Lnet/minecraft/client/util/math/MatrixStack;"
                            + "Lnet/minecraft/client/render/command/OrderedRenderCommandQueue;"
                            + "Lnet/minecraft/client/network/ClientPlayerEntity;I)V"))
    private void director$skipFirstPersonHands(
            net.minecraft.client.render.item.HeldItemRenderer instance,
            float tickProgress,
            net.minecraft.client.util.math.MatrixStack matrices,
            net.minecraft.client.render.command.OrderedRenderCommandQueue queue,
            net.minecraft.client.network.ClientPlayerEntity player,
            int light,
            Operation<Void> original) {
        if (com.director.client.camera.PlayerCameraRecorder.active()
                || DirectorClientController.getInstance().shouldHideVanillaHud()) {
            return;
        }
        original.call(instance, tickProgress, matrices, queue, player, light);
    }

    @Inject(method = "renderWorld", at = @At("HEAD"))
    private void director$onRenderWorldHead(RenderTickCounter tickCounter, CallbackInfo ci) {
        var mc = net.minecraft.client.MinecraftClient.getInstance();
        com.director.client.camera.PlayerCameraRecorder.beforeRender(mc);
        if (mc.currentScreen instanceof DirectorScreen screen) {
            var uiManager = screen.getUIManager();
            if (uiManager != null) {
                // 播放驱动必须在世界渲染前完成，避免相机/方块状态落后一帧
                uiManager.getPlaybackBridge().tickFromRenderWorldHead(tickCounter);
            }
        }

        // 🎥 视频导出：在世界渲染开始前驱动时间线/相机（避免额外 renderWorld）
        VideoRenderPipeline.getInstance().onRenderWorldHead(tickCounter);
        if (!VideoRenderPipeline.getInstance().auxiliaryPass()) {
            com.director.client.camera.CameraDepthOfField.onMainWorldFrameStart();
        }
        // Keep F1 hide pinned for the capture framebuffer (hands gate on hudHidden).
        com.director.export.video.ExportVanillaHudLock.reassert();
    }

    @Inject(method = "renderWorld", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/render/WorldRenderer;render(Lnet/minecraft/client/util/ObjectAllocator;"
                    + "Lnet/minecraft/client/render/RenderTickCounter;ZLnet/minecraft/client/render/Camera;"
                    + "Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;"
                    + "Lcom/mojang/blaze3d/buffers/GpuBufferSlice;Lorg/joml/Vector4f;Z)V"))
    private void director$applyDepthOfField(RenderTickCounter ticks, CallbackInfo ci) {
        com.director.lighting.PointLightRuntime.onWorldRendered();
        VideoRenderPipeline.getInstance().onGeometryRendered();
        if(VideoRenderPipeline.getInstance().auxiliaryPass())return;
        com.director.client.camera.CameraDepthOfField.render(
                net.minecraft.client.MinecraftClient.getInstance().getFramebuffer());
    }

    @Inject(method = "renderWorld", at = @At("TAIL"))
    private void director$onRenderWorldTail(RenderTickCounter tickCounter, CallbackInfo ci) {
        // 🎥 视频导出：在世界渲染结束后（HUD 之前）抓取画面到指定分辨率 offscreen framebuffer
        VideoRenderPipeline.getInstance().onRenderWorldTail();
        var diag = com.director.client.debug.DirectorPerformanceDiagnostics.get();
        if (diag.isEnabled() && !VideoRenderPipeline.getInstance().auxiliaryPass()) {
            diag.onFrameEnd();
        }
    }

    @WrapOperation(method = "getBasicProjectionMatrix", at = @At(value = "INVOKE",
            target = "Lorg/joml/Matrix4f;perspective(FFFF)Lorg/joml/Matrix4f;", remap = false))
    private Matrix4f director$applyClippingPlanes(Matrix4f matrix, float fov, float aspect, float near, float far,
                                                   Operation<Matrix4f> original) {
        var dimensions = com.director.export.video.ExportRenderDimensions.current();
        if (dimensions != null) aspect = dimensions.projectionAspect();
        var state = CameraRenderOverride.get();
        if (state.isTimelineOwner()) {
            var sample = state.sample();
            if (sample != null && sample.hasValidOrthographic()) {
                float safeAspect = (Float.isFinite(aspect) && aspect > 1e-4f) ? aspect : (16.0f / 9.0f);
                float halfH = sample.orthoHalfHeight();
                float halfW = halfH * safeAspect;
                return matrix.setOrtho(-halfW, halfW, -halfH, halfH, sample.nearPlane(), sample.farPlane());
            }
            if (sample != null && sample.hasValidClippingPlanes()) {
                return original.call(matrix, fov, aspect, sample.nearPlane(), sample.farPlane());
            }
        }
        return original.call(matrix, fov, aspect, near, far);
    }

    /**
     * 统一摄像机系统：只在时间线接管时覆盖 FOV。
     * 玩家模式下完全使用原版 FOV（包括动态 FOV 等）。
     */
    @Inject(
            method = "getFov",
            at = @At("HEAD"),
            cancellable = true
    )
    private void director$overrideFov(Camera camera,
                                          float tickDelta,
                                          boolean changingFov,
                                          CallbackInfoReturnable<Float> cir) {
        Float frozen = VideoRenderPipeline.getInstance().frozenPlayerFov();
        if (frozen != null) {
            cir.setReturnValue(frozen);
            return;
        }
        CameraRenderOverride state = CameraRenderOverride.get();

        if (!state.isTimelineOwner()) {
            return;
        }

        CameraSample sample = state.sample();
        if (sample != null) {
            cir.setReturnValue(sample.fov());
        }
    }
}
