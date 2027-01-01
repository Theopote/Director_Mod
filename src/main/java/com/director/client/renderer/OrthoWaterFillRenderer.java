package com.director.client.renderer;

import com.director.client.camera.CameraRenderOverride;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * OrthoWaterFillRenderer — 正交立面 / 剖面轻量水体填充渲染器。
 *
 * <p>解决 Minecraft 原版 / Sodium 在水平正交立面（Pitch ≈ 0°）或近裁切面剖切水体时，
 * 因水平顶面投影厚度为 0 且水体内部面被剔除导致水体“消失”的问题。
 * 仅对面向相机的最表层可见水方块绘制单层半透明水色断面与顶部水位细线，零内部叠层，
 * 不修改原版/Sodium 区块网格，且在实时预览与视频/图纸 PNG 导出中保持一致。</p>
 */
@Environment(EnvType.CLIENT)
public final class OrthoWaterFillRenderer {

    private static final int MAX_QUADS = 16_384;
    private static final float MAX_SCAN_HALF_H = 64.0f;
    private static final float MAX_SCAN_HALF_W = 112.0f;
    private static final int DEPTH_HALF_SPAN = 96;

    private record WaterCell(int x, int y, int z, boolean surfaceTop) {}

    private static long cachedKey = Long.MIN_VALUE;
    private static Direction cachedFace = Direction.SOUTH;
    private static List<WaterCell> cachedCells = List.of();

    private OrthoWaterFillRenderer() {}

    public static void clearCache() {
        cachedKey = Long.MIN_VALUE;
        cachedCells = List.of();
    }

    public static void render(WorldRenderContext context) {
        if (context == null) return;
        CameraRenderOverride override = CameraRenderOverride.get();
        if (!override.isTimelineOwner()) return;
        CameraSample sample = override.sample();
        if (sample == null || !sample.hasValidOrthographic()) return;
        // 顶视平面图（Pitch > 60°）原版水面本身完全可见，跳过侧壁填充
        if (Math.abs(sample.pitch()) > 60.0f) return;

        OrthoPathClip activeOrtho = findActiveWaterFillOrtho();
        if (activeOrtho == null) return;

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.gameRenderer == null) return;
        ClientWorld world = client.world;

        MatrixStack matrices = context.matrices();
        VertexConsumerProvider consumers = context.consumers();
        Camera camera = client.gameRenderer.getCamera();
        if (matrices == null || consumers == null || camera == null) return;

        float aspect = resolveAspect(client);
        float halfH = Math.min(sample.orthoHalfHeight(), MAX_SCAN_HALF_H);
        float halfW = Math.min(halfH * aspect, MAX_SCAN_HALF_W);
        Vec3d camPos = sample.position();
        float yaw = sample.yaw();
        float pitch = sample.pitch();
        float nearPlane = sample.nearPlane();
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        float sampleTime = model != null
                ? Math.clamp(model.getCurrentTime(), activeOrtho.getStartTime(), activeOrtho.getEndTime())
                : activeOrtho.getStartTime();
        Vec3d targetCenter = activeOrtho.sampleState(sampleTime).targetCenter();
        double distToTarget = Math.max(nearPlane + 0.05, camPos.distanceTo(targetCenter));

        long key = computeCacheKey(world, camPos, targetCenter, yaw, pitch, halfH, halfW, nearPlane);
        if (key != cachedKey) {
            rebuildVisibleWaterCells(world, camPos, distToTarget, yaw, pitch, halfH, halfW, nearPlane);
            cachedKey = key;
        }
        if (cachedCells.isEmpty()) return;

        float opacity = activeOrtho.getWaterSectionFillOpacity();
        float waterlineAlpha = Math.min(0.95f, opacity + 0.30f);
        Vec3d renderCam = camera.getPos();
        Matrix4f mat = matrices.peek().getPositionMatrix();
        var layer = RenderLayers.getSelectionFillLayer();
        VertexConsumer consumer = consumers.getBuffer(layer);

        Direction face = cachedFace;
        float nx = face.getOffsetX();
        float ny = face.getOffsetY();
        float nz = face.getOffsetZ();

