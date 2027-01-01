package com.director.dialogue;

import com.director.actor.preview.ActorPreviewManager;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.List;

/**
 * 演员头顶 3D 对话气泡渲染器（挂在 {@code RendererStage.LIGHT_EMITTERS}）。
 *
 * <p>使用纯几何圆角底板 + 底部尖角/思考圆点 + Minecraft 原生 {@link TextRenderer} 多行中文排版，
 * 在实时预览、正交相机、高清静帧 PNG 与 MP4 离线导出中均清晰锐利且 100% 确定一致。</p>
 */
public final class DialogueBubbleRenderer {

    private static final Identifier WHITE = Identifier.of("director", "textures/misc/white.png");
    private static final float BASE_WORLD_PER_PIXEL = 0.024f;
    private static final float PAD_X = 7.0f;
    private static final float PAD_Y = 5.0f;
    private static final float LINE_HEIGHT = 11.0f;
    private static final float TAIL_HEIGHT = 6.5f;

    private DialogueBubbleRenderer() {}

    public static void render(WorldRenderContext context) {
        if (context == null || context.consumers() == null || context.matrices() == null
                || !DirectorServices.isInitialized()) {
            return;
        }
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return;

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.textRenderer == null
                || client.gameRenderer == null || client.gameRenderer.getCamera() == null) {
            return;
        }

        Vec3d cameraPos = client.gameRenderer.getCamera().getPos();
        Quaternionf camRot = client.gameRenderer.getCamera().getRotation();
        double currentTime = model.getCurrentTime();

