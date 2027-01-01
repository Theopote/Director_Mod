package com.director.client.renderer;

import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.camera.path.CameraPathEditController;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.camera.TimelineCameraPathManager;
import com.director.timeline.playback.camera.TimelineCameraPathManager.BezierDebugSegment;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.lwjgl.opengl.GL11;

import java.util.List;
import java.util.Optional;

/**
 * 在世界中渲染摄像机路径轨迹，可视化：
 *  - 整体路径（线）
 *  - 关键帧位置（点）
 *  - Bezier 控制柄线段
 *  - 当前播放时间对应的位置（红点）
 *  - 当前摄像机方向箭头
 * <p>
 * 使用方式：
 *  - TimelineCameraController 在构造时注入 pathManager：
 *      CameraPathRenderer.getInstance().setPathManager(pathManager);
 *  - UI 中通过 checkbox 开关：
 *      CameraPathRenderer.getInstance().setEnabled(showCameraPath);
 *  - 每帧 world render 时调用 render(matrixStack, tickDelta, currentTimeSeconds)
 */
@Environment(EnvType.CLIENT)
public final class CameraPathRenderer {

    private static final Logger LOGGER = LoggerFactory.getLogger(CameraPathRenderer.class);
    private static final CameraPathRenderer INSTANCE = new CameraPathRenderer();

    /** 是否渲染摄像机轨迹（由 UI 开关控制） */
    private boolean enabled = false;

    /** 轨迹数据来源 */
    private TimelineCameraPathManager pathManager;

    /** 是否渲染方向箭头（可扩展 UI 开关） */
    private boolean showDirectionArrow = true;

    /** 是否为选中关键帧及当前播放点渲染 3D 视锥体线框 */
    private boolean showCameraFrustum = true;

    /** 3D 相机视锥体纯数学几何结果（便于单测校验 FOV/画幅/Roll） */
    public record FrustumGeometry(
            Vec3d origin,
            Vec3d topLeft,
            Vec3d topRight,
            Vec3d bottomRight,
            Vec3d bottomLeft,
            Vec3d topApex) {}

    /** Phase 2.12-B: 正交相机矩形世界空间辅助体（近框 + 远框 + 平行棱线 + 投影方向箭头，显示深度与 Far Plane 解耦）。 */
    public record OrthoHelperGeometry(
            Vec3d nearTL, Vec3d nearTR, Vec3d nearBR, Vec3d nearBL,
            Vec3d farTL, Vec3d farTR, Vec3d farBR, Vec3d farBL,
            Vec3d topApex, Vec3d centerStart, Vec3d centerEnd) {}

    public static OrthoHelperGeometry computeOrthoHelperCorners(
            Vec3d origin, float yawDeg, float pitchDeg, float rollDeg,
            float orthoHalfHeight, float aspect, double helperDepth) {
        double d = Math.clamp(Double.isFinite(helperDepth) ? helperDepth : 16.0, 2.0, 64.0);
        double halfH = com.director.client.camera.CameraProjectionMath.sanitizeHalfHeight(orthoHalfHeight);
        double safeAspect = com.director.client.camera.CameraProjectionMath.sanitizeAspect(aspect);
        double halfW = halfH * safeAspect;

        double yawRad = Math.toRadians(Float.isFinite(yawDeg) ? yawDeg : 0f);
        double pitchRad = Math.toRadians(Float.isFinite(pitchDeg) ? Math.clamp(pitchDeg, -89.9f, 89.9f) : 0f);
        double rollRad = Math.toRadians(Float.isFinite(rollDeg) ? rollDeg : 0f);

        Vec3d forward = new Vec3d(
                -Math.sin(yawRad) * Math.cos(pitchRad),
                -Math.sin(pitchRad),
                Math.cos(yawRad) * Math.cos(pitchRad)).normalize();
        Vec3d right0 = new Vec3d(-Math.cos(yawRad), 0.0, -Math.sin(yawRad)).normalize();
        Vec3d up0 = right0.crossProduct(forward).normalize();

        double cosR = Math.cos(rollRad);
        double sinR = Math.sin(rollRad);
        Vec3d right = right0.multiply(cosR).add(up0.multiply(sinR));
        Vec3d up = up0.multiply(cosR).subtract(right0.multiply(sinR));

        Vec3d nTL = origin.subtract(right.multiply(halfW)).add(up.multiply(halfH));
        Vec3d nTR = origin.add(right.multiply(halfW)).add(up.multiply(halfH));
        Vec3d nBR = origin.add(right.multiply(halfW)).subtract(up.multiply(halfH));
        Vec3d nBL = origin.subtract(right.multiply(halfW)).subtract(up.multiply(halfH));

        Vec3d farCenter = origin.add(forward.multiply(d));
        Vec3d fTL = farCenter.subtract(right.multiply(halfW)).add(up.multiply(halfH));
        Vec3d fTR = farCenter.add(right.multiply(halfW)).add(up.multiply(halfH));
        Vec3d fBR = farCenter.add(right.multiply(halfW)).subtract(up.multiply(halfH));
        Vec3d fBL = farCenter.subtract(right.multiply(halfW)).subtract(up.multiply(halfH));
        Vec3d apex = origin.add(up.multiply(halfH * 1.12));

        return new OrthoHelperGeometry(nTL, nTR, nBR, nBL, fTL, fTR, fBR, fBL, apex, origin, farCenter);
    }

    private void renderOrthoCameraHelper(
            VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
            Vec3d worldOrigin, float yawDeg, float pitchDeg, float rollDeg,
            float orthoHalfHeight, float r, float g, float b, float a) {
        if (!showCameraFrustum) return;
        if (worldOrigin.squaredDistanceTo(cameraPos) < 0.12) return;
        double helperDepth = Math.clamp(orthoHalfHeight * 1.8, 6.0, 40.0);
        OrthoHelperGeometry og = computeOrthoHelperCorners(
                worldOrigin.subtract(cameraPos), yawDeg, pitchDeg, rollDeg,
                orthoHalfHeight, activeTrackAspectRatio(), helperDepth);
        VertexConsumer vc = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
        emitLine(vc, matrix, og.nearTL(), og.nearTR(), r, g, b, a);
        emitLine(vc, matrix, og.nearTR(), og.nearBR(), r, g, b, a);
        emitLine(vc, matrix, og.nearBR(), og.nearBL(), r, g, b, a);
        emitLine(vc, matrix, og.nearBL(), og.nearTL(), r, g, b, a);
        float fa = a * 0.65f;
        emitLine(vc, matrix, og.farTL(), og.farTR(), r, g, b, fa);
        emitLine(vc, matrix, og.farTR(), og.farBR(), r, g, b, fa);
        emitLine(vc, matrix, og.farBR(), og.farBL(), r, g, b, fa);
        emitLine(vc, matrix, og.farBL(), og.farTL(), r, g, b, fa);
        float ea = a * 0.78f;
        emitLine(vc, matrix, og.nearTL(), og.farTL(), r, g, b, ea);
        emitLine(vc, matrix, og.nearTR(), og.farTR(), r, g, b, ea);
        emitLine(vc, matrix, og.nearBR(), og.farBR(), r, g, b, ea);
        emitLine(vc, matrix, og.nearBL(), og.farBL(), r, g, b, ea);
        emitLine(vc, matrix, og.nearTL(), og.topApex(), r, g, b, a * 0.9f);
        emitLine(vc, matrix, og.nearTR(), og.topApex(), r, g, b, a * 0.9f);
        emitLine(vc, matrix, og.centerStart(), og.centerEnd(), r, g, b, a * 0.7f);
    }

    public void setShowCameraFrustum(boolean show) {
        this.showCameraFrustum = show;
    }

    public boolean isShowCameraFrustum() {
        return showCameraFrustum;
    }

    /**
     * Computes 3D camera frustum wireframe corners in Minecraft world space
     * (yaw=0 -> +Z South, pitch=+90 -> down -Y, roll=0 -> upright +Y).
     */
    public static FrustumGeometry computeFrustumCorners(
            Vec3d origin, float yawDeg, float pitchDeg, float rollDeg,
            float fovDeg, float aspect, double depth) {
        double d = Math.max(0.1, depth);
        double clampedFov = Math.clamp(Float.isFinite(fovDeg) ? fovDeg : 70f, 10f, 160f);
        double clampedAspect = Math.clamp(Float.isFinite(aspect) ? aspect : (16f / 9f), 0.25f, 4.0f);

        double yawRad = Math.toRadians(Float.isFinite(yawDeg) ? yawDeg : 0f);
        double pitchRad = Math.toRadians(Float.isFinite(pitchDeg) ? pitchDeg : 0f);
        double rollRad = Math.toRadians(Float.isFinite(rollDeg) ? rollDeg : 0f);

        Vec3d forward = new Vec3d(
                -Math.sin(yawRad) * Math.cos(pitchRad),
                -Math.sin(pitchRad),
                Math.cos(yawRad) * Math.cos(pitchRad)).normalize();
        // Horizontal right vector for Minecraft yaw (yaw=0 South -> right is West -X)
        Vec3d right0 = new Vec3d(-Math.cos(yawRad), 0.0, -Math.sin(yawRad)).normalize();
        Vec3d up0 = right0.crossProduct(forward).normalize();

        double cosR = Math.cos(rollRad);
        double sinR = Math.sin(rollRad);
        Vec3d right = right0.multiply(cosR).add(up0.multiply(sinR));
        Vec3d up = up0.multiply(cosR).subtract(right0.multiply(sinR));

        double halfH = d * Math.tan(Math.toRadians(clampedFov) * 0.5);
        double halfW = halfH * clampedAspect;

        Vec3d center = origin.add(forward.multiply(d));
        Vec3d tl = center.subtract(right.multiply(halfW)).add(up.multiply(halfH));
        Vec3d tr = center.add(right.multiply(halfW)).add(up.multiply(halfH));
        Vec3d br = center.add(right.multiply(halfW)).subtract(up.multiply(halfH));
        Vec3d bl = center.subtract(right.multiply(halfW)).subtract(up.multiply(halfH));
        Vec3d apex = center.add(up.multiply(halfH * 1.32));
        return new FrustumGeometry(origin, tl, tr, br, bl, apex);
    }

    private float activeTrackAspectRatio() {
        TimelineTrack active = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (active != null && active.getCameraViewportProfile() != null) {
            float r = active.getCameraViewportProfile().getAspectRatio();
            if (Float.isFinite(r) && r > 0.1f) return r;
        }
        return 16.0f / 9.0f;
    }

