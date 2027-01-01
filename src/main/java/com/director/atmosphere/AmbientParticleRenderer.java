package com.director.atmosphere;

import com.director.client.world.WorldRenderOverride;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.timeline.playback.weather.WeatherSample;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.List;

/**
 * 确定性环境粒子场世界空间渲染器（挂在 {@code RendererStage.LIGHT_EMITTERS}，
 * 实时预览、高清静帧 PNG 与 MP4 离线导出完全一致，不依赖原版随机粒子）。
 *
 * <p>零外部贴图依赖，使用纯几何径向渐变光晕与 3D 翻滚多边形，确保 5 种粒子形态截然不同：</p>
 * <ul>
 *   <li>尘埃：细腻径向柔光微尘（无硬边方块感）</li>
 *   <li>花粉：柔和圆点 + 亮白花芯</li>
 *   <li>萤火虫：三层同心发光光晕球 + 耀眼核心</li>
 *   <li>落叶：真实 3D 空间翻滚的尖头秋叶多边形</li>
 *   <li>灰烬：3D 翻滚深炭细长薄片 + 炽热拉长火星与红橙光晕</li>
 * </ul>
 */
public final class AmbientParticleRenderer {

    private static final Identifier WHITE = Identifier.of("director", "textures/misc/white.png");
    private static final int RADIAL_SEGMENTS = 8;
    private static final float[] COS_RING = new float[RADIAL_SEGMENTS + 1];
    private static final float[] SIN_RING = new float[RADIAL_SEGMENTS + 1];

    static {
        for (int i = 0; i <= RADIAL_SEGMENTS; i++) {
            double ang = (Math.PI * 2.0 * i) / RADIAL_SEGMENTS;
            COS_RING[i] = (float) Math.cos(ang);
            SIN_RING[i] = (float) Math.sin(ang);
        }
    }

    private AmbientParticleRenderer() {}

    public static void render(WorldRenderContext context) {
        if (context == null || context.consumers() == null || context.matrices() == null) return;
        WeatherSample sample = WorldRenderOverride.get().weatherSample();
        if (sample == null || !sample.enabled
                || sample.ambientParticlePreset == null
                || sample.ambientParticlePreset == AmbientParticlePreset.NONE
                || sample.ambientParticleDensity <= 0.001f) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.gameRenderer == null || client.gameRenderer.getCamera() == null) return;

        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();
        Quaternionf camRot = client.gameRenderer.getCamera().getRotation();
        float timeSeconds = TimelineWeatherController.getInstance().getSampledTime();

        boolean followCamera = !sample.ambientParticleCustomBox;
        Vec3d boxCenter = followCamera
                ? cameraPos
                : new Vec3d(sample.ambientBoxCenterX, sample.ambientBoxCenterY, sample.ambientBoxCenterZ);
        Vec3d boxHalf = followCamera
                ? new Vec3d(AmbientParticleField.DEFAULT_FOLLOW_HALF_XZ,
                        AmbientParticleField.DEFAULT_FOLLOW_HALF_Y,
                        AmbientParticleField.DEFAULT_FOLLOW_HALF_XZ)
                : new Vec3d(
                        Math.max(1.0, sample.ambientBoxSizeX * 0.5),
                        Math.max(1.0, sample.ambientBoxSizeY * 0.5),
                        Math.max(1.0, sample.ambientBoxSizeZ * 0.5));

