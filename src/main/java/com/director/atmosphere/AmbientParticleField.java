package com.director.atmosphere;

import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯数学确定性 3D 环境粒子场采样器（零 OpenGL/Minecraft 客户端依赖，支持无头单元测试）。
 *
 * <p>核心特性：</p>
 * <ul>
 *   <li>任意时间 {@code timeSeconds} 下的粒子位置、尺寸、姿态、色相与闪烁透明度均为纯函数，无帧间状态累积；</li>
 *   <li>5 种预设拥有截然不同的物理轨迹与几何形态参数（微尘悬浮、花粉螺旋、萤火虫游走呼吸、落叶 3D 滑翔翻滚、灰烬炭片+火星急升）；</li>
 *   <li>6 面边界 12% 软淡入淡出，避免粒子在区域盒边缘突兀闪烁。</li>
 * </ul>
 */
public final class AmbientParticleField {

    public static final int DEFAULT_MAX_PARTICLES = 360;
    public static final double DEFAULT_FOLLOW_HALF_XZ = 16.0;
    public static final double DEFAULT_FOLLOW_HALF_Y = 9.0;

    public record Particle(
            double x,
            double y,
            double z,
            float size,
            float r,
            float g,
            float b,
            float alpha,
            float rotationRad,
            AmbientParticlePreset.Shape shape,
            float aspectRatio,
            float pitchRad,
            float yawRad,
            boolean glowing,
            float glowScale
    ) {}

    private AmbientParticleField() {}