    private void renderCameraFrustum(
            VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
            Vec3d worldOrigin, float yawDeg, float pitchDeg, float rollDeg,
            float fovDeg, double depth, float r, float g, float b, float a) {
        if (!showCameraFrustum) return;
        // Skip frustum when viewing camera sits on top of the target point (avoids blocking 1st-person view)
        if (worldOrigin.squaredDistanceTo(cameraPos) < 0.12) return;
        FrustumGeometry fg = computeFrustumCorners(
                worldOrigin.subtract(cameraPos), yawDeg, pitchDeg, rollDeg, fovDeg, activeTrackAspectRatio(), depth);
        VertexConsumer vc = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
        emitLine(vc, matrix, fg.origin(), fg.topLeft(), r, g, b, a);
        emitLine(vc, matrix, fg.origin(), fg.topRight(), r, g, b, a);
        emitLine(vc, matrix, fg.origin(), fg.bottomRight(), r, g, b, a);
        emitLine(vc, matrix, fg.origin(), fg.bottomLeft(), r, g, b, a);
        emitLine(vc, matrix, fg.topLeft(), fg.topRight(), r, g, b, a);
        emitLine(vc, matrix, fg.topRight(), fg.bottomRight(), r, g, b, a);
        emitLine(vc, matrix, fg.bottomRight(), fg.bottomLeft(), r, g, b, a);
        emitLine(vc, matrix, fg.bottomLeft(), fg.topLeft(), r, g, b, a);
        // Upright orientation chevron on top edge
        emitLine(vc, matrix, fg.topLeft(), fg.topApex(), r, g, b, a * 0.85f);
        emitLine(vc, matrix, fg.topRight(), fg.topApex(), r, g, b, a * 0.85f);
    }

    private static void emitLine(VertexConsumer vc, Matrix4f matrix, Vec3d a, Vec3d b,
                                 float r, float g, float bl, float alpha) {
        float dx = (float) (b.x - a.x);
        float dy = (float) (b.y - a.y);
        float dz = (float) (b.z - a.z);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1e-6f ? dx / len : 0f;
        float ny = len > 1e-6f ? dy / len : 1f;
        float nz = len > 1e-6f ? dz / len : 0f;
        vc.vertex(matrix, (float) a.x, (float) a.y, (float) a.z).color(r, g, bl, alpha).normal(nx, ny, nz);
        vc.vertex(matrix, (float) b.x, (float) b.y, (float) b.z).color(r, g, bl, alpha).normal(nx, ny, nz);
    }

    /** 轨迹线宽 */
    private static final float LINE_WIDTH = 2.0f;

    /** 关键帧点大小 */
    private static final double KEYFRAME_POINT_SIZE = 0.05;

    /** 当前播放点大小 */
    private static final double CURRENT_POINT_SIZE = 0.08;

    private CameraPathRenderer() {}

    public static CameraPathRenderer getInstance() {
        return INSTANCE;
    }

    // ============ 外部接口 ============

    /** Phase 2.9-B.3 (B.3.5): 独立缓存未激活轨道的编辑路径，避免每帧重建或污染激活轨道播放缓存 */
    private final TimelineCameraPathManager inactiveEditPathManager = new TimelineCameraPathManager();
    private com.director.timeline.model.TimelineModel cachedOverlayModel;
    private TimelineTrack cachedOverlayTrack;
    private long cachedOverlayEditRevision = Long.MIN_VALUE;

    /** Phase 2.9-B.3: 判断当前是否允许渲染世界空间编辑辅助图形（导出与成片预览一律隐藏） */
    public boolean shouldRenderEditingOverlay() {
        return enabled
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                && !TimelineCameraController.getInstance().isProgramPreviewMode();
    }

    /** Phase 2.9-B.3: 清理未激活轨道编辑路径缓存（工程切换/卸载时调用） */
    public void clearOverlayCache() {
        cachedOverlayModel = null;
        cachedOverlayTrack = null;
        cachedOverlayEditRevision = Long.MIN_VALUE;
        inactiveEditPathManager.setKeyframes(java.util.List.of());
    }

    /**
     * Phase 2.9-B.3 (B.3.5): 解析世界空间编辑辅助图形的目标摄像机轨道：
     * - 若当前选中了摄像机轨道、路径片段或关键帧，优先显示其所属轨道（即使未激活）；
     * - 未选中或选中非摄像机对象时，回退显示当前激活摄像机轨道。
     */
    public TimelineTrack resolveOverlayTargetTrack(
            com.director.timeline.model.TimelineModel model, Object selectedItem) {
        if (model != null && selectedItem != null) {
            if (selectedItem instanceof TimelineTrack t
                    && t.getType() == com.director.timeline.model.TrackType.CAMERA
                    && model.getTracks().contains(t)) {
                return t;
            }
            if (selectedItem instanceof CameraPathClip clip) {
                for (TimelineTrack t : model.getTracks()) {
                    if (t != null && t.getType() == com.director.timeline.model.TrackType.CAMERA
                            && t.getCameraPathClips().contains(clip)) {
                        return t;
                    }
                }
            }
            if (selectedItem instanceof com.director.timeline.model.camera.path.OrthoPathClip.OrthoKeyframe orthoKf) {
                for (TimelineTrack t : model.getTracks()) {
                    if (t != null && t.getType() == com.director.timeline.model.TrackType.CAMERA
                            && t.findOrthoPathClipForKeyframe(orthoKf) != null) {
                        return t;
                    }
                }
            }
            if (selectedItem instanceof CameraKeyframe kf) {
                for (TimelineTrack t : model.getTracks()) {
                    if (t != null && t.getType() == com.director.timeline.model.TrackType.CAMERA
                            && (t.getAutomationKeyframes().contains(kf)
                            || t.findCustomPathClipForKeyframe(kf) != null)) {
                        return t;
                    }
                }
            }
        }
        return TimelineCameraController.getInstance().getActiveCameraTrack();
    }

    public TimelineTrack resolveOverlayTargetTrack() {
        com.director.timeline.model.TimelineModel model = TimelineCameraController.getInstance().getTimelineModel();
        Object selected = null;
        try {
            selected = com.director.ui.properties.PropertyContextService.get().getContextTarget();
        } catch (Exception ignored) {
        }
        if (selected == null && com.director.core.DirectorServices.isInitialized()) {
            selected = com.director.core.DirectorServices.get().uiSelection().getCurrentSelection();
        }
        return resolveOverlayTargetTrack(model, selected);
    }

    private TimelineCameraPathManager resolveOverlayPathManager(TimelineTrack overlayTrack) {
        TimelineTrack activeTrack = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (overlayTrack == null) {
            return null;
        }
        if (overlayTrack == activeTrack) {
            return pathManager;
        }
        com.director.timeline.model.TimelineModel model = TimelineCameraController.getInstance().getTimelineModel();
        long rev = model != null ? model.getEditRevision() : -1L;
        if (cachedOverlayModel != model || cachedOverlayTrack != overlayTrack || cachedOverlayEditRevision != rev) {
            cachedOverlayModel = model;
            cachedOverlayTrack = overlayTrack;
            cachedOverlayEditRevision = rev;
            java.util.List<CameraKeyframe> allKeys = new java.util.ArrayList<>();
            for (var sel : overlayTrack.getAutomationKeyframes()) {
                if (sel instanceof CameraKeyframe ck) allKeys.add(ck);
            }
            for (var clip : overlayTrack.getCameraPathClips()) {
                if (clip instanceof com.director.timeline.model.camera.path.CustomPathClip custom) {
                    allKeys.addAll(custom.getKeyframes());
                }
            }
            allKeys.sort(java.util.Comparator.comparingDouble(CameraKeyframe::getTime));
            inactiveEditPathManager.setDefaultInterpolation(overlayTrack.getCameraDefaultInterpolation());
            inactiveEditPathManager.setKeyframes(allKeys);
        }
        return inactiveEditPathManager;
    }

