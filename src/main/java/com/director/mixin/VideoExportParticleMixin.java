package com.director.mixin;

import com.director.export.video.ExportParticleControl;
import com.director.export.video.VideoExportManager;
import com.director.export.video.VideoRenderPipeline;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.client.particle.ParticleRenderer;
import net.minecraft.client.particle.ParticleTextureSheet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.Queue;

/**
 * Keeps particle aging strictly bound to the deterministic export simulation clock during video
 * export so slow 1080p/4K/shader frames or scene-readiness waits never prematurely kill container
 * effect particles (GlowPulse, FlashWhite, DustBurst, ImpactRipple, MagicFlare, MotionTrail), and
 * promotes newly spawned particles into the render map on the exact frame they are emitted.
 */
@Mixin(ParticleManager.class)
public abstract class VideoExportParticleMixin implements ExportParticleControl {

    @Shadow
    @Final
    private Map<ParticleTextureSheet, ParticleRenderer<?>> particles;

    @Shadow
    @Final
    private Queue<Particle> newParticles;

    @Shadow
    protected abstract ParticleRenderer<?> createParticleRenderer(ParticleTextureSheet textureSheet);

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void director$pauseRealtimeParticleTickDuringExport(CallbackInfo ci) {
        if (VideoExportManager.getInstance().isExporting()
                && !VideoRenderPipeline.getInstance().isSteppingExportParticles()) {
            ci.cancel();
        }
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void director$flushNewParticles() {
        if (this.newParticles.isEmpty()) {
            return;
        }
        Particle particle;
        while ((particle = this.newParticles.poll()) != null) {
            ParticleRenderer renderer = this.particles.computeIfAbsent(
                    particle.textureSheet(), this::createParticleRenderer);
            renderer.add(particle);
        }
    }
}