    /**
     * 采样给定时间点、区域盒与风场下的确定性粒子列表。
     */
    public static List<Particle> sample(
            AmbientParticlePreset preset,
            float density01,
            float windSpeed,
            float windDirDeg,
            double timeSeconds,
            Vec3d boxCenter,
            Vec3d boxHalfExtents,
            boolean followCamera,
            int maxParticles) {

        if (preset == null || preset == AmbientParticlePreset.NONE
                || !Float.isFinite(density01) || density01 <= 0.001f
                || !Double.isFinite(timeSeconds)
                || boxCenter == null || boxHalfExtents == null
                || maxParticles <= 0) {
            return List.of();
        }

        double hx = Math.max(1.0, Double.isFinite(boxHalfExtents.x) ? Math.abs(boxHalfExtents.x) : DEFAULT_FOLLOW_HALF_XZ);
        double hy = Math.max(1.0, Double.isFinite(boxHalfExtents.y) ? Math.abs(boxHalfExtents.y) : DEFAULT_FOLLOW_HALF_Y);
        double hz = Math.max(1.0, Double.isFinite(boxHalfExtents.z) ? Math.abs(boxHalfExtents.z) : DEFAULT_FOLLOW_HALF_XZ);
        double spanX = hx * 2.0;
        double spanY = hy * 2.0;
        double spanZ = hz * 2.0;

        float safeDensity = Math.clamp(density01, 0.0f, 1.0f);
        float safeWind = Float.isFinite(windSpeed) ? Math.clamp(windSpeed, 0.0f, 3.0f) : 0.5f;
        double windRad = Math.toRadians(Float.isFinite(windDirDeg) ? windDirDeg : 0.0f);
        double windScale = preset.windResponse();
        double windVx = Math.cos(windRad) * safeWind * 1.45 * windScale;
        double windVz = Math.sin(windRad) * safeWind * 1.45 * windScale;

        // 萤火虫与落叶体积更大/更醒目，适当稀疏数量以保持电影感层次
        float countMultiplier = switch (preset) {
            case FIREFLIES -> 0.52f;
            case FALLING_LEAVES -> 0.65f;
            default -> 1.0f;
        };
        int count = Math.max(1, Math.min(maxParticles, Math.round(safeDensity * maxParticles * countMultiplier)));
        List<Particle> out = new ArrayList<>(count);

        double minX = boxCenter.x - hx;
        double minY = boxCenter.y - hy;
        double minZ = boxCenter.z - hz;

        int rgb1 = preset.primaryRgb();
        int rgb2 = preset.secondaryRgb();
        float r1 = ((rgb1 >> 16) & 0xFF) / 255.0f;
        float g1 = ((rgb1 >> 8) & 0xFF) / 255.0f;
        float b1 = (rgb1 & 0xFF) / 255.0f;
        float r2 = ((rgb2 >> 16) & 0xFF) / 255.0f;
        float g2 = ((rgb2 >> 8) & 0xFF) / 255.0f;
        float b2 = (rgb2 & 0xFF) / 255.0f;

        long presetSalt = (preset.ordinal() + 1L) * 0x9E3779B97F4A7C15L;

        for (int i = 0; i < count; i++) {
            long h0 = splitMix64(i * 0xBF58476D1CE4E5B9L ^ presetSalt);
            long h1 = splitMix64(h0 ^ 0x94D049BB133111EBL);
            long h2 = splitMix64(h1 ^ 0xD6E8FEB86659FD93L);
            long h3 = splitMix64(h2 ^ 0xA0761D6478BD642FL);

            double u0 = unitDouble(h0);
            double v0 = unitDouble(h0 >>> 21);
            double w0 = unitDouble(h0 >>> 42);
            double phase = unitDouble(h1) * Math.PI * 2.0;
            double speedJitter = 0.65 + 0.70 * unitDouble(h1 >>> 21);
            float sizeScale = 0.68f + 0.68f * (float) unitDouble(h1 >>> 42);
            float colorMix = (float) unitDouble(h2);
            double freq = 0.55 + 0.85 * unitDouble(h2 >>> 21);
            double phase2 = unitDouble(h3) * Math.PI * 2.0;

            double t = timeSeconds;
            double swayAmp = preset.swayAmplitude();
            double driftX;
            double driftY;
            double driftZ;

            switch (preset) {
                case DUST -> {
                    // 极缓慢空气悬浮 + 微弱无序布朗漂移
                    driftX = windVx * speedJitter * t
                            + Math.sin(t * freq * 0.45 + phase) * swayAmp
                            + Math.cos(t * freq * 0.19 + phase2) * (swayAmp * 0.45);
                    driftY = preset.verticalVelocity() * speedJitter * t
                            + Math.sin(t * freq * 0.31 + phase2) * (swayAmp * 0.60);
                    driftZ = windVz * speedJitter * t
                            + Math.cos(t * freq * 0.41 + phase * 0.8) * swayAmp;
                }
                case POLLEN -> {
                    // 轻盈螺旋上升 + 随风摇曳
                    double spiralR = swayAmp * (0.55 + 0.45 * unitDouble(h3 >>> 21));
                    double angle = t * (0.9 + freq * 0.65) + phase;
                    driftX = windVx * speedJitter * t + Math.cos(angle) * spiralR;
                    driftY = preset.verticalVelocity() * speedJitter * t + Math.sin(t * freq * 0.7 + phase2) * 0.25;
                    driftZ = windVz * speedJitter * t + Math.sin(angle) * spiralR;
                }
                case FIREFLIES -> {
                    // 有机 3D 昆虫游走：双频叠加密集绕圈与悬停
                    driftX = windVx * speedJitter * t
                            + Math.sin(t * (0.62 * freq) + phase) * swayAmp
                            + Math.sin(t * (1.55 * freq) + phase2) * (swayAmp * 0.38);
                    driftY = preset.verticalVelocity() * speedJitter * t
                            + Math.cos(t * (0.51 * freq) + phase * 1.4) * (swayAmp * 0.58)
                            + Math.sin(t * (1.28 * freq) + phase2) * (swayAmp * 0.22);
                    driftZ = windVz * speedJitter * t
                            + Math.cos(t * (0.58 * freq) + phase * 0.7) * swayAmp
                            + Math.cos(t * (1.42 * freq) + phase2 * 1.1) * (swayAmp * 0.38);
                }
                case FALLING_LEAVES -> {
                    // 真实落叶 Z 字滑翔：横向大幅往复摆动，摆动转折点下落变慢
                    double glidePhase = t * (1.15 + freq * 0.55) + phase;
                    double glideX = Math.sin(glidePhase) * swayAmp;
                    double glideZ = Math.cos(glidePhase * 0.68 + phase2) * (swayAmp * 0.72);
                    driftX = windVx * speedJitter * t + glideX;
                    driftY = preset.verticalVelocity() * speedJitter * t + Math.sin(glidePhase * 2.0) * 0.22;
                    driftZ = windVz * speedJitter * t + glideZ;
                }
                case ASH -> {
                    // 热气流急促上升 + 涡旋紊流
                    double swirlAngle = t * (1.8 + freq * 1.1) + phase;
                    double swirlR = swayAmp * (0.45 + 0.55 * unitDouble(h3 >>> 21));
                    driftX = windVx * speedJitter * t + Math.cos(swirlAngle) * swirlR;
                    driftY = preset.verticalVelocity() * (0.85 + 0.55 * speedJitter) * t
                            + Math.sin(t * 2.1 + phase2) * 0.20;
                    driftZ = windVz * speedJitter * t + Math.sin(swirlAngle) * swirlR;
                }
                default -> {
                    driftX = 0;
                    driftY = 0;
                    driftZ = 0;
                }
            }

            double worldX;
            double worldY;
            double worldZ;
            if (followCamera) {
                worldX = minX + positiveMod(u0 * spanX + driftX - minX, spanX);
                worldY = minY + positiveMod(v0 * spanY + driftY - minY, spanY);
                worldZ = minZ + positiveMod(w0 * spanZ + driftZ - minZ, spanZ);
            } else {
                worldX = minX + positiveMod(u0 * spanX + driftX, spanX);
                worldY = minY + positiveMod(v0 * spanY + driftY, spanY);
                worldZ = minZ + positiveMod(w0 * spanZ + driftZ, spanZ);
            }

            // 6 面 12% 软淡入淡出
            float edgeFade = edgeFadeFactor(worldX - minX, spanX)
                    * edgeFadeFactor(worldY - minY, spanY)
                    * edgeFadeFactor(worldZ - minZ, spanZ);
            if (edgeFade <= 0.01f) continue;

            float r = r1 + (r2 - r1) * colorMix;
            float g = g1 + (g2 - g1) * colorMix;
            float b = b1 + (b2 - b1) * colorMix;
            float pulse = 1.0f;
            float size = preset.baseSize() * sizeScale;
            float aspectRatio = 1.0f;
            float rot = (float) (phase * 0.5);
            float pitchRad = 0.0f;
            float yawRad = 0.0f;
            boolean glowing = false;
            float glowScale = 1.0f;

            switch (preset) {
                case DUST -> {
                    // 微弱光线折射闪烁
                    pulse = (float) (0.55 + 0.45 * Math.sin(t * (0.65 + freq * 0.4) + phase));
                    glowScale = 1.55f;
                }
                case POLLEN -> {
                    pulse = (float) (0.78 + 0.22 * Math.sin(t * (1.2 + freq * 0.6) + phase));
                    glowScale = 1.85f;
                }
                case FIREFLIES -> {
                    // 强烈明灭呼吸：低谷接近熄灭，高峰耀眼发光
                    double wave = 0.5 + 0.5 * Math.sin(t * (1.4 + freq * 1.1) + phase * 2.0);
                    pulse = (float) (0.06 + 0.94 * wave * wave * wave);
                    glowing = true;
                    glowScale = 3.6f;
                }
                case FALLING_LEAVES -> {
                    // 三色秋叶色板：金黄、枫橙、深红
                    if (colorMix < 0.34f) {
                        // 秋日金黄
                        float k = colorMix / 0.34f;
                        r = 0.94f - 0.04f * k;
                        g = 0.72f - 0.14f * k;
                        b = 0.16f + 0.04f * k;
                    } else if (colorMix < 0.72f) {
                        // 枫叶暖橙
                        float k = (colorMix - 0.34f) / 0.38f;
                        r = 0.91f - 0.08f * k;
                        g = 0.48f - 0.16f * k;
                        b = 0.14f;
                    } else {
                        // 深赤红 / 少量枯褐
                        float k = (colorMix - 0.72f) / 0.28f;
                        r = 0.79f - 0.22f * k;
                        g = 0.23f + 0.05f * k;
                        b = 0.13f;
                    }
                    aspectRatio = 1.75f; // 修长尖头叶片
                    yawRad = (float) (t * (1.2 + freq * 0.9) * speedJitter + phase);
                    pitchRad = (float) (Math.sin(t * (1.9 + freq) + phase2) * 1.15);
                    rot = (float) (t * 1.45 * speedJitter + phase);
                }
                case ASH -> {
                    boolean isEmber = colorMix > 0.65f; // 35% 炽热火星，65% 暗炭灰片
                    if (isEmber) {
                        float hot = (float) unitDouble(h3 >>> 42);
                        r = 1.0f;
                        g = 0.36f + 0.46f * hot;
                        b = 0.06f + 0.14f * hot;
                        pulse = (float) (0.45 + 0.55 * (0.5 + 0.5 * Math.sin(t * (5.2 + freq * 3.0) + phase)));
                        size = preset.baseSize() * (0.58f + 0.48f * sizeScale);
                        aspectRatio = 1.85f; // 沿气流方向略拉长
                        glowing = true;
                        glowScale = 2.6f;
                        rot = (float) (Math.sin(t * 2.5 + phase) * 0.35);
                    } else {
                        // 深炭黑 / 烟灰不规则翻滚薄片
                        float shade = 0.14f + 0.20f * (colorMix / 0.65f);
                        r = shade;
                        g = shade * 0.95f;
                        b = shade * 0.93f;
                        aspectRatio = 2.35f; // 细长炭灰碎片
                        yawRad = (float) (t * (2.2 + freq * 1.4) + phase);
                        pitchRad = (float) (t * (1.7 + freq) + phase2);
                        rot = (float) (t * 2.6 + phase);
                    }
                }
                default -> {}
            }

            float alpha = Math.clamp(preset.baseAlpha() * edgeFade * pulse, 0.0f, 1.0f);
            if (alpha <= 0.01f) continue;

            out.add(new Particle(
                    worldX, worldY, worldZ,
                    size, r, g, b, alpha, rot,
                    preset.shape(), aspectRatio, pitchRad, yawRad, glowing, glowScale));
        }

        return out;
    }

    private static float edgeFadeFactor(double localCoord, double span) {
        double margin = span * 0.12;
        if (margin <= 1e-5) return 1.0f;
        double d = Math.min(localCoord, span - localCoord);
        if (d <= 0.0) return 0.0f;
        if (d >= margin) return 1.0f;
        double u = d / margin;
        return (float) (u * u * (3.0 - 2.0 * u));
    }

    private static double positiveMod(double value, double modulus) {
        double r = value % modulus;
        return r < 0.0 ? r + modulus : r;
    }

    private static long splitMix64(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static double unitDouble(long bits) {
        return ((bits & 0x1FFFFFL) / (double) 0x200000L);
    }
}
