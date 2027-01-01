package com.director.atmosphere;

/**
 * 定点粒子发生器预设（烟花、喷泉、爆炸尘、定向火花、持续烟柱）。
 *
 * <p>全部采用纯时间封闭解析解，正播/倒播/拖动/暂停/静帧与 MP4 导出 100% 确定一致。</p>
 */
public enum ParticleEmitterPreset {
    /** 定点烟花：升空尾迹（可选）→ 球形彩爆 → 重力下垂闪烁消散 */
    FIREWORK("定点烟花", 3.5f, 0xFFCC33, 0xFF4D88, 10.0f),
    /** 水景喷泉：持续抛物线水柱 + 顶部水花雾粒 + 基面散开水花 */
    FOUNTAIN("水景喷泉", 8.0f, 0x6EC8FF, 0xE8F8FF, 0.0f),
    /** 爆炸尘烟：高速冲击波尘环 + 3D 翻滚碎块 + 膨胀暖灰烟尘云 */
    EXPLOSION_DUST("爆炸尘烟", 3.0f, 0x9E8E7A, 0x52483E, 0.0f),
    /** 定向火花：锥形高速炽热火星喷溅 + 平面轻弹（舞台冷烟花/碰撞火花） */
    SPARK_BURST("定向火花", 3.0f, 0xFFB833, 0xFFF4B8, 0.0f),
    /** 持续烟柱：缓慢上升并逐渐扩大淡出的柔和烟雾（烟囱/篝火/余烟） */
    SMOKE_PLUME("持续烟柱", 8.0f, 0xB8B8BE, 0x585A60, 0.0f);

    private final String displayName;
    private final float defaultDuration;
    private final int defaultPrimaryRgb;
    private final int defaultSecondaryRgb;
    private final float defaultLaunchHeight;

    ParticleEmitterPreset(
            String displayName,
            float defaultDuration,
            int defaultPrimaryRgb,
            int defaultSecondaryRgb,
            float defaultLaunchHeight) {
        this.displayName = displayName;
        this.defaultDuration = defaultDuration;
        this.defaultPrimaryRgb = defaultPrimaryRgb;
        this.defaultSecondaryRgb = defaultSecondaryRgb;
        this.defaultLaunchHeight = defaultLaunchHeight;
    }

    public String displayName() { return displayName; }
    public float defaultDuration() { return defaultDuration; }
    public int defaultPrimaryRgb() { return defaultPrimaryRgb; }
    public int defaultSecondaryRgb() { return defaultSecondaryRgb; }
    public float defaultLaunchHeight() { return defaultLaunchHeight; }
}
