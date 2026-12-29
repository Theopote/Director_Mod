package com.director.core.animation;

import com.director.export.video.VideoExportManager;
import com.director.mixin.BillboardParticleAccessor;
import com.director.timeline.playback.TimelineSamplingContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.util.math.BlockPos;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Delayed waves and alpha follow game ticks, just like the existing dust particles. */
public final class WholeContainerImpactRingPlayer {
    private static final int MAX_BURSTS = 8;
    private static final List<Burst> bursts = new ArrayList<>();
    private static ClientWorld boundWorld;
    private static int tick;
    private record Active(Particle particle, int bornTick, float strength, int maxAge) {}
    private static final class Burst {
        final List<WholeContainerImpactRing.Wave> waves;
        final List<Active> particles = new ArrayList<>();
        final int start;
        final float intensity;
        final float durationScale;
        int next;
        Burst(List<WholeContainerImpactRing.Wave> waves, float intensity, float durationScale) {
            this.waves = waves;
            this.start = tick;
            this.intensity = intensity;
            this.durationScale = durationScale;
        }
        void clear() { particles.forEach(p -> p.particle().markDead()); }
    }
    private WholeContainerImpactRingPlayer() {}

    public static void play(MinecraftClient client, List<BlockPos> blocks,
            WholeContainerAnimationConfig settings, long seed) {
        if (client == null || !TimelineSamplingContext.current().allowsParticles()) return;
        bind(client.world);
        if (boundWorld == null) return;
        var waves = WholeContainerImpactRing.waves(blocks, settings, seed);
        if (waves.isEmpty()) return;
        if (bursts.size() >= MAX_BURSTS) bursts.removeFirst().clear();
        float durationScale = Math.clamp(settings.getEffectDuration() / 1.5f, 0.45f, 2.5f);
        var burst = new Burst(waves, settings.getDustIntensity(), durationScale);
        bursts.add(burst);
        advance(client, burst); // First ring appears on the exact handoff frame.
    }

    public static void clear() {
        bursts.forEach(Burst::clear);
        bursts.clear();
    }

    private static void bind(ClientWorld world) {
        if (boundWorld == world) return;
        clear();
        boundWorld = world; tick = 0;
    }

    public static void tick(MinecraftClient client) {
        if (client == null || !TimelineSamplingContext.current().allowsParticles()
                || VideoExportManager.getInstance().isExporting()) return;
        bind(client.world);
        if (boundWorld == null || client.isPaused()) return;
        stepTick(client);
    }

    /** Advances shockwave rings in lockstep with offline export simulation ticks. */
    public static void tickForExport(MinecraftClient client) {
        if (client == null || client.world == null) return;
        bind(client.world);
        if (boundWorld == null) return;
        stepTick(client);
    }

    private static void stepTick(MinecraftClient client) {
        tick++;
        for (Iterator<Burst> it = bursts.iterator(); it.hasNext();) {
            var burst = it.next();
            advance(client, burst);
            if (burst.next == burst.waves.size() && burst.particles.isEmpty()) it.remove();
        }
    }

    private static void advance(MinecraftClient client, Burst burst) {
        int ringMaxAge = Math.max(12, Math.round(WholeContainerImpactRing.WAVE_LIFETIME_TICKS * burst.durationScale));
        float intensityBoost = 0.80f + 0.28f * Math.min(5.0f, burst.intensity);
        while (burst.next < burst.waves.size()
                && tick - burst.start >= Math.round(burst.waves.get(burst.next).delayTicks() * Math.clamp(burst.durationScale, 0.5f, 2.0f))) {
            var wave = burst.waves.get(burst.next++);
            float strengthScale = (float) Math.sqrt(wave.strength());
            int idx = 0;
            for (var point : wave.particles()) {
                if (!com.director.core.animation.effect.BlockParticleBudget.acquire(client.world)) break;
                // Primary bright shockwave arc (upscaled END_ROD)
                Particle particle = client.particleManager.addParticle(ParticleTypes.END_ROD,
                        point.x(), point.y() + 0.15, point.z(), point.vx(), 0.015, point.vz());
                if (particle != null) {
                    particle.setMaxAge(ringMaxAge);
                    particle.scale(1.65f * strengthScale * intensityBoost);
                    burst.particles.add(new Active(particle, tick, wave.strength(), ringMaxAge));
                }
                // Accompanying low-altitude billowing shock-air ring so waves read clearly at building scale
                if ((idx++ % 2 == 0) && com.director.core.animation.effect.BlockParticleBudget.acquire(client.world)) {
                    Particle air = client.particleManager.addParticle(ParticleTypes.POOF,
                            point.x(), point.y(), point.z(), point.vx() * 0.85, 0.03, point.vz() * 0.85);
                    if (air != null) {
                        air.setMaxAge(Math.max(10, Math.round(ringMaxAge * 0.85f)));
                        air.scale(1.85f * strengthScale * intensityBoost);
                        if (air instanceof net.minecraft.client.particle.BillboardParticle bp) {
                            bp.setColor(0.86f, 0.91f, 0.96f);
                        }
                        burst.particles.add(new Active(air, tick, wave.strength() * 0.85f, Math.max(10, Math.round(ringMaxAge * 0.85f))));
                    }
                }
            }
        }
        for (Iterator<Active> it = burst.particles.iterator(); it.hasNext();) {
            var active = it.next();
            int age = tick - active.bornTick();
            if (!active.particle().isAlive() || age >= active.maxAge()) {
                active.particle().markDead(); it.remove(); continue;
            }
            if (active.particle() instanceof BillboardParticleAccessor alpha) {
                float rem = Math.clamp(1f - age / (float) active.maxAge(), 0f, 1f);
                alpha.director$setAlpha(active.strength() * rem * rem);
            }
        }
    }
}
