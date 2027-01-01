package com.director.atmosphere;

import java.util.ArrayList;
import java.util.List;

/**
 * 纯数学确定性定点粒子发生器采样器（零 OpenGL / Minecraft 客户端依赖，支持无头单元测试）。
 *
 * <p>直接输出 {@link AmbientParticleField.Particle}，复用共享几何绘制原语
 * （径向柔光圆盘、三层发光球、3D 翻滚碎片与拉长火星），在实时预览、高清静帧 PNG 与 MP4 导出中严格一致。</p>
 */
public final class ParticleEmitterField {

    private static final double TWO_PI = Math.PI * 2.0;

    private ParticleEmitterField() {}

    /**
     * 采样给定配置与局部时间下的确定性粒子列表。
     *
     * @param cfg                 发生器参数
     * @param localTimeSeconds    相对于片段起点的局部时间（秒）；{@code < 0} 或超过片段范围时返回空
     * @param clipDurationSeconds 片段总时长（秒）
     */
    public static List<AmbientParticleField.Particle> sample(
            ParticleEmitterConfig cfg,
            double localTimeSeconds,
            double clipDurationSeconds) {
        if (cfg == null
                || !Double.isFinite(localTimeSeconds)
                || !Double.isFinite(clipDurationSeconds)
                || localTimeSeconds < 0.0
                || clipDurationSeconds <= 0.0
                || localTimeSeconds > clipDurationSeconds) {
            return List.of();
        }

        List<AmbientParticleField.Particle> raw = switch (cfg.preset()) {
            case FIREWORK -> sampleFirework(cfg, localTimeSeconds, clipDurationSeconds);
            case FOUNTAIN -> sampleFountain(cfg, localTimeSeconds, clipDurationSeconds);
            case EXPLOSION_DUST -> sampleExplosionDust(cfg, localTimeSeconds, clipDurationSeconds);
            case SPARK_BURST -> sampleSparkBurst(cfg, localTimeSeconds, clipDurationSeconds);
            case SMOKE_PLUME -> sampleSmokePlume(cfg, localTimeSeconds, clipDurationSeconds);
        };

        // 当关键帧将强度拉低至 < 0.35x 时，额外施加平滑透明度淡出，让 2.00x -> 0.05x 呈现自然的逐渐消失效果
        float intensity = cfg.intensity();
        if (intensity >= 0.35f || raw.isEmpty()) {
            return raw;
        }
        float u = Math.clamp((intensity - ParticleClipKeyframe.MIN_INTENSITY) / (0.35f - ParticleClipKeyframe.MIN_INTENSITY), 0.0f, 1.0f);
        float alphaMul = 0.08f + 0.92f * (u * u * (3.0f - 2.0f * u));
        List<AmbientParticleField.Particle> faded = new ArrayList<>(raw.size());
        for (AmbientParticleField.Particle p : raw) {
            faded.add(new AmbientParticleField.Particle(
                    p.x(), p.y(), p.z(), p.size(),
                    p.r(), p.g(), p.b(), p.alpha() * alphaMul,
                    p.rotationRad(), p.shape(), p.aspectRatio(),
                    p.pitchRad(), p.yawRad(), p.glowing(), p.glowScale()));
        }
        return faded;
    }

    // ==================== 1. 定点烟花 ====================

