package com.director.client.renderer;

import com.director.ui.camera.path.CameraPathEditController;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.model.camera.ViewportMath;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.timeline.render.TimelineColors;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;

/**
 * Screen-space overlays that must stay on the Minecraft game window.
 */
public final class CameraHudOverlayRenderer {

    /**
     * Phase 2.9-C.3: 编辑器级构图辅助偏好（默认关闭；切换不产生工程 Dirty，绝不进入视频导出）。
     */
    public enum CompositionGuideMode {
        OFF,
        RULE_OF_THIRDS,
        CENTER_LINES,
        SAFE_FRAME
    }

    /** 纯数学构图辅助布局结果（便于跨画幅/缩放/窗口变化单元测试）。 */
    public record GuideLayout(
            ViewportMath.ViewportRects viewport,
            float thirdX1, float thirdX2, float thirdY1, float thirdY2,
            float centerX, float centerY,
            float actionX, float actionY, float actionW, float actionH,
            float titleX, float titleY, float titleW, float titleH
    ) {}

    private static volatile CompositionGuideMode compositionGuideMode = CompositionGuideMode.OFF;

    private CameraHudOverlayRenderer() {
    }

    public static CompositionGuideMode getCompositionGuideMode() {
        return compositionGuideMode != null ? compositionGuideMode : CompositionGuideMode.OFF;
    }

    public static void setCompositionGuideMode(CompositionGuideMode mode) {
        compositionGuideMode = mode != null ? mode : CompositionGuideMode.OFF;
    }

    public static CompositionGuideMode cycleCompositionGuideMode() {
        CompositionGuideMode[] values = CompositionGuideMode.values();
        CompositionGuideMode next = values[(getCompositionGuideMode().ordinal() + 1) % values.length];
        compositionGuideMode = next;
        return next;
    }

    /**
     * 基于实际输出画幅计算构图辅助线的精确屏幕坐标（兼容 16:9 / 9:16 / 21:9 / 1:1 及任意窗口尺寸/缩放）。
     */
    public static GuideLayout computeGuideLayout(float screenW, float screenH,
                                                 float targetAspect,
                                                 CameraViewportProfile.PreviewScalePolicy scalePolicy,
                                                 float actionSafe, float titleSafe) {
        float safeW = Float.isFinite(screenW) ? Math.max(1f, screenW) : 1f;
        float safeH = Float.isFinite(screenH) ? Math.max(1f, screenH) : 1f;
        float safeAspect = (Float.isFinite(targetAspect) && targetAspect > 1e-4f) ? targetAspect : (16f / 9f);
        float safeAction = Float.isFinite(actionSafe) ? Math.clamp(actionSafe, 0.1f, 1.0f) : 0.90f;
        float safeTitle = Float.isFinite(titleSafe) ? Math.clamp(titleSafe, 0.1f, 1.0f) : 0.80f;

        ViewportMath.ViewportRects viewport = (scalePolicy == CameraViewportProfile.PreviewScalePolicy.FILL)
                ? ViewportMath.computeFill(0, 0, safeW, safeH, safeAspect)
                : ViewportMath.computeFit(0, 0, safeW, safeH, safeAspect);

        float thirdX1 = viewport.innerX + viewport.innerW / 3.0f;
        float thirdX2 = viewport.innerX + viewport.innerW * 2.0f / 3.0f;
        float thirdY1 = viewport.innerY + viewport.innerH / 3.0f;
        float thirdY2 = viewport.innerY + viewport.innerH * 2.0f / 3.0f;
        float centerX = viewport.innerX + viewport.innerW * 0.5f;
        float centerY = viewport.innerY + viewport.innerH * 0.5f;

        float actionW = viewport.innerW * safeAction;
        float actionH = viewport.innerH * safeAction;
        float actionX = viewport.innerX + (viewport.innerW - actionW) * 0.5f;
        float actionY = viewport.innerY + (viewport.innerH - actionH) * 0.5f;

        float titleW = viewport.innerW * safeTitle;
        float titleH = viewport.innerH * safeTitle;
        float titleX = viewport.innerX + (viewport.innerW - titleW) * 0.5f;
        float titleY = viewport.innerY + (viewport.innerH - titleH) * 0.5f;

        return new GuideLayout(viewport, thirdX1, thirdX2, thirdY1, thirdY2,
                centerX, centerY, actionX, actionY, actionW, actionH, titleX, titleY, titleW, titleH);
    }

