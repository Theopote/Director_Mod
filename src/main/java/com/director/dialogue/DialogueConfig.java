package com.director.dialogue;

import java.util.UUID;

/**
 * 不可变对话气泡配置（支持 Gson 直接序列化与 Undo/Redo 快照）。
 *
 * <p>{@code actorId != null} 时自动紧跟对应演员头顶（演员未出场或隐藏时自动隐藏）；
 * {@code actorId == null} 时渲染在固定世界坐标 {@code (x, y, z)}（可用作旁白/场景说明牌）。</p>
 */
public record DialogueConfig(
        UUID actorId,
        String text,
        SpeechBubbleStyle style,
        double x,
        double y,
        double z,
        float heightOffset,
        float scale,
        int maxLineWidthPx,
        boolean typewriter,
        float charsPerSecond,
        int bgColorRgb,
        int textColorRgb,
        int borderColorRgb,
        float bgOpacity
) {
    public DialogueConfig {
        text = text == null ? "" : text;
        style = style == null ? SpeechBubbleStyle.SPEECH : style;
        x = Double.isFinite(x) ? Math.clamp(x, -30_000_000.0, 30_000_000.0) : 0.0;
        y = Double.isFinite(y) ? Math.clamp(y, -2048.0, 4096.0) : 64.0;
        z = Double.isFinite(z) ? Math.clamp(z, -30_000_000.0, 30_000_000.0) : 0.0;
        heightOffset = Float.isFinite(heightOffset) ? Math.clamp(heightOffset, -1.0f, 6.0f) : 0.55f;
        scale = Float.isFinite(scale) ? Math.clamp(scale, 0.4f, 3.0f) : 1.0f;
        maxLineWidthPx = Math.clamp(maxLineWidthPx <= 0 ? 150 : maxLineWidthPx, 64, 280);
        charsPerSecond = Float.isFinite(charsPerSecond) ? Math.clamp(charsPerSecond, 2.0f, 60.0f) : 14.0f;
        bgColorRgb = bgColorRgb < 0 ? style.defaultBgRgb() : (bgColorRgb & 0xFFFFFF);
        textColorRgb = textColorRgb < 0 ? style.defaultTextRgb() : (textColorRgb & 0xFFFFFF);
        borderColorRgb = borderColorRgb < 0 ? style.defaultBorderRgb() : (borderColorRgb & 0xFFFFFF);
        bgOpacity = Float.isFinite(bgOpacity) ? Math.clamp(bgOpacity, 0.15f, 1.0f) : 0.86f;
    }

    public static DialogueConfig defaults(UUID actorId, String text, SpeechBubbleStyle style, double x, double y, double z) {
        SpeechBubbleStyle safe = style == null ? SpeechBubbleStyle.SPEECH : style;
        return new DialogueConfig(
                actorId,
                text != null ? text : "你好！",
                safe,
                x, y, z,
                0.55f,
                1.0f,
                150,
                true,
                14.0f,
                safe.defaultBgRgb(),
                safe.defaultTextRgb(),
                safe.defaultBorderRgb(),
                0.86f);
    }

    public DialogueConfig withActorId(UUID nextActorId) {
        return new DialogueConfig(nextActorId, text, style, x, y, z, heightOffset, scale,
                maxLineWidthPx, typewriter, charsPerSecond, bgColorRgb, textColorRgb, borderColorRgb, bgOpacity);
    }

    public DialogueConfig withText(String nextText) {
        return new DialogueConfig(actorId, nextText, style, x, y, z, heightOffset, scale,
                maxLineWidthPx, typewriter, charsPerSecond, bgColorRgb, textColorRgb, borderColorRgb, bgOpacity);
    }

    public DialogueConfig withStyle(SpeechBubbleStyle nextStyle, boolean applyDefaultPalette) {
        SpeechBubbleStyle safe = nextStyle == null ? SpeechBubbleStyle.SPEECH : nextStyle;
        int bg = applyDefaultPalette ? safe.defaultBgRgb() : bgColorRgb;
        int fg = applyDefaultPalette ? safe.defaultTextRgb() : textColorRgb;
        int bd = applyDefaultPalette ? safe.defaultBorderRgb() : borderColorRgb;
        return new DialogueConfig(actorId, text, safe, x, y, z, heightOffset, scale,
                maxLineWidthPx, typewriter, charsPerSecond, bg, fg, bd, bgOpacity);
    }

    public DialogueConfig withPosition(double nx, double ny, double nz) {
        return new DialogueConfig(actorId, text, style, nx, ny, nz, heightOffset, scale,
                maxLineWidthPx, typewriter, charsPerSecond, bgColorRgb, textColorRgb, borderColorRgb, bgOpacity);
    }

    public DialogueConfig withHeightOffset(float nextOffset) {
        return new DialogueConfig(actorId, text, style, x, y, z, nextOffset, scale,
                maxLineWidthPx, typewriter, charsPerSecond, bgColorRgb, textColorRgb, borderColorRgb, bgOpacity);
    }

    public DialogueConfig withScale(float nextScale) {
        return new DialogueConfig(actorId, text, style, x, y, z, heightOffset, nextScale,
                maxLineWidthPx, typewriter, charsPerSecond, bgColorRgb, textColorRgb, borderColorRgb, bgOpacity);
    }

    public DialogueConfig withMaxLineWidthPx(int nextWidth) {
        return new DialogueConfig(actorId, text, style, x, y, z, heightOffset, scale,
                nextWidth, typewriter, charsPerSecond, bgColorRgb, textColorRgb, borderColorRgb, bgOpacity);
    }

    public DialogueConfig withTypewriter(boolean enabled, float cps) {
        return new DialogueConfig(actorId, text, style, x, y, z, heightOffset, scale,
                maxLineWidthPx, enabled, cps, bgColorRgb, textColorRgb, borderColorRgb, bgOpacity);
    }

    public DialogueConfig withColors(int bg, int fg, int border, float opacity) {
        return new DialogueConfig(actorId, text, style, x, y, z, heightOffset, scale,
                maxLineWidthPx, typewriter, charsPerSecond, bg, fg, border, opacity);
    }

    public static String summarizeText(String text, SpeechBubbleStyle style) {
        if (text != null) {
            String trimmed = text.replace('\n', ' ').strip();
            if (!trimmed.isEmpty()) {
                int cp = trimmed.codePointCount(0, trimmed.length());
                if (cp > 12) {
                    return trimmed.substring(0, trimmed.offsetByCodePoints(0, 12)) + "…";
                }
                return trimmed;
            }
        }
        return style != null ? style.displayName() : "对话气泡";
    }
}
