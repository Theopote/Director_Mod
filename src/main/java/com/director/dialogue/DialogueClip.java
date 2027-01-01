package com.director.dialogue;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TrackType;

/**
 * 演员头顶对话气泡时间线片段（挂在 {@link TrackType#DIALOGUE} 轨道上）。
 */
public class DialogueClip extends TimelineClip {

    private DialogueConfig config;

    public DialogueClip(String label, float startTime, float endTime, DialogueConfig config) {
        super(resolveLabel(label, config), startTime, endTime, TrackType.DIALOGUE.getClipColor());
        this.config = config != null
                ? config
                : DialogueConfig.defaults(null, "你好！", SpeechBubbleStyle.SPEECH, 0, 64, 0);
    }

    public DialogueClip(DialogueClip other) {
        super(other);
        this.config = other != null && other.config != null
                ? other.config
                : DialogueConfig.defaults(null, "你好！", SpeechBubbleStyle.SPEECH, 0, 64, 0);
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

    private static String resolveLabel(String label, DialogueConfig cfg) {
        if (label != null && !label.isBlank()) {
            return label;
        }
        return summarizeText(cfg != null ? cfg.text() : null, cfg != null ? cfg.style() : SpeechBubbleStyle.SPEECH);
    }

    public DialogueConfig getConfig() {
        return config;
    }

    public void setConfig(DialogueConfig config) {
        if (config != null) {
            this.config = config;
        }
    }
}