    public void setPathManager(TimelineCameraPathManager pathManager) {
        this.pathManager = pathManager;
        LOGGER.debug("[CameraPathRenderer] pathManager 绑定: {}", pathManager != null);
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        LOGGER.info("[CameraPathRenderer] 轨迹渲染开关: {} (pathManager: {}, isEmpty: {})", 
                enabled, 
                pathManager != null, 
                pathManager != null ? pathManager.isEmpty() : "N/A");
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setShowDirectionArrow(boolean showDirectionArrow) {
        this.showDirectionArrow = showDirectionArrow;
    }

    /**
     * 使用 WorldRenderContext 渲染轨迹（用于 Fabric WorldRenderEvents）。
     *
     * @param context WorldRenderContext，包含所有渲染所需信息
     */
    public void render(WorldRenderContext context) {
        if (!shouldRenderEditingOverlay()) {
            return;
        }
        TimelineTrack overlayTrack = resolveOverlayTargetTrack();
        TimelineCameraPathManager activeOverlayPath = resolveOverlayPathManager(overlayTrack);
        if (activeOverlayPath == null && overlayTrack == null) {
            return;
        }
        
        // ⭐ 检查是否有可渲染的内容（关键帧或围绕轨迹）
        boolean hasKeyframes = activeOverlayPath != null && !activeOverlayPath.isEmpty();
        boolean hasProceduralPaths = hasProceduralPathsToRender(overlayTrack);
        
        if (!hasKeyframes && !hasProceduralPaths) {
            return;
        }
        
        MinecraftClient client = MinecraftClient.getInstance();
        float tickDelta = client != null && client.getRenderTickCounter() != null
                ? client.getRenderTickCounter().getTickProgress(false)
                : 0.0f;
        float currentTimeSeconds = TimelineCameraController.getInstance().getCurrentTimeSeconds();
        render(context.matrices(), context.consumers(), tickDelta, currentTimeSeconds);
    }

    /**
     * 在世界渲染阶段调用。
     *
     * @param matrices           当前 world render 的 MatrixStack
     * @param consumers          VertexConsumerProvider
     * @param tickDelta          插值 tick
     * @param currentTimeSeconds 当前时间线时间（秒），用于渲染当前摄像机位置
     */
    public void render(MatrixStack matrices, VertexConsumerProvider consumers, float tickDelta, float currentTimeSeconds) {
        if (!shouldRenderEditingOverlay()) {
            return;
        }
        TimelineTrack overlayTrack = resolveOverlayTargetTrack();
        TimelineCameraPathManager overlayPathMgr = resolveOverlayPathManager(overlayTrack);
        
        // ⭐ 检查是否有可渲染的内容（关键帧或围绕轨迹）
        boolean hasKeyframes = overlayPathMgr != null && !overlayPathMgr.isEmpty();
        boolean hasProceduralPaths = hasProceduralPathsToRender(overlayTrack);
        
        if (!hasKeyframes && !hasProceduralPaths) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || consumers == null) {
            return;
        }

        if (client.gameRenderer == null || client.gameRenderer.getCamera() == null) {
            return;
        }
        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();

        // 采样路径点 / 关键帧点 / Bezier 调试段
        List<Vec3d> pathPoints = overlayPathMgr != null ? overlayPathMgr.getPathPointsForDebug() : new java.util.ArrayList<>();
        List<CameraKeyframe> keyframes = overlayPathMgr != null ? overlayPathMgr.getKeyframes() : new java.util.ArrayList<>();
        List<BezierDebugSegment> bezierSegments = overlayPathMgr != null ? overlayPathMgr.getBezierSegmentsForDebug() : new java.util.ArrayList<>();

        // ⭐ 如果既没有路径点也没有关键帧，且没有围绕轨迹，则不渲染
        // 注意：即使没有关键帧，如果有围绕轨迹，也应该继续渲染
        if (pathPoints.size() < 2 && keyframes.isEmpty() && !hasProceduralPaths) {
            return;
        }

        matrices.push();
        Matrix4f matrix = matrices.peek().getPositionMatrix();

        // Use RenderLayers.getGizmoLinesVisible() (Iris-mapped RenderPipeline with managed blend/depth)
        // instead of raw GlStateManager calls that can fight Iris shaders or FrameGraph state.
        RenderSystem.lineWidth(LINE_WIDTH);

        // 1. 渲染轨迹线（整体路径）- 至少需要2个点才能画线
        if (pathPoints.size() >= 2) {
            renderPathLine(consumers, matrix, cameraPos, pathPoints);
        }

        // 2. 渲染关键帧点（小十字 + 朝向短线）- 即使只有一个关键帧也渲染
        if (!keyframes.isEmpty()) {
            renderKeyframePoints(consumers, matrix, cameraPos, keyframes);
        }

        // 3. 渲染 Bezier 控制柄线段（Phase 2.9-C.2: 仅显示与当前选中关键帧相邻的切线控制柄，避免视图杂乱）
        if (!bezierSegments.isEmpty()) {
            renderBezierHandles(consumers, matrix, cameraPos, bezierSegments, keyframes);
        }

        // 4. 渲染当前时间对应的位置 + 方向箭头 + 3D 视锥体（同时覆盖关键帧与全部 6 类 PathClip）
        renderCurrentSample(consumers, matrix, cameraPos, currentTimeSeconds, overlayTrack, overlayPathMgr);

        // 5. ⭐ 渲染路径片段（OrbitPathClip, DollyPathClip, CranePathClip, FollowPathClip, RecordedPathClip）
        renderPathClips(consumers, matrix, cameraPos, overlayTrack);

        // 6. 选中任意 PathClip 且播放头不在其区间内时，在片段起点绘制实时 3D 视锥体（调整 FOV 实时可见）
        renderSelectedPathClipFrustum(consumers, matrix, cameraPos, currentTimeSeconds, overlayTrack);

        // 7. Phase 2.9-C.3: 自定义摄像机观察目标辅助标记、视线与世界拾取悬停预览
        renderCustomLookAtOverlay(consumers, matrix, cameraPos, currentTimeSeconds, overlayTrack);

        matrices.pop();
    }

    // ============ 轨迹线渲染 ============

    private void renderPathLine(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos, List<Vec3d> pathPoints) {
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
        
        // 淡蓝色线
        float r = 64 / 255.0f;
        float g = 160 / 255.0f;
        float b = 255 / 255.0f;
        float a = 200 / 255.0f;

        // 使用 LINE_STRIP 模式：连续线段
        for (int i = 0; i < pathPoints.size() - 1; i++) {
            Vec3d p0 = pathPoints.get(i);
            Vec3d p1 = pathPoints.get(i + 1);
            
            double x0 = p0.x - cameraPos.x;
            double y0 = p0.y - cameraPos.y;
            double z0 = p0.z - cameraPos.z;
            double x1 = p1.x - cameraPos.x;
            double y1 = p1.y - cameraPos.y;
            double z1 = p1.z - cameraPos.z;
            
            // 计算法线（用于线条渲染）
            double dx = x1 - x0;
            double dy = y1 - y0;
            double dz = z1 - z0;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            float nx = len > 1e-6 ? (float)(dx / len) : 0f;
            float ny = len > 1e-6 ? (float)(dy / len) : 1f;
            float nz = len > 1e-6 ? (float)(dz / len) : 0f;
            
            consumer.vertex(matrix, (float) x0, (float) y0, (float) z0)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
            consumer.vertex(matrix, (float) x1, (float) y1, (float) z1)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
        }
    }

    // ============ 关键帧点渲染 ============

    private void renderKeyframePoints(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos, List<CameraKeyframe> keyframes) {
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());

        // 关键帧点颜色：黄色
        float pointR = 255 / 255.0f;
        float pointG = 220 / 255.0f;
        float pointB = 64 / 255.0f;
        float pointA = 255 / 255.0f;

        // 朝向线颜色：橙色（更明显）
        float dirR = 255 / 255.0f;
        float dirG = 165 / 255.0f;
        float dirB = 0 / 255.0f;
        float dirA = 255 / 255.0f;

        // 选中点颜色：青蓝，便于与未选中黄点区分
        float selectedR = 64 / 255.0f;
        float selectedG = 225 / 255.0f;
        float selectedB = 255 / 255.0f;
        float selectedA = 255 / 255.0f;

        double s = KEYFRAME_POINT_SIZE;
        double dirLen = 0.5; // 朝向线长度

        for (CameraKeyframe kf : keyframes) {
            boolean selected = CameraPathEditController.getInstance().isKeyframeSelected(kf)
                    || com.director.ui.properties.PropertyContextService.get().getContextTarget() == kf;
            org.joml.Vector3f pos = kf.getPosition();
            org.joml.Vector3f rot = kf.getRotation();
            if (selected) {
                renderCameraFrustum(consumers, matrix, cameraPos,
                        new Vec3d(pos.x, pos.y, pos.z), rot.y, rot.x, rot.z, kf.getFov(),
                        0.85, 1.0f, 0.84f, 0.25f, 0.92f);
            }
            
            double x = pos.x - cameraPos.x;
            double y = pos.y - cameraPos.y;
            double z = pos.z - cameraPos.z;

            // 1. 画关键帧位置点（小十字）
            // X 轴
                consumer.vertex(matrix, (float) (x - s), (float) y, (float) z)
                    .color(selected ? selectedR : pointR, selected ? selectedG : pointG, selected ? selectedB : pointB, selected ? selectedA : pointA)
                    .normal(1f, 0f, 0f);
                consumer.vertex(matrix, (float) (x + s), (float) y, (float) z)
                    .color(selected ? selectedR : pointR, selected ? selectedG : pointG, selected ? selectedB : pointB, selected ? selectedA : pointA)
                    .normal(1f, 0f, 0f);
            // Y 轴
                consumer.vertex(matrix, (float) x, (float) (y - s), (float) z)
                    .color(selected ? selectedR : pointR, selected ? selectedG : pointG, selected ? selectedB : pointB, selected ? selectedA : pointA)
                    .normal(0f, 1f, 0f);
                consumer.vertex(matrix, (float) x, (float) (y + s), (float) z)
                    .color(selected ? selectedR : pointR, selected ? selectedG : pointG, selected ? selectedB : pointB, selected ? selectedA : pointA)
                    .normal(0f, 1f, 0f);
            // Z 轴
                consumer.vertex(matrix, (float) x, (float) y, (float) (z - s))
                    .color(selected ? selectedR : pointR, selected ? selectedG : pointG, selected ? selectedB : pointB, selected ? selectedA : pointA)
                    .normal(0f, 0f, 1f);
                consumer.vertex(matrix, (float) x, (float) y, (float) (z + s))
                    .color(selected ? selectedR : pointR, selected ? selectedG : pointG, selected ? selectedB : pointB, selected ? selectedA : pointA)
                    .normal(0f, 0f, 1f);

            // 2. 画朝向短线（根据 pitch/yaw 计算前向向量）
            // Minecraft 的旋转：pitch (x), yaw (y), roll (z)
            // 正确的 Minecraft yaw/pitch 到前向向量转换
            float yawDeg = rot.y;   // yaw: 0度指向正Z方向（南方），逆时针为正
            float pitchDeg = rot.x; // pitch: 0度为水平，向上为正（-90到90度）
            
            // 转换为弧度
            double yawRad = Math.toRadians(yawDeg);
            double pitchRad = Math.toRadians(pitchDeg);
            
            // 计算前向向量（Minecraft 标准坐标系）
            // x = -sin(yaw) * cos(pitch)
            // y = -sin(pitch)
            // z = cos(yaw) * cos(pitch)
            double dx = -Math.sin(yawRad) * Math.cos(pitchRad);
            double dy = -Math.sin(pitchRad);
            double dz = Math.cos(yawRad) * Math.cos(pitchRad);
            
            // 朝向线的终点
            double xEnd = x + dx * dirLen;
            double yEnd = y + dy * dirLen;
            double zEnd = z + dz * dirLen;
            
            // 计算朝向线的法线
            float nx = (float) dx;
            float ny = (float) dy;
            float nz = (float) dz;
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len > 1e-6f) {
                nx /= len;
                ny /= len;
                nz /= len;
            } else {
                nx = 0f;
                ny = 1f;
                nz = 0f;
            }
            
