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
 */
public final class AmbientParticleRenderer {

    private static final Identifier WHITE = Identifier.of("director", "textures/misc/white.png");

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

        VertexConsumer consumer = context.consumers().getBuffer(RenderLayer.getEntityTranslucent(WHITE));
        Matrix4f matrix = context.matrices().peek().getPositionMatrix();

        Vector3f camRight = new Vector3f(1, 0, 0).rotate(camRot);
        Vector3f camUp = new Vector3f(0, 1, 0).rotate(camRot);
        boolean isLeaf = sample.ambientParticlePreset == AmbientParticlePreset.FALLING_LEAVES;

        for (AmbientParticleField.Particle p : particles) {
            float halfW = p.size();
            float halfH = isLeaf ? p.size() * 0.65f : p.size();
            float cosR = (float) Math.cos(p.rotationRad());
            float sinR = (float) Math.sin(p.rotationRad());

            float rx = (camRight.x * cosR + camUp.x * sinR) * halfW;
            float ry = (camRight.y * cosR + camUp.y * sinR) * halfW;
            float rz = (camRight.z * cosR + camUp.z * sinR) * halfW;

            float ux = (-camRight.x * sinR + camUp.x * cosR) * halfH;
            float uy = (-camRight.y * sinR + camUp.y * cosR) * halfH;
            float uz = (-camRight.z * sinR + camUp.z * cosR) * halfH;

            float cx = (float) (p.x() - cameraPos.x);
            float cy = (float) (p.y() - cameraPos.y);
            float cz = (float) (p.z() - cameraPos.z);

            float r = p.r(), g = p.g(), b = p.b(), a = p.alpha();

            // Double-sided billboard quad so camera rotation/ortho never back-face culls particles
            emit(consumer, matrix, cx - rx - ux, cy - ry - uy, cz - rz - uz, r, g, b, a, 0f, 0f);
            emit(consumer, matrix, cx + rx - ux, cy + ry - uy, cz + rz - uz, r, g, b, a, 1f, 0f);
            emit(consumer, matrix, cx + rx + ux, cy + ry + uy, cz + rz + uz, r, g, b, a, 1f, 1f);
            emit(consumer, matrix, cx - rx + ux, cy - ry + uy, cz - rz + uz, r, g, b, a, 0f, 1f);
        }
    }

    private static void emit(
            VertexConsumer consumer, Matrix4f matrix,
            float x, float y, float z,
            float r, float g, float b, float a, float u, float v) {
        consumer.vertex(matrix, x, y, z)
                .color(r, g, b, a)
                .texture(u, v)
                .overlay(OverlayTexture.DEFAULT_UV)
                .light(LightmapTextureManager.MAX_LIGHT_COORDINATE)
                .normal(0, 1, 0);
    }
}
