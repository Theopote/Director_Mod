package com.director.core.animation;

import com.director.core.animation.WholeContainerCinematicBurst.BurstParticle;
import com.director.core.animation.WholeContainerCinematicBurst.Wave;
import com.director.core.animation.effect.BlockParticleBudget;
import com.director.mixin.BillboardParticleAccessor;
import com.director.timeline.playback.TimelineSamplingContext;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.particle.BillboardParticle;
import net.minecraft.client.particle.BlockDustParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.particle.TintedParticleEffect;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Function;

/**
 * Timeline-time-driven multi-wave cinematic burst player for whole-container animations (Plan A).
 * <p>
 * Drives waves from authoritative timeline {@code currentTime} rather than wall-clock time so
 * multi-stage smoke, flash, and debris bursts stay synchronized with playback speed and clear
 * cleanly on scrubbing, rewinding, or world switches.
 */
public final class WholeContainerCinematicBurstPlayer {

    private static final int MAX_ACTIVE_BURSTS = 8;
    private static final List<ActiveBurst> ACTIVE = new ArrayList<>();
    private static ClientWorld boundWorld;

    private static final class ActiveBurst {
        final List<Wave> waves;
        final float triggerTime;
        final Function<BlockPos, BlockState> stateResolver;
        int nextWaveIndex = 0;

        ActiveBurst(List<Wave> waves, float triggerTime, Function<BlockPos, BlockState> stateResolver) {
            this.waves = waves;
            this.triggerTime = triggerTime;
            this.stateResolver = stateResolver;
        }
    }

    private WholeContainerCinematicBurstPlayer() {}

    public static void play(
            MinecraftClient client,
            List<BlockPos> blocks,
            WholeContainerAnimationConfig settings,
            long seed,
            float triggerTime,
            Function<BlockPos, BlockState> stateResolver) {
        if (client == null || client.world == null || client.particleManager == null
                || !TimelineSamplingContext.current().allowsParticles()
                || !Float.isFinite(triggerTime)) {
            return;
        }
        bindWorld(client.world);
        List<Wave> waves = WholeContainerCinematicBurst.buildWaves(blocks, settings, seed);
        if (waves.isEmpty()) return;

        if (ACTIVE.size() >= MAX_ACTIVE_BURSTS) {
            ACTIVE.removeFirst();
        }
        ActiveBurst burst = new ActiveBurst(waves, triggerTime, stateResolver);
        ACTIVE.add(burst);
        // Emit wave 0 (delay == 0) immediately on the exact landing/departure frame
        advanceBurst(client, burst, triggerTime);
        if (burst.nextWaveIndex >= burst.waves.size()) {
            ACTIVE.remove(burst);
        }
    }

    public static void update(MinecraftClient client, float currentTime) {
        if (ACTIVE.isEmpty()) return;
        if (client == null || client.world == null || client.particleManager == null
                || !TimelineSamplingContext.current().allowsParticles()
                || !Float.isFinite(currentTime)) {
            return;
        }
        bindWorld(client.world);
        for (Iterator<ActiveBurst> it = ACTIVE.iterator(); it.hasNext(); ) {
            ActiveBurst burst = it.next();
            if (currentTime < burst.triggerTime - 1e-4f) {
                it.remove();
                continue;
            }
            advanceBurst(client, burst, currentTime);
            if (burst.nextWaveIndex >= burst.waves.size()) {
                it.remove();
            }
        }
    }

    public static void clear() {
        ACTIVE.clear();
    }

    private static void bindWorld(ClientWorld world) {
        if (boundWorld != world) {
            ACTIVE.clear();
            boundWorld = world;
        }
    }

    private static void advanceBurst(MinecraftClient client, ActiveBurst burst, float currentTime) {
        float elapsed = Math.max(0f, currentTime - burst.triggerTime);
        while (burst.nextWaveIndex < burst.waves.size()
                && elapsed + 1e-4f >= burst.waves.get(burst.nextWaveIndex).delaySeconds()) {
            Wave wave = burst.waves.get(burst.nextWaveIndex++);
            for (BurstParticle bp : wave.particles()) {
                if (!BlockParticleBudget.acquire(client.world)) break;
                spawnParticle(client, bp, burst.stateResolver);
            }
        }
    }

    private static void spawnParticle(
            MinecraftClient client,
            BurstParticle bp,
            Function<BlockPos, BlockState> stateResolver) {
        Particle particle = null;
        switch (bp.layer()) {
            case FLASH -> {
                particle = client.particleManager.addParticle(
                        TintedParticleEffect.create(ParticleTypes.FLASH, bp.r(), bp.g(), bp.b()),
                        bp.x(), bp.y(), bp.z(), 0.0, 0.0, 0.0);
            }
            case HEAVY_SMOKE -> {
                particle = client.particleManager.addParticle(
                        ParticleTypes.POOF, bp.x(), bp.y(), bp.z(), bp.vx(), bp.vy(), bp.vz());
            }
            case ROLLING_PLUME -> {
                particle = client.particleManager.addParticle(
                        ParticleTypes.CAMPFIRE_SIGNAL_SMOKE, bp.x(), bp.y(), bp.z(), bp.vx(), bp.vy(), bp.vz());
            }
            case LARGE_DEBRIS -> {
                BlockState state = stateResolver != null ? stateResolver.apply(bp.source()) : null;
                if (state != null && !state.isAir() && state.hasBlockBreakParticles()) {
                    BlockDustParticle debris = new BlockDustParticle(
                            client.world, bp.x(), bp.y(), bp.z(), bp.vx(), bp.vy(), bp.vz(), state, bp.source());
                    debris.setVelocity(bp.vx(), bp.vy(), bp.vz());
                    debris.scale(bp.scale());
                    debris.setMaxAge(bp.maxAgeTicks());
                    client.particleManager.addParticle(debris);
                    return;
                }
                particle = client.particleManager.addParticle(
                        ParticleTypes.POOF, bp.x(), bp.y(), bp.z(), bp.vx(), bp.vy(), bp.vz());
            }
            case SPARK -> {
                particle = client.particleManager.addParticle(
                        ParticleTypes.END_ROD, bp.x(), bp.y(), bp.z(), bp.vx(), bp.vy(), bp.vz());
            }
        }

        if (particle == null) return;
        particle.scale(bp.scale());
        particle.setMaxAge(bp.maxAgeTicks());
        if (particle instanceof BillboardParticle billboard) {
            billboard.setColor(bp.r(), bp.g(), bp.b());
        }
        if (particle instanceof BillboardParticleAccessor alphaAccessor) {
            alphaAccessor.director$setAlpha(bp.alpha());
        }
    }
}