        List<AmbientParticleField.Particle> particles = AmbientParticleField.sample(
                sample.ambientParticlePreset,
                sample.ambientParticleDensity,
                sample.ambientParticleWindSpeed,
                sample.windDirectionDegrees,
                timeSeconds,
                boxCenter,
                boxHalf,
                followCamera,
                AmbientParticleField.DEFAULT_MAX_PARTICLES);
        if (particles.isEmpty()) return;
        renderParticles(context, particles, cameraPos, camRot);
    }

    static void renderParticles(
            WorldRenderContext context,
            List<AmbientParticleField.Particle> particles,
            Vec3d cameraPos,
            Quaternionf camRot) {
        if (context == null || context.consumers() == null || context.matrices() == null
                || particles == null || particles.isEmpty()
                || cameraPos == null || camRot == null) {
            return;
        }

        VertexConsumer consumer = context.consumers().getBuffer(RenderLayer.getEntityTranslucent(WHITE));
        Matrix4f matrix = context.matrices().peek().getPositionMatrix();

        Vector3f camRight = new Vector3f(1, 0, 0).rotate(camRot);
        Vector3f camUp = new Vector3f(0, 1, 0).rotate(camRot);

        for (AmbientParticleField.Particle p : particles) {
            float cx = (float) (p.x() - cameraPos.x);
            float cy = (float) (p.y() - cameraPos.y);
            float cz = (float) (p.z() - cameraPos.z);

            switch (p.shape()) {
                case SOFT_MOTE -> emitRadialDisc(
                        consumer, matrix, camRight, camUp,
                        cx, cy, cz,
                        p.size() * p.glowScale(), p.size() * p.glowScale(),
                        p.r(), p.g(), p.b(), p.alpha(), 0.0f);

                case SOFT_POLLEN -> {
                    // 外层柔和金黄柔晕 + 中心更亮的花粉核心
                    emitRadialDisc(
                            consumer, matrix, camRight, camUp,
                            cx, cy, cz,
                            p.size() * p.glowScale(), p.size() * p.glowScale(),
                            p.r(), p.g(), p.b(), p.alpha() * 0.65f, 0.0f);
                    emitRadialDisc(
                            consumer, matrix, camRight, camUp,
                            cx, cy, cz,
                            p.size() * 0.80f, p.size() * 0.80f,
                            Math.min(1.0f, p.r() + 0.14f),
                            Math.min(1.0f, p.g() + 0.12f),
                            Math.min(1.0f, p.b() + 0.25f),
                            p.alpha(), 0.0f);
                }

                case GLOW_ORB -> {
                    // 三层同心萤火虫发光体：大外光晕 + 中辉光 + 耀眼暖白核心
                    float a = p.alpha();
                    emitRadialDisc(
                            consumer, matrix, camRight, camUp,
                            cx, cy, cz,
                            p.size() * p.glowScale(), p.size() * p.glowScale(),
                            p.r(), p.g(), p.b(), a * 0.28f, 0.0f);
                    emitRadialDisc(
                            consumer, matrix, camRight, camUp,
                            cx, cy, cz,
                            p.size() * 1.65f, p.size() * 1.65f,
                            p.r(), p.g(), p.b(), a * 0.62f, 0.0f);
                    emitRadialDisc(
                            consumer, matrix, camRight, camUp,
                            cx, cy, cz,
                            p.size() * 0.72f, p.size() * 0.72f,
                            1.0f, 1.0f, 0.84f, Math.min(1.0f, a * 1.08f), 0.0f);
                }

                case LEAF_3D -> emit3DLeaf(consumer, matrix, cx, cy, cz, p);

                case ASH_AND_EMBER -> {
                    if (p.glowing()) {
                        // 炽热火星：红橙外光晕 + 沿气流拉长的炽亮菱形火星核
                        emitRadialDisc(
                                consumer, matrix, camRight, camUp,
                                cx, cy, cz,
                                p.size() * p.glowScale(), p.size() * p.glowScale(),
                                1.0f, 0.34f, 0.05f, p.alpha() * 0.34f, 0.0f);
                        emitElongatedDiamond(
                                consumer, matrix, camRight, camUp,
                                cx, cy, cz,
                                p.size() * 0.58f, p.size() * p.aspectRatio() * 0.78f,
                                p.rotationRad(),
                                1.0f, Math.min(1.0f, p.g() + 0.35f), Math.min(1.0f, p.b() + 0.30f),
                                p.alpha());
                    } else {
                        // 深炭黑 3D 翻滚细长炭片
                        emit3DCharcoalFlake(consumer, matrix, cx, cy, cz, p);
                    }
                }
            }
        }
    }

    /**
     * 绘制中心亮、外圈平滑衰减到 alpha=0 的 8 瓣径向渐变圆盘（零贴图柔边光晕）。
     */
    private static void emitRadialDisc(
            VertexConsumer consumer, Matrix4f matrix,
            Vector3f camRight, Vector3f camUp,
            float cx, float cy, float cz,
            float radiusX, float radiusY,
            float r, float g, float b,
            float centerAlpha, float edgeAlpha) {
        if (centerAlpha <= 0.004f) return;
        for (int i = 0; i < RADIAL_SEGMENTS; i++) {
            float c0 = COS_RING[i] * radiusX;
            float s0 = SIN_RING[i] * radiusY;
            float c1 = COS_RING[i + 1] * radiusX;
            float s1 = SIN_RING[i + 1] * radiusY;

            float x0 = cx + camRight.x * c0 + camUp.x * s0;
            float y0 = cy + camRight.y * c0 + camUp.y * s0;
            float z0 = cz + camRight.z * c0 + camUp.z * s0;

            float x1 = cx + camRight.x * c1 + camUp.x * s1;
            float y1 = cy + camRight.y * c1 + camUp.y * s1;
            float z1 = cz + camRight.z * c1 + camUp.z * s1;

            // 退化三角形扇（QUADS 模式，正反双面防剔除）
            emit(consumer, matrix, cx, cy, cz, r, g, b, centerAlpha);
            emit(consumer, matrix, cx, cy, cz, r, g, b, centerAlpha);
            emit(consumer, matrix, x0, y0, z0, r, g, b, edgeAlpha);
            emit(consumer, matrix, x1, y1, z1, r, g, b, edgeAlpha);
        }
    }

    /**
     * 绘制沿速度/旋转方向拉长的尖锐菱形火星核心。
     */
    private static void emitElongatedDiamond(
            VertexConsumer consumer, Matrix4f matrix,
            Vector3f camRight, Vector3f camUp,
            float cx, float cy, float cz,
            float halfW, float halfH, float rotRad,
            float r, float g, float b, float a) {
        float cosR = (float) Math.cos(rotRad);
        float sinR = (float) Math.sin(rotRad);

        float rx = (camRight.x * cosR + camUp.x * sinR) * halfW;
        float ry = (camRight.y * cosR + camUp.y * sinR) * halfW;
        float rz = (camRight.z * cosR + camUp.z * sinR) * halfW;

        float ux = (-camRight.x * sinR + camUp.x * cosR) * halfH;
        float uy = (-camRight.y * sinR + camUp.y * cosR) * halfH;
        float uz = (-camRight.z * sinR + camUp.z * cosR) * halfH;

        // CCW 面向相机（top -> left -> bottom -> right）
        emit(consumer, matrix, cx + ux, cy + uy, cz + uz, r, g, b, a);
        emit(consumer, matrix, cx - rx, cy - ry, cz - rz, r, g, b, a * 0.85f);
        emit(consumer, matrix, cx - ux, cy - uy, cz - uz, r, g, b, a * 0.75f);
        emit(consumer, matrix, cx + rx, cy + ry, cz + rz, r, g, b, a * 0.85f);
    }

    /**
     * 绘制在 3D 空间真实翻滚的尖头树叶多边形（双面绘制 + 叶尖/叶柄明暗层次）。
     */
    private static void emit3DLeaf(
            VertexConsumer consumer, Matrix4f matrix,
            float cx, float cy, float cz,
            AmbientParticleField.Particle p) {
        Quaternionf q = new Quaternionf()
                .rotateY(p.yawRad())
                .rotateX(p.pitchRad())
                .rotateZ(p.rotationRad());

        float halfLen = p.size() * 0.62f * p.aspectRatio();
        float halfWid = p.size() * 0.56f;
        Vector3f fwd = new Vector3f(0, 0, halfLen).rotate(q);
        Vector3f right = new Vector3f(halfWid, 0, 0).rotate(q);
        // 轻微弯曲拱度让树叶更具立体感
        Vector3f cup = new Vector3f(0, p.size() * 0.14f, 0).rotate(q);

        float tipX = cx + fwd.x;
        float tipY = cy + fwd.y;
        float tipZ = cz + fwd.z;

        float stemX = cx - fwd.x * 0.85f;
        float stemY = cy - fwd.y * 0.85f;
        float stemZ = cz - fwd.z * 0.85f;

        float leftX = cx - right.x + cup.x;
        float leftY = cy - right.y + cup.y;
        float leftZ = cz - right.z + cup.z;

        float rightX = cx + right.x + cup.x;
        float rightY = cy + right.y + cup.y;
        float rightZ = cz + right.z + cup.z;

        float r = p.r(), g = p.g(), b = p.b(), a = p.alpha();
        float tipR = Math.min(1.0f, r * 1.12f), tipG = Math.min(1.0f, g * 1.10f), tipB = Math.min(1.0f, b * 1.05f);
        float stemR = r * 0.72f, stemG = g * 0.72f, stemB = b * 0.72f;

        // 正面
        emit(consumer, matrix, tipX, tipY, tipZ, tipR, tipG, tipB, a);
        emit(consumer, matrix, rightX, rightY, rightZ, r, g, b, a);
        emit(consumer, matrix, stemX, stemY, stemZ, stemR, stemG, stemB, a);
        emit(consumer, matrix, leftX, leftY, leftZ, r, g, b, a);
        // 反面（略暗，翻面时呈现真实双面叶片质感）
        emit(consumer, matrix, tipX, tipY, tipZ, tipR * 0.82f, tipG * 0.82f, tipB * 0.82f, a);
        emit(consumer, matrix, leftX, leftY, leftZ, r * 0.80f, g * 0.80f, b * 0.80f, a);
        emit(consumer, matrix, stemX, stemY, stemZ, stemR * 0.80f, stemG * 0.80f, stemB * 0.80f, a);
        emit(consumer, matrix, rightX, rightY, rightZ, r * 0.80f, g * 0.80f, b * 0.80f, a);
    }

    /**
     * 绘制在 3D 空间翻滚的不规则深炭细长灰烬碎片（双面绘制）。
     */
    private static void emit3DCharcoalFlake(
            VertexConsumer consumer, Matrix4f matrix,
            float cx, float cy, float cz,
            AmbientParticleField.Particle p) {
        Quaternionf q = new Quaternionf()
                .rotateY(p.yawRad())
                .rotateX(p.pitchRad())
                .rotateZ(p.rotationRad());

        float halfLen = p.size() * 0.55f * p.aspectRatio();
        float halfWid = p.size() * 0.34f;
        Vector3f fwd = new Vector3f(0, 0, halfLen).rotate(q);
        Vector3f right = new Vector3f(halfWid, 0, 0).rotate(q);

        // 不对称斜四边形模拟撕裂炭灰片
        float x0 = cx + fwd.x + right.x * 0.35f;
        float y0 = cy + fwd.y + right.y * 0.35f;
        float z0 = cz + fwd.z + right.z * 0.35f;

        float x1 = cx + right.x - fwd.x * 0.25f;
        float y1 = cy + right.y - fwd.y * 0.25f;
        float z1 = cz + right.z - fwd.z * 0.25f;

        float x2 = cx - fwd.x - right.x * 0.20f;
        float y2 = cy - fwd.y - right.y * 0.20f;
        float z2 = cz - fwd.z - right.z * 0.20f;

        float x3 = cx - right.x + fwd.x * 0.30f;
        float y3 = cy - right.y + fwd.y * 0.30f;
        float z3 = cz - right.z + fwd.z * 0.30f;

        float r = p.r(), g = p.g(), b = p.b(), a = p.alpha();
        emit(consumer, matrix, x0, y0, z0, r, g, b, a);
        emit(consumer, matrix, x1, y1, z1, r * 0.85f, g * 0.85f, b * 0.85f, a);
        emit(consumer, matrix, x2, y2, z2, r * 0.75f, g * 0.75f, b * 0.75f, a);
        emit(consumer, matrix, x3, y3, z3, r * 0.90f, g * 0.90f, b * 0.90f, a);

        emit(consumer, matrix, x0, y0, z0, r * 0.85f, g * 0.85f, b * 0.85f, a);
        emit(consumer, matrix, x3, y3, z3, r * 0.80f, g * 0.80f, b * 0.80f, a);
        emit(consumer, matrix, x2, y2, z2, r * 0.70f, g * 0.70f, b * 0.70f, a);
        emit(consumer, matrix, x1, y1, z1, r * 0.78f, g * 0.78f, b * 0.78f, a);
    }

    private static void emit(
            VertexConsumer consumer, Matrix4f matrix,
            float x, float y, float z,
            float r, float g, float b, float a) {
        consumer.vertex(matrix, x, y, z)
                .color(r, g, b, a)
                .texture(0.5f, 0.5f)
                .overlay(OverlayTexture.DEFAULT_UV)
                .light(LightmapTextureManager.MAX_LIGHT_COORDINATE)
                .normal(0, 1, 0);
    }
}
