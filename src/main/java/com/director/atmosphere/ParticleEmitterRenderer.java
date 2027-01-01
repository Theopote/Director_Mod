package com.director.atmosphere;

import com.director.core.DirectorServices;
import com.director.export.video.VideoExportManager;
import com.director.export.video.VideoRenderPipeline;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.ui.DirectorScreen;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.List;

/**
 * 定点粒子发生器世界空间渲染器（挂在 {@code RendererStage.LIGHT_EMITTERS}）。
 *
 * <p>复用 {@link AmbientParticleRenderer#renderParticles} 的纯几何渲染原语，
 * 实时预览、暂停拖动、高清静帧 PNG 与 MP4 导出完全一致。</p>
 */
public final class ParticleEmitterRenderer {

    private ParticleEmitterRenderer() {}

    public static void render(WorldRenderContext context) {
        if (context == null || context.consumers() == null || context.matrices() == null
                || !DirectorServices.isInitialized()) return;
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return;

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.gameRenderer == null || client.gameRenderer.getCamera() == null) return;

        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();
        Quaternionf camRot = client.gameRenderer.getCamera().getRotation();
        double currentTime = model.getCurrentTime();

        boolean solo = model.getTracks().stream().anyMatch(
                t -> t != null && t.getType() == TrackType.PARTICLE
                        && t.isSolo() && t.isVisible() && !t.isMuted());

        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.getType() != TrackType.PARTICLE) continue;
            if (solo && !track.isSolo()) continue;
            if (!track.isVisible() || track.isMuted()) continue;

            for (TimelineClip clip : track.getClips()) {
                if (!(clip instanceof ParticleEmitterClip emitter)) continue;
                double start = emitter.getStartTime();
                double end = emitter.getEndTime();
                if (currentTime < start || currentTime > end) continue;

                List<AmbientParticleField.Particle> particles = ParticleEmitterField.sample(
                        emitter.sampleConfig((float) currentTime),
                        currentTime - start,
                        end - start);
                if (!particles.isEmpty()) {
                    AmbientParticleRenderer.renderParticles(context, particles, cameraPos, camRot);
                }
            }
        }

        // 编辑模式下绘制粒子发生器锚点标记（导出时自动隐藏）
        boolean editorMode = client.currentScreen instanceof DirectorScreen
                && !VideoExportManager.getInstance().isExporting()
                && !VideoRenderPipeline.getInstance().isExportWorldPass();
        if (editorMode) {
            Object selected = DirectorServices.get().uiSelection().getSelectionPayload();
            boolean sceneSelectActive = com.director.ui.tools.ToolRegistry.SCENE_SELECT_TOOL_ID.equals(
                    com.director.ui.tools.ToolRegistry.get().getActiveNonSelectionToolId());
            if (sceneSelectActive) {
                for (TimelineTrack track : model.getTracks()) {
                    if (track == null || track.getType() != TrackType.PARTICLE) continue;
                    if (solo && !track.isSolo()) continue;
                    if (!track.isVisible() || track.isMuted()) continue;
                    for (TimelineClip clip : track.getClips()) {
                        if (clip instanceof ParticleEmitterClip emitter && emitter != selected) {
                            renderUnselectedAnchor(context, emitter.getConfig(), cameraPos);
                        }
                    }
                }
            }
            if (selected instanceof ParticleEmitterClip selectedEmitter) {
                renderSelectedMarker(context, selectedEmitter.getConfig(), cameraPos);
            }
        }
    }

    private static void renderUnselectedAnchor(WorldRenderContext context, ParticleEmitterConfig cfg, Vec3d cam) {
        if (cfg == null) return;
        VertexConsumer lines = context.consumers().getBuffer(RenderLayer.getLines());
        Matrix4f m = context.matrices().peek().getPositionMatrix();
        float cx = (float) (cfg.x() - cam.x);
        float cy = (float) (cfg.y() - cam.y);
        float cz = (float) (cfg.z() - cam.z);
        float r = 0.35f;
        line(lines, m, cx - r, cy, cz, cx + r, cy, cz, 0.95f, 0.65f, 0.25f, 0.55f);
        line(lines, m, cx, cy - r, cz, cx, cy + r, cz, 0.95f, 0.65f, 0.25f, 0.55f);
        line(lines, m, cx, cy, cz - r, cx, cy, cz + r, 0.95f, 0.65f, 0.25f, 0.55f);
    }

    private static void renderSelectedMarker(WorldRenderContext context, ParticleEmitterConfig cfg, Vec3d cam) {
        if (cfg == null) return;
        VertexConsumer lines = context.consumers().getBuffer(RenderLayer.getLines());
        Matrix4f m = context.matrices().peek().getPositionMatrix();

        float cx = (float) (cfg.x() - cam.x);
        float cy = (float) (cfg.y() - cam.y);
        float cz = (float) (cfg.z() - cam.z);
        float r = 0.55f;

        // 暖橙色 3D 十字准星
        line(lines, m, cx - r, cy, cz, cx + r, cy, cz, 1.0f, 0.65f, 0.22f, 0.95f);
        line(lines, m, cx, cy - r, cz, cx, cy + r, cz, 1.0f, 0.65f, 0.22f, 0.95f);
        line(lines, m, cx, cy, cz - r, cx, cy, cz + r, 1.0f, 0.65f, 0.22f, 0.95f);

        // 若是升空烟花，额外画出升空路径参考线与绽放点小菱形
        if (cfg.preset() == ParticleEmitterPreset.FIREWORK && cfg.launchHeight() > 0.25f) {
            float topY = cy + cfg.launchHeight() * cfg.scale();
            line(lines, m, cx, cy, cz, cx, topY, cz, 1.0f, 0.85f, 0.35f, 0.65f);
            float d = 0.45f;
            line(lines, m, cx - d, topY, cz, cx + d, topY, cz, 1.0f, 0.92f, 0.42f, 0.90f);
            line(lines, m, cx, topY, cz - d, cx, topY, cz + d, 1.0f, 0.92f, 0.42f, 0.90f);
        }
    }

    private static void line(
            VertexConsumer lines, Matrix4f m,
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float r, float g, float b, float a) {
        lines.vertex(m, x0, y0, z0).color(r, g, b, a).normal(0, 1, 0);
        lines.vertex(m, x1, y1, z1).color(r, g, b, a).normal(0, 1, 0);
    }
}