    private static List<AmbientParticleField.Particle> sampleFirework(
            ParticleEmitterConfig cfg, double t, double duration) {
        float scale = cfg.scale();
        float launchH = cfg.launchHeight() * scale;
        double burstTime = launchH > 0.25f
                ? Math.min(duration * 0.42, 0.30 + launchH * 0.036)
                : 0.0;

        float r1 = red(cfg.primaryColorRgb()), g1 = green(cfg.primaryColorRgb()), b1 = blue(cfg.primaryColorRgb());
        float r2 = red(cfg.secondaryColorRgb()), g2 = green(cfg.secondaryColorRgb()), b2 = blue(cfg.secondaryColorRgb());

        long baseSalt = cfg.seed() * 0x9E3779B97F4A7C15L ^ 0x51A1E1L;
        List<AmbientParticleField.Particle> out = new ArrayList<>(192);

        // 阶段 1：升空火箭 + 金色尾迹
        if (burstTime > 0.0 && t < burstTime) {
            double u = t / burstTime;
            // 匀减速上升到绽放顶点：h(u) = H * (1 - (1-u)^2)
            double curY = cfg.y() + launchH * (1.0 - (1.0 - u) * (1.0 - u));
            double wobbleX = Math.sin(t * 14.0 + cfg.seed()) * 0.14 * scale * u;
            double wobbleZ = Math.cos(t * 12.5 + cfg.seed() * 1.7) * 0.14 * scale * u;

            // 火箭亮芯
            out.add(new AmbientParticleField.Particle(
                    cfg.x() + wobbleX, curY, cfg.z() + wobbleZ,
                    0.13f * scale, 1.0f, 0.94f, 0.72f, 0.98f,
                    0f, AmbientParticlePreset.Shape.GLOW_ORB, 1.0f, 0f, 0f, true, 3.2f));

            // 尾迹火花
            int trailCount = Math.max(8, Math.round(20 * cfg.intensity()));
            for (int i = 1; i <= trailCount; i++) {
                double lag = i * 0.022;
                double tt = t - lag;
                if (tt < 0.0) break;
                double uu = tt / burstTime;
                double ty = cfg.y() + launchH * (1.0 - (1.0 - uu) * (1.0 - uu));
                long h = splitMix64(baseSalt ^ (i * 0xBF58476D1CE4E5B9L));
                double jx = (unitDouble(h) - 0.5) * 0.30 * scale * (i / (double) trailCount);
                double jz = (unitDouble(h >>> 21) - 0.5) * 0.30 * scale * (i / (double) trailCount);
                float fade = (float) Math.pow(1.0 - i / (double) (trailCount + 1), 1.4);
                out.add(new AmbientParticleField.Particle(
                        cfg.x() + wobbleX + jx, ty, cfg.z() + wobbleZ + jz,
                        0.07f * scale * (0.5f + 0.5f * fade),
                        1.0f, 0.72f, 0.28f, 0.85f * fade,
                        0f, AmbientParticlePreset.Shape.ASH_AND_EMBER, 1.8f, 0f, 0f, true, 2.2f));
            }
            return out;
        }

        // 阶段 2：绽放彩爆
        double dt = t - burstTime;
        double burstLife = Math.max(1.2, Math.min(3.2, duration - burstTime));
        if (dt > burstLife) return out;
        double lifeU = dt / burstLife;

        double bx = cfg.x();
        double by = cfg.y() + launchH;
        double bz = cfg.z();

        // 绽放瞬间中心闪光
        if (dt < 0.28) {
            float flashAlpha = (float) (1.0 - dt / 0.28);
            flashAlpha *= flashAlpha;
            out.add(new AmbientParticleField.Particle(
                    bx, by, bz,
                    (0.55f + (float) dt * 2.4f) * scale,
                    1.0f, 0.96f, 0.84f, flashAlpha * 0.85f,
                    0f, AmbientParticlePreset.Shape.GLOW_ORB, 1.0f, 0f, 0f, true, 3.8f));
        }

        int starCount = Math.max(24, Math.min(220, Math.round(110 * cfg.intensity())));
        double drag = 1.65;
        double gravity = 3.2 * scale;
        double dispFactor = (1.0 - Math.exp(-drag * dt)) / drag;
        double goldenAngle = Math.PI * (3.0 - Math.sqrt(5.0));

        for (int i = 0; i < starCount; i++) {
            long h0 = splitMix64(baseSalt ^ (i * 0xBF58476D1CE4E5B9L));
            long h1 = splitMix64(h0 ^ 0x94D049BB133111EBL);

            // Fibonacci 球面分布 + 随机壳层抖动，确保 360° 饱满均匀
            double yDir = 1.0 - (2.0 * (i + 0.5)) / starCount;
            double ringR = Math.sqrt(Math.max(0.0, 1.0 - yDir * yDir));
            double theta = goldenAngle * i + (unitDouble(h0) - 0.5) * 0.35;
            double dx = Math.cos(theta) * ringR;
            double dz = Math.sin(theta) * ringR;

            boolean innerShell = (i % 3 == 0);
            double speed = (innerShell ? 5.2 : 8.6) * scale * (0.82 + 0.34 * unitDouble(h0 >>> 21));
            double px = bx + dx * speed * dispFactor;
            double py = by + yDir * speed * dispFactor - 0.5 * gravity * dt * dt;
            double pz = bz + dz * speed * dispFactor;

            float colorMix = innerShell ? 1.0f : (float) (0.15 * unitDouble(h1));
            float r = r1 + (r2 - r1) * colorMix;
            float g = g1 + (g2 - g1) * colorMix;
            float b = b1 + (b2 - b1) * colorMix;

            // 尾端星雨闪烁 + 柔和消散
            double phase = unitDouble(h1 >>> 21) * TWO_PI;
            float twinkle = lifeU > 0.45
                    ? (float) (0.45 + 0.55 * Math.sin(dt * 22.0 + phase))
                    : 1.0f;
            float fade = (float) Math.pow(Math.max(0.0, 1.0 - lifeU), 1.35) * twinkle;
            if (fade <= 0.015f) continue;

            float size = (innerShell ? 0.085f : 0.105f) * scale * (0.55f + 0.45f * (1.0f - (float) lifeU));
            out.add(new AmbientParticleField.Particle(
                    px, py, pz, size, r, g, b, Math.min(1.0f, fade * 0.98f),
                    0f, AmbientParticlePreset.Shape.GLOW_ORB, 1.0f, 0f, 0f, true, 3.0f));

            // 短拖尾点增强烟花放射线条感
            if (dt > 0.06) {
                double dtPrev = Math.max(0.0, dt - 0.055);
                double dispPrev = (1.0 - Math.exp(-drag * dtPrev)) / drag;
                double tx = bx + dx * speed * dispPrev;
                double ty = by + yDir * speed * dispPrev - 0.5 * gravity * dtPrev * dtPrev;
                double tz = bz + dz * speed * dispPrev;
                out.add(new AmbientParticleField.Particle(
                        tx, ty, tz, size * 0.65f, r, g, b, fade * 0.48f,
                        0f, AmbientParticlePreset.Shape.SOFT_MOTE, 1.0f, 0f, 0f, false, 1.6f));
            }
        }
        return out;
    }

