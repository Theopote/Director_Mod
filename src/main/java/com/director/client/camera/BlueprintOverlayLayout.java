package com.director.client.camera;

import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import com.director.timeline.model.camera.path.OrthoViewPreset;

/**
 * 建筑图纸叠加层纯数学布局计算器（供编辑期 ImGui 预览与离线 Java2D PNG 合成共享）。
 *
 * <p>严格按 Minecraft {@code 1 方块 = 1 m} 换算比例尺，无任何 OpenGL/ImGui 依赖，可直接进行无头单元测试。</p>
 */
public final class BlueprintOverlayLayout {

    private static final int[] STANDARD_SCALE_STEPS = { 1, 2, 5, 10, 20, 25, 50, 100, 200, 500 };
    private static final float MIN_NORTH_PITCH_DEGREES = 15.0f;
    private static final double MIN_NORTH_PROJECTION_LENGTH = 0.15;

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
     * 计算指定画布尺寸与正交视口参数下的图纸布局（兼容旧调用方，默认 TRUE_ORTHO 与预设俯仰角）。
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
        OrthoViewPreset safePreset = preset != null ? preset : OrthoViewPreset.AXONOMETRIC_SW;
        return compute(
                canvasWidth,
                canvasHeight,
                canvasHeight,
                orthoHalfHeight,
                cameraYawDegrees,
                safePreset.defaultPitch(),
                CameraProjectionMode.TRUE_ORTHO,
                safePreset,
                config,
                fallbackTitle,
                viewLabel
        );
    }

    /**
     * Phase 2.12-E.2: 完整图纸布局计算（显式区分世界画面区域高度、俯仰角与投影模式）。
     *
     * <ul>
     *   <li>{@code pixelsPerBlock = worldViewportHeightPx / (2 * orthoHalfHeight)}</li>
     *   <li>仅在 {@link CameraProjectionMode#TRUE_ORTHO} 下启用严格正交比例尺；透视与超长焦模式自动禁用</li>
     *   <li>指北针根据 Minecraft 世界北向 {@code (0, 0, -1)} 在当前相机屏幕平面上的实际投影计算；
     *       水平立面/剖面（{@code |pitch| < 15°}）或北向投影退化（长度 {@code < 0.15}）时自动隐藏</li>
     * </ul>
     */
    public static Layout compute(
            int canvasWidth,
            int canvasHeight,
            int worldViewportHeightPx,
            float orthoHalfHeight,
            float cameraYawDegrees,
            float cameraPitchDegrees,
            CameraProjectionMode projectionMode,
            OrthoViewPreset preset,
            BlueprintOverlayConfig config,
            String fallbackTitle,
            String viewLabel) {

        int w = Math.max(64, canvasWidth);
        int h = Math.max(64, canvasHeight);
        int worldH = Math.max(64, worldViewportHeightPx > 0 ? worldViewportHeightPx : h);
        float safeHalfH = (Float.isFinite(orthoHalfHeight) && orthoHalfHeight > 0.1f) ? orthoHalfHeight : 16.0f;
        BlueprintOverlayConfig cfg = config != null ? config : new BlueprintOverlayConfig();
        OrthoViewPreset safePreset = preset != null ? preset : OrthoViewPreset.AXONOMETRIC_SW;
        boolean isTrueOrtho = (projectionMode == null || projectionMode == CameraProjectionMode.TRUE_ORTHO);

        int margin = Math.max(10, Math.round(Math.min(w, h) * 0.020f));
        int innerInset = Math.max(3, Math.round(margin * 0.25f));
        Rect outer = new Rect(margin, margin, Math.max(16, w - margin * 2), Math.max(16, h - margin * 2));
        Rect inner = new Rect(
                outer.x() + innerInset,
                outer.y() + innerInset,
                Math.max(8, outer.width() - innerInset * 2),
                Math.max(8, outer.height() - innerInset * 2)
        );
        int pad = Math.max(10, Math.round(Math.min(w, h) * 0.016f));

        // 标题栏（右下角内侧，紧凑建筑图签）——先计算标题栏以便比例尺绝不与标题栏重叠；
        // Phase 2.12-R (R-P2-01): 极端小画布/极窄画幅不足以容纳标题栏时安全隐藏，防止向左溢出内图框。
        boolean titleFits = inner.width() >= 96 && inner.height() >= 48;
        boolean effectiveShowTitleBlock = cfg.isShowTitleBlock() && titleFits;
        int titleW = titleFits
                ? Math.min(inner.width(), Math.max(136, Math.min(inner.width() / 4, Math.round(w * 0.175f))))
                : 0;
        int titleH = titleFits
                ? Math.min(inner.height(), Math.max(38, Math.round(h * 0.058f)))
                : 0;
        Rect titleRect = new Rect(
                inner.right() - titleW,
                inner.bottom() - titleH,
                titleW,
                titleH
        );

        // 比例尺换算：严格按实际世界画面高度 worldH / (2 * orthoHalfHeight) 计算；
        // 若连最小标准档位（1 格）都无法完整放入可用宽度，或可用宽度不足 24px，则自动隐藏比例尺，绝不截断或与标题栏重叠。
        double pixelsPerBlock = worldH / (2.0 * safeHalfH);
        int availableScalePx = effectiveShowTitleBlock
                ? (titleRect.x() - inner.x() - pad * 3)
                : (inner.width() - pad * 2);
        int maxBarPx = Math.min(inner.width() / 4, availableScalePx);
        double targetBarPx = Math.min(w * 0.13, Math.max(0, maxBarPx));
        int chosenBlocks = maxBarPx >= 24 ? pickFittingScaleBlocks(targetBarPx, maxBarPx, pixelsPerBlock) : 0;
        boolean effectiveShowScaleBar = cfg.isShowScaleBar() && isTrueOrtho && chosenBlocks > 0;
        int barWidthPx = chosenBlocks > 0
                ? Math.max(1, (int) Math.round(chosenBlocks * pixelsPerBlock))
                : 0;
        int barHeightPx = Math.max(6, Math.round(h * 0.009f));
        Rect scaleRect = new Rect(
                inner.x() + pad,
                inner.bottom() - pad - barHeightPx,
                barWidthPx,
                barHeightPx
        );

        // 指北针（右上角内侧，紧凑比例，上方预留 "N" 标签空间防裁切）：Minecraft 中 -Z 为北，+X 为东
        int northRadius = Math.max(11, Math.round(Math.min(w, h) * 0.020f));
        int northLabelAllowance = Math.max(12, Math.round(northRadius * 0.70f));
        int northCx = inner.right() - pad - northRadius;
        int northCy = inner.y() + pad + northLabelAllowance + northRadius;

        float safeYaw = Float.isFinite(cameraYawDegrees) ? cameraYawDegrees : 0.0f;
        float safePitch = Float.isFinite(cameraPitchDegrees) ? cameraPitchDegrees : 0.0f;
        double yawRad = Math.toRadians(safeYaw);
        double pitchRad = Math.toRadians(safePitch);
        // 世界北向 N = (0, 0, -1) 在相机屏幕平面 (right, up) 上的投影：
        // right = (-cos(yaw), 0, -sin(yaw)) -> nx = dot(N, right) = sin(yaw)
        // up    = (-sin(yaw)*sin(pitch), cos(pitch), cos(yaw)*sin(pitch)) -> ny = dot(N, up) = -cos(yaw)*sin(pitch)
        double nx = Math.sin(yawRad);
        double ny = -Math.cos(yawRad) * Math.sin(pitchRad);
        double northProjLen = Math.hypot(nx, ny);
        int northBottomLimit = effectiveShowTitleBlock ? (titleRect.y() - pad) : inner.bottom();
        boolean northFits = (northCx - northRadius >= inner.x())
                && (northCy - northRadius >= inner.y())
                && (northCy + northRadius <= northBottomLimit);
        boolean northValid = Math.abs(safePitch) >= MIN_NORTH_PITCH_DEGREES && northProjLen >= MIN_NORTH_PROJECTION_LENGTH;
        boolean effectiveShowNorthArrow = cfg.isShowNorthArrow() && northValid && northFits;
        float northAngleDeg = northValid
                ? normalizeDegrees((float) Math.toDegrees(Math.atan2(nx, ny)))
                : normalizeDegrees(180.0f - safeYaw);

        String title = !cfg.getCustomTitle().isBlank()
                ? cfg.getCustomTitle()
                : (fallbackTitle != null && !fallbackTitle.isBlank() ? fallbackTitle : "DIRECTOR BLUEPRINT");
        String subtitle = !cfg.getSubtitle().isBlank()
                ? cfg.getSubtitle()
                : (viewLabel != null && !viewLabel.isBlank() ? viewLabel : safePreset.name());
        String scaleCaption = effectiveShowScaleBar
                ? String.format("1 blk = 1m | Bar: %d blk", chosenBlocks)
                : "";

        return new Layout(
                w, h,
                cfg.getTheme(),
                cfg.isShowBorder(),
                effectiveShowScaleBar,
                effectiveShowNorthArrow,
                effectiveShowTitleBlock,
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

    /**
     * 从标准建筑比例尺刻度中选出在 {@code maxBarPx} 范围内最接近 {@code targetBarPx} 的档位，
     * 确保最终绘制宽度严格匹配 {@code chosenBlocks * pixelsPerBlock} 且不溢出图纸。
     * 若连最小标准档位（1 格）都无法完整放入 {@code maxBarPx}，返回 {@code 0} 以触发自动隐藏。
     */
    static int pickFittingScaleBlocks(double targetBarPx, int maxBarPx, double pixelsPerBlock) {
        if (!Double.isFinite(pixelsPerBlock) || pixelsPerBlock <= 1e-6 || maxBarPx <= 0) {
            return 0;
        }
        int bestFitting = 0;
        double bestDiff = Double.POSITIVE_INFINITY;
        for (int step : STANDARD_SCALE_STEPS) {
            double px = step * pixelsPerBlock;
            if (px <= maxBarPx + 0.5) {
                double diff = Math.abs(px - targetBarPx);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    bestFitting = step;
                }
            }
        }
        return bestFitting;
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
