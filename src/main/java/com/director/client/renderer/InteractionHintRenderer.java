package com.director.client.renderer;

import com.director.client.gizmo.util.GizmoVisualScale;
import com.director.client.input.DirectorInputSystem;
import com.director.client.settings.RenderSettings;
import com.director.core.DirectorServices;
import com.director.core.selection.SelectionManager;
import com.director.core.selection.tools.FaceHandleManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.Window;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

/**
 * Renders transient interaction hints such as face resize handles, hover face highlights,
 * drag arrows, and Blender-style drag offset readouts.
 */
public final class InteractionHintRenderer {

    private InteractionHintRenderer() {}

    // 全局设置中心（新系统优先读取）
    private static final RenderSettings settings = RenderSettings.get();

    /** 悬停双向箭头基础长度（世界单位，再乘距离系数）。 */
    private static final double ARROW_LENGTH_BASE = 0.85;
    /** 悬停双向箭头箭头头尺寸。 */
    private static final double ARROW_HEAD_BASE = 0.24;
    /** 拖拽方向箭头头尺寸。 */
    private static final double DRAG_ARROW_HEAD = 0.28;
    /** 被遮挡 Pass 的透明度倍率（Blender 风格透视提示）。 */
    private static final float OCCLUDED_ALPHA_SCALE = 0.35f;
    /** 悬停/拖拽面片沿法线微移量，防止与方块面 Z-fighting。 */
    private static final double FACE_HIGHLIGHT_OFFSET = 0.004;

    public static void render(MatrixStack matrices,
                              VertexConsumerProvider consumers,
                              Vec3d camPos,
                              SelectionManager manager,
                              float tickDelta) {
        if (manager == null || consumers == null || matrices == null || camPos == null) {
            return;
        }
        // 该渲染器绘制的是“包围盒交互手柄/箭头”，应受“显示包围盒”开关控制
        if (!settings.selection_showBoundingBox) {
            // 如果用户关闭包围盒显示，确保面缩放预览状态也被取消，避免“关闭不了”的错觉
            if (manager.isFaceResizeActive()) {
                manager.cancelFaceResize();
            }
            return;
        }

        // ✅ 直接从全局设置读取（实时生效）
        if (!settings.tool_showOutline) {
            return;
        }

        Box selectionBox = manager.getCurrentBounds();
        if (selectionBox == null) {
            return;
        }

        FaceHandleManager faceHandleManager = manager.getFaceHandleManager();
        Integer hoveredFace = faceHandleManager.getHoveredFaceIndex();
        Integer draggingFace = faceHandleManager.isDragging() ? faceHandleManager.getDraggingFaceIndex() : null;
        Box previewBox = manager.isFaceResizeActive() ? manager.getResizePreviewBounds() : null;
        Box baseBounds = manager.isFaceResizeActive() && manager.getResizeBaseBounds() != null
            ? manager.getResizeBaseBounds()
            : selectionBox;

        Box handleBox = (draggingFace != null && previewBox != null)
            ? previewBox
            : selectionBox;

        Matrix4f matrix = matrices.peek().getPositionMatrix();

        // Pass 1：可见部分（LEQUAL 深度测试，全透明度）
        renderPass(
            consumers,
            matrix,
            camPos,
            baseBounds,
            handleBox,
            previewBox,
            hoveredFace,
            draggingFace,
            RenderLayers.getGizmoFillVisible(),
            RenderLayers.getGizmoLinesVisible(),
            1.0f
        );

        // Pass 2：被方块遮挡部分（GREATER 深度测试，约 35% 透明度，避免与前方部分叠加变亮）
        renderPass(
            consumers,
            matrix,
            camPos,
            baseBounds,
            handleBox,
            previewBox,
            hoveredFace,
            draggingFace,
            RenderLayers.getGizmoFillOccluded(),
            RenderLayers.getGizmoLinesOccluded(),
            OCCLUDED_ALPHA_SCALE
        );
    }

