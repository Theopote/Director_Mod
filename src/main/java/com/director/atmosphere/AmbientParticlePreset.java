package com.director.atmosphere;

/**
 * 确定性环境粒子场预设（尘埃、花粉、萤火虫、落叶、灰烬）。
 *
 * <p>纯时间函数驱动，不依赖 Minecraft 原版随机粒子系统，
 * 正向/反向播放、暂停拖动、高清静帧 PNG 与 MP4 导出均严格一致。</p>
 */
public enum AmbientParticlePreset {
    NONE("关闭", 0xFFFFFF, 0xFFFFFF, 0.0f, 0.0f, 0.0f, 0.0f, false),
    /** 尘埃：暖白微粒，低速悬浮漂移（室内窗光/古建筑氛围） */
    DUST("尘埃", 0xFFF4DC, 0xE8DEC8, 0.055f, 0.06f, 0.35f, 0.52f, false),
    /** 花粉：淡金黄亮粒，轻盈上浮微旋（春日花园/草地氛围） */
    POLLEN("花粉", 0xF8F29C, 0xE4F598, 0.065f, 0.14f, 0.55f, 0.68f, false),
    /** 萤火虫：暖黄绿自发光粒子，有机 3D 游走 + 柔和呼吸闪烁（黄昏/夜晚林间） */
    FIREFLIES("萤火虫", 0xD8FF66, 0xFFE66B, 0.095f, 0.04f, 0.75f, 0.92f, true),
    /** 落叶：秋叶暖橙/金黄/赤红片，柔和飘落与风向摆动 */
    FALLING_LEAVES("落叶", 0xE08434, 0xC84E28, 0.145f, -0.75f, 0.95f, 0.88f, false),
    /** 灰烬：暗炭与余烬橙光混合，缓慢热气流上升与风飘 */
    ASH("灰烬", 0x625D5C, 0xFF7A28, 0.080f, 0.42f, 0.85f, 0.74f, true);

    private final String displayName;
    private final int primaryRgb;
    private final int secondaryRgb;
    private final float baseSize;
    private final float verticalVelocity;
    private final float swayAmplitude;
    private final float baseAlpha;
    private final boolean emissivePulse;

    AmbientParticlePreset(
            String displayName,
            int primaryRgb,
            int secondaryRgb,
            float baseSize,
            float verticalVelocity,
            float swayAmplitude,
            float baseAlpha,
            boolean emissivePulse) {
        this.displayName = displayName;
        this.primaryRgb = primaryRgb;
        this.secondaryRgb = secondaryRgb;
        this.baseSize = baseSize;
        this.verticalVelocity = verticalVelocity;
        this.swayAmplitude = swayAmplitude;
        this.baseAlpha = baseAlpha;
        this.emissivePulse = emissivePulse;
    }

    public String displayName() { return displayName; }
    public int primaryRgb() { return primaryRgb; }
    public int secondaryRgb() { return secondaryRgb; }
    public float baseSize() { return baseSize; }
    public float verticalVelocity() { return verticalVelocity; }
    public float swayAmplitude() { return swayAmplitude; }
    public float baseAlpha() { return baseAlpha; }
    public boolean emissivePulse() { return emissivePulse; }
}
