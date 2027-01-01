package com.director.atmosphere;

import com.director.lighting.LightRig;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.weather.WeatherSample;
import com.director.timeline.playback.weather.WeatherTrackSampler;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for Spotlight Volumetric Beam ({@link LightRig}) and Deterministic Ambient Particle Field
 * ({@link AmbientParticleField}, {@link WeatherKeyframe}, {@link WeatherTrackSampler}, persistence).
 */
class AtmosphereBeamAndParticleTest {

    @Test
    void lightRigVolumetricBeamDefaultsPreservationAndJsonRoundTrip() {
        // 1. Legacy 5-arg constructor defaults
        LightRig legacy = new LightRig(true, 45f, 0.3f, 0.5f, null);
        assertFalse(legacy.beamEnabled());
        assertEquals(LightRig.DEFAULT_BEAM_INTENSITY, legacy.beamIntensity(), 1e-6f);
        assertEquals(LightRig.DEFAULT_BEAM_COLOR_RGB, legacy.resolvedBeamColorRgb());
        assertEquals(14.0f, legacy.resolvedBeamLength(14.0f), 1e-5f);

        // 2. withBeam, withCone, withActorId preserve beam properties
        LightRig beamed = legacy.withBeam(true, 0.85f, 0xFFE0A0, 18.0f);
        assertTrue(beamed.beamEnabled());
        assertEquals(0.85f, beamed.beamIntensity(), 1e-6f);
        assertEquals(0xFFE0A0, beamed.resolvedBeamColorRgb());
        assertEquals(18.0f, beamed.resolvedBeamLength(10.0f), 1e-5f);

        LightRig animatedCone = beamed.withCone(60f, 0.5f);
        assertTrue(animatedCone.beamEnabled());
        assertEquals(0.85f, animatedCone.beamIntensity(), 1e-6f);
        assertEquals(0xFFE0A0, animatedCone.beamColorRgb());
        assertEquals(18.0f, animatedCone.beamLength(), 1e-6f);

        UUID actorId = UUID.randomUUID();
        LightRig attached = animatedCone.withActorId(actorId);
        assertEquals(actorId, attached.actorId());
        assertTrue(attached.beamEnabled());
        assertEquals(0xFFE0A0, attached.beamColorRgb());

        // 3. Full TimelineModelPersistence JSON round-trip
        TimelineViewportState vpOut = new TimelineViewportState();
        TimelineModel modelOut = new TimelineModel(vpOut, false);
        PointLight light = PointLight.create(10, 80, 20)
                .named("WindowBeam")
                .settings(15f, 12f, 1f, true)
                .withRig(beamed);
        modelOut.replacePointLight(light.id(), light);
        TimelineTrack lightTrack = new TimelineTrack("Spotlight Track", TrackType.LIGHT);
        lightTrack.addClip(new com.director.lighting.LightTimelineClip("WindowBeam", 0f, 10f, light.id()));
        modelOut.addTrack(lightTrack);

        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(modelOut, vpOut));
        TimelineViewportState vpIn = new TimelineViewportState();
        TimelineModel modelIn = new TimelineModel(vpIn, false);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), modelIn, vpIn);

        PointLight restored = modelIn.getPointLight(light.id());
        assertNotNull(restored);
        assertTrue(restored.rig().beamEnabled());
        assertEquals(0.85f, restored.rig().beamIntensity(), 1e-5f);
        assertEquals(0xFFE0A0, restored.rig().resolvedBeamColorRgb());
        assertEquals(18.0f, restored.rig().beamLength(), 1e-5f);
    }

    @Test
    void ambientParticleFieldDeterminismBoundsAndAllPresets() {
        Vec3d center = new Vec3d(100.0, 72.0, -50.0);
        Vec3d half = new Vec3d(12.0, 6.0, 12.0);

        // NONE or zero density returns empty
        assertTrue(AmbientParticleField.sample(
                AmbientParticlePreset.NONE, 0.8f, 1.0f, 0f, 3.0, center, half, false, 200).isEmpty());
        assertTrue(AmbientParticleField.sample(
                AmbientParticlePreset.DUST, 0.0f, 1.0f, 0f, 3.0, center, half, false, 200).isEmpty());

        for (AmbientParticlePreset preset : AmbientParticlePreset.values()) {
            if (preset == AmbientParticlePreset.NONE) continue;

            List<AmbientParticleField.Particle> forward = AmbientParticleField.sample(
                    preset, 0.6f, 0.8f, 45f, 4.25, center, half, false, 200);
            assertFalse(forward.isEmpty(), "Expected particles for preset " + preset);

            // Sample another time, then jump back to 4.25s -> must be bit-identical
            AmbientParticleField.sample(preset, 0.6f, 0.8f, 45f, 12.75, center, half, false, 200);
            List<AmbientParticleField.Particle> rewound = AmbientParticleField.sample(
                    preset, 0.6f, 0.8f, 45f, 4.25, center, half, false, 200);
            assertEquals(forward, rewound, "Ambient particle field must be 100% deterministic across seeks");

            for (AmbientParticleField.Particle p : forward) {
                assertTrue(p.x() >= center.x - half.x - 1e-6 && p.x() <= center.x + half.x + 1e-6);
                assertTrue(p.y() >= center.y - half.y - 1e-6 && p.y() <= center.y + half.y + 1e-6);
                assertTrue(p.z() >= center.z - half.z - 1e-6 && p.z() <= center.z + half.z + 1e-6);
                assertTrue(Float.isFinite(p.size()) && p.size() > 0f);
                assertTrue(p.alpha() >= 0f && p.alpha() <= 1f);
                assertEquals(preset.shape(), p.shape());
            }
        }

        // Verify distinct visual profiles across presets
        List<AmbientParticleField.Particle> dust = AmbientParticleField.sample(
                AmbientParticlePreset.DUST, 0.8f, 0.5f, 0f, 3.0, center, half, false, 200);
        List<AmbientParticleField.Particle> fireflies = AmbientParticleField.sample(
                AmbientParticlePreset.FIREFLIES, 0.8f, 0.5f, 0f, 3.0, center, half, false, 200);
        List<AmbientParticleField.Particle> leaves = AmbientParticleField.sample(
                AmbientParticlePreset.FALLING_LEAVES, 0.8f, 0.5f, 0f, 3.0, center, half, false, 200);
        List<AmbientParticleField.Particle> ash = AmbientParticleField.sample(
                AmbientParticlePreset.ASH, 0.8f, 0.5f, 0f, 3.0, center, half, false, 200);

        double avgDustSize = dust.stream().mapToDouble(AmbientParticleField.Particle::size).average().orElse(0);
        double avgLeafSize = leaves.stream().mapToDouble(AmbientParticleField.Particle::size).average().orElse(0);
        assertTrue(avgLeafSize > avgDustSize * 3.0, "Falling leaves should be substantially larger than dust motes");
        assertTrue(fireflies.stream().allMatch(p -> p.glowing() && p.glowScale() >= 3.0f),
                "Fireflies should all carry large luminous halos");
        assertTrue(ash.stream().anyMatch(AmbientParticleField.Particle::glowing)
                && ash.stream().anyMatch(p -> !p.glowing()),
                "Ash should mix glowing embers with dark charcoal flakes");
    }

    @Test
    void ambientParticleWeatherInterpolationAndPersistenceRoundTrip() {
        TimelineViewportState vpOut = new TimelineViewportState();
        TimelineModel modelOut = new TimelineModel(vpOut, false);
        TimelineTrack weatherTrack = new TimelineTrack("Weather", TrackType.WEATHER);

        WeatherKeyframe k0 = new WeatherKeyframe(0.0f);
        k0.setInterpolation(TimelineInterpolation.LINEAR);
        k0.setAmbientParticlePreset(AmbientParticlePreset.NONE);
        k0.setAmbientParticleDensity(0.0f);

        WeatherKeyframe k1 = new WeatherKeyframe(10.0f);
        k1.setInterpolation(TimelineInterpolation.LINEAR);
        k1.setAmbientParticlePreset(AmbientParticlePreset.FIREFLIES);
        k1.setAmbientParticleDensity(0.8f);
        k1.setAmbientParticleWindSpeed(1.2f);
        k1.setAmbientParticleCustomBox(true);
        k1.setAmbientBoxCenter(128.0f, 70.0f, -64.0f);
        k1.setAmbientBoxSize(32.0f, 14.0f, 28.0f);

        weatherTrack.addAutomationKeyframe(k0);
        weatherTrack.addAutomationKeyframe(k1);
        modelOut.addTrack(weatherTrack);

        // Interpolation from NONE -> FIREFLIES smoothly fades density from 0 to 0.8
        WeatherTrackSampler sampler = new WeatherTrackSampler(weatherTrack);
        WeatherSample mid = sampler.sampleAt(5.0f);
        assertEquals(AmbientParticlePreset.FIREFLIES, mid.ambientParticlePreset);
        assertEquals(0.4f, mid.ambientParticleDensity, 1e-4f);

        // Full JSON round-trip via TimelineModelPersistence
        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(modelOut, vpOut));
        TimelineViewportState vpIn = new TimelineViewportState();
        TimelineModel modelIn = new TimelineModel(vpIn, false);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), modelIn, vpIn);

        TimelineTrack restoredTrack = modelIn.getTracks().stream()
                .filter(t -> t.getType() == TrackType.WEATHER)
                .findFirst()
                .orElseThrow();
        WeatherKeyframe restoredK1 = restoredTrack.getAutomationKeyframes().stream()
                .filter(WeatherKeyframe.class::isInstance)
                .map(WeatherKeyframe.class::cast)
                .filter(k -> Math.abs(k.getTime() - 10.0f) < 1e-3f)
                .findFirst()
                .orElseThrow();

        assertEquals(AmbientParticlePreset.FIREFLIES, restoredK1.getAmbientParticlePreset());
        assertEquals(0.8f, restoredK1.getAmbientParticleDensity(), 1e-4f);
        assertEquals(1.2f, restoredK1.getAmbientParticleWindSpeed(), 1e-4f);
        assertTrue(restoredK1.isAmbientParticleCustomBox());
        assertEquals(128.0f, restoredK1.getAmbientBoxCenterX(), 1e-3f);
        assertEquals(70.0f, restoredK1.getAmbientBoxCenterY(), 1e-3f);
        assertEquals(-64.0f, restoredK1.getAmbientBoxCenterZ(), 1e-3f);
        assertEquals(32.0f, restoredK1.getAmbientBoxSizeX(), 1e-3f);
        assertEquals(14.0f, restoredK1.getAmbientBoxSizeY(), 1e-3f);
        assertEquals(28.0f, restoredK1.getAmbientBoxSizeZ(), 1e-3f);
    }

    @Test
    void particleEmitterFieldDeterminismAndAllFivePresets() {
        for (ParticleEmitterPreset preset : ParticleEmitterPreset.values()) {
            ParticleEmitterConfig cfg = ParticleEmitterConfig.defaults(preset, 40.0, 70.0, -20.0, 2027);
            double dur = preset.defaultDuration();

            // Out-of-range local time returns empty
            assertTrue(ParticleEmitterField.sample(cfg, -0.1, dur).isEmpty());
            assertTrue(ParticleEmitterField.sample(cfg, dur + 0.1, dur).isEmpty());

            double sampleT = preset == ParticleEmitterPreset.FIREWORK ? 1.2 : 0.8;
            List<AmbientParticleField.Particle> p1 = ParticleEmitterField.sample(cfg, sampleT, dur);
            assertFalse(p1.isEmpty(), "Expected particles for emitter preset " + preset);

            // Jump to another time and rewind -> bit-identical
            ParticleEmitterField.sample(cfg, dur * 0.75, dur);
            List<AmbientParticleField.Particle> p2 = ParticleEmitterField.sample(cfg, sampleT, dur);
            assertEquals(p1, p2, "Particle emitter must be 100% deterministic across seeks");
        }

        // Firework: launch stage vs burst stage
        ParticleEmitterConfig fw = ParticleEmitterConfig.defaults(ParticleEmitterPreset.FIREWORK, 0, 64, 0, 77);
        List<AmbientParticleField.Particle> launch = ParticleEmitterField.sample(fw, 0.25, 3.5);
        List<AmbientParticleField.Particle> burst = ParticleEmitterField.sample(fw, 1.15, 3.5);
        assertFalse(launch.isEmpty());
        assertTrue(burst.size() > launch.size() * 3, "Firework burst should emit far more particles than launch trail");

        // Explosion dust: mixes 3D debris flakes and soft dust clouds
        ParticleEmitterConfig exp = ParticleEmitterConfig.defaults(ParticleEmitterPreset.EXPLOSION_DUST, 0, 64, 0, 99);
        List<AmbientParticleField.Particle> expP = ParticleEmitterField.sample(exp, 0.45, 3.0);
        assertTrue(expP.stream().anyMatch(p -> p.shape() == AmbientParticlePreset.Shape.ASH_AND_EMBER));
        assertTrue(expP.stream().anyMatch(p -> p.shape() == AmbientParticlePreset.Shape.SOFT_MOTE));
    }

    @Test
    void particleEmitterClipTrackConstraintsCopyAndJsonRoundTrip() {
        TimelineViewportState vpOut = new TimelineViewportState();
        TimelineModel modelOut = new TimelineModel(vpOut, false);

        ParticleEmitterConfig cfg = new ParticleEmitterConfig(
                ParticleEmitterPreset.FIREWORK,
                120.5, 82.0, -45.25,
                35.0f, -60.0f,
                1.6f, 1.4f, 14.0f,
                0x33E6FF, 0xFF55AA, 424242);
        ParticleEmitterClip clip = new ParticleEmitterClip("庆典烟花", 2.5f, 6.0f, cfg);

        TimelineTrack particleTrack = new TimelineTrack("粒子特效", TrackType.PARTICLE);
        TimelineTrack containerTrack = new TimelineTrack("容器轨道", TrackType.CONTAINER);
        assertFalse(containerTrack.canAddClip(clip), "ParticleEmitterClip must be rejected by non-PARTICLE track");
        modelOut.addTrack(particleTrack);

        // InsertClipCommand with null audio initializer must succeed and support undo/redo
        var insertCmd = new com.director.ui.timeline.commands.InsertClipCommand(modelOut, particleTrack, clip, null, null);
        insertCmd.execute();
        assertEquals(1, particleTrack.getClips().size());
        insertCmd.undo();
        assertTrue(particleTrack.getClips().isEmpty());
        insertCmd.execute();
        assertEquals(1, particleTrack.getClips().size());

        // Copy preserves full config
        com.director.timeline.model.TimelineClip copied = com.director.timeline.model.TimelineClipCopies.copy(clip);
        assertInstanceOf(ParticleEmitterClip.class, copied);
        assertEquals(cfg, ((ParticleEmitterClip) copied).getConfig());

        // Full JSON round-trip via TimelineModelPersistence
        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(modelOut, vpOut));
        TimelineViewportState vpIn = new TimelineViewportState();
        TimelineModel modelIn = new TimelineModel(vpIn, false);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), modelIn, vpIn);

        TimelineTrack restoredTrack = modelIn.getTracks().stream()
                .filter(t -> t.getType() == TrackType.PARTICLE)
                .findFirst()
                .orElseThrow();
        assertEquals(1, restoredTrack.getClips().size());
        assertInstanceOf(ParticleEmitterClip.class, restoredTrack.getClips().getFirst());
        ParticleEmitterClip restored = (ParticleEmitterClip) restoredTrack.getClips().getFirst();
        assertEquals("庆典烟花", restored.getLabel());
        assertEquals(2.5f, restored.getStartTime(), 1e-4f);
        assertEquals(6.0f, restored.getEndTime(), 1e-4f);
        assertEquals(cfg, restored.getConfig());

        // SceneObjectPickController supports PARTICLE_EMITTER candidate selection
        var emitterCandidate = com.director.ui.tools.SceneObjectPickController.PickCandidate.particleEmitter(restored, 12.0);
        var voxelCandidate = com.director.ui.tools.SceneObjectPickController.PickCandidate.voxel(null, 12.1);
        var winner = com.director.ui.tools.SceneObjectPickController.chooseWinner(List.of(voxelCandidate, emitterCandidate));
        assertNotNull(winner);
        assertEquals(com.director.ui.tools.SceneObjectPickController.PickKind.PARTICLE_EMITTER, winner.kind());
        assertSame(restored, winner.particleEmitterClip());
    }

    @Test
    void particleIntensityKeyframesInterpolationFadeAndJsonRoundTrip() {
        TimelineViewportState vpOut = new TimelineViewportState();
        TimelineModel modelOut = new TimelineModel(vpOut, false);
        TimelineTrack track = new TimelineTrack("粒子特效", TrackType.PARTICLE);
        ParticleEmitterConfig cfg = ParticleEmitterConfig.defaults(ParticleEmitterPreset.FOUNTAIN, 10, 64, 10, 55);
        ParticleEmitterClip clip = new ParticleEmitterClip("渐隐喷泉", 0.0f, 10.0f, cfg);

        // Bounds clamping: 0.05x .. 2.00x
        ParticleClipKeyframe k0 = new ParticleClipKeyframe(1.0f, TimelineInterpolation.LINEAR, 3.5f);
        assertEquals(2.00f, k0.getIntensity(), 1e-5f);
        ParticleClipKeyframe k1 = new ParticleClipKeyframe(5.0f, TimelineInterpolation.LINEAR, 0.0f);
        assertEquals(0.05f, k1.getIntensity(), 1e-5f);

        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        // Generic TimelineClip.addKeyframe(float) must also create ParticleClipKeyframe, never raw ClipKeyframe
        clip.addKeyframe(3.0f);
        assertTrue(clip.getClipKeyframes().stream().allMatch(ParticleClipKeyframe.class::isInstance),
                "All keyframes on ParticleEmitterClip must be ParticleClipKeyframe");
        clip.removeKeyframe(clip.findKeyframeAt(3.0f, 0.01f).getId());
        track.addClip(clip);
        modelOut.addTrack(track);

        // Sampling before first, midpoint, and after last keyframe
        assertEquals(2.00f, clip.sampleIntensity(0.2f), 1e-4f);
        assertEquals(1.025f, clip.sampleIntensity(3.0f), 1e-4f);
        assertEquals(0.05f, clip.sampleIntensity(8.0f), 1e-4f);

        // Fade verification: 0.05x emits fewer & softer particles than 2.00x
        List<AmbientParticleField.Particle> strong = ParticleEmitterField.sample(clip.sampleConfig(1.0f), 1.0, 10.0);
        List<AmbientParticleField.Particle> faded = ParticleEmitterField.sample(clip.sampleConfig(5.0f), 5.0, 10.0);
        assertTrue(strong.size() > faded.size(), "2.00x intensity should emit more particles than 0.05x");
        double avgStrongAlpha = strong.stream().mapToDouble(AmbientParticleField.Particle::alpha).average().orElse(0);
        double avgFadedAlpha = faded.stream().mapToDouble(AmbientParticleField.Particle::alpha).average().orElse(0);
        assertTrue(avgFadedAlpha < avgStrongAlpha * 0.35, "0.05x intensity should smoothly fade particle alpha");

        // JSON persistence round-trip
        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(modelOut, vpOut));
        TimelineViewportState vpIn = new TimelineViewportState();
        TimelineModel modelIn = new TimelineModel(vpIn, false);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), modelIn, vpIn);

        ParticleEmitterClip restored = (ParticleEmitterClip) modelIn.getTracks().stream()
                .filter(t -> t.getType() == TrackType.PARTICLE)
                .findFirst().orElseThrow()
                .getClips().getFirst();
        assertEquals(2, restored.getClipKeyframes().size());
        assertEquals(2.00f, restored.sampleIntensity(1.0f), 1e-4f);
        assertEquals(1.025f, restored.sampleIntensity(3.0f), 1e-4f);
        assertEquals(0.05f, restored.sampleIntensity(5.0f), 1e-4f);
    }
}