    /**
     * 在 2D HUD 空间绘制面手柄拖拽时的实时偏移数值（如 "+3"、"-2"），紧贴当前拖拽手柄旁。
     */
    public static void renderDragReadoutHud(DrawContext context) {
        if (context == null || !settings.selection_showBoundingBox || !settings.tool_showOutline) {
            return;
        }

        SelectionManager manager = DirectorServices.get().selection();
        if (manager == null || !manager.isFaceResizeActive()) {
            return;
        }

        FaceHandleManager faceHandleManager = manager.getFaceHandleManager();
        if (faceHandleManager == null || !faceHandleManager.isDragging()) {
            return;
        }

        Integer draggingFace = faceHandleManager.getDraggingFaceIndex();
        Box baseBounds = manager.getResizeBaseBounds();
        Box previewBox = manager.getResizePreviewBounds();
        if (draggingFace == null || baseBounds == null || previewBox == null) {
            return;
        }

        Vec3d handleCenter = OverlayRenderHelper.faceCenter(previewBox, draggingFace);
        DirectorInputSystem.FramebufferPoint projected = DirectorInputSystem.projectWorldToFramebuffer(handleCenter);
        if (projected == null) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.getWindow() == null || client.textRenderer == null) {
            return;
        }

        Window window = client.getWindow();
        int fbW = Math.max(1, window.getFramebufferWidth());
        int fbH = Math.max(1, window.getFramebufferHeight());
        int screenW = Math.max(1, window.getScaledWidth());
        int screenH = Math.max(1, window.getScaledHeight());

        int guiX = (int) Math.round(projected.x() * screenW / (double) fbW);
        int guiY = (int) Math.round(projected.y() * screenH / (double) fbH);

        long delta = computeSignedFaceDelta(baseBounds, previewBox, draggingFace);
        String label = formatSignedDelta(delta);

        TextRenderer font = client.textRenderer;
        int textW = font.getWidth(label);
        int textH = font.fontHeight;
        int accentW = 3;
        int padX = 5;
        int padY = 3;
        int pillW = accentW + padX + textW + padX;
        int pillH = textH + padY * 2;

        // 默认显示在手柄右上方，避免遮挡手柄中心，并限制在屏幕范围内
        int x = Math.clamp(guiX + 14, 4, Math.max(4, screenW - pillW - 4));
        int y = Math.clamp(guiY - pillH - 6, 4, Math.max(4, screenH - pillH - 4));

        int accentColor = toArgb(axisBaseColor(draggingFace), 1.0f);
        int bgColor = 0xD814171D;
        int borderColor = 0xAA3A4252;

