package com.director.core.animation;

import com.director.core.animation.WholeContainerAnimationConfig.DustPreset;
import com.director.timeline.playback.TimelineSamplingContext;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

/**
 * Pure, deterministic multi-wave cinematic particle burst sampler for whole-container animations.
 * <p>
 * Plan A: achieves dramatic scale and weight for large assemblies using:
 * <ul>
 *   <li>Volume-adaptive particle scaling ({@code 1.0x .. 2.6x}) based on assembly block count &amp; footprint</li>
 *   <li>Multi-stage timed waves (instant flash/debris -> ground shock dust -> towering rolling plumes)</li>
 *   <li>Tinted, upscaled vanilla particles ({@code FLASH}, {@code POOF}, {@code CAMPFIRE_SIGNAL_SMOKE},
 *       upscaled {@code BlockDustParticle}, {@code END_ROD}/{@code FIREWORK})</li>
 * </ul>
 * 100% compatible with Sodium/Iris shaders and {@link com.director.core.animation.effect.BlockParticleBudget}.
 */
public final class WholeContainerCinematicBurst {

    public static final int MAX_TOTAL_PARTICLES = 1024;

    public enum Layer {
        FLASH,
        HEAVY_SMOKE,
        ROLLING_PLUME,
        LARGE_DEBRIS,
        SPARK
    }

    public record BurstParticle(
            Layer layer,
            BlockPos source,
            double x, double y, double z,
            double vx, double vy, double vz,
            float scale,
            int maxAgeTicks,
            float r, float g, float b,
            float alpha) {}

    public record Wave(float delaySeconds, List<BurstParticle> particles) {}

    private record Edge(BlockPos source, Direction direction) {}

    private WholeContainerCinematicBurst() {}

    public static boolean isCinematicPreset(DustPreset preset) {
        return preset == DustPreset.ROLLING_SMOKE
                || preset == DustPreset.COLOSSAL_IMPACT
                || preset == DustPreset.ENERGY_SURGE;
    }

    /**
     * Computes a bounded volume multiplier so large buildings produce proportionally larger smoke
     * plumes and launch velocities while small containers remain tasteful.
     */
    public static float computeVolumeScale(int blockCount, int footprintSize) {
        double vol = 1.0 + Math.log1p(Math.max(1, blockCount)) * 0.20 + Math.log1p(Math.max(1, footprintSize)) * 0.08;
        return (float) Math.clamp(vol, 1.0, 2.6);
    }

    public static List<Wave> buildWaves(List<BlockPos> blocks, WholeContainerAnimationConfig settings, long seed) {
        if (!TimelineSamplingContext.current().allowsParticles()
                || blocks == null || blocks.isEmpty()
                || settings == null || !settings.isDustEnabled()
                || settings.getDustIntensity() <= 0f) {
            return List.of();
        }
        DustPreset preset = settings.getDustPreset();
        if (!isCinematicPreset(preset)) {
            return List.of();
        }

        // Deterministic ordering independent of HashSet iteration
        List<BlockPos> sorted = blocks.stream()
                .sorted(Comparator.comparingLong(BlockPos::asLong))
                .toList();
        var occupied = new HashSet<>(sorted);

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos p : sorted) {
            if (p.getX() < minX) minX = p.getX();
            if (p.getY() < minY) minY = p.getY();
            if (p.getZ() < minZ) minZ = p.getZ();
            if (p.getX() > maxX) maxX = p.getX();
            if (p.getY() > maxY) maxY = p.getY();
            if (p.getZ() > maxZ) maxZ = p.getZ();
        }

        final int bottomY = minY;
        List<BlockPos> footprint = new ArrayList<>();
        List<Edge> bottomEdges = new ArrayList<>();
        List<Edge> allExteriorEdges = new ArrayList<>();
        for (BlockPos p : sorted) {
            boolean isBottom = p.getY() == bottomY;
            if (isBottom) footprint.add(p);
            for (Direction dir : Direction.Type.HORIZONTAL) {
                if (!occupied.contains(p.offset(dir))) {
                    Edge e = new Edge(p, dir);
                    allExteriorEdges.add(e);
                    if (isBottom) bottomEdges.add(e);
                }
            }
        }
        if (bottomEdges.isEmpty()) {
            for (BlockPos p : footprint) bottomEdges.add(new Edge(p, Direction.NORTH));
        }
        if (allExteriorEdges.isEmpty()) {
            allExteriorEdges.addAll(bottomEdges);
        }

