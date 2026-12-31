package com.director.client.camera;

import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import com.director.timeline.model.camera.path.OrthoViewPreset;

/**
 * 建筑图纸叠加层纯数学布局计算器（供编辑期 ImGui 预览与离线 Java2D PNG 合成共享）。
 *
 * <p>严格按 Minecraft {@code 1 方块 = 1 m} 换算比例尺，无任何 OpenGL/ImGui 依赖，可直接进行无头单元测试。</p>
 */
public final class BlueprintOverlayLayout {

    private static final int[] STANDARD_SCALE_STEPS = { 1, 2, 5, 10, 20, 25, 50, 100, 200, 500 };

    public record Rect(int x, int y, int width, int height) {
        public int right() { return x + width; }
        public int bottom() { return y + height; }
    }

    public record Layout(
            int canvasWidth,
            int canvasHeight,
            BlueprintOverlayConfig.Theme theme,
            boolean showBorder,
            boolean showScaleBar,
            boolean showNorthArrow,
            boolean showTitleBlock,
            Rect outerBorder,
            Rect innerBorder,
            Rect scaleBarRect,
            int scaleBlocks,
            double pixelsPerBlock,
            int northCenterX,
            int northCenterY,
            int northRadius,
            float northAngleDegrees,
            Rect titleBlockRect,
            String titleText,
            String subtitleText,
            String scaleCaption
    ) {}

    private BlueprintOverlayLayout() {}

    /**
     * 按摄像机画幅比与清晰度短边像素（1080 / 1440 / 2160）计算偶数对齐的图纸导出宽高。
     * 横屏/正方形以短边为高度，竖屏（aspect < 1）以短边为宽度，且自动限制在 [16, 8192] 内。
     */
    public static int[] computeExportDimensions(float aspectRatio, int shortEdgePx) {
        float safeAspect = CameraProjectionMath.sanitizeAspect(aspectRatio);
        int base = Math.clamp(shortEdgePx, 64, 4320);
        int w;
        int h;
        if (safeAspect >= 1.0f) {
            h = base;
            w = Math.round(h * safeAspect);
        } else {
            w = base;
            h = Math.round(w / safeAspect);
        }
        // 等比钳制到最大 8192 边长，并保证宽高均为偶数
        int maxDim = Math.max(w, h);
        if (maxDim > 8192) {
            double scale = 8192.0 / maxDim;
            w = (int) Math.round(w * scale);
            h = (int) Math.round(h * scale);
        }
        w = Math.max(16, (w + 1) & ~1);
        h = Math.max(16, (h + 1) & ~1);
        if (w > 8192) w = 8192;
        if (h > 8192) h = 8192;
        return new int[] { w, h };
    }

    /**
     * 计算指定画布尺寸与正交视口参数下的图纸布局。
     */
    public static Layout compute(
            int canvasWidth,
            int canvasHeight,
            float orthoHalfHeight,
            float cameraYawDegrees,
            OrthoViewPreset preset,
            BlueprintOverlayConfig config,
            String fallbackTitle,
            String viewLabel) {

        int w = Math.max(64, canvasWidth);
        int h = Math.max(64, canvasHeight);
        float safeHalfH = (Float.isFinite(orthoHalfHeight) && orthoHalfHeight > 0.1f) ? orthoHalfHeight : 16.0f;
        BlueprintOverlayConfig cfg = config != null ? config : new BlueprintOverlayConfig();
        OrthoViewPreset safePreset = preset != null ? preset : OrthoViewPreset.AXONOMETRIC_SW;

        int margin = Math.max(12, Math.round(Math.min(w, h) * 0.025f));
        int innerInset = Math.max(4, Math.round(margin * 0.25f));
        Rect outer = new Rect(margin, margin, Math.max(16, w - margin * 2), Math.max(16, h - margin * 2));
        Rect inner = new Rect(
                outer.x() + innerInset,
                outer.y() + innerInset,
                Math.max(8, outer.width() - innerInset * 2),
                Math.max(8, outer.height() - innerInset * 2)
        );

        // 比例尺换算：画面总高度 h 对应 2 * orthoHalfHeight 方块（米）
        double pixelsPerBlock = h / (2.0 * safeHalfH);
        double targetBarPx = w * 0.15;
        int chosenBlocks = pickStandardScaleBlocks(targetBarPx / Math.max(1e-5, pixelsPerBlock));
        int barWidthPx = Math.max(40, Math.min(inner.width() / 3, (int) Math.round(chosenBlocks * pixelsPerBlock)));
        int barHeightPx = Math.max(8, Math.round(h * 0.011f));
        int pad = Math.max(14, Math.round(Math.min(w, h) * 0.022f));
        Rect scaleRect = new Rect(
                inner.x() + pad,
                inner.bottom() - pad - barHeightPx,
                barWidthPx,
                barHeightPx
        );

        // 指北针（右上角内侧）：Minecraft 中 -Z 为北，yaw=0 朝南(+Z)，因此屏幕上方为北时指针朝上(0°)
        int northRadius = Math.max(16, Math.round(Math.min(w, h) * 0.032f));
        int northCx = inner.right() - pad - northRadius;
        int northCy = inner.y() + pad + northRadius;
        // 相机朝向 yawDeg 时，正北(-Z) 在屏幕中的顺时针偏转角：
        float northAngleDeg = normalizeDegrees(180.0f - cameraYawDegrees);

        // 标题栏（右下角内侧）
        int titleW = Math.max(180, Math.min(inner.width() / 3, Math.round(w * 0.24f)));
        int titleH = Math.max(54, Math.round(h * 0.085f));
        Rect titleRect = new Rect(
                inner.right() - titleW,
                inner.bottom() - titleH,
                titleW,
                titleH
        );

        String title = !cfg.getCustomTitle().isBlank()
                ? cfg.getCustomTitle()
                : (fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : "DIRECTOR BLUEPRINT");
        String subtitle = !cfg.getSubtitle().isBlank()
                ? cfg.getSubtitle()
                : (viewLabel != null && !viewLabel.isBlank() ? viewLabel : safePreset.name());
        String scaleCaption = String.format("1 block = 1m  |  Bar: %dm (%d blk)", chosenBlocks, chosenBlocks);

        return new Layout(
                w, h,
                cfg.getTheme(),
                cfg.isShowBorder(),
                cfg.isShowScaleBar(),
                cfg.isShowNorthArrow(),
                cfg.isShowTitleBlock(),
                outer,
                inner,
                scaleRect,
                chosenBlocks,
                pixelsPerBlock,
                northCx,
                northCy,
                northRadius,
                northAngleDeg,
                titleRect,
                title,
                subtitle,
                scaleCaption
        );
    }

    /** 从标准建筑比例尺刻度中选出最接近目标格数的档位。 */
    static int pickStandardScaleBlocks(double targetBlocks) {
        if (!Double.isFinite(targetBlocks) || targetBlocks <= 1.0) {
            return STANDARD_SCALE_STEPS[0];
        }
        int best = STANDARD_SCALE_STEPS[0];
        double bestDiff = Math.abs(targetBlocks - best);
        for (int step : STANDARD_SCALE_STEPS) {
            double diff = Math.abs(targetBlocks - step);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = step;
            }
        }
        return best;
    }

    private static float normalizeDegrees(float deg) {
        if (!Float.isFinite(deg)) return 0.0f;
        float r = deg % 360.0f;
        return r < 0.0f ? r + 360.0f : r;
    }
}
