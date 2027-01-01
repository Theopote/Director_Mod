package com.director.dialogue;

/**
 * 纯数学确定性对话气泡动画采样器（零 OpenGL / Minecraft 客户端依赖，支持无头单元测试）。
 *
 * <p>包含弹出弹性缩放、柔和退场淡出、以及按 Unicode 码点安全截取的打字机逐字出现，
 * 正播、倒播、拖动时间线、静帧 PNG 与 MP4 导出均 100% 确定一致。</p>
 */
public final class DialogueAnimator {

    public static final double POP_IN_SECONDS = 0.18;
    public static final double FADE_OUT_SECONDS = 0.18;

    public record Frame(
            String visibleText,
            float scaleMultiplier,
            float alphaMultiplier,
            boolean visible
    ) {
        public static final Frame HIDDEN = new Frame("", 0f, 0f, false);
    }

    private DialogueAnimator() {}

    /**
     * 计算给定局部时间下的气泡可见文本、弹性缩放与透明度。
     */
    public static Frame sample(DialogueConfig cfg, double localTimeSeconds, double clipDurationSeconds) {
        if (cfg == null
                || !Double.isFinite(localTimeSeconds)
                || !Double.isFinite(clipDurationSeconds)
                || localTimeSeconds < 0.0
                || clipDurationSeconds <= 0.0
                || localTimeSeconds > clipDurationSeconds) {
            return Frame.HIDDEN;
        }
        String fullText = cfg.text();
        if (fullText == null || fullText.isBlank()) {
            return Frame.HIDDEN;
        }

        double popIn = Math.min(POP_IN_SECONDS, clipDurationSeconds * 0.30);
        double fadeOut = Math.min(FADE_OUT_SECONDS, clipDurationSeconds * 0.30);

        float scaleMul = 1.0f;
        float alphaMul = 1.0f;

        if (popIn > 1e-4 && localTimeSeconds < popIn) {
            double u = localTimeSeconds / popIn;
            // 轻弹性放大（0.65 -> 1.07 -> 1.00）
            double eased = easeOutBack(u);
            scaleMul = (float) (0.65 + 0.35 * eased);
            alphaMul = (float) Math.min(1.0, u * 1.4);
        } else if (fadeOut > 1e-4 && localTimeSeconds > clipDurationSeconds - fadeOut) {
            double rem = Math.max(0.0, clipDurationSeconds - localTimeSeconds);
            double u = rem / fadeOut;
            double smooth = u * u * (3.0 - 2.0 * u);
            scaleMul = (float) (0.80 + 0.20 * smooth);
            alphaMul = (float) smooth;
        }

        if (alphaMul <= 0.01f) {
            return Frame.HIDDEN;
        }

        String visibleText = fullText;
        if (cfg.typewriter()) {
            int totalCodePoints = fullText.codePointCount(0, fullText.length());
            // 入场前 0.05s 起步即至少显示 1 个字，避免空框闪烁
            int count = Math.max(1, (int) Math.floor(localTimeSeconds * cfg.charsPerSecond()) + 1);
            if (count < totalCodePoints) {
                int endIndex = fullText.offsetByCodePoints(0, count);
                visibleText = fullText.substring(0, endIndex);
            }
        }

        return new Frame(visibleText, scaleMul, Math.clamp(alphaMul, 0f, 1f), true);
    }

    private static double easeOutBack(double x) {
        double c1 = 1.70158;
        double c3 = c1 + 1.0;
        double t = x - 1.0;
        return 1.0 + c3 * t * t * t + c1 * t * t;
    }
}
