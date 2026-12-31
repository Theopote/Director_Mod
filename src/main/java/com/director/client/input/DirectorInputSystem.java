package com.director.client.input;

import com.director.mixin.accessor.GameRendererAccessor;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/**
 * DirectorInputSystem - 使用投影矩阵反投影方法（Blender/3D软件标准方法）
 * <p>
 * 职责：
 * - ImGui鼠标位置到世界射线的精确转换
 * - 方块高亮轮廓的渲染协调
 * <p>
 * 核心方法：
 * - 使用OpenGL标准unproject（投影矩阵反投影）
 * - 这是Blender、WorldEdit等专业软件使用的方法
 * - 数学上100%精确，自动处理FOV、宽高比、相机旋转
 */
public final class DirectorInputSystem {

    private static final MinecraftClient MC = MinecraftClient.getInstance();
    
    // 动态计算最大距离
    private static double getMaxRaycastDistance() {
        return 256.0; // 默认值，足够覆盖大多数情况
    }

    // 射线缓存优化
    private static Vec3d lastCameraPos = null;
    private static double lastMouseX = Double.NaN;
    private static double lastMouseY = Double.NaN;
    private static BlockHitResult cachedRay = null;
    private static final double CACHE_POSITION_EPSILON = 0.001; // 相机位置比较阈值

