package com.director.atmosphere;

/**
 * 不可变定点粒子发生器参数配置（支持 Gson 直接持久化与 Undo/Redo 快照）。
 */
public record ParticleEmitterConfig(
        ParticleEmitterPreset preset,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        float scale,
        float intensity,
        float launchHeight,
        int primaryColorRgb,
        int secondaryColorRgb,
        int seed
) {
    public ParticleEmitterConfig {
        preset = preset == null ? ParticleEmitterPreset.FIREWORK : preset;
        x = Double.isFinite(x) ? Math.clamp(x, -30_000_000.0, 30_000_000.0) : 0.0;
        y = Double.isFinite(y) ? Math.clamp(y, -2048.0, 4096.0) : 64.0;
        z = Double.isFinite(z) ? Math.clamp(z, -30_000_000.0, 30_000_000.0) : 0.0;
        yaw = Float.isFinite(yaw) ? yaw : 0.0f;
        pitch = Float.isFinite(pitch) ? Math.clamp(pitch, -90.0f, 90.0f) : -90.0f;
        scale = Float.isFinite(scale) ? Math.clamp(scale, 0.25f, 4.0f) : 1.0f;
        intensity = Float.isFinite(intensity) ? Math.clamp(intensity, ParticleClipKeyframe.MIN_INTENSITY, ParticleClipKeyframe.MAX_INTENSITY) : 1.0f;
        launchHeight = Float.isFinite(launchHeight) ? Math.clamp(launchHeight, 0.0f, 40.0f) : preset.defaultLaunchHeight();
        primaryColorRgb = primaryColorRgb < 0 ? preset.defaultPrimaryRgb() : (primaryColorRgb & 0xFFFFFF);
        secondaryColorRgb = secondaryColorRgb < 0 ? preset.defaultSecondaryRgb() : (secondaryColorRgb & 0xFFFFFF);
    }

    public static ParticleEmitterConfig defaults(ParticleEmitterPreset preset, double x, double y, double z, int seed) {
        ParticleEmitterPreset safe = preset == null ? ParticleEmitterPreset.FIREWORK : preset;
        return new ParticleEmitterConfig(
                safe, x, y, z,
                0.0f, -90.0f,
                1.0f, 1.0f,
                safe.defaultLaunchHeight(),
                safe.defaultPrimaryRgb(),
                safe.defaultSecondaryRgb(),
                seed);
    }

    public ParticleEmitterConfig withPreset(ParticleEmitterPreset next, boolean applyDefaultPalette) {
        ParticleEmitterPreset safe = next == null ? ParticleEmitterPreset.FIREWORK : next;
        int pRgb = applyDefaultPalette ? safe.defaultPrimaryRgb() : primaryColorRgb;
        int sRgb = applyDefaultPalette ? safe.defaultSecondaryRgb() : secondaryColorRgb;
        float nextLaunch = safe == ParticleEmitterPreset.FIREWORK
                ? (launchHeight > 0.01f ? launchHeight : safe.defaultLaunchHeight())
                : 0.0f;
        return new ParticleEmitterConfig(safe, x, y, z, yaw, pitch, scale, intensity, nextLaunch, pRgb, sRgb, seed);
    }

    public ParticleEmitterConfig withPosition(double nx, double ny, double nz) {
        return new ParticleEmitterConfig(preset, nx, ny, nz, yaw, pitch, scale, intensity, launchHeight, primaryColorRgb, secondaryColorRgb, seed);
    }

    public ParticleEmitterConfig withDirection(float nYaw, float nPitch) {
        return new ParticleEmitterConfig(preset, x, y, z, nYaw, nPitch, scale, intensity, launchHeight, primaryColorRgb, secondaryColorRgb, seed);
    }

    public ParticleEmitterConfig withScale(float nScale) {
        return new ParticleEmitterConfig(preset, x, y, z, yaw, pitch, nScale, intensity, launchHeight, primaryColorRgb, secondaryColorRgb, seed);
    }

    public ParticleEmitterConfig withIntensity(float nIntensity) {
        return new ParticleEmitterConfig(preset, x, y, z, yaw, pitch, scale, nIntensity, launchHeight, primaryColorRgb, secondaryColorRgb, seed);
    }

    public ParticleEmitterConfig withLaunchHeight(float nLaunchHeight) {
        return new ParticleEmitterConfig(preset, x, y, z, yaw, pitch, scale, intensity, nLaunchHeight, primaryColorRgb, secondaryColorRgb, seed);
    }

    public ParticleEmitterConfig withColors(int primaryRgb, int secondaryRgb) {
        return new ParticleEmitterConfig(preset, x, y, z, yaw, pitch, scale, intensity, launchHeight, primaryRgb, secondaryRgb, seed);
    }

    public ParticleEmitterConfig withSeed(int nSeed) {
        return new ParticleEmitterConfig(preset, x, y, z, yaw, pitch, scale, intensity, launchHeight, primaryColorRgb, secondaryColorRgb, nSeed);
    }
}
