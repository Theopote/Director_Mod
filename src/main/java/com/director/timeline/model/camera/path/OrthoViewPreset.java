package com.director.timeline.model.camera.path;

import net.minecraft.util.math.Vec3d;

/**
 * 标准建筑正交四视图预设（平面 / 立面 / 轴测 / 剖面）。
 *
 * <p>角度遵循 Minecraft 摄像机约定：
 * {@code forward = (-sin(yaw) * cos(pitch), -sin(pitch), cos(yaw) * cos(pitch))}，
 * 其中 {@code yaw = 0°} 朝南（+Z），{@code yaw = 180°} 朝北（-Z），
 * {@code yaw = -90°} 朝东（+X），{@code yaw = 90°} 朝西（-X），
 * {@code pitch = 90°} 垂直向下（-Y）。</p>
 */
public enum OrthoViewPreset {
    /** 平面图（俯视 -Y，屏幕上方为正北 -Z） */
    PLAN_TOP(0.0f, 89.9f, "plan"),
    /** 45° 俯视（适合城市规划与施工演示） */
    TOP_45(45.0f, 45.0f, "top_45"),
    /** 北立面（从北向南看 +Z） */
    ELEVATION_NORTH(0.0f, 0.0f, "elevation_north"),
    /** 南立面（从南向北看 -Z） */
    ELEVATION_SOUTH(180.0f, 0.0f, "elevation_south"),
    /** 东立面（从东向西看 -X） */
    ELEVATION_EAST(90.0f, 0.0f, "elevation_east"),
    /** 西立面（从西向东看 +X） */
    ELEVATION_WEST(-90.0f, 0.0f, "elevation_west"),
    /** 等轴测（西南向东北，标准等轴测俯角 arcsin(tan 30°) ≈ 35.264°） */
    AXONOMETRIC_SW(45.0f, 35.26439f, "axonometric_sw"),
    /** 等轴测（东南向西北） */
    AXONOMETRIC_SE(-45.0f, 35.26439f, "axonometric_se"),
    /** 等轴测（东北向西南） */
    AXONOMETRIC_NE(-135.0f, 35.26439f, "axonometric_ne"),
    /** 等轴测（西北向东南） */
    AXONOMETRIC_NW(135.0f, 35.26439f, "axonometric_nw"),
    /** 剖面图视角（默认正立面 + 近平面剖切偏移，后续 Phase 3.1 直接联动剖切轨道） */
    SECTION_FRONT(180.0f, 0.0f, "section");

    private final float defaultYaw;
    private final float defaultPitch;
    private final String i18nSuffix;

    OrthoViewPreset(float defaultYaw, float defaultPitch, String i18nSuffix) {
        this.defaultYaw = defaultYaw;
        this.defaultPitch = defaultPitch;
        this.i18nSuffix = i18nSuffix;
    }

    public float defaultYaw() {
        return defaultYaw;
    }

    public float defaultPitch() {
        return defaultPitch;
    }

    public String i18nKey() {
        return "gui.director.camera.ortho.preset." + i18nSuffix;
    }

    public boolean isPlan() {
        return this == PLAN_TOP;
    }

    public boolean isElevation() {
        return this == ELEVATION_NORTH || this == ELEVATION_SOUTH
                || this == ELEVATION_EAST || this == ELEVATION_WEST;
    }

    public boolean isAxonometric() {
        return this == AXONOMETRIC_SW || this == AXONOMETRIC_SE
                || this == AXONOMETRIC_NE || this == AXONOMETRIC_NW;
    }

    public boolean isSection() {
        return this == SECTION_FRONT;
    }

    /** 根据 Minecraft yaw/pitch 计算单位前向向量。 */
    public static Vec3d forwardFromYawPitch(float yawDeg, float pitchDeg) {
        double yawRad = Math.toRadians(yawDeg);
        double pitchRad = Math.toRadians(pitchDeg);
        double cosPitch = Math.cos(pitchRad);
        return new Vec3d(
                -Math.sin(yawRad) * cosPitch,
                -Math.sin(pitchRad),
                Math.cos(yawRad) * cosPitch
        ).normalize();
    }

    /** 计算与前向正交的右向量（水平面内，俯视时对齐 +X）。 */
    public static Vec3d rightFromYawPitch(float yawDeg, float pitchDeg) {
        double yawRad = Math.toRadians(yawDeg);
        return new Vec3d(-Math.cos(yawRad), 0.0, -Math.sin(yawRad)).normalize();
    }

    /** 计算与前向、右向量正交的屏幕上方向量。 */
    public static Vec3d upFromYawPitch(float yawDeg, float pitchDeg) {
        Vec3d forward = forwardFromYawPitch(yawDeg, pitchDeg);
        Vec3d right = rightFromYawPitch(yawDeg, pitchDeg);
        return right.crossProduct(forward).normalize();
    }
}