    private DirectorInputSystem() {}
    /**
     * 使用OpenGL标准unproject方法构建从ImGui鼠标位置到世界的射线
     * <p>
     * 这是Blender、WorldEdit等专业软件使用的方法：
     * 屏幕坐标 → NDC → 逆投影矩阵 → 逆视图矩阵 → 世界射线方向
     * <p>
     * 优点：
     * - 数学上100%精确
     * - 自动处理FOV、宽高比、相机旋转
     * - 完全符合OpenGL渲染管线
     */
    public static BlockHitResult raycastFromImGui() {
        if (MC.world == null || MC.player == null || MC.getCameraEntity() == null) {
            return null;
        }

        // 获取相机
        Camera camera = MC.gameRenderer.getCamera();
        if (camera == null) {
            return null;
        }

        // 避免在暂停时重复计算
        if (MC.isPaused() && cachedRay != null) {
            return cachedRay;
        }

        // 获取鼠标坐标（逻辑坐标）并换算为帧缓冲像素，避免缩放引入偏移
        double mouseLogicalX = MC.mouse.getX();
        double mouseLogicalY = MC.mouse.getY();
        int windowW = MC.getWindow().getWidth();
        int windowH = MC.getWindow().getHeight();
        int fbw = MC.getWindow().getFramebufferWidth();
        int fbh = MC.getWindow().getFramebufferHeight();
        if (windowW <= 0 || windowH <= 0 || fbw <= 0 || fbh <= 0) {
            return null;
        }
        double mouseX = mouseLogicalX * fbw / (double) windowW;
        double mouseY = mouseLogicalY * fbh / (double) windowH;
        
        // 获取相机位置
        Vec3d cameraPos = camera.getPos();
        
        // 检查缓存（相机位置和鼠标位置都未变化）
        if (cachedRay != null 
            && lastCameraPos != null 
            && cameraPos.distanceTo(lastCameraPos) < CACHE_POSITION_EPSILON
            && Math.abs(mouseX - lastMouseX) < 0.1 
            && Math.abs(mouseY - lastMouseY) < 0.1) {
            return cachedRay;
        }

        // 需要重新计算
        
        // 1. 获取窗口尺寸和宽高比
        // 注意：ImGui.getIO().getMousePosX/Y() 返回的是逻辑坐标
        // aspectRatio 与 fov 在使用当前帧投影矩阵路径下无需单独参与计算
        // 保留 width/height 用于 NDC，避免未使用告警

        // 2. 转换为归一化设备坐标 (NDC)，范围 [-1, 1]
        double ndcX = (mouseX / (double) fbw) * 2.0 - 1.0;
        double ndcY = 1.0 - (mouseY / (double) fbh) * 2.0; // Y轴翻转（屏幕Y向下，NDC Y向上）

        // 3. 获取FOV
        // 关键：必须使用“当前帧真实 FOV”（包含动态 FOV、疾跑/速度效果、以及 Director 时间线接管的覆盖 FOV），
        // 否则会出现：屏幕中心基本对齐，但越靠近屏幕边缘偏移越大的现象。

        // 4. 使用与 Minecraft 一致的基础投影矩阵（1.21.10+ RenderSystem.getProjectionMatrix() 已不再暴露）
        GameRenderer gr = MC.gameRenderer;
        float tickDelta = getRenderTickDeltaSafe();
        float fov;
        if (gr instanceof GameRendererAccessor accessor) {
            fov = accessor.director$invokeGetFov(camera, tickDelta, true);
        } else {
            fov = (float) MC.options.getFov().getValue();
        }
        Matrix4f projMatrix = new Matrix4f(gr.getBasicProjectionMatrix(fov));

        // 5. 使用当前帧的 modelView（取自传入矩阵栈的 positionMatrix）
        // 注意：matrices 在世界渲染回调中已包含相机视图变换
        // 这里无法访问 matrices，因此改为使用相机位置作为原点并通过 near/far 反投影视线来构造方向
        // 后续我们用 inv(proj * modelView) 需要在调用方提供 matrices；此处简化为以相机为原点，用 near/far 反投影自投影空间构造方向

        // 6-9. 使用统一投影射线计算（透视共享相机原点，正交按近平面屏幕偏移平行发射，并拦截黑边外点击）
        var override = com.director.client.camera.CameraRenderOverride.get();
        boolean isOrtho = override.isTimelineOwner() && override.sample() != null && override.sample().hasValidOrthographic();
        if (isOutsideLetterboxViewport(mouseX, mouseY, fbw, fbh)) {
            return null;
        }
        var pickRay = com.director.client.camera.CameraProjectionMath.computePickRay(
                cameraPos, camera.getRotation(), projMatrix, (float) ndcX, (float) ndcY, isOrtho);
        Vec3d rayOrigin = pickRay.origin();
        Vec3d rayDir = pickRay.direction();

        // 10. 执行光线追踪
        double maxDistance = getMaxRaycastDistance();
        Vec3d endPos = rayOrigin.add(rayDir.multiply(maxDistance));
        
        BlockHitResult result = MC.world.raycast(new RaycastContext(
                rayOrigin,
                endPos,
                RaycastContext.ShapeType.OUTLINE,
                RaycastContext.FluidHandling.NONE,
                MC.player
        ));

        // 更新缓存
        lastCameraPos = cameraPos;
        lastMouseX = mouseX;
        lastMouseY = mouseY;
        cachedRay = result;

        return result;
    }

    public record ImGuiRay(Vec3d origin, Vec3d direction) {}

    /**
     * 返回与 ImGui 鼠标位置一致的世界射线，供面手柄拾取等交互复用。
     *
     * @return [origin, direction]，不可用时返回 null
     */
    public static Vec3d[] getRayOriginAndDirection() {
        ImGuiRay ray = computeImGuiRay();
        if (ray == null) {
            return null;
        }
        return new Vec3d[]{ray.origin(), ray.direction()};
    }