        for (WaterCell cell : cachedCells) {
            emitWaterFace(consumer, mat, renderCam, cell.x(), cell.y(), cell.z(),
                    face, nx, ny, nz, 0.14f, 0.54f, 0.84f, opacity, 0.0f, cell.surfaceTop() ? 0.88f : 1.0f);
            if (cell.surfaceTop()) {
                // 顶部水位高光细线，强化建筑立面/剖面水位读数
                emitWaterFace(consumer, mat, renderCam, cell.x(), cell.y(), cell.z(),
                        face, nx, ny, nz, 0.72f, 0.92f, 1.0f, waterlineAlpha, 0.82f, 0.90f);
            }
        }
        if (consumers instanceof VertexConsumerProvider.Immediate immediate) {
            immediate.draw(layer);
        }
    }

    private static void rebuildVisibleWaterCells(ClientWorld world, Vec3d camPos, double distToTarget,
                                                 float yaw, float pitch,
                                                 float halfH, float halfW, float nearPlane) {
        Vec3d forward = OrthoViewPreset.forwardFromYawPitch(yaw, pitch);
        Vec3d right = OrthoViewPreset.rightFromYawPitch(yaw, pitch);
        Vec3d up = OrthoViewPreset.upFromYawPitch(yaw, pitch);
        cachedFace = dominantFrontFace(forward);

        int stepsU = Math.max(1, (int) Math.ceil(halfW * 2.0f));
        // 以目标中心距离为锚点向前后各扫 DEPTH_HALF_SPAN 格，避免大退距（pullback > 96m）时扫不到目标水体
        double startDepth = Math.max(nearPlane + 0.05, distToTarget - DEPTH_HALF_SPAN);
        int maxSteps = DEPTH_HALF_SPAN * 2;

        List<WaterCell> cells = new ArrayList<>(Math.min(4096, stepsU * 8));
        Set<Long> visited = new HashSet<>(Math.min(8192, stepsU * 16));
        BlockPos.Mutable cursor = new BlockPos.Mutable();
        BlockPos.Mutable above = new BlockPos.Mutable();

        int bottomY = world.getBottomY();
        int topY = world.getTopYInclusive();

        outer:
        for (int iu = -Math.round(halfW); iu <= Math.round(halfW); iu++) {
            double rx = right.x * iu;
            double ry = right.y * iu;
            double rz = right.z * iu;
            for (int iv = -Math.round(halfH); iv <= Math.round(halfH); iv++) {
                double baseX = camPos.x + rx + up.x * iv + forward.x * startDepth;
                double baseY = camPos.y + ry + up.y * iv + forward.y * startDepth;
                double baseZ = camPos.z + rz + up.z * iv + forward.z * startDepth;

                for (int d = 0; d < maxSteps; d++) {
                    int bx = (int) Math.floor(baseX + forward.x * d);
                    int by = (int) Math.floor(baseY + forward.y * d);
                    int bz = (int) Math.floor(baseZ + forward.z * d);
                    if (by < bottomY || by > topY) continue;
                    if (!world.isChunkLoaded(bx >> 4, bz >> 4)) continue;

                    cursor.set(bx, by, bz);
                    if (world.getFluidState(cursor).isIn(FluidTags.WATER)) {
                        long packed = cursor.asLong();
                        if (visited.add(packed)) {
                            above.set(bx, by + 1, bz);
                            boolean surfaceTop = (by + 1 > topY) || !world.getFluidState(above).isIn(FluidTags.WATER);
                            cells.add(new WaterCell(bx, by, bz, surfaceTop));
                            if (cells.size() >= MAX_QUADS) break outer;
                        }
                        break;
                    }
                    if (world.getBlockState(cursor).isOpaqueFullCube()) {
                        break;
                    }
                }
            }
        }
        cachedCells = cells;
    }

    private static Direction dominantFrontFace(Vec3d forward) {
        // 面向相机的方块表面法线与 -forward 同向
        double bx = -forward.x;
        double bz = -forward.z;
        if (Math.abs(bx) >= Math.abs(bz)) {
            return bx >= 0 ? Direction.EAST : Direction.WEST;
        }
        return bz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private static void emitWaterFace(VertexConsumer c, Matrix4f m, Vec3d cam,
                                      int bx, int by, int bz,
                                      Direction face, float nx, float ny, float nz,
                                      float r, float g, float b, float a,
                                      float yMinFrac, float yMaxFrac) {
        float x0 = (float) (bx - cam.x);
        float y0 = (float) (by + yMinFrac - cam.y);
        float z0 = (float) (bz - cam.z);
        float x1 = x0 + 1.0f;
        float y1 = (float) (by + yMaxFrac - cam.y);
        float z1 = z0 + 1.0f;
        float eps = 0.004f;

        switch (face) {
            case NORTH -> {
                float z = z0 - eps;
                quad(c, m, x1, y0, z, x0, y0, z, x0, y1, z, x1, y1, z, r, g, b, a, nx, ny, nz);
            }
            case SOUTH -> {
                float z = z1 + eps;
                quad(c, m, x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z, r, g, b, a, nx, ny, nz);
            }
            case WEST -> {
                float x = x0 - eps;
                quad(c, m, x, y0, z0, x, y0, z1, x, y1, z1, x, y1, z0, r, g, b, a, nx, ny, nz);
            }
            case EAST -> {
                float x = x1 + eps;
                quad(c, m, x, y0, z1, x, y0, z0, x, y1, z0, x, y1, z1, r, g, b, a, nx, ny, nz);
            }
            default -> {}
        }
    }

    private static void quad(VertexConsumer c, Matrix4f m,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3,
                             float x4, float y4, float z4,
                             float r, float g, float b, float a,
                             float nx, float ny, float nz) {
        // 双面写入，防止任意斜角正交视图下背面剔除导致不可见
        vertex(c, m, x1, y1, z1, r, g, b, a, nx, ny, nz);
        vertex(c, m, x2, y2, z2, r, g, b, a, nx, ny, nz);
        vertex(c, m, x3, y3, z3, r, g, b, a, nx, ny, nz);
        vertex(c, m, x4, y4, z4, r, g, b, a, nx, ny, nz);

        vertex(c, m, x4, y4, z4, r, g, b, a, -nx, -ny, -nz);
        vertex(c, m, x3, y3, z3, r, g, b, a, -nx, -ny, -nz);
        vertex(c, m, x2, y2, z2, r, g, b, a, -nx, -ny, -nz);
        vertex(c, m, x1, y1, z1, r, g, b, a, -nx, -ny, -nz);
    }

    private static void vertex(VertexConsumer c, Matrix4f m,
                               float x, float y, float z,
                               float r, float g, float b, float a,
                               float nx, float ny, float nz) {
        c.vertex(m, x, y, z)
                .color(r, g, b, a)
                .texture(0.5f, 0.5f)
                .overlay(OverlayTexture.DEFAULT_UV)
                .light(LightmapTextureManager.MAX_LIGHT_COORDINATE)
                .normal(nx, ny, nz);
    }

    private static OrthoPathClip findActiveWaterFillOrtho() {
        TimelineTrack activeTrack = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (activeTrack == null || activeTrack.isMuted()) return null;
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return null;
        float t = model.getCurrentTime();
        for (CameraPathClip clip : activeTrack.getCameraPathClips()) {
            if (clip instanceof OrthoPathClip ortho
                    && ortho.isEnabled()
                    && ortho.isWaterSectionFillEnabled()
                    && t >= ortho.getStartTime()
                    && t <= ortho.getEndTime()) {
                return ortho;
            }
        }
        return null;
    }

    private static float resolveAspect(MinecraftClient client) {
        var dims = com.director.export.video.ExportRenderDimensions.current();
        if (dims != null) return dims.projectionAspect();
        if (client.getWindow() != null && client.getWindow().getFramebufferHeight() > 0) {
            return (float) client.getWindow().getFramebufferWidth() / (float) client.getWindow().getFramebufferHeight();
        }
        return 16.0f / 9.0f;
    }

    private static long computeCacheKey(ClientWorld world, Vec3d camPos, Vec3d targetCenter,
                                        float yaw, float pitch, float halfH, float halfW, float nearPlane) {
        long h = 1469598103934665603L;
        h = (h ^ System.identityHashCode(world)) * 1099511628211L;
        h = (h ^ Math.round(camPos.x * 2.0)) * 1099511628211L;
        h = (h ^ Math.round(camPos.y * 2.0)) * 1099511628211L;
        h = (h ^ Math.round(camPos.z * 2.0)) * 1099511628211L;
        h = (h ^ Math.round(targetCenter.x * 2.0)) * 1099511628211L;
        h = (h ^ Math.round(targetCenter.y * 2.0)) * 1099511628211L;
        h = (h ^ Math.round(targetCenter.z * 2.0)) * 1099511628211L;
        h = (h ^ Math.round(yaw * 4.0f)) * 1099511628211L;
        h = (h ^ Math.round(pitch * 4.0f)) * 1099511628211L;
        h = (h ^ Math.round(halfH * 2.0f)) * 1099511628211L;
        h = (h ^ Math.round(halfW * 2.0f)) * 1099511628211L;
        h = (h ^ Math.round(nearPlane * 4.0f)) * 1099511628211L;
        return h;
    }
}
