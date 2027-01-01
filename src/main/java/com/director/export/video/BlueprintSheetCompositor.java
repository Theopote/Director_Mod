package com.director.export.video;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import net.minecraft.client.texture.NativeImage;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;

/**
 * 使用 Java2D 将建筑图纸图框、比例尺、指北针与标题栏抗锯齿合成到导出 {@link NativeImage}。
 *
 * <p>仅在静帧 PNG 图纸导出阶段执行，零侵入 Minecraft 3D 渲染管线，
 * 内置浅色图纸（{@link BlueprintOverlayConfig.Theme#LIGHT_DRAFT}）与深色蓝图（{@link BlueprintOverlayConfig.Theme#DARK_BLUEPRINT}）两套主题。</p>
 */
public final class BlueprintSheetCompositor {

    private BlueprintSheetCompositor() {}

    /** 将图纸叠加层绘制到独立的透明 {@link BufferedImage}（支持无头单元测试验证）。 */
    public static BufferedImage renderOverlayLayer(BlueprintOverlayLayout.Layout layout) {
        BufferedImage overlay = new BufferedImage(
                layout.canvasWidth(), layout.canvasHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = overlay.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            boolean dark = layout.theme() == BlueprintOverlayConfig.Theme.DARK_BLUEPRINT;
            Color primaryLine = dark ? new Color(220, 240, 255, 235) : new Color(32, 36, 42, 235);
            Color secondaryLine = dark ? new Color(120, 185, 235, 190) : new Color(75, 82, 92, 190);
            Color panelFill = dark ? new Color(14, 34, 62, 210) : new Color(248, 249, 250, 220);
            Color altFill = dark ? new Color(40, 105, 165, 220) : new Color(230, 234, 240, 230);
            Color accent = dark ? new Color(90, 215, 255, 245) : new Color(195, 55, 45, 240);

            float outerStroke = Math.max(2.0f, layout.canvasHeight() / 540.0f);
            float innerStroke = Math.max(1.0f, outerStroke * 0.55f);

            // 1. 双线图框
            if (layout.showBorder()) {
                var o = layout.outerBorder();
                var in = layout.innerBorder();
                g.setColor(primaryLine);
                g.setStroke(new BasicStroke(outerStroke));
                g.drawRect(o.x(), o.y(), o.width(), o.height());
                g.setColor(secondaryLine);
                g.setStroke(new BasicStroke(innerStroke));
                g.drawRect(in.x(), in.y(), in.width(), in.height());
            }

            // 2. 比例尺（4 段黑白/蓝白交替刻度条）
            if (layout.showScaleBar()) {
                var sb = layout.scaleBarRect();
                int pad = Math.max(8, sb.height());
                g.setColor(panelFill);
                g.fillRect(sb.x() - pad, sb.y() - pad * 2, sb.width() + pad * 2, sb.height() + pad * 3);
                g.setColor(secondaryLine);
                g.setStroke(new BasicStroke(innerStroke));
                g.drawRect(sb.x() - pad, sb.y() - pad * 2, sb.width() + pad * 2, sb.height() + pad * 3);

                int segments = 4;
                int segW = Math.max(1, sb.width() / segments);
                for (int i = 0; i < segments; i++) {
                    int sx = sb.x() + i * segW;
                    int sw = (i == segments - 1) ? (sb.right() - sx) : segW;
                    g.setColor((i % 2 == 0) ? primaryLine : altFill);
                    g.fillRect(sx, sb.y(), sw, sb.height());
                }
                g.setColor(primaryLine);
                g.drawRect(sb.x(), sb.y(), sb.width(), sb.height());

                int fontSize = Math.max(11, Math.round(layout.canvasHeight() * 0.013f));
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, fontSize));
                java.awt.FontMetrics fm = g.getFontMetrics();
                g.drawString("0", sb.x(), sb.y() - 4);
                String midLabel = formatScaleMidpointLabel(layout.scaleBlocks());
                if (layout.scaleBlocks() >= 2 && sb.width() >= fm.stringWidth(midLabel) * 2 + 12) {
                    g.drawString(midLabel, sb.x() + (sb.width() - fm.stringWidth(midLabel)) / 2, sb.y() - 4);
                }
                String endLabel = layout.scaleBlocks() + " blk";
                g.drawString(endLabel, sb.right() - fm.stringWidth(endLabel), sb.y() - 4);
            }