            // 绘制朝向线
            consumer.vertex(matrix, (float) x, (float) y, (float) z).color(dirR, dirG, dirB, dirA).normal(nx, ny, nz);
            consumer.vertex(matrix, (float) xEnd, (float) yEnd, (float) zEnd).color(dirR, dirG, dirB, dirA).normal(nx, ny, nz);
        }
    }

    // ============ Bezier 控制柄渲染 ============

    private void renderBezierHandles(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                     List<BezierDebugSegment> segments, List<CameraKeyframe> keyframes) {
        if (keyframes == null || keyframes.isEmpty()) {
            return;
        }
        List<Vec3d> selectedPositions = new java.util.ArrayList<>();
        Object contextTarget = com.director.ui.properties.PropertyContextService.get().getContextTarget();
        for (CameraKeyframe kf : keyframes) {
            if (kf == null) continue;
            if (CameraPathEditController.getInstance().isKeyframeSelected(kf) || contextTarget == kf) {
                org.joml.Vector3f p = kf.getPosition();
                selectedPositions.add(new Vec3d(p.x, p.y, p.z));
            }
        }
        if (selectedPositions.isEmpty()) {
            return;
        }

        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());

        // 控制柄线颜色：暖金青色，仅渲染与选中关键帧直接相连的切线手柄（P0-C1 / C2-P3），不画 C1-C2 连线
        float r = 64 / 255.0f;
        float g = 255 / 255.0f;
        float b = 200 / 255.0f;
        float a = 210 / 255.0f;
        double handleMarkerSize = KEYFRAME_POINT_SIZE * 0.75;

        for (BezierDebugSegment seg : segments) {
            Vec3d P0 = seg.p0();
            Vec3d C1 = seg.c1();
            Vec3d C2 = seg.c2();
            Vec3d P3 = seg.p3();

            if (matchesAnySelectedPosition(P0, selectedPositions)) {
                lineVertexPair(consumer, matrix, cameraPos, P0, C1, r, g, b, a);
                renderHandleCross(consumer, matrix, cameraPos, C1, handleMarkerSize, r, g, b, a);
            }
            if (matchesAnySelectedPosition(P3, selectedPositions)) {
                lineVertexPair(consumer, matrix, cameraPos, C2, P3, r, g, b, a);
                renderHandleCross(consumer, matrix, cameraPos, C2, handleMarkerSize, r, g, b, a);
            }
        }
    }

    private static boolean matchesAnySelectedPosition(Vec3d pos, List<Vec3d> selectedPositions) {
        if (pos == null) return false;
        for (Vec3d sel : selectedPositions) {
            if (sel.squaredDistanceTo(pos) <= 1e-4) {
                return true;
            }
        }
        return false;
    }

    private void renderHandleCross(VertexConsumer consumer, Matrix4f matrix, Vec3d cameraPos,
                                   Vec3d pt, double s, float r, float g, float b, float a) {
        lineVertexPair(consumer, matrix, cameraPos, pt.add(-s, 0, 0), pt.add(s, 0, 0), r, g, b, a);
        lineVertexPair(consumer, matrix, cameraPos, pt.add(0, -s, 0), pt.add(0, s, 0), r, g, b, a);
        lineVertexPair(consumer, matrix, cameraPos, pt.add(0, 0, -s), pt.add(0, 0, s), r, g, b, a);
    }

    // ============ Phase 2.9-C.3: 自定义摄像机观察目标与世界拾取辅助 ============

    private void renderCustomLookAtOverlay(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                           float currentTimeSeconds, TimelineTrack overlayTrack) {
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());

        // 1. 世界拾取悬停落点预览（高亮橙色十字）
        var picker = com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance();
        Vec3d hover = picker.getHoverPreviewPoint();
        if (hover != null) {
            renderHandleCross(consumer, matrix, cameraPos, hover, 0.35, 1.0f, 0.62f, 0.12f, 0.95f);
        }

        if (overlayTrack == null) {
            return;
        }

        // 2. 仅针对当前正在编辑的 CustomPathClip 绘制观察目标与视线（不默认显示全部轨道）
        com.director.timeline.model.camera.path.CustomPathClip selectedCustom = resolveSelectedCustomClip(overlayTrack);
        if (selectedCustom == null) {
            return;
        }

        var mode = selectedCustom.getOrientationMode();
        Vec3d targetPos = null;
        if (mode == com.director.timeline.model.camera.path.CustomPathClip.OrientationMode.LOOK_AT_POSITION) {
            targetPos = selectedCustom.getLookAtPosition();
        } else if (mode == com.director.timeline.model.camera.path.CustomPathClip.OrientationMode.LOOK_AT_ACTOR
                && selectedCustom.hasLookAtTarget()) {
            targetPos = resolveOverlayActorTarget(selectedCustom, currentTimeSeconds);
        }
        if (targetPos == null || !Double.isFinite(targetPos.lengthSquared())) {
            return;
        }

        // 目标点标记（橙色三维十字）
        renderHandleCross(consumer, matrix, cameraPos, targetPos, 0.30, 1.0f, 0.60f, 0.15f, 0.95f);

        // 从当前时间对应采样点（或片段起点）连一条观察辅助线至目标点
        float sampleT = selectedCustom.isActiveAt(currentTimeSeconds)
                ? currentTimeSeconds
                : selectedCustom.getStartTime();
        CameraSample camSample = selectedCustom.sampleCamera(sampleT, overlayTrack.getCameraDefaultInterpolation(), targetPos);
        if (camSample != null && camSample.position() != null) {
            lineVertexPair(consumer, matrix, cameraPos, camSample.position(), targetPos,
                    0.30f, 0.92f, 0.55f, 0.85f);
        }
    }

    private static com.director.timeline.model.camera.path.CustomPathClip resolveSelectedCustomClip(TimelineTrack track) {
        Object sel = com.director.ui.properties.PropertyContextService.get().getContextTarget();
        if (sel instanceof com.director.timeline.model.camera.path.CustomPathClip custom
                && track.getCameraPathClips().contains(custom)) {
            return custom;
        }
        if (sel instanceof CameraKeyframe kf) {
            return track.findCustomPathClipForKeyframe(kf);
        }
        return null;
    }

    private static Vec3d resolveOverlayActorTarget(com.director.timeline.model.camera.path.CustomPathClip clip, float time) {
        Vec3d base = null;
        if (clip.getLookAtGroupId() != null) {
            var grpOpt = com.director.actor.ActorRegistryManager.getInstance().getGroup(clip.getLookAtGroupId());
            if (grpOpt.isPresent()) {
                double sx = 0, sy = 0, sz = 0;
                int count = 0;
                for (var id : grpOpt.get().getActorIds()) {
                    var target = com.director.actor.runtime.ActorRuntimeController.getInstance().sampleCameraTarget(id, time);
                    Vec3d p = target != null ? target.eyes() : null;
                    if (p != null && Double.isFinite(p.lengthSquared())) {
                        sx += p.x; sy += p.y; sz += p.z; count++;
                    }
                }
                if (count > 0) base = new Vec3d(sx / count, sy / count, sz / count);
            }
        } else if (clip.getLookAtActorId() != null) {
            var target = com.director.actor.runtime.ActorRuntimeController.getInstance()
                    .sampleCameraTarget(clip.getLookAtActorId(), time);
            base = target != null ? target.eyes() : null;
        }
        if (base == null) return null;
        float yOff = clip.getLookAtTargetHeightOffset();
        return Math.abs(yOff) > 1e-5f ? new Vec3d(base.x, base.y + yOff, base.z) : base;
    }

    private void lineVertexPair(VertexConsumer consumer,
                                Matrix4f matrix,
                                Vec3d cameraPos,
                                Vec3d p0,
                                Vec3d p1,
                                float r, float g, float b, float a) {

        double x0 = p0.x - cameraPos.x;
        double y0 = p0.y - cameraPos.y;
        double z0 = p0.z - cameraPos.z;

        double x1 = p1.x - cameraPos.x;
        double y1 = p1.y - cameraPos.y;
        double z1 = p1.z - cameraPos.z;

        // 计算法线
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1e-6 ? (float)(dx / len) : 0f;
        float ny = len > 1e-6 ? (float)(dy / len) : 1f;
        float nz = len > 1e-6 ? (float)(dz / len) : 0f;

        consumer.vertex(matrix, (float) x0, (float) y0, (float) z0).color(r, g, b, a).normal(nx, ny, nz);
        consumer.vertex(matrix, (float) x1, (float) y1, (float) z1).color(r, g, b, a).normal(nx, ny, nz);
    }

    // ============ 当前采样点 & 方向箭头 ============

    private void renderCurrentSample(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                     float currentTimeSeconds, TimelineTrack overlayTrack,
                                     TimelineCameraPathManager overlayPathMgr) {
        Optional<CameraSample> opt = resolveCurrentRenderSample(overlayTrack, overlayPathMgr, currentTimeSeconds);
        if (opt.isEmpty()) {
            return;
        }

        CameraSample sample = opt.get();
        if (sample == null || sample == CameraSample.EMPTY || sample.position() == null) {
            return;
        }
        Vec3d worldPos = sample.position();
        double x = worldPos.x - cameraPos.x;
        double y = worldPos.y - cameraPos.y;
        double z = worldPos.z - cameraPos.z;

        // 1. 当前点（红色小十字）
        renderCrossPoint(consumers, matrix, x, y, z,
                64 / 255.0f, 64 / 255.0f);

        // 2. 方向箭头 + 3D 视锥体线框
        if (showDirectionArrow) {
            renderDirectionArrow(consumers, matrix, x, y, z, sample.yaw(), sample.pitch());
        }
        if (sample.hasValidOrthographic()) {
            renderOrthoCameraHelper(consumers, matrix, cameraPos,
                    sample.position(), sample.yaw(), sample.pitch(), sample.roll(), sample.orthoHalfHeight(),
                    0.30f, 0.78f, 1.0f, 0.90f);
        } else {
            renderCameraFrustum(consumers, matrix, cameraPos,
                    sample.position(), sample.yaw(), sample.pitch(), sample.roll(), sample.fov(),
                    1.0, 0.25f, 0.95f, 0.80f, 0.90f);
        }
    }

    private Optional<CameraSample> resolveCurrentRenderSample(
            TimelineTrack overlayTrack, TimelineCameraPathManager overlayPathMgr, float currentTimeSeconds) {
        TimelineCameraController controller = TimelineCameraController.getInstance();
        TimelineTrack activeTrack = controller.getActiveCameraTrack();
        Optional<CameraSample> opt = overlayTrack != null && overlayTrack != activeTrack
                ? controller.sampleTrackSnapshot(overlayTrack, currentTimeSeconds)
                : controller.sampleSnapshot(currentTimeSeconds);
        if (opt.isPresent()) {
            return opt;
        }
        if (overlayTrack == null || overlayTrack == activeTrack) {
            var runtime = com.director.timeline.playback.camera.CameraRuntime.getInstance();
            if (runtime.isTimelineOwner()) {
                CameraSample live = runtime.getCurrentSample();
                if (live != null && live != CameraSample.EMPTY && live.position() != null) {
                    return Optional.of(live);
                }
            }
        }
        return overlayPathMgr != null ? overlayPathMgr.sample(currentTimeSeconds) : Optional.empty();
    }

    private void renderSelectedPathClipFrustum(VertexConsumerProvider consumers, Matrix4f matrix,
                                               Vec3d cameraPos, float currentTimeSeconds,
                                               TimelineTrack overlayTrack) {
        if (!showCameraFrustum) return;
        CameraPathClip selected = null;
        Object ctx = com.director.ui.properties.PropertyContextService.get().getContextTarget();
        if (ctx instanceof CameraPathClip c) {
            selected = c;
        } else {
            Object uiSel = com.director.core.DirectorServices.get().uiSelection().getCurrentSelection();
            if (uiSel instanceof CameraPathClip c) {
                selected = c;
            }
        }
        if (selected == null || !selected.isEnabled()) return;
        // When playhead is already inside the selected clip, renderCurrentSample already draws its live frustum.
        if (currentTimeSeconds >= selected.getStartTime() && currentTimeSeconds < selected.getEndTime()) {
            return;
        }

        float previewTime = selected.getStartTime();
        TimelineCameraController controller = TimelineCameraController.getInstance();
        Optional<CameraSample> opt = overlayTrack != null && overlayTrack != controller.getActiveCameraTrack()
                ? controller.sampleTrackSnapshot(overlayTrack, previewTime)
                : controller.sampleSnapshot(previewTime);
        if (opt.isPresent()) {
            CameraSample s = opt.get();
            if (s != null && s != CameraSample.EMPTY && s.position() != null) {
                if (s.hasValidOrthographic()) {
                    renderOrthoCameraHelper(consumers, matrix, cameraPos,
                            s.position(), s.yaw(), s.pitch(), s.roll(), s.orthoHalfHeight(),
                            1.0f, 0.84f, 0.25f, 0.92f);
                } else {
                    renderCameraFrustum(consumers, matrix, cameraPos,
                            s.position(), s.yaw(), s.pitch(), s.roll(), s.fov(),
                            0.95, 1.0f, 0.84f, 0.25f, 0.92f);
                }
                return;
            }
        }

        // Direct fallback for relative Orbit/Dolly/Crane clips without a deterministic predecessor
        var pathSample = selected.sample(previewTime);
        if (pathSample == null || pathSample.getPosition() == null) return;
        Vec3d pos = pathSample.getPosition();
        float yaw = 0f;
        float pitch = 0f;
        if (pathSample.hasLookAt()) {
            Vec3d dir = pathSample.getDirection();
            double clampedY = Math.max(-1.0, Math.min(1.0, -dir.y));
            yaw = (float) Math.toDegrees(Math.atan2(-dir.x, dir.z));
            pitch = (float) Math.toDegrees(Math.asin(clampedY));
        }
        if (selected.isOrthographicProjection()) {
            renderOrthoCameraHelper(consumers, matrix, cameraPos,
                    pos, yaw, pitch, 0f, selected.getOrthoHalfHeight(),
                    1.0f, 0.84f, 0.25f, 0.92f);
        } else {
            float fov = selected.hasFovOverride() ? selected.getFovOverride() : 70.0f;
            renderCameraFrustum(consumers, matrix, cameraPos,
                    pos, yaw, pitch, 0f, fov,
                    0.95, 1.0f, 0.84f, 0.25f, 0.92f);
        }
    }

    private void renderCrossPoint(VertexConsumerProvider consumers,
                                  Matrix4f matrix,
                                  double x, double y, double z,
                                  float g, float b) {
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());

        // X 轴
        consumer.vertex(matrix, (float) (x - CameraPathRenderer.CURRENT_POINT_SIZE), (float) y, (float) z).color((float) 1.0, g, b, (float) 1.0).normal(1f, 0f, 0f);
        consumer.vertex(matrix, (float) (x + CameraPathRenderer.CURRENT_POINT_SIZE), (float) y, (float) z).color((float) 1.0, g, b, (float) 1.0).normal(1f, 0f, 0f);
        // Y 轴
        consumer.vertex(matrix, (float) x, (float) (y - CameraPathRenderer.CURRENT_POINT_SIZE), (float) z).color((float) 1.0, g, b, (float) 1.0).normal(0f, 1f, 0f);
        consumer.vertex(matrix, (float) x, (float) (y + CameraPathRenderer.CURRENT_POINT_SIZE), (float) z).color((float) 1.0, g, b, (float) 1.0).normal(0f, 1f, 0f);
        // Z 轴
        consumer.vertex(matrix, (float) x, (float) y, (float) (z - CameraPathRenderer.CURRENT_POINT_SIZE)).color((float) 1.0, g, b, (float) 1.0).normal(0f, 0f, 1f);
        consumer.vertex(matrix, (float) x, (float) y, (float) (z + CameraPathRenderer.CURRENT_POINT_SIZE)).color((float) 1.0, g, b, (float) 1.0).normal(0f, 0f, 1f);
    }

    /**
     * 渲染当前摄像机方向箭头（简单由 yaw/pitch 推出前向向量）。
     */
    private void renderDirectionArrow(VertexConsumerProvider consumers,
                                      Matrix4f matrix,
                                      double x, double y, double z,
                                      float yawDeg, float pitchDeg) {
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());

        // 箭头颜色：青色
        float r = 64 / 255.0f;
        float g = 255 / 255.0f;
        float b = 200 / 255.0f;
        float a = 255 / 255.0f;

        // 箭头长度
        double len = 0.8;

        // Minecraft 中 yaw/pitch 到前向向量的正确转换
        // yaw: 0度指向正Z方向（南方），逆时针为正
        // pitch: 0度为水平，向上为正（-90到90度）
        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);

        // 计算前向向量（Minecraft 标准坐标系）
        // x = -sin(yaw) * cos(pitch)
        // y = -sin(pitch)
        // z = cos(yaw) * cos(pitch)
        double dx = -Math.sin(yawRad) * Math.cos(pitchRad);
        double dy = -Math.sin(pitchRad);
        double dz = Math.cos(yawRad) * Math.cos(pitchRad);

        double x2 = x + dx * len;
        double y2 = y + dy * len;
        double z2 = z + dz * len;

        // 计算法线
        float nx = (float) dx;
        float ny = (float) dy;
        float nz = (float) dz;

        // 箭头主体线
        consumer.vertex(matrix, (float) x,  (float) y,  (float) z ).color(r, g, b, a).normal(nx, ny, nz);
        consumer.vertex(matrix, (float) x2, (float) y2, (float) z2).color(r, g, b, a).normal(nx, ny, nz);

        // 箭头分叉（尾部两个小翅膀）
        // 计算一个简单的侧向向量
        double sideLen = len * 0.25;
        // 使用 yaw + 90 度 生成一个侧向
        double sideYaw = yawRad + Math.toRadians(90.0);
        double sx = -Math.sin(sideYaw) * Math.cos(pitchRad) * sideLen;
        double sz = Math.cos(sideYaw) * Math.cos(pitchRad) * sideLen;
        double sy = 0; // 简化：忽略竖直方向偏移

        Vec3d tip = new Vec3d(x2, y2, z2);
        Vec3d left  = tip.add(-sx, sy, -sz);
        Vec3d right = tip.add(sx, sy, sz);

        // 计算翅膀法线
        double leftDx = left.x - x2;
        double leftDy = left.y - y2;
        double leftDz = left.z - z2;
        double leftLen = Math.sqrt(leftDx * leftDx + leftDy * leftDy + leftDz * leftDz);
        float leftNx = leftLen > 1e-6 ? (float)(leftDx / leftLen) : nx;
        float leftNy = leftLen > 1e-6 ? (float)(leftDy / leftLen) : ny;
        float leftNz = leftLen > 1e-6 ? (float)(leftDz / leftLen) : nz;

        double rightDx = right.x - x2;
        double rightDy = right.y - y2;
        double rightDz = right.z - z2;
        double rightLen = Math.sqrt(rightDx * rightDx + rightDy * rightDy + rightDz * rightDz);
        float rightNx = rightLen > 1e-6 ? (float)(rightDx / rightLen) : nx;
        float rightNy = rightLen > 1e-6 ? (float)(rightDy / rightLen) : ny;
        float rightNz = rightLen > 1e-6 ? (float)(rightDz / rightLen) : nz;

        // 左翅
        consumer.vertex(matrix, (float) left.x,  (float) left.y,  (float) left.z ).color(r, g, b, a).normal(leftNx, leftNy, leftNz);
        consumer.vertex(matrix, (float) x2,      (float) y2,      (float) z2     ).color(r, g, b, a).normal(leftNx, leftNy, leftNz);
        // 右翅
        consumer.vertex(matrix, (float) right.x, (float) right.y, (float) right.z).color(r, g, b, a).normal(rightNx, rightNy, rightNz);
        consumer.vertex(matrix, (float) x2,      (float) y2,      (float) z2     ).color(r, g, b, a).normal(rightNx, rightNy, rightNz);
    }

    // ============ 围绕轨迹渲染 ============

    /**
     * ⭐ 检查是否有围绕轨迹需要渲染
     */
    private boolean hasProceduralPathsToRender(TimelineTrack overlayTrack) {
        return hasRenderableProceduralPath(overlayTrack);
    }

    /** 检查轨道上是否存在任意可渲染的路径片段（含 OrthoPathClip）。 */
    public static boolean hasRenderableProceduralPath(TimelineTrack overlayTrack) {
        if (overlayTrack == null || !overlayTrack.hasCameraPathClips()) {
            return false;
        }

        List<CameraPathClip> pathClips = overlayTrack.getCameraPathClips();
        for (CameraPathClip clip : pathClips) {
            if (!clip.isEnabled()) {
                continue;
            }
            if (clip instanceof OrbitPathClip || clip instanceof DollyPathClip || clip instanceof CranePathClip
                    || clip instanceof OrthoPathClip
                    || clip instanceof com.director.timeline.model.camera.path.FollowPathClip
                    || clip instanceof com.director.timeline.model.camera.path.RecordedPathClip) {
                return true;
            }
        }
        return false;
    }

    /** 正交相机片段轨迹采样结果（纯数学，供世界渲染与单元测试复用）。 */
    public record OrthoPathPreview(
            List<Vec3d> cameraPoints,
            List<Vec3d> targetPoints,
            List<Vec3d> keyframeCameraPoints,
            List<Vec3d> keyframeTargetPoints,
            Vec3d anchorCameraPos,
            Vec3d anchorTargetPos) {}

    /** 采样 OrthoPathClip 的相机轨迹、目标中心轨迹与关键帧位置。 */
    public static OrthoPathPreview sampleOrthoPath(OrthoPathClip clip) {
        if (clip == null) {
            return new OrthoPathPreview(List.of(), List.of(), List.of(), List.of(), Vec3d.ZERO, Vec3d.ZERO);
        }
        OrthoPathClip.SampledState startState = clip.sampleState(clip.getStartTime());
        Vec3d anchorCam = startState.cameraPosition();
        Vec3d anchorTarget = startState.targetCenter();

        List<OrthoPathClip.OrthoKeyframe> kfs = clip.getKeyframes();
        if (kfs.size() < 2) {
            List<Vec3d> kfCams = new java.util.ArrayList<>(kfs.size());
            List<Vec3d> kfTargets = new java.util.ArrayList<>(kfs.size());
            for (OrthoPathClip.OrthoKeyframe kf : kfs) {
                OrthoPathClip.SampledState s = clip.sampleState(kf.getTime());
                kfCams.add(s.cameraPosition());
                kfTargets.add(s.targetCenter());
            }
            return new OrthoPathPreview(
                    List.of(anchorCam), List.of(anchorTarget),
                    List.copyOf(kfCams), List.copyOf(kfTargets),
                    anchorCam, anchorTarget);
        }

        float start = clip.getStartTime();
        float duration = Math.max(0.001f, clip.getDuration());
        int steps = Math.clamp(Math.round(duration * 12f), 16, 128);
        List<Vec3d> camPoints = new java.util.ArrayList<>(steps + 1);
        List<Vec3d> targetPoints = new java.util.ArrayList<>(steps + 1);
        for (int i = 0; i <= steps; i++) {
            float t = start + duration * (i / (float) steps);
            OrthoPathClip.SampledState s = clip.sampleState(t);
            if (camPoints.isEmpty() || camPoints.get(camPoints.size() - 1).squaredDistanceTo(s.cameraPosition()) > 1e-8) {
                camPoints.add(s.cameraPosition());
            }
            if (targetPoints.isEmpty() || targetPoints.get(targetPoints.size() - 1).squaredDistanceTo(s.targetCenter()) > 1e-8) {
                targetPoints.add(s.targetCenter());
            }
        }
        List<Vec3d> kfCams = new java.util.ArrayList<>(kfs.size());
        List<Vec3d> kfTargets = new java.util.ArrayList<>(kfs.size());
        for (OrthoPathClip.OrthoKeyframe kf : kfs) {
            OrthoPathClip.SampledState s = clip.sampleState(kf.getTime());
            kfCams.add(s.cameraPosition());
            kfTargets.add(s.targetCenter());
        }
        return new OrthoPathPreview(
                List.copyOf(camPoints), List.copyOf(targetPoints),
                List.copyOf(kfCams), List.copyOf(kfTargets),
                anchorCam, anchorTarget);
    }

    private final Vec3d[] followPreview = new Vec3d[33];
    private java.util.UUID previewClip;
    private int previewCursor;

    private void renderFollowPreview(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                     com.director.timeline.model.camera.path.FollowPathClip clip) {
        if (!clip.isEnabled() || com.director.core.DirectorServices.get().uiSelection().getCurrentSelection() != clip)
            return;
        if (!clip.getId().equals(previewClip)) {
            java.util.Arrays.fill(followPreview, null);
            previewClip = clip.getId();
            previewCursor = 0;
        }
        // A full trail may need hundreds of historical actor evaluations. Spread work over frames.
        for (int n = 0; n < 3; n++) {
            int i = previewCursor;
            previewCursor = (i + 1) % followPreview.length;
            float time = clip.getStartTime() + clip.getDuration() * i / (followPreview.length - 1);
            var target = clip.positionTargetAt(Math.min(time, Math.nextDown(clip.getEndTime())));
            followPreview[i] = target == null ? null : clip.evaluate(time, target).getPosition();
        }
        var consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
        for (int i = 1; i < followPreview.length; i++) {
            var a = followPreview[i - 1];
            var b = followPreview[i];
            if (a != null && b != null && a.squaredDistanceTo(b) > 1e-10)
                drawWorldLine(consumer, matrix, cameraPos, a, b, .84f, .57f, 1f, .9f);
        }
    }

    private void renderPathClips(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos,
                                 TimelineTrack overlayTrack) {
        if (overlayTrack == null) {
            return;
        }
        
        if (!overlayTrack.hasCameraPathClips()) {
            return;
        }

        List<CameraPathClip> pathClips = overlayTrack.getCameraPathClips();
        int orbitCount = 0;
        int dollyCount = 0;
        int craneCount = 0;
        
        for (CameraPathClip clip : pathClips) {
            if (!clip.isEnabled()) {
                continue;
            }
            if (clip instanceof OrbitPathClip orbitClip) {
                orbitCount++;
                renderOrbitPath(consumers, matrix, cameraPos, orbitClip);
            } else if (clip instanceof com.director.timeline.model.camera.path.FollowPathClip follow) {
                renderFollowPreview(consumers, matrix, cameraPos, follow);
            } else if (clip instanceof com.director.timeline.model.camera.path.RecordedPathClip take
                    && take.isEnabled() && com.director.core.DirectorServices.get().uiSelection().getCurrentSelection() == take) {
                var consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
                int count = Math.max(1, Math.min(160, take.size() - 1));
                Vec3d startPos = take.sampleCamera(take.getStartTime()).position();
                Vec3d previous = startPos;
                Vec3d firstStep = null;
                for (int i = 1; i <= count; i++) {
                    var next = take.sampleCamera(take.getStartTime() + take.getDuration() * i / count).position();
                    if (previous.squaredDistanceTo(next) > 1e-10) {
                        if (firstStep == null) firstStep = next;
                        drawWorldLine(consumer, matrix, cameraPos, previous, next, 1f, .43f, .49f, .9f);
                    }
                    previous = next;
                }
                // Phase 2.9-C.5 (C5-03): 起点（亮绿十字）、终点（橙红十字）及起始运动方向标记
                renderHandleCross(consumer, matrix, cameraPos, startPos, 0.22, 0.25f, 1.0f, 0.45f, 0.95f);
                renderHandleCross(consumer, matrix, cameraPos, previous, 0.22, 1.0f, 0.42f, 0.20f, 0.95f);
                if (firstStep != null) {
                    Vec3d dir = firstStep.subtract(startPos);
                    if (dir.lengthSquared() > 1e-8) {
                        lineVertexPair(consumer, matrix, cameraPos, startPos,
                                startPos.add(dir.normalize().multiply(0.75)), 0.35f, 1.0f, 0.65f, 0.95f);
                    }
                }
            } else if (clip instanceof DollyPathClip dollyClip) {
                dollyCount++;
                renderDollyPath(consumers, matrix, cameraPos, dollyClip);
            } else if (clip instanceof CranePathClip craneClip) {
                craneCount++;
                renderCranePath(consumers, matrix, cameraPos, craneClip);
            } else if (clip instanceof OrthoPathClip orthoClip) {
                renderOrthoPath(consumers, matrix, cameraPos, orthoClip);
            }
        }
        
        if (LOGGER.isDebugEnabled() && (orbitCount > 0 || dollyCount > 0 || craneCount > 0)) {
            LOGGER.debug("[CameraPathRenderer] 已渲染 {} 个围绕轨迹, {} 个推拉轨迹, {} 个升降轨迹", 
                    orbitCount, dollyCount, craneCount);
        }
    }

    /**
     * 渲染单个 OrthoPathClip 的正交相机运动轨迹、目标中心轨迹、视线与关键帧点（支持整条路径与单关键帧选中高亮）。
     */
    private void renderOrthoPath(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos, OrthoPathClip clip) {
        OrthoPathPreview preview = sampleOrthoPath(clip);
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());

        // 精确区分「整段选中」与「单关键帧选中」（避免 uiSelection 映射到父片段导致选中单关键帧时整条路径高亮）
        var editCtrl = CameraPathEditController.getInstance();
        OrthoPathClip.OrthoKeyframe selectedKf = null;
        boolean clipSelected = false;
        if (editCtrl.getSelectedOrthoClip() == clip) {
            selectedKf = editCtrl.getSelectedOrthoKeyframe();
            clipSelected = (selectedKf == null);
        } else {
            var timelineModel = TimelineCameraController.getInstance().getTimelineModel();
            if (timelineModel != null) {
                for (Object item : timelineModel.getSelectedItems()) {
                    if (item instanceof OrthoPathClip.OrthoKeyframe okf && clip.containsKeyframe(okf)) {
                        selectedKf = clip.findKeyframeById(okf.getId());
                    } else if (item == clip) {
                        clipSelected = true;
                    }
                }
            }
            if (selectedKf != null) {
                clipSelected = false;
            }
        }

        float camR = clipSelected ? 1.0f : 0.24f;
        float camG = clipSelected ? 0.90f : 0.82f;
        float camB = clipSelected ? 0.28f : 1.0f;
        float camA = clipSelected ? 1.0f : 0.90f;

        // 1. 相机运动轨迹（默认青蓝色，整条路径选中时高亮亮金色）+ 起止点十字标记
        List<Vec3d> camPoints = preview.cameraPoints();
        if (camPoints.size() >= 2) {
            for (int i = 0; i < camPoints.size() - 1; i++) {
                drawWorldLine(consumer, matrix, cameraPos, camPoints.get(i), camPoints.get(i + 1),
                        camR, camG, camB, camA);
            }
            renderHandleCross(consumer, matrix, cameraPos, camPoints.get(0), 0.35, 0.25f, 1.0f, 0.45f, 0.95f);
            renderHandleCross(consumer, matrix, cameraPos, camPoints.get(camPoints.size() - 1), 0.35, 1.0f, 0.42f, 0.20f, 0.95f);
        } else {
            renderHandleCross(consumer, matrix, cameraPos, preview.anchorCameraPos(), clipSelected ? 0.48 : 0.35,
                    camR, camG, camB, 0.95f);
        }

        // 2. 观察目标中心轨迹（琥珀橙，整条路径选中时提亮）或静态目标中心十字
        float tgtR = 1.0f;
        float tgtG = clipSelected ? 0.92f : 0.72f;
        float tgtB = clipSelected ? 0.35f : 0.25f;
        List<Vec3d> targetPoints = preview.targetPoints();
        if (targetPoints.size() >= 2) {
            for (int i = 0; i < targetPoints.size() - 1; i++) {
                drawWorldLine(consumer, matrix, cameraPos, targetPoints.get(i), targetPoints.get(i + 1),
                        tgtR, tgtG, tgtB, clipSelected ? 0.98f : 0.80f);
            }
            renderHandleCross(consumer, matrix, cameraPos, targetPoints.get(0), 0.38, 1.0f, 0.78f, 0.25f, 0.92f);
            renderHandleCross(consumer, matrix, cameraPos, targetPoints.get(targetPoints.size() - 1), 0.38, 1.0f, 0.55f, 0.20f, 0.92f);
        } else {
            renderHandleCross(consumer, matrix, cameraPos, preview.anchorTargetPos(), clipSelected ? 0.54 : 0.42,
                    tgtR, tgtG, tgtB, 0.95f);
        }

        // 3. 视线辅助线（对称绘制起点与终点，低不透明度，避免单侧实线与双轨拼成“U 型”误解）
        float sightA = clipSelected ? 0.45f : 0.28f;
        if (camPoints.size() >= 2 && targetPoints.size() >= 2) {
            Vec3d c0 = camPoints.get(0);
            Vec3d t0 = targetPoints.get(0);
            Vec3d c1 = camPoints.get(camPoints.size() - 1);
            Vec3d t1 = targetPoints.get(targetPoints.size() - 1);
            if (c0.squaredDistanceTo(t0) > 1e-4) {
                drawWorldLine(consumer, matrix, cameraPos, c0, t0, 0.55f, 0.90f, 1.0f, sightA);
            }
            if (c1.squaredDistanceTo(t1) > 1e-4) {
                drawWorldLine(consumer, matrix, cameraPos, c1, t1, 0.55f, 0.90f, 1.0f, sightA);
            }
        } else if (preview.anchorCameraPos().squaredDistanceTo(preview.anchorTargetPos()) > 1e-4) {
            drawWorldLine(consumer, matrix, cameraPos, preview.anchorCameraPos(), preview.anchorTargetPos(),
                    clipSelected ? 1.0f : 0.55f, clipSelected ? 0.92f : 0.90f, clipSelected ? 0.45f : 1.0f,
                    clipSelected ? 0.72f : 0.45f);
        }

        // 4. 正交关键帧位置点（同时标记相机端与目标端；选中关键帧放大并白金高亮）
        List<OrthoPathClip.OrthoKeyframe> kfs = clip.getKeyframes();
        for (int i = 0; i < kfs.size(); i++) {
            boolean isSelKf = kfs.get(i) == selectedKf;
            double crossSize = isSelKf ? 0.52 : 0.30;
            float r = 1.0f;
            float g = isSelKf ? 1.0f : 0.88f;
            float b = isSelKf ? 0.85f : 0.28f;
            if (i < preview.keyframeCameraPoints().size()) {
                renderHandleCross(consumer, matrix, cameraPos, preview.keyframeCameraPoints().get(i),
                        crossSize, r, g, b, 0.98f);
            }
            if (i < preview.keyframeTargetPoints().size()) {
                renderHandleCross(consumer, matrix, cameraPos, preview.keyframeTargetPoints().get(i),
                        crossSize, r, g, b, 0.95f);
            }
        }
    }

    /**
     * 渲染单个 OrbitPathClip 的围绕轨迹
     */
    private void renderOrbitPath(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos, OrbitPathClip clip) {
        List<Vec3d> orbitPoints = clip.samplePathPositions();
        if (orbitPoints.size() < 2) {
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[CameraPathRenderer] OrbitPathClip 采样点不足 ({} 个点)，跳过渲染", orbitPoints.size());
            }
            return;
        }
        
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[CameraPathRenderer] 渲染围绕轨迹: {} 个点, center=({}, {}, {}), radius={}",
                    orbitPoints.size(), clip.getCenter().x, clip.getCenter().y, clip.getCenter().z, clip.getRadius());
        }

        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
        
        // 围绕轨迹颜色：绿色（与关键帧路径的蓝色区分）
        float r = 64 / 255.0f;
        float g = 255 / 255.0f;
        float b = 64 / 255.0f;
        float a = 200 / 255.0f;

        // 渲染围绕轨迹线
        for (int i = 0; i < orbitPoints.size() - 1; i++) {
            Vec3d p0 = orbitPoints.get(i);
            Vec3d p1 = orbitPoints.get(i + 1);
            
            double x0 = p0.x - cameraPos.x;
            double y0 = p0.y - cameraPos.y;
            double z0 = p0.z - cameraPos.z;
            double x1 = p1.x - cameraPos.x;
            double y1 = p1.y - cameraPos.y;
            double z1 = p1.z - cameraPos.z;
            
            // 计算法线
            double dx = x1 - x0;
            double dy = y1 - y0;
            double dz = z1 - z0;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            float nx = len > 1e-6 ? (float)(dx / len) : 0f;
            float ny = len > 1e-6 ? (float)(dy / len) : 1f;
            float nz = len > 1e-6 ? (float)(dz / len) : 0f;
            
            consumer.vertex(matrix, (float) x0, (float) y0, (float) z0)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
            consumer.vertex(matrix, (float) x1, (float) y1, (float) z1)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
        }

        // Phase 2.9-C.4 (C4-03 / C4-07): 清晰标记 Orbit 起点（亮绿十字）、终点（橙红十字）及运动方向箭头
        Vec3d startPt = orbitPoints.getFirst();
        Vec3d endPt = orbitPoints.getLast();
        renderHandleCross(consumer, matrix, cameraPos, startPt, 0.22, 0.25f, 1.0f, 0.45f, 0.95f);
        renderHandleCross(consumer, matrix, cameraPos, endPt, 0.22, 1.0f, 0.42f, 0.20f, 0.95f);
        if (orbitPoints.size() >= 3) {
            Vec3d dirA = orbitPoints.get(0);
            Vec3d dirB = orbitPoints.get(1);
            Vec3d tangent = dirB.subtract(dirA);
            if (tangent.lengthSquared() > 1e-8) {
                Vec3d tip = dirA.add(tangent.normalize().multiply(0.75));
                lineVertexPair(consumer, matrix, cameraPos, dirA, tip, 0.35f, 1.0f, 0.65f, 0.95f);
            }
        }

        // 渲染中心点与辅助连线（更易辨认）
        boolean centerSelected = CameraPathEditController.getInstance().isOrbitCenterSelected(clip);
        renderOrbitCenterMarker(consumer, matrix, cameraPos, clip, orbitPoints, centerSelected);

        Vec3d center = clip.getCenter();
        Vec3d lookAt = clip.getLookAt();
        if (!lookAt.equals(center)) {
            float lookAtR = 255 / 255.0f;
            float lookAtG = 200 / 255.0f;
            float lookAtB = 0 / 255.0f;
            float lookAtA = 255 / 255.0f;
            double lookAtSize = 0.08;

            double lx = lookAt.x - cameraPos.x;
            double ly = lookAt.y - cameraPos.y;
            double lz = lookAt.z - cameraPos.z;

            consumer.vertex(matrix, (float)(lx - lookAtSize), (float) ly, (float) lz).color(lookAtR, lookAtG, lookAtB, lookAtA).normal(1f, 0f, 0f);
            consumer.vertex(matrix, (float)(lx + lookAtSize), (float) ly, (float) lz).color(lookAtR, lookAtG, lookAtB, lookAtA).normal(1f, 0f, 0f);
            consumer.vertex(matrix, (float) lx, (float)(ly - lookAtSize), (float) lz).color(lookAtR, lookAtG, lookAtB, lookAtA).normal(0f, 1f, 0f);
            consumer.vertex(matrix, (float) lx, (float)(ly + lookAtSize), (float) lz).color(lookAtR, lookAtG, lookAtB, lookAtA).normal(0f, 1f, 0f);
            consumer.vertex(matrix, (float) lx, (float) ly, (float)(lz - lookAtSize)).color(lookAtR, lookAtG, lookAtB, lookAtA).normal(0f, 0f, 1f);
            consumer.vertex(matrix, (float) lx, (float) ly, (float)(lz + lookAtSize)).color(lookAtR, lookAtG, lookAtB, lookAtA).normal(0f, 0f, 1f);
        }
    }

    private void renderOrbitCenterMarker(
            VertexConsumer consumer,
            Matrix4f matrix,
            Vec3d cameraPos,
            OrbitPathClip clip,
            List<Vec3d> orbitPoints,
            boolean centerSelected) {
        Vec3d center = clip.getCenter();
        double cx = center.x - cameraPos.x;
        double cy = center.y - cameraPos.y;
        double cz = center.z - cameraPos.z;
        double distToCam = Math.sqrt(cx * cx + cy * cy + cz * cz);
        double centerSize = Math.max(0.35, Math.min(1.2, distToCam * 0.025));
        if (centerSelected) {
            centerSize *= 1.25;
        }

        float centerR = centerSelected ? 0 / 255.0f : 255 / 255.0f;
        float centerG = centerSelected ? 255 / 255.0f : 255 / 255.0f;
        float centerB = centerSelected ? 255 / 255.0f : 0 / 255.0f;
        float centerA = 255 / 255.0f;

        drawCross(consumer, matrix, cx, cy, cz, centerSize, centerR, centerG, centerB, centerA);

        // 垂直指示线
        double pole = Math.max(0.75, clip.getRadius() * 0.2);
        drawLine(consumer, matrix, cx, cy, cz, cx, cy + pole, cz, centerR, centerG, centerB, 180 / 255.0f);

        // 中心到轨迹的辐条（起点 + 中点）
        float spokeR = 255 / 255.0f;
        float spokeG = 220 / 255.0f;
        float spokeB = 64 / 255.0f;
        float spokeA = 180 / 255.0f;
        Vec3d ringStart = orbitPoints.getFirst();
        drawWorldLine(consumer, matrix, cameraPos, center, ringStart, spokeR, spokeG, spokeB, spokeA);
        if (orbitPoints.size() > 2) {
            Vec3d ringMid = orbitPoints.get(orbitPoints.size() / 2);
            drawWorldLine(consumer, matrix, cameraPos, center, ringMid, spokeR, spokeG, spokeB, spokeA);
        }
    }

    private static void drawCross(
            VertexConsumer consumer, Matrix4f matrix,
            double x, double y, double z, double size,
            float r, float g, float b, float a) {
        drawLine(consumer, matrix, x - size, y, z, x + size, y, z, r, g, b, a);
        drawLine(consumer, matrix, x, y - size, z, x, y + size, z, r, g, b, a);
        drawLine(consumer, matrix, x, y, z - size, x, y, z + size, r, g, b, a);
    }

    private static void drawWorldLine(
            VertexConsumer consumer, Matrix4f matrix, Vec3d cameraPos,
            Vec3d from, Vec3d to,
            float r, float g, float b, float a) {
        drawLine(
                consumer, matrix,
                from.x - cameraPos.x, from.y - cameraPos.y, from.z - cameraPos.z,
                to.x - cameraPos.x, to.y - cameraPos.y, to.z - cameraPos.z,
                r, g, b, a);
    }

    private static void drawLine(
            VertexConsumer consumer, Matrix4f matrix,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            float r, float g, float b, float a) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1e-6 ? (float) (dx / len) : 0f;
        float ny = len > 1e-6 ? (float) (dy / len) : 1f;
        float nz = len > 1e-6 ? (float) (dz / len) : 0f;
        consumer.vertex(matrix, (float) x0, (float) y0, (float) z0).color(r, g, b, a).normal(nx, ny, nz);
        consumer.vertex(matrix, (float) x1, (float) y1, (float) z1).color(r, g, b, a).normal(nx, ny, nz);
    }

    /**
     * 渲染单个 DollyPathClip 的推拉轨迹
     */
    private void renderDollyPath(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos, DollyPathClip clip) {
        // 采样推拉路径的点
        List<Vec3d> dollyPoints = sampleDollyPath(clip);
        if (dollyPoints.size() < 2) {
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[CameraPathRenderer] DollyPathClip 采样点不足 ({} 个点)，跳过渲染", dollyPoints.size());
            }
            return;
        }
        
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
        
        // 推拉轨迹颜色：绿色（与 Orbit 的绿色区分，使用更亮的绿色）
        float r = 100 / 255.0f;
        float g = 255 / 255.0f;
        float b = 150 / 255.0f;
        float a = 200 / 255.0f;
        
        // 渲染推拉轨迹线
        for (int i = 0; i < dollyPoints.size() - 1; i++) {
            Vec3d p0 = dollyPoints.get(i);
            Vec3d p1 = dollyPoints.get(i + 1);
            
            double x0 = p0.x - cameraPos.x;
            double y0 = p0.y - cameraPos.y;
            double z0 = p0.z - cameraPos.z;
            double x1 = p1.x - cameraPos.x;
            double y1 = p1.y - cameraPos.y;
            double z1 = p1.z - cameraPos.z;
            
            // 计算法线
            double dx = x1 - x0;
            double dy = y1 - y0;
            double dz = z1 - z0;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            float nx = len > 1e-6 ? (float)(dx / len) : 0f;
            float ny = len > 1e-6 ? (float)(dy / len) : 1f;
            float nz = len > 1e-6 ? (float)(dz / len) : 0f;
            
            consumer.vertex(matrix, (float) x0, (float) y0, (float) z0)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
            consumer.vertex(matrix, (float) x1, (float) y1, (float) z1)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
        }
        
        // 渲染起始点、终点与方向箭头
        Vec3d startPos = clip.getStartPosition();
        Vec3d endPos = clip.getEndPosition();
        Vec3d dollyDir = clip.getDollyDirection();

        if (startPos != null) {
            boolean startSelected = CameraPathEditController.getInstance()
                    .isLinearEndpointSelected(clip, CameraPathEditController.LinearEndpoint.START);
            renderLinearEndpointMarker(consumer, matrix, cameraPos, startPos, startSelected,
                    0 / 255.0f, 255 / 255.0f, 255 / 255.0f);
        }
        if (endPos != null) {
            boolean endSelected = CameraPathEditController.getInstance()
                    .isLinearEndpointSelected(clip, CameraPathEditController.LinearEndpoint.END);
            renderLinearEndpointMarker(consumer, matrix, cameraPos, endPos, endSelected,
                    100 / 255.0f, 255 / 255.0f, 200 / 255.0f);
        }

        if (startPos != null && dollyDir != null) {
            float arrowR = 0 / 255.0f;
            float arrowG = 255 / 255.0f;
            float arrowB = 255 / 255.0f;
            float arrowA = 255 / 255.0f;

            double sx = startPos.x - cameraPos.x;
            double sy = startPos.y - cameraPos.y;
            double sz = startPos.z - cameraPos.z;

            double arrowLength = 2.0;
            Vec3d arrowEnd = startPos.add(dollyDir.multiply(arrowLength));
            double ex = arrowEnd.x - cameraPos.x;
            double ey = arrowEnd.y - cameraPos.y;
            double ez = arrowEnd.z - cameraPos.z;

            drawLine(consumer, matrix, sx, sy, sz, ex, ey, ez, arrowR, arrowG, arrowB, arrowA);
        }
    }
    
    /**
     * 采样 DollyPathClip 的路径点
     */
    private List<Vec3d> sampleDollyPath(DollyPathClip clip) {
        List<Vec3d> points = new java.util.ArrayList<>();
        
        float startTime = clip.getStartTime();
        float endTime = clip.getEndTime();
        float duration = endTime - startTime;
        
        if (duration <= 0) {
            return points;
        }
        
        // 采样点数：根据时长决定
        int sampleCount = Math.max(16, (int)(duration * 10));
        
        for (int i = 0; i <= sampleCount; i++) {
            float t = (float) i / sampleCount;
            float timeSeconds = startTime + t * duration;
            
            var sample = clip.sample(timeSeconds);
            if (sample != null) {
                points.add(sample.getPosition());
            }
        }
        
        return points;
    }
    
    /**
     * 渲染单个 CranePathClip 的升降轨迹
     */
    private void renderCranePath(VertexConsumerProvider consumers, Matrix4f matrix, Vec3d cameraPos, CranePathClip clip) {
        // 采样升降路径的点
        List<Vec3d> cranePoints = sampleCranePath(clip);
        if (cranePoints.size() < 2) {
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[CameraPathRenderer] CranePathClip 采样点不足 ({} 个点)，跳过渲染", cranePoints.size());
            }
            return;
        }
        
        VertexConsumer consumer = consumers.getBuffer(RenderLayers.getGizmoLinesVisible());
        
        // 升降轨迹颜色：橙色
        float r = 255 / 255.0f;
        float g = 180 / 255.0f;
        float b = 100 / 255.0f;
        float a = 200 / 255.0f;
        
        // 渲染升降轨迹线
        for (int i = 0; i < cranePoints.size() - 1; i++) {
            Vec3d p0 = cranePoints.get(i);
            Vec3d p1 = cranePoints.get(i + 1);
            
            double x0 = p0.x - cameraPos.x;
            double y0 = p0.y - cameraPos.y;
            double z0 = p0.z - cameraPos.z;
            double x1 = p1.x - cameraPos.x;
            double y1 = p1.y - cameraPos.y;
            double z1 = p1.z - cameraPos.z;
            
            // 计算法线
            double dx = x1 - x0;
            double dy = y1 - y0;
            double dz = z1 - z0;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            float nx = len > 1e-6 ? (float)(dx / len) : 0f;
            float ny = len > 1e-6 ? (float)(dy / len) : 1f;
            float nz = len > 1e-6 ? (float)(dz / len) : 0f;
            
            consumer.vertex(matrix, (float) x0, (float) y0, (float) z0)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
            consumer.vertex(matrix, (float) x1, (float) y1, (float) z1)
                    .color(r, g, b, a)
                    .normal(nx, ny, nz);
        }
        
        // 渲染起始点与终点
        Vec3d startPos = clip.getStartPosition();
        Vec3d endPos = clip.getEndPosition();
        if (startPos != null) {
            boolean startSelected = CameraPathEditController.getInstance()
                    .isLinearEndpointSelected(clip, CameraPathEditController.LinearEndpoint.START);
            renderLinearEndpointMarker(consumer, matrix, cameraPos, startPos, startSelected,
                    255 / 255.0f, 200 / 255.0f, 0 / 255.0f);
        }
        if (endPos != null) {
            boolean endSelected = CameraPathEditController.getInstance()
                    .isLinearEndpointSelected(clip, CameraPathEditController.LinearEndpoint.END);
            renderLinearEndpointMarker(consumer, matrix, cameraPos, endPos, endSelected,
                    255 / 255.0f, 140 / 255.0f, 80 / 255.0f);
        }
    }

    private void renderLinearEndpointMarker(
            VertexConsumer consumer,
            Matrix4f matrix,
            Vec3d cameraPos,
            Vec3d worldPos,
            boolean selected,
            float baseR, float baseG, float baseB) {
        double cx = worldPos.x - cameraPos.x;
        double cy = worldPos.y - cameraPos.y;
        double cz = worldPos.z - cameraPos.z;
        double distToCam = Math.sqrt(cx * cx + cy * cy + cz * cz);
        double size = Math.max(0.35, Math.min(1.2, distToCam * 0.025));
        if (selected) {
            size *= 1.25;
        }

        float r = selected ? 0 / 255.0f : baseR;
        float g = selected ? 255 / 255.0f : baseG;
        float b = selected ? 255 / 255.0f : baseB;
        float a = 255 / 255.0f;
        drawCross(consumer, matrix, cx, cy, cz, size, r, g, b, a);
    }
    
    /**
     * 采样 CranePathClip 的路径点
     */
    private List<Vec3d> sampleCranePath(CranePathClip clip) {
        List<Vec3d> points = new java.util.ArrayList<>();
        
        float startTime = clip.getStartTime();
        float endTime = clip.getEndTime();
        float duration = endTime - startTime;
        
        if (duration <= 0) {
            return points;
        }
        
        // 采样点数：根据时长决定
        int sampleCount = Math.max(16, (int)(duration * 10));
        
        for (int i = 0; i <= sampleCount; i++) {
            float t = (float) i / sampleCount;
            float timeSeconds = startTime + t * duration;
            
            var sample = clip.sample(timeSeconds);
            if (sample != null) {
                points.add(sample.getPosition());
            }
        }
        
        return points;
    }
}