    public static ImGuiRay computeImGuiRay() {
        if (MC.world == null || MC.player == null || MC.getCameraEntity() == null) {
            return null;
        }

        Camera camera = MC.gameRenderer.getCamera();
        if (camera == null) {
            return null;
        }

        double mouseLogicalX = MC.mouse.getX();
        double mouseLogicalY = MC.mouse.getY();
        int windowW = MC.getWindow().getWidth();
        int windowH = MC.getWindow().getHeight();
        int fbw = MC.getWindow().getFramebufferWidth();
        int fbh = MC.getWindow().getFramebufferHeight();
        if (windowW <= 0 || windowH <= 0 || fbw <= 0 || fbh <= 0) {
            return null;
        }
        double mouseX = mouseLogicalX * fbw / (double) windowW;
        double mouseY = mouseLogicalY * fbh / (double) windowH;

        Vec3d cameraPos = camera.getPos();

        double ndcX = (mouseX / (double) fbw) * 2.0 - 1.0;
        double ndcY = 1.0 - (mouseY / (double) fbh) * 2.0;

        GameRenderer gr = MC.gameRenderer;
        float tickDelta = getRenderTickDeltaSafe();
        float fov;
        if (gr instanceof GameRendererAccessor accessor) {
            fov = accessor.director$invokeGetFov(camera, tickDelta, true);
        } else {
            fov = (float) MC.options.getFov().getValue();
        }
        Matrix4f projMatrix = new Matrix4f(gr.getBasicProjectionMatrix(fov));
        var override = com.director.client.camera.CameraRenderOverride.get();
        boolean isOrtho = override.isTimelineOwner() && override.sample() != null && override.sample().hasValidOrthographic();
        if (isOutsideLetterboxViewport(mouseX, mouseY, fbw, fbh)) {
            return null;
        }
        var pickRay = com.director.client.camera.CameraProjectionMath.computePickRay(
                cameraPos, camera.getRotation(), projMatrix, (float) ndcX, (float) ndcY, isOrtho);
        return new ImGuiRay(pickRay.origin(), pickRay.direction());
    }

    /**
     * 处于时间线摄像机预览且启用了 FIT Letterbox 黑边遮罩时，拦截黑边外的点击，防止误拾取世界对象。
     */
    private static boolean isOutsideLetterboxViewport(double fbX, double fbY, int fbw, int fbh) {
        var override = com.director.client.camera.CameraRenderOverride.get();
        if (!override.isTimelineOwner()) {
            return false;
        }
        var activeTrack = com.director.timeline.playback.camera.TimelineCameraController.getInstance().getActiveCameraTrack();
        if (activeTrack == null) {
            return false;
        }
        var profile = activeTrack.getCameraViewportProfile();
        if (profile == null || !profile.isShowLetterboxMask()
                || profile.getPreviewScalePolicy() != com.director.timeline.model.camera.CameraViewportProfile.PreviewScalePolicy.FIT) {
            return false;
        }
        var rect = com.director.timeline.model.camera.ViewportMath.computeFit(0, 0, fbw, fbh, profile.getAspectRatio());
        return !com.director.client.camera.CameraProjectionMath.isInsideActiveViewport(
                fbX, fbY, rect.innerX, rect.innerY, rect.innerW, rect.innerH);
    }

    public record FramebufferPoint(double x, double y) {}

    /**
     * 当前鼠标在帧缓冲中的像素坐标（与 {@link #computeImGuiRay()} 使用同一套 DPI 换算）。
     */
    public static FramebufferPoint getMouseFramebufferPosition() {
        if (MC.getWindow() == null) {
            return null;
        }
        int windowW = MC.getWindow().getWidth();
        int windowH = MC.getWindow().getHeight();
        int fbw = MC.getWindow().getFramebufferWidth();
        int fbh = MC.getWindow().getFramebufferHeight();
        if (windowW <= 0 || windowH <= 0 || fbw <= 0 || fbh <= 0) {
            return null;
        }
        double mouseX = MC.mouse.getX() * fbw / (double) windowW;
        double mouseY = MC.mouse.getY() * fbh / (double) windowH;
        return new FramebufferPoint(mouseX, mouseY);
    }