        boolean solo = model.getTracks().stream().anyMatch(
                t -> t != null && t.getType() == TrackType.ACTOR
                        && t.isSolo() && t.isVisible() && !t.isMuted());

        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.getType() != TrackType.ACTOR) continue;
            if (solo && !track.isSolo()) continue;
            if (!track.isVisible() || track.isMuted()) continue;
            var actorPayload = track.getActorTrackPayload();
            if (actorPayload == null || actorPayload.getActorRef() == null) continue;
            java.util.UUID actorId = actorPayload.getActorRef().getActorId();

            for (TimelineClip clip : track.getClips()) {
                if (!(clip instanceof com.director.timeline.model.entity.EntityTimelineClip wrapper)
                        || !(wrapper.getEntityClip() instanceof com.director.timeline.model.entity.EntitySpawnClip spawn)
                        || spawn.isMuted()) {
                    continue;
                }
                if (currentTime < spawn.getStartTime() || currentTime > spawn.getEndTime()) continue;

                for (var dialogue : spawn.getDialogueIntervals()) {
                    if (dialogue == null || dialogue.isMuted()) continue;
                    double start = dialogue.getStartTime();
                    double end = dialogue.getEndTime();
                    if (currentTime < start || currentTime > end) continue;

                    DialogueConfig cfg = dialogue.getConfig().withActorId(actorId);
                    DialogueAnimator.Frame frame = DialogueAnimator.sample(cfg, currentTime - start, end - start);
                    if (!frame.visible()) continue;

                    Vec3d anchor = resolveAnchorPosition(cfg);
                    if (anchor == null) continue; // 演员未出场或隐藏时自动隐藏

                    renderBubble(context, client.textRenderer, cfg, frame, anchor, cameraPos, camRot);
                }
            }
        }
    }

    /**
     * 解析气泡世界锚点：绑定演员时取演员实时头顶 + 高度偏移；未绑定演员时取固定世界坐标。
     * 绑定演员未出场或不可见时返回 {@code null}。
     */
    public static Vec3d resolveAnchorPosition(DialogueConfig cfg) {
        if (cfg == null) return null;
        if (cfg.actorId() != null) {
            Entity entity = ActorPreviewManager.getInstance().getPreview(cfg.actorId());
            if (entity == null || entity.isRemoved() || entity.isInvisible()) {
                return null;
            }
            Vec3d pos = entity.getEntityPos();
            return new Vec3d(pos.x, pos.y + entity.getHeight() + cfg.heightOffset(), pos.z);
        }
        return new Vec3d(cfg.x(), cfg.y() + cfg.heightOffset(), cfg.z());
    }

    private static void renderBubble(
            WorldRenderContext context,
            TextRenderer textRenderer,
            DialogueConfig cfg,
            DialogueAnimator.Frame frame,
            Vec3d anchor,
            Vec3d cameraPos,
            Quaternionf camRot) {

        List<OrderedText> lines = textRenderer.wrapLines(Text.literal(frame.visibleText()), cfg.maxLineWidthPx());
        if (lines.isEmpty()) return;

        int maxLineW = 16;
        for (OrderedText line : lines) {
            maxLineW = Math.max(maxLineW, textRenderer.getWidth(line));
        }

        float boxW = maxLineW + PAD_X * 2.0f;
        float boxH = lines.size() * LINE_HEIGHT + PAD_Y * 2.0f - 2.0f;
        float halfW = boxW * 0.5f;

        // 气泡在本地像素空间里：底部尖角位于 y=0，主体向上延伸（注意 TextRenderer Y 轴向下，翻转后 -Y 为屏幕上方）
        float bottomY = -TAIL_HEIGHT;
        float topY = bottomY - boxH;

        MatrixStack matrices = context.matrices();
        matrices.push();
        try {
            matrices.translate(anchor.x - cameraPos.x, anchor.y - cameraPos.y, anchor.z - cameraPos.z);
            matrices.multiply(camRot);
            float worldScale = BASE_WORLD_PER_PIXEL * cfg.scale() * frame.scaleMultiplier();
            // Minecraft 1.21+ 中 camRot 已面向相机：X 为正、Y 翻转使 TextRenderer 正向且为 CCW 正面（避免背面剔除）
            matrices.scale(worldScale, -worldScale, worldScale);

            Matrix4f mat = matrices.peek().getPositionMatrix();
            VertexConsumer consumer = context.consumers().getBuffer(RenderLayer.getEntityTranslucent(WHITE));

            float alphaMul = frame.alphaMultiplier();
            float bgA = cfg.bgOpacity() * alphaMul;
            float borderA = Math.min(1.0f, 0.92f * alphaMul);

            float bgR = red(cfg.bgColorRgb()), bgG = green(cfg.bgColorRgb()), bgB = blue(cfg.bgColorRgb());
            float bdR = red(cfg.borderColorRgb()), bdG = green(cfg.borderColorRgb()), bdB = blue(cfg.borderColorRgb());

            float borderW = cfg.style() == SpeechBubbleStyle.SHOUT ? 2.2f : 1.3f;

            // 注意：相机沿 -Z 观察，在本地空间中 +Z 更靠近相机。
            // 仅在背景不透明度 > 1% 时绘制外框、半透明底板与尖角（设为 0% 时为纯悬浮文字）
            if (cfg.bgOpacity() > 0.01f) {
                // 1. 镂空外描边（中间不填实心，确保半透明底板能真正透出背后世界）
                emitHollowBorder(consumer, mat,
                        -halfW, topY, halfW, bottomY,
                        borderW, 0.02f, bdR, bdG, bdB, borderA * Math.min(1.0f, cfg.bgOpacity() * 1.4f));

                // 2. 半透明圆角主底板（z = +0.06 位于描边前方）
                emitRoundedRect(consumer, mat,
                        -halfW, topY,
                        halfW, bottomY,
                        1.5f, 0.06f, bgR, bgG, bgB, bgA);

                // 3. 底部指针（普通/喊叫为三角形尖角，思考为递减小圆点）
                if (cfg.style() == SpeechBubbleStyle.THOUGHT) {
                    emitQuad(consumer, mat, -2.2f, bottomY + 1.6f, 2.2f, bottomY + 4.8f, 0.02f, bdR, bdG, bdB, borderA * cfg.bgOpacity());
                    emitQuad(consumer, mat, -1.4f, bottomY + 2.2f, 1.4f, bottomY + 4.2f, 0.07f, bgR, bgG, bgB, bgA);
                    emitQuad(consumer, mat, -1.3f, bottomY + 5.6f, 1.3f, bottomY + 7.6f, 0.02f, bdR, bdG, bdB, borderA * cfg.bgOpacity());
                    emitQuad(consumer, mat, -0.7f, bottomY + 6.0f, 0.7f, bottomY + 7.2f, 0.07f, bgR, bgG, bgB, bgA);
                } else {
                    // 尖角描边
                    emitTriangle(consumer, mat,
                            -5.2f, bottomY + borderW * 0.4f,
                            5.2f, bottomY + borderW * 0.4f,
                            0.0f, 0.8f,
                            0.02f, bdR, bdG, bdB, borderA * Math.min(1.0f, cfg.bgOpacity() * 1.4f));
                    // 尖角内部填充
                    emitTriangle(consumer, mat,
                            -3.8f, bottomY - 0.3f,
                            3.8f, bottomY - 0.3f,
                            0.0f, -0.7f,
                            0.07f, bgR, bgG, bgB, bgA);
                }
            }

            // 4. 文字层（z = +0.25 最靠近相机，配合 POLYGON_OFFSET 确保绝不被底板深度遮挡）
            matrices.translate(0.0f, 0.0f, 0.25f);
            Matrix4f textMat = matrices.peek().getPositionMatrix();
            int textAlpha = Math.clamp(Math.round(alphaMul * 255.0f), 4, 255);
            int textArgb = (textAlpha << 24) | (cfg.textColorRgb() & 0xFFFFFF);

            float curY = topY + PAD_Y;
            for (OrderedText line : lines) {
                float lineW = textRenderer.getWidth(line);
                textRenderer.draw(
                        line,
                        -lineW * 0.5f,
                        curY,
                        textArgb,
                        false,
                        textMat,
                        context.consumers(),
                        TextRenderer.TextLayerType.POLYGON_OFFSET,
                        0,
                        LightmapTextureManager.MAX_LIGHT_COORDINATE);
                curY += LINE_HEIGHT;
            }
        } finally {
            matrices.pop();
        }
    }

    /** 绘制中空四边边框，避免挡住半透明底板的透视背景。 */
    private static void emitHollowBorder(
            VertexConsumer c, Matrix4f m,
            float x0, float y0, float x1, float y1,
            float bw, float z,
            float cr, float cg, float cb, float ca) {
        // 上边 & 下边
        emitQuad(c, m, x0 - bw * 0.5f, y0 - bw, x1 + bw * 0.5f, y0, z, cr, cg, cb, ca);
        emitQuad(c, m, x0 - bw * 0.5f, y1, x1 + bw * 0.5f, y1 + bw, z, cr, cg, cb, ca);
        // 左边 & 右边
        emitQuad(c, m, x0 - bw, y0 - bw * 0.5f, x0, y1 + bw * 0.5f, z, cr, cg, cb, ca);
        emitQuad(c, m, x1, y0 - bw * 0.5f, x1 + bw, y1 + bw * 0.5f, z, cr, cg, cb, ca);
    }

    /** 用三段阶梯矩形拼出精致圆角底板（零贴图、无锯齿）。 */
    private static void emitRoundedRect(
            VertexConsumer c, Matrix4f m,
            float x0, float y0, float x1, float y1,
            float r, float z,
            float cr, float cg, float cb, float ca) {
        emitQuad(c, m, x0 + r, y0, x1 - r, y0 + r, z, cr, cg, cb, ca);
        emitQuad(c, m, x0, y0 + r, x1, y1 - r, z, cr, cg, cb, ca);
        emitQuad(c, m, x0 + r, y1 - r, x1 - r, y1, z, cr, cg, cb, ca);
    }

    private static void emitQuad(
            VertexConsumer c, Matrix4f m,
            float x0, float y0, float x1, float y1, float z,
            float r, float g, float b, float a) {
        // 正反双面，确保透视与正交投影均不发生背面剔除
        v(c, m, x0, y0, z, r, g, b, a);
        v(c, m, x0, y1, z, r, g, b, a);
        v(c, m, x1, y1, z, r, g, b, a);
        v(c, m, x1, y0, z, r, g, b, a);

        v(c, m, x0, y0, z, r, g, b, a);
        v(c, m, x1, y0, z, r, g, b, a);
        v(c, m, x1, y1, z, r, g, b, a);
        v(c, m, x0, y1, z, r, g, b, a);
    }

    private static void emitTriangle(
            VertexConsumer c, Matrix4f m,
            float x0, float y0, float x1, float y1, float x2, float y2, float z,
            float r, float g, float b, float a) {
        v(c, m, x0, y0, z, r, g, b, a);
        v(c, m, x1, y1, z, r, g, b, a);
        v(c, m, x2, y2, z, r, g, b, a);
        v(c, m, x2, y2, z, r, g, b, a);

        v(c, m, x0, y0, z, r, g, b, a);
        v(c, m, x2, y2, z, r, g, b, a);
        v(c, m, x2, y2, z, r, g, b, a);
        v(c, m, x1, y1, z, r, g, b, a);
    }

    private static void v(VertexConsumer c, Matrix4f m, float x, float y, float z, float r, float g, float b, float a) {
        c.vertex(m, x, y, z)
                .color(r, g, b, a)
                .texture(0.5f, 0.5f)
                .overlay(OverlayTexture.DEFAULT_UV)
                .light(LightmapTextureManager.MAX_LIGHT_COORDINATE)
                .normal(0, 0, -1);
    }

    private static float red(int rgb) { return ((rgb >> 16) & 0xFF) / 255.0f; }
    private static float green(int rgb) { return ((rgb >> 8) & 0xFF) / 255.0f; }
    private static float blue(int rgb) { return (rgb & 0xFF) / 255.0f; }
}
