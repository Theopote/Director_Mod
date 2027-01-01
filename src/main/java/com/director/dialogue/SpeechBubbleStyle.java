package com.director.dialogue;

/**
 * 演员头顶对话气泡样式预设。
 */
public enum SpeechBubbleStyle {
    /** 普通对话：精致圆角框 + 底部指向演员头顶的尖角 */
    SPEECH("普通对话", 0x1E222C, 0xFFFFFF, 0xDCE3F0),
    /** 内心思考：柔和淡蓝灰底 + 底部递减小圆点 */
    THOUGHT("内心思考", 0x242D3F, 0xE6F1FF, 0x99B8E8),
    /** 喊叫/强调：暖红高亮描边 + 亮金文字 */
    SHOUT("喊叫强调", 0x3B1914, 0xFFE66D, 0xFF5C33);

    private final String displayName;
    private final int defaultBgRgb;
    private final int defaultTextRgb;
    private final int defaultBorderRgb;

    SpeechBubbleStyle(String displayName, int defaultBgRgb, int defaultTextRgb, int defaultBorderRgb) {
        this.displayName = displayName;
        this.defaultBgRgb = defaultBgRgb;
        this.defaultTextRgb = defaultTextRgb;
        this.defaultBorderRgb = defaultBorderRgb;
    }

    public String displayName() { return displayName; }
    public int defaultBgRgb() { return defaultBgRgb; }
    public int defaultTextRgb() { return defaultTextRgb; }
    public int defaultBorderRgb() { return defaultBorderRgb; }
}
