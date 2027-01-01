package com.director.atmosphere;

import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯数学确定性 3D 环境粒子场采样器（零 OpenGL/Minecraft 客户端依赖，支持无头单元测试）。
 *
 * <p>核心特性：</p>
 * <ul>
 *   <li>任意时间 {@code timeSeconds} 下的粒子位置、尺寸、色相与闪烁透明度均为纯函数，无帧间状态累积；</li>
 *   <li>支持两种区域模式：跟随相机无限世界平铺（粒子锚定世界空间不随镜头拖拽）与自定义区域盒；</li>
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
            float rotationRad
    ) {}

    private AmbientParticleField() {}

    /**
     * 采样给定时间点、区域盒与风场下的确定性粒子列表。
     *
     * @param preset         环境粒子预设（{@code null} 或 {@link AmbientParticlePreset#NONE} 返回空）
     * @param density01      密度 [0, 1]
     * @param windSpeed      风速倍率 [0, 3]
     * @param windDirDeg     风向角度（0°=+X, 90°=+Z）
     * @param timeSeconds    确定性时间线时刻（秒）
     * @param boxCenter      区域中心（跟随相机模式下为相机坐标，粒子仍锚定世界坐标循环平铺）
     * @param boxHalfExtents 区域半尺寸（X/Y/Z，均 > 0）
     * @param followCamera   true = 世界空间无限平铺围绕相机；false = 严格限定在固定世界区域盒内
     * @param maxParticles   密度=1 时的上限粒子数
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
        double windVx = Math.cos(windRad) * safeWind * 1.45;
        double windVz = Math.sin(windRad) * safeWind * 1.45;

        int count = Math.max(1, Math.min(maxParticles, Math.round(safeDensity * maxParticles)));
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

            double u0 = unitDouble(h0);
            double v0 = unitDouble(h0 >>> 21);
            double w0 = unitDouble(h0 >>> 42);
            double phase = unitDouble(h1) * Math.PI * 2.0;
            double speedJitter = 0.65 + 0.70 * unitDouble(h1 >>> 21);
            float sizeScale = 0.70f + 0.65f * (float) unitDouble(h1 >>> 42);
            float colorMix = (float) unitDouble(h2);
            double freq = 0.55 + 0.85 * unitDouble(h2 >>> 21);

            double t = timeSeconds;
            double swayAmp = preset.swayAmplitude();
            double driftX = windVx * speedJitter * t + Math.sin(t * freq + phase) * swayAmp;
            double driftY = preset.verticalVelocity() * speedJitter * t + Math.cos(t * freq * 0.73 + phase * 1.3) * (swayAmp * 0.45);
            double driftZ = windVz * speedJitter * t + Math.cos(t * freq * 0.89 + phase * 0.7) * swayAmp;

            double worldX;
            double worldY;
            double worldZ;
            if (followCamera) {
                // World-space anchored periodic tiling around the camera window
                worldX = minX + positiveMod(u0 * spanX + driftX - minX, spanX);
                worldY = minY + positiveMod(v0 * spanY + driftY - minY, spanY);
                worldZ = minZ + positiveMod(w0 * spanZ + driftZ - minZ, spanZ);
            } else {
                worldX = minX + positiveMod(u0 * spanX + driftX, spanX);
                worldY = minY + positiveMod(v0 * spanY + driftY, spanY);
                worldZ = minZ + positiveMod(w0 * spanZ + driftZ, spanZ);
            }

            // Soft 12% edge fade on all 6 faces of the volume box
            float edgeFade = edgeFadeFactor(worldX - minX, spanX)
                    * edgeFadeFactor(worldY - minY, spanY)
                    * edgeFadeFactor(worldZ - minZ, spanZ);
            if (edgeFade <= 0.01f) continue;

            float pulse = 1.0f;
            if (preset == AmbientParticlePreset.FIREFLIES) {
                double s = 0.5 + 0.5 * Math.sin(t * (1.8 + freq) + phase * 2.0);
                pulse = (float) (0.18 + 0.82 * s * s);
            } else if (preset == AmbientParticlePreset.ASH) {
                // ~30% glowing embers, ~70% dark charcoal ash
                colorMix = colorMix > 0.70f ? 1.0f : 0.0f;
                if (colorMix > 0.5f) {
                    pulse = (float) (0.65 + 0.35 * Math.sin(t * 4.5 + phase));
                }
            }

            float r = r1 + (r2 - r1) * colorMix;
            float g = g1 + (g2 - g1) * colorMix;
            float b = b1 + (b2 - b1) * colorMix;
            float alpha = Math.clamp(preset.baseAlpha() * edgeFade * pulse, 0.0f, 1.0f);
            float size = preset.baseSize() * sizeScale;
            float rot = preset == AmbientParticlePreset.FALLING_LEAVES
                    ? (float) (t * 1.8 * speedJitter + phase)
                    : (float) (phase * 0.5);

            out.add(new Particle(worldX, worldY, worldZ, size, r, g, b, alpha, rot));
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