    // ==================== 2. 水景喷泉 ====================

    private static List<AmbientParticleField.Particle> sampleFountain(
            ParticleEmitterConfig cfg, double t, double duration) {
        float scale = cfg.scale();
        int count = Math.max(36, Math.min(280, Math.round(150 * cfg.intensity())));
        float r1 = red(cfg.primaryColorRgb()), g1 = green(cfg.primaryColorRgb()), b1 = blue(cfg.primaryColorRgb());
        float r2 = red(cfg.secondaryColorRgb()), g2 = green(cfg.secondaryColorRgb()), b2 = blue(cfg.secondaryColorRgb());

        long baseSalt = cfg.seed() * 0x9E3779B97F4A7C15L ^ 0xF007A1L;
        double gravity = 11.5 * scale;
        double jetSpeedBase = 7.8 * scale;
        List<AmbientParticleField.Particle> out = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            long h0 = splitMix64(baseSalt ^ (i * 0xBF58476D1CE4E5B9L));
            long h1 = splitMix64(h0 ^ 0x94D049BB133111EBL);

            double cycle = 1.25 + 0.65 * unitDouble(h0);
            double offset = unitDouble(h0 >>> 21) * cycle;
            // 确定性周期发射：在 [0, duration - 0.35] 内发射新水滴，尾段自然落完
            double emitIndex = Math.floor((t - offset) / cycle);
            double birth = emitIndex * cycle + offset;
            if (birth < 0.0 || birth > Math.max(0.0, duration - 0.25)) continue;

            double age = t - birth;
            if (age < 0.0 || age > cycle) continue;

            // 每次新发射混合 emitIndex 保证循环间自然随机且完全确定
            long hs = splitMix64(h1 ^ ((long) emitIndex * 0xD6E8FEB86659FD93L));
            double azim = unitDouble(hs) * TWO_PI;
            double spread = (0.12 + 0.28 * unitDouble(hs >>> 21)) * jetSpeedBase;
            double vy0 = jetSpeedBase * (0.82 + 0.32 * unitDouble(hs >>> 42));

            double px = cfg.x() + Math.cos(azim) * spread * age;
            double pz = cfg.z() + Math.sin(azim) * spread * age;
            double py = cfg.y() + vy0 * age - 0.5 * gravity * age * age;

            boolean splashed = false;
            float alpha;
            float size;
            float mix;
            if (py <= cfg.y() && age > 0.15) {
                // 落回喷口基面：化作白色水花雾散开淡出
                splashed = true;
                double hitTime = (2.0 * vy0) / gravity;
                double splashAge = Math.max(0.0, age - hitTime);
                if (splashAge > 0.35) continue;
                double splashU = splashAge / 0.35;
                py = cfg.y() + 0.06 + Math.sin(splashU * Math.PI) * 0.22 * scale;
                px = cfg.x() + Math.cos(azim) * (spread * hitTime + splashAge * 1.4 * scale);
                pz = cfg.z() + Math.sin(azim) * (spread * hitTime + splashAge * 1.4 * scale);
                alpha = (float) (0.72 * (1.0 - splashU));
                size = (0.10f + 0.14f * (float) splashU) * scale;
                mix = 0.85f;
            } else {
                double u = age / cycle;
                // 接近最高点时偏白水雾感，上升/下落段清澈水蓝
                double vyCur = vy0 - gravity * age;
                double crestFactor = Math.max(0.0, 1.0 - Math.abs(vyCur) / (jetSpeedBase * 0.55));
                mix = (float) (0.20 + 0.70 * crestFactor);
                alpha = (float) (0.82 * Math.min(1.0, age * 8.0) * (1.0 - 0.25 * u));
                size = (0.075f + 0.055f * (float) crestFactor) * scale;
            }

            float r = r1 + (r2 - r1) * mix;
            float g = g1 + (g2 - g1) * mix;
            float b = b1 + (b2 - b1) * mix;
            AmbientParticlePreset.Shape shape = splashed
                    ? AmbientParticlePreset.Shape.SOFT_MOTE
                    : AmbientParticlePreset.Shape.SOFT_POLLEN;
            out.add(new AmbientParticleField.Particle(
                    px, py, pz, size, r, g, b, Math.clamp(alpha, 0f, 1f),
                    0f, shape, 1.0f, 0f, 0f, false, splashed ? 2.1f : 1.75f));
        }
        return out;
    }

    // ==================== 3. 爆炸尘烟 ====================

    private static List<AmbientParticleField.Particle> sampleExplosionDust(
            ParticleEmitterConfig cfg, double t, double duration) {
        float scale = cfg.scale();
        double life = Math.max(1.2, Math.min(3.5, duration));
        if (t > life) return List.of();
        double u = t / life;

        float r1 = red(cfg.primaryColorRgb()), g1 = green(cfg.primaryColorRgb()), b1 = blue(cfg.primaryColorRgb());
        float r2 = red(cfg.secondaryColorRgb()), g2 = green(cfg.secondaryColorRgb()), b2 = blue(cfg.secondaryColorRgb());

        long baseSalt = cfg.seed() * 0x9E3779B97F4A7C15L ^ 0xE10510L;
        int ringCount = Math.max(20, Math.round(52 * cfg.intensity()));
        int debrisCount = Math.max(16, Math.round(44 * cfg.intensity()));
        int cloudCount = Math.max(14, Math.round(32 * cfg.intensity()));
        List<AmbientParticleField.Particle> out = new ArrayList<>(ringCount + debrisCount + cloudCount + 4);

        // 0. 瞬间爆燃微光
        if (t < 0.24) {
            float flash = (float) Math.pow(1.0 - t / 0.24, 1.6);
            out.add(new AmbientParticleField.Particle(
                    cfg.x(), cfg.y() + 0.35 * scale, cfg.z(),
                    (0.65f + (float) t * 3.0f) * scale,
                    1.0f, 0.56f, 0.16f, flash * 0.78f,
                    0f, AmbientParticlePreset.Shape.GLOW_ORB, 1.0f, 0f, 0f, true, 3.4f));
        }

        // 1. 地面高速冲击波尘环（指数减速 + 膨胀淡出）
        double ringDrag = 2.4;
        double ringDisp = (1.0 - Math.exp(-ringDrag * t)) / ringDrag;
        for (int i = 0; i < ringCount; i++) {
            long h = splitMix64(baseSalt ^ (i * 0xBF58476D1CE4E5B9L));
            double ang = (TWO_PI * i) / ringCount + (unitDouble(h) - 0.5) * 0.25;
            double speed = (5.8 + 3.4 * unitDouble(h >>> 21)) * scale;
            double px = cfg.x() + Math.cos(ang) * speed * ringDisp;
            double pz = cfg.z() + Math.sin(ang) * speed * ringDisp;
            double py = cfg.y() + (0.25 + 0.9 * u + 0.35 * unitDouble(h >>> 42)) * scale;

            float fade = (float) (Math.min(1.0, t * 10.0) * Math.pow(1.0 - u, 1.25));
            if (fade <= 0.015f) continue;
            float size = (0.22f + 0.58f * (float) Math.sqrt(u)) * scale;
            out.add(new AmbientParticleField.Particle(
                    px, py, pz, size, r1, g1, b1, fade * 0.62f,
                    0f, AmbientParticlePreset.Shape.SOFT_MOTE, 1.0f, 0f, 0f, false, 2.2f));
        }

        // 2. 3D 翻滚碎块（抛物线炸飞 + 地面反弹一次）
        double gravity = 13.5 * scale;
        for (int i = 0; i < debrisCount; i++) {
            long h0 = splitMix64(baseSalt ^ ((i + 500L) * 0x94D049BB133111EBL));
            long h1 = splitMix64(h0 ^ 0xD6E8FEB86659FD93L);
            double ang = unitDouble(h0) * TWO_PI;
            double hSpeed = (2.4 + 4.8 * unitDouble(h0 >>> 21)) * scale;
            double vSpeed = (4.2 + 5.6 * unitDouble(h0 >>> 42)) * scale;

            double px = cfg.x() + Math.cos(ang) * hSpeed * t;
            double pz = cfg.z() + Math.sin(ang) * hSpeed * t;
            double py = cfg.y() + vSpeed * t - 0.5 * gravity * t * t;

            // 地面轻弹一次
            double hit1 = (2.0 * vSpeed) / gravity;
            if (t > hit1) {
                double t2 = t - hit1;
                double v2 = vSpeed * 0.36;
                py = cfg.y() + Math.max(0.05, v2 * t2 - 0.5 * gravity * t2 * t2);
                px = cfg.x() + Math.cos(ang) * (hSpeed * hit1 + hSpeed * 0.35 * Math.min(t2, 0.5));
                pz = cfg.z() + Math.sin(ang) * (hSpeed * hit1 + hSpeed * 0.35 * Math.min(t2, 0.5));
            }

            float fade = (float) Math.pow(Math.max(0.0, 1.0 - u), 0.9);
            float size = (0.09f + 0.09f * (float) unitDouble(h1)) * scale;
            float yaw = (float) (t * (5.0 + 4.0 * unitDouble(h1 >>> 21)));
            float pitch = (float) (t * (4.0 + 5.0 * unitDouble(h1 >>> 42)));
            out.add(new AmbientParticleField.Particle(
                    px, py, pz, size, r2, g2, b2, fade * 0.92f,
                    yaw * 0.7f, AmbientParticlePreset.Shape.ASH_AND_EMBER,
                    1.5f, pitch, yaw, false, 1.0f));
        }

        // 3. 中心厚重翻腾烟尘云
        for (int i = 0; i < cloudCount; i++) {
            long h = splitMix64(baseSalt ^ ((i + 1200L) * 0xA0761D6478BD642FL));
            double ang = unitDouble(h) * TWO_PI;
            double rad = (0.4 + 2.2 * unitDouble(h >>> 21)) * scale * Math.sqrt(u);
            double rise = (0.8 + 2.8 * unitDouble(h >>> 42)) * scale * Math.pow(u, 0.75);
            double px = cfg.x() + Math.cos(ang) * rad;
            double py = cfg.y() + 0.3 * scale + rise;
            double pz = cfg.z() + Math.sin(ang) * rad;

            float mix = (float) (0.25 + 0.35 * unitDouble(h >>> 10));
            float r = r1 + (r2 - r1) * mix;
            float g = g1 + (g2 - g1) * mix;
            float b = b1 + (b2 - b1) * mix;
            float fade = (float) (Math.min(1.0, t * 6.0) * Math.pow(1.0 - u, 1.1));
            float size = (0.35f + 0.85f * (float) u) * scale;
            out.add(new AmbientParticleField.Particle(
                    px, py, pz, size, r, g, b, fade * 0.56f,
                    0f, AmbientParticlePreset.Shape.SOFT_MOTE, 1.0f, 0f, 0f, false, 2.3f));
        }
        return out;
    }

    // ==================== 4. 定向火花 / 冷烟花 ====================

    private static List<AmbientParticleField.Particle> sampleSparkBurst(
            ParticleEmitterConfig cfg, double t, double duration) {
        float scale = cfg.scale();
        int count = Math.max(32, Math.min(260, Math.round(130 * cfg.intensity())));
        float r1 = red(cfg.primaryColorRgb()), g1 = green(cfg.primaryColorRgb()), b1 = blue(cfg.primaryColorRgb());
        float r2 = red(cfg.secondaryColorRgb()), g2 = green(cfg.secondaryColorRgb()), b2 = blue(cfg.secondaryColorRgb());

        // 根据 yaw/pitch 计算发射主轴方向
        double yawRad = Math.toRadians(cfg.yaw());
        double pitchRad = Math.toRadians(cfg.pitch());
        double dirX = -Math.sin(yawRad) * Math.cos(pitchRad);
        double dirY = -Math.sin(pitchRad);
        double dirZ = Math.cos(yawRad) * Math.cos(pitchRad);

        // 构造垂直正交基 (uAxis, vAxis)
        double refX = Math.abs(dirY) > 0.92 ? 1.0 : 0.0;
        double refY = Math.abs(dirY) > 0.92 ? 0.0 : 1.0;
        double refZ = 0.0;
        double ux = refY * dirZ - refZ * dirY;
        double uy = refZ * dirX - refX * dirZ;
        double uz = refX * dirY - refY * dirX;
        double uLen = Math.hypot(ux, Math.hypot(uy, uz));
        if (uLen > 1e-6) { ux /= uLen; uy /= uLen; uz /= uLen; }
        double vx = dirY * uz - dirZ * uy;
        double vy = dirZ * ux - dirX * uz;
        double vz = dirX * uy - dirY * ux;

        long baseSalt = cfg.seed() * 0x9E3779B97F4A7C15L ^ 0x5A8B1CL;
        double gravity = 10.5 * scale;
        List<AmbientParticleField.Particle> out = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            long h0 = splitMix64(baseSalt ^ (i * 0xBF58476D1CE4E5B9L));
            long h1 = splitMix64(h0 ^ 0x94D049BB133111EBL);

            double cycle = 0.55 + 0.55 * unitDouble(h0);
            double offset = unitDouble(h0 >>> 21) * cycle;
            double emitIdx = Math.floor((t - offset) / cycle);
            double birth = emitIdx * cycle + offset;
            if (birth < 0.0 || birth > Math.max(0.0, duration - 0.15)) continue;

            double age = t - birth;
            if (age < 0.0 || age > cycle) continue;
            double lifeU = age / cycle;

            long hs = splitMix64(h1 ^ ((long) emitIdx * 0xD6E8FEB86659FD93L));
            double coneAng = unitDouble(hs) * TWO_PI;
            double coneR = 0.24 * Math.sqrt(unitDouble(hs >>> 21));
            double speed = (5.5 + 4.8 * unitDouble(hs >>> 42)) * scale;

            double sdx = dirX + (ux * Math.cos(coneAng) + vx * Math.sin(coneAng)) * coneR;
            double sdy = dirY + (uy * Math.cos(coneAng) + vy * Math.sin(coneAng)) * coneR;
            double sdz = dirZ + (uz * Math.cos(coneAng) + vz * Math.sin(coneAng)) * coneR;

            double px = cfg.x() + sdx * speed * age;
            double py = cfg.y() + sdy * speed * age - 0.5 * gravity * age * age;
            double pz = cfg.z() + sdz * speed * age;
            if (py < cfg.y()) {
                py = cfg.y() + Math.abs(py - cfg.y()) * 0.35;
            }

            float fade = (float) Math.pow(1.0 - lifeU, 1.3);
            float hot = (float) Math.max(0.0, 1.0 - lifeU * 1.4);
            float r = r1 + (r2 - r1) * hot;
            float g = g1 + (g2 - g1) * hot;
            float b = b1 + (b2 - b1) * hot;
            float size = (0.06f + 0.045f * hot) * scale;
            out.add(new AmbientParticleField.Particle(
                    px, py, pz, size, r, g, b, fade * 0.96f,
                    (float) (coneAng * 0.35),
                    AmbientParticlePreset.Shape.ASH_AND_EMBER,
                    2.2f, 0f, 0f, true, 2.5f));
        }
        return out;
    }

    // ==================== 5. 持续烟柱 ====================

    private static List<AmbientParticleField.Particle> sampleSmokePlume(
            ParticleEmitterConfig cfg, double t, double duration) {
        float scale = cfg.scale();
        int count = Math.max(20, Math.min(140, Math.round(64 * cfg.intensity())));
        float r1 = red(cfg.primaryColorRgb()), g1 = green(cfg.primaryColorRgb()), b1 = blue(cfg.primaryColorRgb());
        float r2 = red(cfg.secondaryColorRgb()), g2 = green(cfg.secondaryColorRgb()), b2 = blue(cfg.secondaryColorRgb());

        long baseSalt = cfg.seed() * 0x9E3779B97F4A7C15L ^ 0x530C3L;
        List<AmbientParticleField.Particle> out = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            long h0 = splitMix64(baseSalt ^ (i * 0xBF58476D1CE4E5B9L));
            long h1 = splitMix64(h0 ^ 0x94D049BB133111EBL);

            double cycle = 2.6 + 1.8 * unitDouble(h0);
            double offset = unitDouble(h0 >>> 21) * cycle;
            double emitIdx = Math.floor((t - offset) / cycle);
            double birth = emitIdx * cycle + offset;
            if (birth < 0.0 || birth > Math.max(0.0, duration - 0.5)) continue;

            double age = t - birth;
            if (age < 0.0 || age > cycle) continue;
            double u = age / cycle;

            long hs = splitMix64(h1 ^ ((long) emitIdx * 0xD6E8FEB86659FD93L));
            double phase = unitDouble(hs) * TWO_PI;
            double riseSpeed = (1.5 + 0.9 * unitDouble(hs >>> 21)) * scale;
            double spread = (0.25 + 1.45 * u) * scale;

            double px = cfg.x() + Math.sin(age * 1.15 + phase) * spread;
            double py = cfg.y() + riseSpeed * age;
            double pz = cfg.z() + Math.cos(age * 0.95 + phase * 1.3) * spread;

            float mix = (float) (0.25 + 0.55 * u);
            float r = r1 + (r2 - r1) * mix;
            float g = g1 + (g2 - g1) * mix;
            float b = b1 + (b2 - b1) * mix;

            float fadeIn = (float) Math.min(1.0, u * 5.0);
            float fadeOut = (float) Math.pow(1.0 - u, 1.35);
            float alpha = fadeIn * fadeOut * 0.54f;
            if (alpha <= 0.01f) continue;

            float size = (0.24f + 0.72f * (float) u) * scale;
            out.add(new AmbientParticleField.Particle(
                    px, py, pz, size, r, g, b, alpha,
                    0f, AmbientParticlePreset.Shape.SOFT_MOTE, 1.0f, 0f, 0f, false, 2.35f));
        }
        return out;
    }

    private static float red(int rgb) { return ((rgb >> 16) & 0xFF) / 255.0f; }
    private static float green(int rgb) { return ((rgb >> 8) & 0xFF) / 255.0f; }
    private static float blue(int rgb) { return (rgb & 0xFF) / 255.0f; }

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