        double centerX = (minX + maxX + 1.0) * 0.5;
        double centerZ = (minZ + maxZ + 1.0) * 0.5;
        double heightSpan = Math.max(1.0, (maxY - minY + 1.0));
        float volumeScale = computeVolumeScale(sorted.size(), footprint.size());
        float intensity = settings.getDustIntensity();
        double spread = Math.max(0.25, settings.getDustSpread());
        float debrisRatio = settings.getDebrisRatio();

        float intensityScale = 0.72f + 0.16f * Math.min(5.0f, intensity);
        float effectiveScale = volumeScale * intensityScale;

        Random rng = new Random(seed ^ (preset.ordinal() * 0x9E3779B97F4A7C15L));

        List<Wave> rawWaves = switch (preset) {
            case ROLLING_SMOKE -> buildRollingSmoke(
                    bottomEdges, allExteriorEdges, bottomY, heightSpan, effectiveScale, intensity, spread, rng);
            case COLOSSAL_IMPACT -> buildColossalImpact(
                    bottomEdges, allExteriorEdges, centerX, bottomY, centerZ, heightSpan, effectiveScale, intensity, spread, debrisRatio, rng);
            case ENERGY_SURGE -> buildEnergySurge(
                    bottomEdges, allExteriorEdges, centerX, bottomY, centerZ, heightSpan, effectiveScale, intensity, spread, rng);
            default -> List.of();
        };
        return applyDurationScale(rawWaves, settings.getEffectDuration());
    }

    private static List<Wave> applyDurationScale(List<Wave> waves, float effectDurationSeconds) {
        float ratio = effectDurationSeconds / 1.5f;
        if (Math.abs(ratio - 1.0f) < 1e-3f || waves.isEmpty()) {
            return waves;
        }
        float delayScale = Math.clamp(ratio, 0.30f, 2.50f);
        float ageScale = Math.clamp(ratio, 0.35f, 3.00f);
        List<Wave> scaled = new ArrayList<>(waves.size());
        for (Wave wave : waves) {
            List<BurstParticle> adjusted = new ArrayList<>(wave.particles().size());
            for (BurstParticle p : wave.particles()) {
                int newAge = p.layer() == Layer.FLASH
                        ? Math.clamp(Math.round(p.maxAgeTicks() * Math.clamp(ratio, 0.6f, 1.8f)), 5, 18)
                        : Math.max(8, Math.round(p.maxAgeTicks() * ageScale));
                adjusted.add(new BurstParticle(
                        p.layer(), p.source(), p.x(), p.y(), p.z(), p.vx(), p.vy(), p.vz(),
                        p.scale(), newAge, p.r(), p.g(), p.b(), p.alpha()));
            }
            scaled.add(new Wave(wave.delaySeconds() * delayScale, List.copyOf(adjusted)));
        }
        return List.copyOf(scaled);
    }

    private static List<Wave> buildRollingSmoke(
            List<Edge> bottomEdges, List<Edge> exteriorEdges,
            int bottomY, double heightSpan, float volumeScale, float intensity, double spread, Random rng) {

        int totalBudget = scaledCount(bottomEdges.size(), intensity, 22.0, 48, MAX_TOTAL_PARTICLES);
        int w0 = Math.max(12, (int) (totalBudget * 0.28));
        int w1 = Math.max(16, (int) (totalBudget * 0.32));
        int w2 = Math.max(12, (int) (totalBudget * 0.24));
        int w3 = Math.max(8, totalBudget - w0 - w1 - w2);

        List<Wave> waves = new ArrayList<>(4);

        // Wave 0 (0.00s): Dense low-altitude outward blast smoke
        List<BurstParticle> p0 = new ArrayList<>(w0);
        for (int i = 0; i < w0; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.45 + spread * (0.35 + rng.nextDouble() * 0.65);
            double tan = (rng.nextDouble() - 0.5) * 1.1;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            float scale = (2.2f + rng.nextFloat() * 1.4f) * volumeScale;
            float tint = 0.74f + rng.nextFloat() * 0.14f;
            p0.add(new BurstParticle(
                    Layer.HEAVY_SMOKE, e.source(),
                    e.source().getX() + 0.5 + dx * 0.45,
                    bottomY + 0.15 + rng.nextDouble() * 0.6,
                    e.source().getZ() + 0.5 + dz * 0.45,
                    dx * 0.22, 0.05 + rng.nextDouble() * 0.09, dz * 0.22,
                    scale, 45 + rng.nextInt(30),
                    tint, tint * 0.97f, tint * 0.92f, 0.92f));
        }
        waves.add(new Wave(0.00f, List.copyOf(p0)));

        // Wave 1 (0.10s): Billowing wall of rolling plumes pushing outward & upward
        List<BurstParticle> p1 = new ArrayList<>(w1);
        for (int i = 0; i < w1; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.70 + spread * (0.55 + rng.nextDouble() * 0.75);
            double tan = (rng.nextDouble() - 0.5) * 1.4;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            float scale = (2.8f + rng.nextFloat() * 1.7f) * volumeScale;
            float tint = 0.66f + rng.nextFloat() * 0.16f;
            p1.add(new BurstParticle(
                    Layer.ROLLING_PLUME, e.source(),
                    e.source().getX() + 0.5 + dx * 0.65,
                    bottomY + 0.30 + rng.nextDouble() * Math.min(2.2, heightSpan * 0.45),
                    e.source().getZ() + 0.5 + dz * 0.65,
                    dx * 0.16, 0.08 + rng.nextDouble() * 0.10, dz * 0.16,
                    scale, 65 + rng.nextInt(40),
                    tint, tint * 0.97f, tint * 0.93f, 0.88f));
        }
        waves.add(new Wave(0.10f, List.copyOf(p1)));

        // Wave 2 (0.22s): Secondary rolling surge climbing higher around perimeter
        List<BurstParticle> p2 = new ArrayList<>(w2);
        for (int i = 0; i < w2; i++) {
            Edge e = exteriorEdges.get(rng.nextInt(exteriorEdges.size()));
            double out = 0.90 + spread * (0.65 + rng.nextDouble() * 0.85);
            double tan = (rng.nextDouble() - 0.5) * 1.5;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            float scale = (2.6f + rng.nextFloat() * 1.6f) * volumeScale;
            float tint = 0.62f + rng.nextFloat() * 0.16f;
            p2.add(new BurstParticle(
                    Layer.ROLLING_PLUME, e.source(),
                    e.source().getX() + 0.5 + dx * 0.75,
                    e.source().getY() + 0.35 + rng.nextDouble() * 0.9,
                    e.source().getZ() + 0.5 + dz * 0.75,
                    dx * 0.12, 0.09 + rng.nextDouble() * 0.11, dz * 0.12,
                    scale, 70 + rng.nextInt(45),
                    tint, tint * 0.98f, tint * 0.95f, 0.78f));
        }
        waves.add(new Wave(0.22f, List.copyOf(p2)));

        // Wave 3 (0.38s): Lingering rising clouds
        List<BurstParticle> p3 = new ArrayList<>(w3);
        for (int i = 0; i < w3; i++) {
            Edge e = exteriorEdges.get(rng.nextInt(exteriorEdges.size()));
            double out = 1.0 + spread * (0.75 + rng.nextDouble() * 0.9);
            double dx = e.direction().getOffsetX() * out;
            double dz = e.direction().getOffsetZ() * out;
            float scale = (2.4f + rng.nextFloat() * 1.4f) * volumeScale;
            float tint = 0.72f + rng.nextFloat() * 0.14f;
            p3.add(new BurstParticle(
                    Layer.ROLLING_PLUME, e.source(),
                    e.source().getX() + 0.5 + dx * 0.85,
                    bottomY + 0.6 + rng.nextDouble() * Math.min(3.5, heightSpan * 0.7),
                    e.source().getZ() + 0.5 + dz * 0.85,
                    dx * 0.08, 0.07 + rng.nextDouble() * 0.08, dz * 0.08,
                    scale, 65 + rng.nextInt(40),
                    tint, tint * 0.98f, tint * 0.96f, 0.65f));
        }
        waves.add(new Wave(0.38f, List.copyOf(p3)));

        return List.copyOf(waves);
    }

    private static List<Wave> buildColossalImpact(
            List<Edge> bottomEdges, List<Edge> exteriorEdges,
            double centerX, int bottomY, double centerZ, double heightSpan,
            float volumeScale, float intensity, double spread, float debrisRatio, Random rng) {

        int totalBudget = scaledCount(bottomEdges.size() + exteriorEdges.size() / 2, intensity, 26.0, 64, MAX_TOTAL_PARTICLES);
        int flashCount = Math.clamp((int) (4 + Math.sqrt(bottomEdges.size()) * 1.4 * Math.min(2.0f, intensity)), 4, 24);
        int remaining = Math.max(24, totalBudget - flashCount);
        int debrisTotal = Math.max(8, (int) (remaining * Math.clamp(debrisRatio * 0.55f, 0.12f, 0.50f)));
        int sparkTotal = Math.max(8, (int) (remaining * 0.14f));
        int smokeTotal = Math.max(16, remaining - debrisTotal - sparkTotal);

        List<Wave> waves = new ArrayList<>(4);

        // Wave 0 (0.00s): Blinding impact flash + primary high-velocity debris + shock sparks
        List<BurstParticle> p0 = new ArrayList<>(flashCount + (debrisTotal * 2 / 3) + sparkTotal);
        // Center flash
        p0.add(new BurstParticle(
                Layer.FLASH, bottomEdges.getFirst().source(),
                centerX, bottomY + Math.min(1.5, heightSpan * 0.3), centerZ,
                0, 0, 0, 4.2f * volumeScale, 8, 1.0f, 0.95f, 0.82f, 0.95f));
        for (int i = 1; i < flashCount; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.5 + spread * 0.45 * rng.nextDouble();
            p0.add(new BurstParticle(
                    Layer.FLASH, e.source(),
                    e.source().getX() + 0.5 + e.direction().getOffsetX() * out,
                    bottomY + 0.4 + rng.nextDouble() * 0.8,
                    e.source().getZ() + 0.5 + e.direction().getOffsetZ() * out,
                    0, 0, 0, (2.6f + rng.nextFloat() * 1.8f) * volumeScale, 7 + rng.nextInt(4),
                    1.0f, 0.94f, 0.78f, 0.90f));
        }

        int primaryDebris = (debrisTotal * 2) / 3;
        for (int i = 0; i < primaryDebris; i++) {
            Edge e = exteriorEdges.get(rng.nextInt(exteriorEdges.size()));
            double out = 0.55 + spread * (0.45 + rng.nextDouble() * 0.85);
            double tan = (rng.nextDouble() - 0.5) * 1.2;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            p0.add(new BurstParticle(
                    Layer.LARGE_DEBRIS, e.source(),
                    e.source().getX() + 0.5 + dx * 0.35,
                    e.source().getY() + 0.2 + rng.nextDouble() * 0.7,
                    e.source().getZ() + 0.5 + dz * 0.35,
                    dx * (0.28 + rng.nextDouble() * 0.22),
                    0.28 + rng.nextDouble() * 0.38 * Math.min(1.6, volumeScale),
                    dz * (0.28 + rng.nextDouble() * 0.22),
                    1.6f + rng.nextFloat() * 1.2f,
                    35 + rng.nextInt(30),
                    1.0f, 1.0f, 1.0f, 1.0f));
        }

        for (int i = 0; i < sparkTotal; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.8 + spread * (0.6 + rng.nextDouble() * 0.9);
            double tan = (rng.nextDouble() - 0.5) * 1.3;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            p0.add(new BurstParticle(
                    Layer.SPARK, e.source(),
                    e.source().getX() + 0.5 + dx * 0.3,
                    bottomY + 0.25 + rng.nextDouble() * 0.9,
                    e.source().getZ() + 0.5 + dz * 0.3,
                    dx * 0.32, 0.16 + rng.nextDouble() * 0.30, dz * 0.32,
                    1.3f + rng.nextFloat() * 0.7f, 22 + rng.nextInt(20),
                    1.0f, 0.88f, 0.55f, 1.0f));
        }
        waves.add(new Wave(0.00f, List.copyOf(p0)));

        // Wave 1 (0.06s): Heavy shock dust wall + secondary debris cascade
        int w1Smoke = (int) (smokeTotal * 0.42);
        int secondaryDebris = debrisTotal - primaryDebris;
        List<BurstParticle> p1 = new ArrayList<>(w1Smoke + secondaryDebris);
        for (int i = 0; i < w1Smoke; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.75 + spread * (0.55 + rng.nextDouble() * 0.75);
            double tan = (rng.nextDouble() - 0.5) * 1.3;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            float tint = 0.76f + rng.nextFloat() * 0.14f;
            p1.add(new BurstParticle(
                    Layer.HEAVY_SMOKE, e.source(),
                    e.source().getX() + 0.5 + dx * 0.55,
                    bottomY + 0.2 + rng.nextDouble() * 0.7,
                    e.source().getZ() + 0.5 + dz * 0.55,
                    dx * 0.26, 0.06 + rng.nextDouble() * 0.10, dz * 0.26,
                    (2.8f + rng.nextFloat() * 1.6f) * volumeScale, 50 + rng.nextInt(35),
                    tint, tint * 0.95f, tint * 0.89f, 0.94f));
        }
        for (int i = 0; i < secondaryDebris; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.65 + spread * (0.5 + rng.nextDouble() * 0.75);
            double dx = e.direction().getOffsetX() * out;
            double dz = e.direction().getOffsetZ() * out;
            p1.add(new BurstParticle(
                    Layer.LARGE_DEBRIS, e.source(),
                    e.source().getX() + 0.5 + dx * 0.4,
                    bottomY + 0.3 + rng.nextDouble() * 0.6,
                    e.source().getZ() + 0.5 + dz * 0.4,
                    dx * 0.24, 0.22 + rng.nextDouble() * 0.26, dz * 0.24,
                    1.4f + rng.nextFloat() * 1.0f, 30 + rng.nextInt(25),
                    1.0f, 1.0f, 1.0f, 1.0f));
        }
        waves.add(new Wave(0.06f, List.copyOf(p1)));

        // Wave 2 (0.16s): Towering rolling smoke plumes
        int w2Smoke = (int) (smokeTotal * 0.36);
        List<BurstParticle> p2 = new ArrayList<>(w2Smoke);
        for (int i = 0; i < w2Smoke; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 1.0 + spread * (0.75 + rng.nextDouble() * 0.9);
            double tan = (rng.nextDouble() - 0.5) * 1.6;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            float tint = 0.64f + rng.nextFloat() * 0.16f;
            p2.add(new BurstParticle(
                    Layer.ROLLING_PLUME, e.source(),
                    e.source().getX() + 0.5 + dx * 0.75,
                    bottomY + 0.4 + rng.nextDouble() * Math.min(2.5, heightSpan * 0.5),
                    e.source().getZ() + 0.5 + dz * 0.75,
                    dx * 0.16, 0.09 + rng.nextDouble() * 0.12, dz * 0.16,
                    (3.2f + rng.nextFloat() * 1.8f) * volumeScale, 75 + rng.nextInt(45),
                    tint, tint * 0.96f, tint * 0.91f, 0.88f));
        }
        waves.add(new Wave(0.16f, List.copyOf(p2)));

        // Wave 3 (0.32s): Outer settling dust cloud
        int w3Smoke = Math.max(8, smokeTotal - w1Smoke - w2Smoke);
        List<BurstParticle> p3 = new ArrayList<>(w3Smoke);
        for (int i = 0; i < w3Smoke; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 1.2 + spread * (0.9 + rng.nextDouble() * 1.0);
            double dx = e.direction().getOffsetX() * out;
            double dz = e.direction().getOffsetZ() * out;
            float tint = 0.70f + rng.nextFloat() * 0.14f;
            p3.add(new BurstParticle(
                    Layer.ROLLING_PLUME, e.source(),
                    e.source().getX() + 0.5 + dx * 0.9,
                    bottomY + 0.5 + rng.nextDouble() * 1.5,
                    e.source().getZ() + 0.5 + dz * 0.9,
                    dx * 0.09, 0.07 + rng.nextDouble() * 0.08, dz * 0.09,
                    (2.6f + rng.nextFloat() * 1.4f) * volumeScale, 60 + rng.nextInt(40),
                    tint, tint * 0.97f, tint * 0.94f, 0.68f));
        }
        waves.add(new Wave(0.32f, List.copyOf(p3)));

        return List.copyOf(waves);
    }

    private static List<Wave> buildEnergySurge(
            List<Edge> bottomEdges, List<Edge> exteriorEdges,
            double centerX, int bottomY, double centerZ, double heightSpan,
            float volumeScale, float intensity, double spread, Random rng) {

        int totalBudget = scaledCount(bottomEdges.size(), intensity, 20.0, 48, MAX_TOTAL_PARTICLES);
        int flashCount = Math.clamp((int) (5 + Math.sqrt(bottomEdges.size()) * 1.5 * Math.min(2.0f, intensity)), 5, 24);
        int remaining = Math.max(24, totalBudget - flashCount);
        int sparkCount = Math.max(12, (int) (remaining * 0.42));
        int plumeCount = Math.max(12, remaining - sparkCount);

        List<Wave> waves = new ArrayList<>(3);

        // Wave 0 (0.00s): Luminous cyan-gold flash ring + ascending spark fountain
        List<BurstParticle> p0 = new ArrayList<>(flashCount + sparkCount / 2);
        p0.add(new BurstParticle(
                Layer.FLASH, bottomEdges.getFirst().source(),
                centerX, bottomY + Math.min(2.0, heightSpan * 0.4), centerZ,
                0, 0, 0, 4.0f * volumeScale, 9, 0.55f, 0.92f, 1.0f, 0.95f));
        for (int i = 1; i < flashCount; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.5 + spread * 0.5 * rng.nextDouble();
            p0.add(new BurstParticle(
                    Layer.FLASH, e.source(),
                    e.source().getX() + 0.5 + e.direction().getOffsetX() * out,
                    bottomY + 0.5 + rng.nextDouble() * Math.min(2.5, heightSpan * 0.6),
                    e.source().getZ() + 0.5 + e.direction().getOffsetZ() * out,
                    0, 0, 0, (2.4f + rng.nextFloat() * 1.6f) * volumeScale, 8 + rng.nextInt(4),
                    0.50f + rng.nextFloat() * 0.25f, 0.88f + rng.nextFloat() * 0.12f, 1.0f, 0.90f));
        }
        int w0Sparks = sparkCount / 2;
        for (int i = 0; i < w0Sparks; i++) {
            Edge e = exteriorEdges.get(rng.nextInt(exteriorEdges.size()));
            double out = 0.6 + spread * (0.4 + rng.nextDouble() * 0.8);
            double dx = e.direction().getOffsetX() * out;
            double dz = e.direction().getOffsetZ() * out;
            p0.add(new BurstParticle(
                    Layer.SPARK, e.source(),
                    e.source().getX() + 0.5 + dx * 0.35,
                    e.source().getY() + 0.25 + rng.nextDouble() * 0.75,
                    e.source().getZ() + 0.5 + dz * 0.35,
                    dx * 0.24, 0.18 + rng.nextDouble() * 0.32, dz * 0.24,
                    1.4f + rng.nextFloat() * 0.8f, 28 + rng.nextInt(24),
                    0.60f, 0.95f, 1.0f, 1.0f));
        }
        waves.add(new Wave(0.00f, List.copyOf(p0)));

        // Wave 1 (0.10s): Rising luminous tinted energy smoke plumes
        int w1Plumes = (plumeCount * 2) / 3;
        List<BurstParticle> p1 = new ArrayList<>(w1Plumes);
        for (int i = 0; i < w1Plumes; i++) {
            Edge e = bottomEdges.get(rng.nextInt(bottomEdges.size()));
            double out = 0.75 + spread * (0.5 + rng.nextDouble() * 0.8);
            double tan = (rng.nextDouble() - 0.5) * 1.3;
            double dx = e.direction().getOffsetX() * out + e.direction().getOffsetZ() * tan;
            double dz = e.direction().getOffsetZ() * out + e.direction().getOffsetX() * tan;
            p1.add(new BurstParticle(
                    Layer.ROLLING_PLUME, e.source(),
                    e.source().getX() + 0.5 + dx * 0.55,
                    bottomY + 0.4 + rng.nextDouble() * Math.min(2.5, heightSpan * 0.5),
                    e.source().getZ() + 0.5 + dz * 0.55,
                    dx * 0.14, 0.12 + rng.nextDouble() * 0.14, dz * 0.14,
                    (2.5f + rng.nextFloat() * 1.5f) * volumeScale, 55 + rng.nextInt(35),
                    0.45f + rng.nextFloat() * 0.18f, 0.84f + rng.nextFloat() * 0.12f, 1.0f, 0.82f));
        }
        waves.add(new Wave(0.10f, List.copyOf(p1)));

        // Wave 2 (0.24s): Ascending high wisps & trailing sparks
        int w2Plumes = plumeCount - w1Plumes;
        int w2Sparks = sparkCount - w0Sparks;
        List<BurstParticle> p2 = new ArrayList<>(w2Plumes + w2Sparks);
        for (int i = 0; i < w2Plumes; i++) {
            Edge e = exteriorEdges.get(rng.nextInt(exteriorEdges.size()));
            double out = 0.8 + spread * (0.6 + rng.nextDouble() * 0.8);
            double dx = e.direction().getOffsetX() * out;
            double dz = e.direction().getOffsetZ() * out;
            p2.add(new BurstParticle(
                    Layer.HEAVY_SMOKE, e.source(),
                    e.source().getX() + 0.5 + dx * 0.65,
                    e.source().getY() + 0.5 + rng.nextDouble() * 1.0,
                    e.source().getZ() + 0.5 + dz * 0.65,
                    dx * 0.10, 0.14 + rng.nextDouble() * 0.14, dz * 0.10,
                    (2.2f + rng.nextFloat() * 1.2f) * volumeScale, 48 + rng.nextInt(30),
                    0.65f, 0.92f, 1.0f, 0.72f));
        }
        for (int i = 0; i < w2Sparks; i++) {
            Edge e = exteriorEdges.get(rng.nextInt(exteriorEdges.size()));
            double out = 0.7 + spread * (0.5 + rng.nextDouble() * 0.8);
            double dx = e.direction().getOffsetX() * out;
            double dz = e.direction().getOffsetZ() * out;
            p2.add(new BurstParticle(
                    Layer.SPARK, e.source(),
                    e.source().getX() + 0.5 + dx * 0.5,
                    e.source().getY() + 0.4 + rng.nextDouble() * 0.8,
                    e.source().getZ() + 0.5 + dz * 0.5,
                    dx * 0.16, 0.20 + rng.nextDouble() * 0.25, dz * 0.16,
                    1.2f + rng.nextFloat() * 0.6f, 25 + rng.nextInt(20),
                    0.95f, 0.92f, 0.65f, 0.95f));
        }
        waves.add(new Wave(0.24f, List.copyOf(p2)));

        return List.copyOf(waves);
    }

    private static int scaledCount(int edgeCount, float intensity, double factor, int min, int max) {
        // Scale proportionally across the entire 0..5 intensity range without prematurely saturating at intensity ~1.5
        int dynamicMin = Math.max(12, Math.round(min * Math.clamp(intensity / 1.5f, 0.25f, 1.0f)));
        int raw = (int) Math.round(factor * 0.55 * Math.sqrt(Math.max(1, edgeCount)) * intensity);
        return Math.clamp(raw, dynamicMin, max);
    }
}