    public static void render(DrawContext context) {
        if (context == null || com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.getWindow() == null) {
            return;
        }

        int screenW = Math.max(1, client.getWindow().getScaledWidth());
        int screenH = Math.max(1, client.getWindow().getScaledHeight());

        renderCameraViewportOverlay(context, screenW, screenH);
        renderBlueprintPreviewOverlay(context, client, screenW, screenH);
        if (!TimelineCameraController.getInstance().isProgramPreviewMode()) {
            CameraPathEditController.getInstance().renderHudOverlay(context);
            InteractionHintRenderer.renderDragReadoutHud(context);
        }
    }

    /**
     * 编辑期建筑图纸图框轻量实时预览（仅在非导出状态下、当前激活正交片段且开启图纸叠加时绘制）。
     */
    private static void renderBlueprintPreviewOverlay(DrawContext context, MinecraftClient client, int screenW, int screenH) {
        if (!com.director.client.camera.CameraRenderOverride.get().isTimelineOwner()) {
            return;
        }
        TimelineTrack activeCameraTrack = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (activeCameraTrack == null) {
            return;
        }
        com.director.timeline.model.TimelineModel model =
                com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) {
            return;
        }
        float t = model.getCurrentTime();
        com.director.timeline.model.camera.path.OrthoPathClip activeOrtho = null;
        for (com.director.timeline.model.camera.path.CameraPathClip clip : activeCameraTrack.getCameraPathClips()) {
            if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho
                    && ortho.isEnabled()
                    && t >= ortho.getStartTime() && t <= ortho.getEndTime()) {
                activeOrtho = ortho;
                break;
            }
        }
        if (activeOrtho == null || !activeOrtho.getBlueprintConfig().isEnabled()) {
            return;
        }

        int vpX = 0;
        int vpY = 0;
        int vpW = screenW;
        int vpH = screenH;
        CameraViewportProfile profile = activeCameraTrack.getCameraViewportProfile();
        if (profile != null) {
            float targetAspect = profile.getAspectRatio();
            ViewportMath.ViewportRects viewport = profile.getPreviewScalePolicy() == CameraViewportProfile.PreviewScalePolicy.FIT
                    ? ViewportMath.computeFit(0, 0, screenW, screenH, targetAspect)
                    : ViewportMath.computeFill(0, 0, screenW, screenH, targetAspect);
            vpX = Math.max(0, Math.round(viewport.innerX));
            vpY = Math.max(0, Math.round(viewport.innerY));
            vpW = Math.max(64, Math.min(screenW - vpX, Math.round(viewport.innerW)));
            vpH = Math.max(64, Math.min(screenH - vpY, Math.round(viewport.innerH)));
        }

        com.director.timeline.model.camera.path.OrthoPathClip.SampledState state = activeOrtho.sampleState(t);
        com.director.client.camera.BlueprintOverlayLayout.Layout layout =
                com.director.client.camera.BlueprintOverlayLayout.compute(
                        vpW, vpH, vpH,
                        state.orthoHalfHeight(),
                        state.yaw(),
                        state.pitch(),
                        activeOrtho.getProjectionMode(),
                        activeOrtho.getViewPreset(),
                        activeOrtho.getBlueprintConfig(),
                        activeOrtho.getName(),
                        com.director.i18n.DirectorI18n.translate(activeOrtho.getViewPreset().i18nKey())
                );

        boolean dark = layout.theme() == com.director.timeline.model.camera.path.BlueprintOverlayConfig.Theme.DARK_BLUEPRINT;
        int panelBg = dark ? TimelineColors.rgba(14, 38, 72, 185) : TimelineColors.rgba(248, 246, 240, 185);
        int lineColor = dark ? TimelineColors.rgba(210, 236, 255, 220) : TimelineColors.rgba(28, 32, 38, 220);
        int textColor = dark ? TimelineColors.rgba(235, 246, 255, 255) : TimelineColors.rgba(24, 28, 34, 255);
        int accentColor = dark ? TimelineColors.rgba(110, 200, 255, 255) : TimelineColors.rgba(180, 42, 42, 255);

        if (layout.showBorder()) {
            var o = layout.outerBorder();
            var in = layout.innerBorder();
            drawRectOutline(context, vpX + o.x(), vpY + o.y(), vpX + o.right(), vpY + o.bottom(), lineColor, 2);
            drawRectOutline(context, vpX + in.x(), vpY + in.y(), vpX + in.right(), vpY + in.bottom(), lineColor, 1);
        }

        if (layout.showScaleBar()) {
            var sb = layout.scaleBarRect();
            int sbx = vpX + sb.x();
            int sby = vpY + sb.y();
            int sbr = vpX + sb.right();
            int sbb = vpY + sb.bottom();
            int pad = 4;
            context.fill(sbx - pad, sby - 14, sbr + pad, sbb + pad, panelBg);
            drawRectOutline(context, sbx - pad, sby - 14, sbr + pad, sbb + pad, lineColor, 1);
            int segs = 4;
            int segW = Math.max(2, sb.width() / segs);
            for (int i = 0; i < segs; i++) {
                int sx = sbx + i * segW;
                int ex = (i == segs - 1) ? sbr : sx + segW;
                context.fill(sx, sby, ex, sbb, (i % 2 == 0) ? lineColor : panelBg);
            }
            drawRectOutline(context, sbx, sby, sbr, sbb, lineColor, 1);
            if (client.textRenderer != null) {
                context.drawText(client.textRenderer, layout.scaleBlocks() + " blk", sbx, sby - 11, textColor, false);
            }
        }

        if (layout.showNorthArrow()) {
            int cx = vpX + layout.northCenterX();
            int cy = vpY + layout.northCenterY();
            int r = Math.max(10, layout.northRadius());
            context.fill(cx - r, cy - r, cx + r, cy + r, panelBg);
            drawRectOutline(context, cx - r, cy - r, cx + r, cy + r, lineColor, 1);
            double rad = Math.toRadians(layout.northAngleDegrees());
            int tipX = cx + (int) Math.round(Math.sin(rad) * (r - 3));
            int tipY = cy - (int) Math.round(Math.cos(rad) * (r - 3));
            context.fill(tipX - 2, tipY - 2, tipX + 2, tipY + 2, accentColor);
            if (client.textRenderer != null) {
                context.drawText(client.textRenderer, "N", cx - 3, cy - 4, accentColor, false);
            }
        }

        if (layout.showTitleBlock()) {
            var tb = layout.titleBlockRect();
            int tbx = vpX + tb.x();
            int tby = vpY + tb.y();
            int tbr = vpX + tb.right();
            int tbb = vpY + tb.bottom();
            context.fill(tbx, tby, tbr, tbb, panelBg);
            drawRectOutline(context, tbx, tby, tbr, tbb, lineColor, 1);
            if (client.textRenderer != null) {
                int lineH = Math.max(10, (tb.height() - 8) / 3);
                int maxTextW = Math.max(16, tb.width() - 10);
                context.drawText(client.textRenderer,
                        trimWithEllipsis(client.textRenderer, layout.titleText(), maxTextW),
                        tbx + 5, tby + 4, textColor, false);
                context.drawText(client.textRenderer,
                        trimWithEllipsis(client.textRenderer, layout.subtitleText(), maxTextW),
                        tbx + 5, tby + 4 + lineH, lineColor, false);
                if (layout.scaleCaption() != null && !layout.scaleCaption().isBlank()) {
                    context.drawText(client.textRenderer,
                            trimWithEllipsis(client.textRenderer, layout.scaleCaption(), maxTextW),
                            tbx + 5, tby + 4 + lineH * 2, accentColor, false);
                }
            }
        }
    }

    private static String trimWithEllipsis(net.minecraft.client.font.TextRenderer renderer, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) return "";
        if (renderer.getWidth(text) <= maxWidth) return text;
        int ellipsisW = renderer.getWidth("...");
        if (ellipsisW >= maxWidth) return "...";
        return renderer.trimToWidth(text, maxWidth - ellipsisW) + "...";
    }

    private static void renderCameraViewportOverlay(DrawContext context, int screenW, int screenH) {
        TimelineTrack activeCameraTrack = TimelineCameraController.getInstance().getActiveCameraTrack();
        if (activeCameraTrack == null) {
            return;
        }

        CameraViewportProfile profile = activeCameraTrack.getCameraViewportProfile();
        if (profile == null) {
            return;
        }

        float targetAspect = profile.getAspectRatio();
        ViewportMath.ViewportRects viewport;
        if (profile.getPreviewScalePolicy() == CameraViewportProfile.PreviewScalePolicy.FIT) {
            viewport = ViewportMath.computeFit(0, 0, screenW, screenH, targetAspect);
        } else {
            viewport = ViewportMath.computeFill(0, 0, screenW, screenH, targetAspect);
        }

        if (profile.isShowLetterboxMask()) {
            drawLetterboxMask(context, viewport, profile.getLetterboxAlpha());
        }

        drawRectOutline(context,
                Math.round(viewport.innerX),
                Math.round(viewport.innerY),
                Math.round(viewport.innerX2()),
                Math.round(viewport.innerY2()),
            TimelineColors.rgba(255, 255, 255, 128),
            1);

        CompositionGuideMode editorGuide = getCompositionGuideMode();

        if (profile.isShowSafeAreas() || editorGuide == CompositionGuideMode.SAFE_FRAME) {
            drawSafeAreas(context, viewport, profile.getActionSafe(), profile.getTitleSafe());
        }

        if (profile.isShowRuleOfThirds() || editorGuide == CompositionGuideMode.RULE_OF_THIRDS) {
            drawRuleOfThirds(context, viewport);
        }

        if (editorGuide == CompositionGuideMode.CENTER_LINES) {
            drawCenterLines(context, viewport);
        } else if (profile.isShowCenterCross()) {
            drawCenterCross(context, viewport);
        }
    }

    private static void drawLetterboxMask(DrawContext context, ViewportMath.ViewportRects viewport, float alpha) {
        int color = TimelineColors.rgba(0, 0, 0, (int) (Math.max(0.0f, Math.min(1.0f, alpha)) * 255f));

        int outerX = Math.round(viewport.outerX);
        int outerY = Math.round(viewport.outerY);
        int outerX2 = Math.round(viewport.outerX + viewport.outerW);
        int outerY2 = Math.round(viewport.outerY + viewport.outerH);

        int innerX = Math.round(viewport.innerX);
        int innerY = Math.round(viewport.innerY);
        int innerX2 = Math.round(viewport.innerX2());
        int innerY2 = Math.round(viewport.innerY2());

        if (innerY > outerY) {
            context.fill(outerX, outerY, outerX2, innerY, color);
        }
        if (innerY2 < outerY2) {
            context.fill(outerX, innerY2, outerX2, outerY2, color);
        }
        if (innerX > outerX) {
            context.fill(outerX, innerY, innerX, innerY2, color);
        }
        if (innerX2 < outerX2) {
            context.fill(innerX2, innerY, outerX2, innerY2, color);
        }
    }

    private static void drawSafeAreas(DrawContext context, ViewportMath.ViewportRects viewport, float actionSafe, float titleSafe) {
        float actionW = viewport.innerW * actionSafe;
        float actionH = viewport.innerH * actionSafe;
        float actionX = viewport.innerX + (viewport.innerW - actionW) * 0.5f;
        float actionY = viewport.innerY + (viewport.innerH - actionH) * 0.5f;

        drawRectOutline(context,
                Math.round(actionX),
                Math.round(actionY),
                Math.round(actionX + actionW),
                Math.round(actionY + actionH),
                TimelineColors.rgba(0, 255, 0, 200),
                1);

        float titleW = viewport.innerW * titleSafe;
        float titleH = viewport.innerH * titleSafe;
        float titleX = viewport.innerX + (viewport.innerW - titleW) * 0.5f;
        float titleY = viewport.innerY + (viewport.innerH - titleH) * 0.5f;

        drawRectOutline(context,
                Math.round(titleX),
                Math.round(titleY),
                Math.round(titleX + titleW),
                Math.round(titleY + titleH),
                TimelineColors.rgba(255, 0, 0, 200),
                1);
    }

    private static void drawRuleOfThirds(DrawContext context, ViewportMath.ViewportRects viewport) {
        int color = TimelineColors.rgba(255, 255, 255, 136);

        int x1 = Math.round(viewport.innerX + viewport.innerW / 3.0f);
        int x2 = Math.round(viewport.innerX + viewport.innerW * 2.0f / 3.0f);
        int y1 = Math.round(viewport.innerY + viewport.innerH / 3.0f);
        int y2 = Math.round(viewport.innerY + viewport.innerH * 2.0f / 3.0f);

        int top = Math.round(viewport.innerY);
        int bottom = Math.round(viewport.innerY2());
        int left = Math.round(viewport.innerX);
        int right = Math.round(viewport.innerX2());

        drawVerticalLine(context, x1, top, bottom, color, 1);
        drawVerticalLine(context, x2, top, bottom, color, 1);
        drawHorizontalLine(context, left, right, y1, color, 1);
        drawHorizontalLine(context, left, right, y2, color, 1);
    }

    private static void drawCenterCross(DrawContext context, ViewportMath.ViewportRects viewport) {
        int color = TimelineColors.rgba(255, 255, 255, 170);

        int cx = Math.round(viewport.innerX + viewport.innerW * 0.5f);
        int cy = Math.round(viewport.innerY + viewport.innerH * 0.5f);

        int halfLen = Math.max(8, Math.round(Math.min(viewport.innerW, viewport.innerH) * 0.04f));
        drawHorizontalLine(context, cx - halfLen, cx + halfLen, cy, color, 1);
        drawVerticalLine(context, cx, cy - halfLen, cy + halfLen, color, 1);
    }

    private static void drawCenterLines(DrawContext context, ViewportMath.ViewportRects viewport) {
        int lineColor = TimelineColors.rgba(255, 255, 255, 118);
        int cx = Math.round(viewport.innerX + viewport.innerW * 0.5f);
        int cy = Math.round(viewport.innerY + viewport.innerH * 0.5f);
        int top = Math.round(viewport.innerY);
        int bottom = Math.round(viewport.innerY2());
        int left = Math.round(viewport.innerX);
        int right = Math.round(viewport.innerX2());
        drawVerticalLine(context, cx, top, bottom, lineColor, 1);
        drawHorizontalLine(context, left, right, cy, lineColor, 1);
        drawCenterCross(context, viewport);
    }

    private static void drawRectOutline(DrawContext context, int x1, int y1, int x2, int y2, int color, int thickness) {
        int t = Math.max(1, thickness);
        if (x2 <= x1 || y2 <= y1) {
            return;
        }
        context.fill(x1, y1, x2, y1 + t, color);
        context.fill(x1, y2 - t, x2, y2, color);
        context.fill(x1, y1 + t, x1 + t, y2 - t, color);
        context.fill(x2 - t, y1 + t, x2, y2 - t, color);
    }

    private static void drawHorizontalLine(DrawContext context, int x1, int x2, int y, int color, int thickness) {
        int t = Math.max(1, thickness);
        int left = Math.min(x1, x2);
        int right = Math.max(x1, x2);
        context.fill(left, y, right, y + t, color);
    }

    private static void drawVerticalLine(DrawContext context, int x, int y1, int y2, int color, int thickness) {
        int t = Math.max(1, thickness);
        int top = Math.min(y1, y2);
        int bottom = Math.max(y1, y2);
        context.fill(x, top, x + t, bottom, color);
    }
}