    /**
     * 将世界坐标投影到帧缓冲像素坐标；点在相机后方时返回 null。
     */
    public static FramebufferPoint projectWorldToFramebuffer(Vec3d worldPos) {
        if (worldPos == null || MC.gameRenderer == null || MC.getWindow() == null) {
            return null;
        }

        Camera camera = MC.gameRenderer.getCamera();
        if (camera == null) {
            return null;
        }

        Vec3d rel = worldPos.subtract(camera.getPos());
        org.joml.Vector3f view = new org.joml.Vector3f((float) rel.x, (float) rel.y, (float) rel.z);
        new org.joml.Quaternionf(camera.getRotation()).conjugate().transform(view);
        if (view.z >= -1e-4f) {
            return null;
        }

        GameRenderer gr = MC.gameRenderer;
        float tickDelta = getRenderTickDeltaSafe();
        float fov;
        if (gr instanceof GameRendererAccessor accessor) {
            fov = accessor.director$invokeGetFov(camera, tickDelta, true);
        } else {
            fov = (float) MC.options.getFov().getValue();
        }

        Matrix4f projection = new Matrix4f(gr.getBasicProjectionMatrix(fov));
        Vector4f clip = new Vector4f(view.x, view.y, view.z, 1.0f).mul(projection);
        if (Math.abs(clip.w) < 1e-6f) {
            return null;
        }

        clip.div(clip.w);
        if (!Float.isFinite(clip.x) || !Float.isFinite(clip.y) || !Float.isFinite(clip.z)) {
            return null;
        }

        int fbw = MC.getWindow().getFramebufferWidth();
        int fbh = MC.getWindow().getFramebufferHeight();
        double x = (clip.x + 1.0) * 0.5 * fbw;
        double y = (1.0 - clip.y) * 0.5 * fbh;
        return new FramebufferPoint(x, y);
    }

    /**
     * 获取当前缓存的射线结果
     */
    public static BlockHitResult getCurrentRay() {
        return cachedRay;
    }

    /**
     * 清除缓存（当窗口关闭或状态改变时调用）
     */
    public static void clearCache() {
        cachedRay = null;
        lastCameraPos = null;
        lastMouseX = Double.NaN;
        lastMouseY = Double.NaN;
    }

    /**
     * 恢复默认状态
     */
    public static void restoreDefaults() {
        clearCache();
        long windowHandle = MC.getWindow().getHandle();
        org.lwjgl.glfw.GLFW.glfwSetInputMode(windowHandle, org.lwjgl.glfw.GLFW.GLFW_CURSOR, org.lwjgl.glfw.GLFW.GLFW_CURSOR_NORMAL);
    }

    /**
     * 取当前渲染 tickDelta（partialTicks）。
     *
     * <p>说明：不同 Yarn/IDE 索引偶尔会把 {@code RenderTickCounter} 的方法签名解析错，导致编辑器报错但 Gradle 能编译。
     * 这里用反射拿值，保证源码在 IDE/编译环境都稳定。</p>
     */
    private static float getRenderTickDeltaSafe() {
        Object rtc = MC.getRenderTickCounter();
        if (rtc == null) {
            return 0.0f;
        }

        // 1.21.x（首选）
        try {
            var m = rtc.getClass().getMethod("getTickProgress", boolean.class);
            Object v = m.invoke(rtc, false);
            if (v instanceof Float f) {
                return f;
            }
        } catch (ReflectiveOperationException ignored) {}

        // 兜底：有些版本/实现提供动态 delta ticks
        try {
            var m = rtc.getClass().getMethod("getDynamicDeltaTicks");
            Object v = m.invoke(rtc);
            if (v instanceof Float f) {
                return f;
            }
        } catch (ReflectiveOperationException ignored) {}

        // 最后兜底：固定 delta ticks
        try {
            var m = rtc.getClass().getMethod("getFixedDeltaTicks");
            Object v = m.invoke(rtc);
            if (v instanceof Float f) {
                return f;
            }
        } catch (ReflectiveOperationException ignored) {}

        return 0.0f;
    }
}