        context.fill(x - 1, y - 1, x + pillW + 1, y + pillH + 1, borderColor);
        context.fill(x, y, x + pillW, y + pillH, bgColor);
        context.fill(x, y, x + accentW, y + pillH, accentColor);
        context.drawTextWithShadow(font, label, x + accentW + padX, y + padY, 0xFFF5F7FA);
    }

    private static void renderPass(VertexConsumerProvider consumers,
                                   Matrix4f matrix,
                                   Vec3d camPos,
                                   Box baseBounds,
                                   Box handleBox,
                                   Box previewBox,
                                   Integer hoveredFace,
                                   Integer draggingFace,
                                   RenderLayer fillLayer,
                                   RenderLayer lineLayer,
                                   float alphaScale) {
        Integer activeFace = draggingFace != null ? draggingFace : hoveredFace;

        // 1. 填充层：悬停/拖拽面片高亮 + 6 个面中心实心手柄
        VertexConsumer fillBuffer = consumers.getBuffer(fillLayer);
        if (activeFace != null) {
            float[] base = axisBaseColor(activeFace);
            float faceAlpha = (draggingFace != null ? 0.22f : 0.14f) * alphaScale;
            float[] faceColor = new float[]{base[0], base[1], base[2], faceAlpha};
            OverlayRenderHelper.drawFaceHighlightQuad(
                fillBuffer, matrix, handleBox, activeFace, camPos, faceColor, FACE_HIGHLIGHT_OFFSET
            );
        }

        for (int faceIndex = 0; faceIndex < 6; faceIndex++) {
            Vec3d center = OverlayRenderHelper.faceCenter(handleBox, faceIndex);
            Vec3d rel = center.subtract(camPos);
            double scale = GizmoVisualScale.distanceMultiplier(center, camPos);

            float[] base = axisBaseColor(faceIndex);
            boolean hovered = hoveredFace != null && hoveredFace == faceIndex;
            boolean dragging = draggingFace != null && draggingFace == faceIndex;
            boolean active = hovered || dragging;

            float[] fillColor;
            if (dragging) {
                fillColor = new float[]{1.0f, 0.95f, 0.35f, 0.85f * alphaScale};
            } else if (hovered) {
                float[] hot = brighten(base);
                fillColor = new float[]{hot[0], hot[1], hot[2], 0.80f * alphaScale};
            } else {
                fillColor = new float[]{base[0], base[1], base[2], 0.65f * alphaScale};
            }

            OverlayRenderHelper.drawSolidHandlePositionColor(fillBuffer, matrix, rel, fillColor, active, scale);
        }

        // 2. 线框层：高亮面边框 + 手柄黑色对比描边 + 亮色轴线框 + 方向箭头
        VertexConsumer lineBuffer = consumers.getBuffer(lineLayer);
        if (activeFace != null) {
            float[] borderRgb = draggingFace != null
                ? new float[]{1.0f, 0.95f, 0.45f}
                : brighten(axisBaseColor(activeFace));
            float[] borderColor = new float[]{
                borderRgb[0], borderRgb[1], borderRgb[2],
                (draggingFace != null ? 0.85f : 0.65f) * alphaScale
            };
            OverlayRenderHelper.drawFaceBorder(
                lineBuffer, matrix, handleBox, activeFace, camPos, borderColor, FACE_HIGHLIGHT_OFFSET
            );
        }

        float[] handleHalo = new float[]{0.02f, 0.02f, 0.05f, 0.85f * alphaScale};
        for (int faceIndex = 0; faceIndex < 6; faceIndex++) {
            Vec3d center = OverlayRenderHelper.faceCenter(handleBox, faceIndex);
            Vec3d rel = center.subtract(camPos);
            double scale = GizmoVisualScale.distanceMultiplier(center, camPos);

            float[] base = axisBaseColor(faceIndex);
            boolean hovered = hoveredFace != null && hoveredFace == faceIndex;
            boolean dragging = draggingFace != null && draggingFace == faceIndex;
            boolean active = hovered || dragging;

            float[] outlineColor;
            if (dragging) {
                outlineColor = new float[]{1.0f, 1.0f, 0.65f, 1.0f * alphaScale};
            } else if (hovered) {
                float[] hot = brighten(base);
                outlineColor = new float[]{hot[0], hot[1], hot[2], 1.0f * alphaScale};
            } else {
                outlineColor = new float[]{base[0], base[1], base[2], 0.95f * alphaScale};
            }

            // 外圈深色细描边，亮/暗背景下都能看清
            OverlayRenderHelper.drawHandleHalo(lineBuffer, matrix, rel, handleHalo, active, scale);
            OverlayRenderHelper.drawHandle(lineBuffer, matrix, rel, outlineColor, active, scale);
        }

        if (draggingFace != null && previewBox != null) {
            drawDragArrow(lineBuffer, matrix, camPos, baseBounds, previewBox, draggingFace, alphaScale);
        } else if (hoveredFace != null) {
            drawBidirectionalArrow(lineBuffer, matrix, camPos, baseBounds, hoveredFace, alphaScale);
        }
    }

    private static void drawDragArrow(VertexConsumer consumer,
                                      Matrix4f matrix,
                                      Vec3d camPos,
                                      Box baseBox,
                                      Box previewBox,
                                      int faceIndex,
                                      float alphaScale) {
        Vec3d start = OverlayRenderHelper.faceCenter(baseBox, faceIndex);
        Vec3d end = OverlayRenderHelper.faceCenter(previewBox, faceIndex);
        Vec3d delta = end.subtract(start);
        if (delta.lengthSquared() < 1e-6) {
            return;
        }

        double scale = GizmoVisualScale.distanceMultiplier(end, camPos);
        float[] color = scaleAlpha(axisArrowColor(faceIndex), alphaScale);
        Vec3d startRel = start.subtract(camPos);
        Vec3d endRel = end.subtract(camPos);
        // 深色描边线，提高对比度
        line(consumer, matrix, startRel, endRel, new float[]{0.02f, 0.02f, 0.05f, 0.85f * alphaScale});
        line(consumer, matrix, startRel, endRel, color);

        Vec3d dir = delta.normalize();
        drawArrowHead(consumer, matrix, endRel, dir, DRAG_ARROW_HEAD * scale, color, alphaScale);
    }

    private static void drawBidirectionalArrow(VertexConsumer consumer,
                                               Matrix4f matrix,
                                               Vec3d camPos,
                                               Box box,
                                               int faceIndex,
                                               float alphaScale) {
        Vec3d faceCenter = OverlayRenderHelper.faceCenter(box, faceIndex);
        Vec3d normal = OverlayRenderHelper.faceNormal(faceIndex).normalize();

        double distanceMultiplier = GizmoVisualScale.distanceMultiplier(faceCenter, camPos);
        double arrowLength = ARROW_LENGTH_BASE * distanceMultiplier;
        double arrowHeadSize = ARROW_HEAD_BASE * distanceMultiplier;

        float[] color = scaleAlpha(axisArrowColor(faceIndex), alphaScale);
        float[] halo = {0.02f, 0.02f, 0.05f, 0.9f * alphaScale};

        Vec3d arrow1Start = faceCenter.subtract(normal.multiply(arrowLength));
        Vec3d arrow2End = faceCenter.add(normal.multiply(arrowLength));

        Vec3d arrow1StartRel = arrow1Start.subtract(camPos);
        Vec3d arrow1EndRel = faceCenter.subtract(camPos);
        Vec3d arrow2EndRel = arrow2End.subtract(camPos);

        // 先画深色粗感描边，再画轴色主体
        line(consumer, matrix, arrow1StartRel, arrow1EndRel, halo);
        line(consumer, matrix, arrow1EndRel, arrow2EndRel, halo);
        line(consumer, matrix, arrow1StartRel, arrow1EndRel, color);
        line(consumer, matrix, arrow1EndRel, arrow2EndRel, color);

        drawArrowHead(consumer, matrix, arrow1StartRel, normal.multiply(-1), arrowHeadSize, color, alphaScale);
        drawArrowHead(consumer, matrix, arrow2EndRel, normal, arrowHeadSize, color, alphaScale);
    }

    /**
     * X=红 / Y=绿 / Z=蓝；正方向（0/2/4）略亮，负方向（1/3/5）略暗，便于区分正负轴。
     */
    static float[] axisBaseColor(int faceIndex) {
        return switch (faceIndex) {
            case 0 -> new float[]{1.0f, 0.28f, 0.28f};  // +X 亮红
            case 1 -> new float[]{0.76f, 0.16f, 0.18f}; // -X 深红
            case 2 -> new float[]{0.28f, 1.0f, 0.36f};  // +Y 亮绿
            case 3 -> new float[]{0.16f, 0.74f, 0.24f}; // -Y 深绿
            case 4 -> new float[]{0.34f, 0.62f, 1.0f};  // +Z 亮蓝
            case 5 -> new float[]{0.20f, 0.42f, 0.78f}; // -Z 深蓝
            default -> new float[]{0.95f, 0.95f, 0.95f};
        };
    }

    /**
     * 计算拖拽面的有符号方块偏移量（沿面法线向外扩张为正，向内收缩为负）。
     */
    static long computeSignedFaceDelta(Box baseBox, Box previewBox, int faceIndex) {
        if (baseBox == null || previewBox == null) {
            return 0L;
        }
        double delta = switch (faceIndex) {
            case 0 -> previewBox.maxX - baseBox.maxX; // +X
            case 1 -> baseBox.minX - previewBox.minX; // -X
            case 2 -> previewBox.maxY - baseBox.maxY; // +Y
            case 3 -> baseBox.minY - previewBox.minY; // -Y
            case 4 -> previewBox.maxZ - baseBox.maxZ; // +Z
            case 5 -> baseBox.minZ - previewBox.minZ; // -Z
            default -> 0.0;
        };
        return Math.round(delta);
    }

    static String formatSignedDelta(long delta) {
        if (delta > 0) {
            return "+" + delta;
        }
        return Long.toString(delta);
    }

    private static float[] axisArrowColor(int faceIndex) {
        float[] base = brighten(axisBaseColor(faceIndex));
        return new float[]{base[0], base[1], base[2], 1.0f};
    }

    private static float[] brighten(float[] base) {
        return new float[]{
            clamp(base[0] + 0.24f),
            clamp(base[1] + 0.24f),
            clamp(base[2] + 0.24f),
            1.0f
        };
    }

    private static float[] scaleAlpha(float[] rgba, float alphaScale) {
        return new float[]{rgba[0], rgba[1], rgba[2], clamp(rgba[3] * alphaScale)};
    }

    private static int toArgb(float[] rgb, float alpha) {
        int a = Math.round(clamp(alpha) * 255.0f);
        int r = Math.round(clamp(rgb[0]) * 255.0f);
        int g = Math.round(clamp(rgb[1]) * 255.0f);
        int b = Math.round(clamp(rgb[2]) * 255.0f);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static float clamp(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    private static void line(VertexConsumer consumer, Matrix4f matrix, Vec3d start, Vec3d end, float[] color) {
        consumer.vertex(matrix, (float) start.x, (float) start.y, (float) start.z)
            .color(color[0], color[1], color[2], color[3])
            .normal(0, 1, 0);
        consumer.vertex(matrix, (float) end.x, (float) end.y, (float) end.z)
            .color(color[0], color[1], color[2], color[3])
            .normal(0, 1, 0);
    }

    private static void drawArrowHead(VertexConsumer consumer,
                                      Matrix4f matrix,
                                      Vec3d tip,
                                      Vec3d dir,
                                      double size,
                                      float[] color,
                                      float alphaScale) {
        Vec3d base = tip.subtract(dir.multiply(size));

        Vec3d perp1;
        Vec3d perp2;
        if (Math.abs(dir.y) < 0.9) {
            Vec3d up = new Vec3d(0, 1, 0);
            perp1 = dir.crossProduct(up).normalize().multiply(size * 0.55);
            perp2 = dir.crossProduct(perp1).normalize().multiply(size * 0.55);
        } else {
            Vec3d right = new Vec3d(1, 0, 0);
            perp1 = dir.crossProduct(right).normalize().multiply(size * 0.55);
            perp2 = dir.crossProduct(perp1).normalize().multiply(size * 0.55);
        }

        Vec3d p1 = base.add(perp1);
        Vec3d p2 = base.add(perp2);
        Vec3d p3 = base.subtract(perp1).subtract(perp2);

        float[] halo = {0.02f, 0.02f, 0.05f, 0.85f * alphaScale};
        line(consumer, matrix, tip, p1, halo);
        line(consumer, matrix, tip, p2, halo);
        line(consumer, matrix, tip, p3, halo);

        line(consumer, matrix, tip, p1, color);
        line(consumer, matrix, tip, p2, color);
        line(consumer, matrix, tip, p3, color);
        line(consumer, matrix, p1, p2, color);
        line(consumer, matrix, p2, p3, color);
        line(consumer, matrix, p3, p1, color);
    }
}