            // 3. 指北针（随相机 Yaw 旋转）
            if (layout.showNorthArrow()) {
                int cx = layout.northCenterX();
                int cy = layout.northCenterY();
                int r = layout.northRadius();
                g.setColor(panelFill);
                g.fillOval(cx - r, cy - r, r * 2, r * 2);
                g.setColor(primaryLine);
                g.setStroke(new BasicStroke(innerStroke));
                g.drawOval(cx - r, cy - r, r * 2, r * 2);

                AffineTransform old = g.getTransform();
                g.rotate(Math.toRadians(layout.northAngleDegrees()), cx, cy);
                int tipY = cy - (int) (r * 0.72f);
                int baseY = cy + (int) (r * 0.55f);
                int halfW = Math.max(4, (int) (r * 0.24f));
                Polygon northNeedle = new Polygon(
                        new int[]{ cx, cx - halfW, cx, cx + halfW },
                        new int[]{ tipY, cy, cy - (int) (r * 0.12f), cy },
                        4
                );
                g.setColor(accent);
                g.fillPolygon(northNeedle);
                Polygon southNeedle = new Polygon(
                        new int[]{ cx, cx - halfW, cx, cx + halfW },
                        new int[]{ baseY, cy, cy + (int) (r * 0.12f), cy },
                        4
                );
                g.setColor(secondaryLine);
                g.fillPolygon(southNeedle);
                g.setTransform(old);

                int nFont = Math.max(10, Math.round(r * 0.55f));
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, nFont));
                g.setColor(primaryLine);
                int nW = g.getFontMetrics().stringWidth("N");
                g.drawString("N", cx - nW / 2, cy - r - 4);
            }

            // 4. 右下角标题栏
            if (layout.showTitleBlock()) {
                var tb = layout.titleBlockRect();
                g.setColor(panelFill);
                g.fillRect(tb.x(), tb.y(), tb.width(), tb.height());
                g.setColor(primaryLine);
                g.setStroke(new BasicStroke(outerStroke * 0.8f));
                g.drawRect(tb.x(), tb.y(), tb.width(), tb.height());

                int padX = Math.max(10, tb.width() / 22);
                int maxTextW = Math.max(16, tb.width() - padX * 2);
                int titleFont = Math.max(13, Math.round(tb.height() * 0.28f));
                int subFont = Math.max(10, Math.round(tb.height() * 0.20f));

                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, titleFont));
                g.setColor(primaryLine);
                g.drawString(ellipsize(g, layout.titleText(), maxTextW), tb.x() + padX, tb.y() + titleFont + 6);

                int divY = tb.y() + titleFont + 12;
                g.setColor(secondaryLine);
                g.setStroke(new BasicStroke(innerStroke));
                g.drawLine(tb.x() + padX, divY, tb.right() - padX, divY);

                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, subFont));
                g.setColor(secondaryLine);
                g.drawString(ellipsize(g, layout.subtitleText(), maxTextW), tb.x() + padX, divY + subFont + 4);
                if (layout.scaleCaption() != null && !layout.scaleCaption().isBlank()) {
                    g.drawString(ellipsize(g, layout.scaleCaption(), maxTextW), tb.x() + padX, tb.bottom() - 8);
                }
            }
        } finally {
            g.dispose();
        }
        return overlay;
    }

    /** 将图纸叠加层按 Alpha 混合合成到导出 {@link NativeImage} 中（原地修改）。 */
    public static void composeInPlace(NativeImage target, BlueprintOverlayLayout.Layout layout) {
        if (target == null || layout == null) return;
        if (target.getWidth() != layout.canvasWidth() || target.getHeight() != layout.canvasHeight()) {
            return;
        }
        BufferedImage overlay = renderOverlayLayer(layout);
        int w = target.getWidth();
        int h = target.getHeight();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int srcArgb = overlay.getRGB(x, y);
                int srcA = (srcArgb >>> 24) & 0xFF;
                if (srcA == 0) continue;
                int dstArgb = target.getColorArgb(x, y);
                int blended = alphaBlendArgb(dstArgb, srcArgb);
                target.setColorArgb(x, y, blended);
            }
        }
    }

    static String formatScaleMidpointLabel(int scaleBlocks) {
        if (scaleBlocks <= 0) return "";
        if ((scaleBlocks & 1) == 0) {
            return (scaleBlocks / 2) + " blk";
        }
        return String.format(java.util.Locale.ROOT, "%.1f blk", scaleBlocks / 2.0);
    }

    static String ellipsize(Graphics2D g, String text, int maxWidthPx) {
        if (text == null || text.isEmpty() || maxWidthPx <= 0) return "";
        java.awt.FontMetrics fm = g.getFontMetrics();
        if (fm.stringWidth(text) <= maxWidthPx) return text;
        String ellipsis = "...";
        int ellipsisW = fm.stringWidth(ellipsis);
        if (ellipsisW >= maxWidthPx) return ellipsis;
        int end = text.length();
        while (end > 0 && fm.stringWidth(text.substring(0, end)) + ellipsisW > maxWidthPx) {
            end--;
        }
        return end > 0 ? text.substring(0, end) + ellipsis : ellipsis;
    }

    static int alphaBlendArgb(int dstArgb, int srcArgb) {
        int sa = (srcArgb >>> 24) & 0xFF;
        if (sa == 0) return dstArgb;
        if (sa == 255) return srcArgb;
        int sr = (srcArgb >>> 16) & 0xFF;
        int sg = (srcArgb >>> 8) & 0xFF;
        int sb = srcArgb & 0xFF;

        int da = (dstArgb >>> 24) & 0xFF;
        int dr = (dstArgb >>> 16) & 0xFF;
        int dg = (dstArgb >>> 8) & 0xFF;
        int db = dstArgb & 0xFF;

        int invSa = 255 - sa;
        int outA = sa + (da * invSa + 127) / 255;
        int outR = (sr * sa + dr * invSa + 127) / 255;
        int outG = (sg * sa + dg * invSa + 127) / 255;
        int outB = (sb * sa + db * invSa + 127) / 255;
        return (outA << 24) | (outR << 16) | (outG << 8) | outB;
    }
}
