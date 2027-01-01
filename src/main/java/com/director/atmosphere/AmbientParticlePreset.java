package com.director.atmosphere;

/**
 * 确定性环境粒子场预设（尘埃、花粉、萤火虫、落叶、灰烬）。
 *
 * <p>每种预设拥有独立的几何形态、着色层次与物理运动特征，且均由纯时间函数驱动，
 * 不依赖 Minecraft 原版随机粒子系统，正播/倒播/暂停拖动/高清静帧/MP4 导出完全一致。</p>
 */
public enum AmbientParticlePreset {
    NONE("关闭", Shape.SOFT_MOTE, 0xFFFFFF, 0xFFFFFF, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, false),
    /** 尘埃：极细微柔和暖白浮尘，低速悬浮漂移（室内窗光/古建筑氛围） */
    DUST("尘埃", Shape.SOFT_MOTE, 0xFFF7E8, 0xE2D5BE, 0.036f, 0.025f, 0.28f, 0.56f, 0.45f, false),
    /** 花粉：饱满嫩金黄柔光圆点，轻盈螺旋上浮（春日花园/草地氛围） */
    POLLEN("花粉", Shape.SOFT_POLLEN, 0xFFF066, 0xD4F56E, 0.058f, 0.22f, 0.68f, 0.78f, 1.0f, false),
    /** 萤火虫：暖黄绿三层发光光球，有机 3D 游走 + 强烈呼吸明灭（黄昏/夜晚林间） */
    FIREFLIES("萤火虫", Shape.GLOW_ORB, 0xCCFF38, 0xFFE84A, 0.062f, 0.03f, 1.35f, 0.96f, 0.25f, true),
    /** 落叶：大尺寸 3D 翻滚秋叶（金黄/暖橙/枫红），真实 Z 字滑翔飘落 */
    FALLING_LEAVES("落叶", Shape.LEAF_3D, 0xE87A24, 0xC93A22, 0.21f, -0.95f, 1.45f, 0.94f, 1.15f, false),
    /** 灰烬：深炭黑 3D 翻滚薄片 + 炽热橙红火星余烬，热气流急促螺旋上升 */
    ASH("灰烬", Shape.ASH_AND_EMBER, 0x2F2B2A, 0xFF6A1A, 0.095f, 0.92f, 0.95f, 0.88f, 1.25f, true);

    public enum Shape {
        /** 极小柔光微尘（径向衰减软点） */
        SOFT_MOTE,
        /** 饱满柔和圆点 + 亮芯（花粉） */
        SOFT_POLLEN,
        /** 三层同心自发光光晕球（萤火虫） */
        GLOW_ORB,
        /** 3D 空间翻滚尖头树叶多边形（落叶） */
        LEAF_3D,
        /** 暗炭 3D 细长薄片 + 炽热拉长火星与红橙光晕（灰烬） */
        ASH_AND_EMBER
    }

    private final String displayName;
    private final Shape shape;
    private final int primaryRgb;
    private final int secondaryRgb;
    private final float baseSize;
    private final float verticalVelocity;
    private final float swayAmplitude;
    private final float baseAlpha;
    private final float windResponse;
    private final boolean emissivePulse;

    AmbientParticlePreset(
            String displayName,
            Shape shape,
            int primaryRgb,
            int secondaryRgb,
            float baseSize,
            float verticalVelocity,
            float swayAmplitude,
            float baseAlpha,
            float windResponse,
            boolean emissivePulse) {
        this.displayName = displayName;
        this.shape = shape;
        this.primaryRgb = primaryRgb;
        this.secondaryRgb = secondaryRgb;
        this.baseSize = baseSize;
        this.verticalVelocity = verticalVelocity;
        this.swayAmplitude = swayAmplitude;
        this.baseAlpha = baseAlpha;
        this.windResponse = windResponse;
        this.emissivePulse = emissivePulse;
    }

    public String displayName() { return displayName; }
    public Shape shape() { return shape; }
    public int primaryRgb() { return primaryRgb; }
    public int secondaryRgb() { return secondaryRgb; }
    public float baseSize() { return baseSize; }
    public float verticalVelocity() { return verticalVelocity; }
    public float swayAmplitude() { return swayAmplitude; }
    public float baseAlpha() { return baseAlpha; }
    public float windResponse() { return windResponse; }
    public boolean emissivePulse() { return emissivePulse; }
}
