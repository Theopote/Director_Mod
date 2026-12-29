package com.director.core.animation;

import com.director.core.animation.WholeContainerAnimationConfig.DustPreset;
import com.director.core.animation.WholeContainerCinematicBurst.BurstParticle;
import com.director.core.animation.WholeContainerCinematicBurst.Layer;
import com.director.core.animation.WholeContainerCinematicBurst.Wave;
import com.director.timeline.playback.TimelineSamplingContext;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class WholeContainerCinematicBurstTest {

    private static List<BlockPos> cube(int sizeX, int sizeY, int sizeZ) {
        List<BlockPos> list = new ArrayList<>(sizeX * sizeY * sizeZ);
        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                for (int z = 0; z < sizeZ; z++) {
                    list.add(new BlockPos(x, 64 + y, z));
                }
            }
        }
        return list;
    }

    @Test
    void rollingSmokeProducesDeterministicMultiWavePlumesBoundedByMaxParticles() {
        List<BlockPos> blocks = cube(8, 6, 8);
        WholeContainerAnimationConfig cfg = new WholeContainerAnimationConfig();
        cfg.setDustPreset(DustPreset.ROLLING_SMOKE);

        List<Wave> run1 = WholeContainerCinematicBurst.buildWaves(blocks, cfg, 42L);
        List<Wave> run2 = WholeContainerCinematicBurst.buildWaves(blocks, cfg, 42L);

        assertEquals(4, run1.size());
        assertEquals(run1, run2, "Same input and seed must produce identical waves");
        assertEquals(0.0f, run1.get(0).delaySeconds(), 1e-5f);
        for (int i = 1; i < run1.size(); i++) {
            assertTrue(run1.get(i).delaySeconds() > run1.get(i - 1).delaySeconds(),
                    "Wave delays must be strictly increasing");
        }

        int total = run1.stream().mapToInt(w -> w.particles().size()).sum();
        assertTrue(total >= 48 && total <= WholeContainerCinematicBurst.MAX_TOTAL_PARTICLES,
                "Total particles should be substantial yet bounded: " + total);
        assertTrue(run1.stream().flatMap(w -> w.particles().stream())
                .anyMatch(p -> p.layer() == Layer.ROLLING_PLUME && p.scale() >= 3.0f));
    }

    @Test
    void colossalImpactIncludesFlashDebrisSparksAndRollingSmoke() {
        List<BlockPos> blocks = cube(6, 5, 6);
        WholeContainerAnimationConfig cfg = new WholeContainerAnimationConfig();
        cfg.setDustPreset(DustPreset.COLOSSAL_IMPACT);

        List<Wave> waves = WholeContainerCinematicBurst.buildWaves(blocks, cfg, 99L);
        assertEquals(4, waves.size());

        Set<Layer> layers = EnumSet.noneOf(Layer.class);
        for (Wave w : waves) {
            for (BurstParticle p : w.particles()) {
                layers.add(p.layer());
                assertTrue(Double.isFinite(p.x()) && Double.isFinite(p.y()) && Double.isFinite(p.z()));
                assertTrue(p.scale() > 0f && p.maxAgeTicks() > 0);
            }
        }
        assertTrue(layers.contains(Layer.FLASH));
        assertTrue(layers.contains(Layer.LARGE_DEBRIS));
        assertTrue(layers.contains(Layer.SPARK));
        assertTrue(layers.contains(Layer.HEAVY_SMOKE));
        assertTrue(layers.contains(Layer.ROLLING_PLUME));
    }

    @Test
    void energySurgeProducesTintedFlashSparksAndPlumes() {
        List<BlockPos> blocks = cube(5, 4, 5);
        WholeContainerAnimationConfig cfg = new WholeContainerAnimationConfig();
        cfg.setDustPreset(DustPreset.ENERGY_SURGE);

        List<Wave> waves = WholeContainerCinematicBurst.buildWaves(blocks, cfg, 7L);
        assertEquals(3, waves.size());
        assertTrue(waves.get(0).particles().stream().anyMatch(p -> p.layer() == Layer.FLASH));
        assertTrue(waves.get(0).particles().stream().anyMatch(p -> p.layer() == Layer.SPARK));
        assertTrue(waves.get(1).particles().stream().anyMatch(p -> p.layer() == Layer.ROLLING_PLUME && p.b() >= 0.9f));
    }

    @Test
    void largerAssembliesReceiveLargerVolumeScale() {
        float smallScale = WholeContainerCinematicBurst.computeVolumeScale(8, 4);
        float largeScale = WholeContainerCinematicBurst.computeVolumeScale(2000, 144);
        assertTrue(largeScale > smallScale, "Large buildings must scale smoke/flash bigger than small boxes");
        assertTrue(smallScale >= 1.0f && largeScale <= 2.6f);
    }

    @Test
    void disabledOrZeroIntensityOrExportStrictContextEmitsNothing() {
        List<BlockPos> blocks = cube(4, 4, 4);
        WholeContainerAnimationConfig cfg = new WholeContainerAnimationConfig();
        cfg.setDustPreset(DustPreset.COLOSSAL_IMPACT);
        cfg.setDustIntensity(0f);
        assertTrue(WholeContainerCinematicBurst.buildWaves(blocks, cfg, 1L).isEmpty());

        cfg.setDustIntensity(2.5f);
        cfg.setDustPreset(DustPreset.NONE);
        assertTrue(WholeContainerCinematicBurst.buildWaves(blocks, cfg, 1L).isEmpty());

        cfg.setDustPreset(DustPreset.ROLLING_SMOKE);
        TimelineSamplingContext.run(TimelineSamplingContext.HEADLESS, () ->
                assertTrue(WholeContainerCinematicBurst.buildWaves(blocks, cfg, 1L).isEmpty()));
    }

    @Test
    void configCopyEqualityAndI18nKeysAreComplete() throws Exception {
        WholeContainerAnimationConfig cfg = new WholeContainerAnimationConfig();
        cfg.setDustPreset(DustPreset.COLOSSAL_IMPACT);
        WholeContainerAnimationConfig copy = cfg.copy();
        assertTrue(cfg.hasSameValues(copy));
        assertEquals(DustPreset.COLOSSAL_IMPACT, copy.getDustPreset());

        Gson gson = new Gson();
        var mapType = new TypeToken<Map<String, String>>() {}.getType();
        Map<String, String> zh = gson.fromJson(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8), mapType);
        Map<String, String> en = gson.fromJson(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8), mapType);
        for (String suffix : List.of(
                "visual_rolling_smoke", "visual_colossal_impact", "visual_energy_surge",
                "rolling_smoke_hint", "colossal_impact_hint", "energy_surge_hint")) {
            String key = "gui.director.properties.clip_ui.whole_animation." + suffix;
            assertNotNull(zh.get(key), key + " missing in zh_cn");
            assertFalse(zh.get(key).isBlank(), key + " blank in zh_cn");
            assertNotNull(en.get(key), key + " missing in en_us");
            assertFalse(en.get(key).isBlank(), key + " blank in en_us");
        }
    }

    @Test
    void sharedWorldTransformAppliesBlockPosTranslationAfterSharedMatrix() {
        // Container far from world origin (-760, 100, -540)
        BlockPos pos = new BlockPos(-760, 100, -540);
        net.minecraft.util.math.Vec3d pivot = new net.minecraft.util.math.Vec3d(-758.0, 100.0, -538.0);
        WholeContainerAnimation.Frame frame = new WholeContainerAnimation.Frame(
                false, true, true, 0.5f, 0.75f, 2.0f, 6.0f, -3.0f, 10f, 45f, -5f, 1.0f);

        org.joml.Matrix4f shared = frame.worldTransform(pivot);
        BlockAnimationSnapshot snapshot = new BlockAnimationSnapshot(pos, null);
        snapshot.setSharedWorldTransform(shared);

        // Camera at (-750, 105, -530)
        net.minecraft.client.util.math.MatrixStack matrices = new net.minecraft.client.util.math.MatrixStack();
        matrices.translate(750.0, -105.0, 530.0);
        BlockAnimationRenderer.applyBlockModelTransform(matrices, pos, snapshot, null);

        // A local block vertex (0.5, 0.5, 0.5) must land at shared * (pos + (0.5, 0.5, 0.5)) - cameraPos
        org.joml.Vector3f actual = matrices.peek().getPositionMatrix()
                .transformPosition(new org.joml.Vector3f(0.5f, 0.5f, 0.5f));
        org.joml.Vector3f expectedWorld = shared.transformPosition(
                new org.joml.Vector3f(pos.getX() + 0.5f, pos.getY() + 0.5f, pos.getZ() + 0.5f));
        assertEquals(expectedWorld.x + 750.0f, actual.x, 1e-3f);
        assertEquals(expectedWorld.y - 105.0f, actual.y, 1e-3f);
        assertEquals(expectedWorld.z + 530.0f, actual.z, 1e-3f);
    }

    @Test
    void wholeContainerEventTimeSupportsAutoBounceLandingCustomAndOffset() {
        ClipAnimationConfig cfg = ClipAnimationConfig.defaultConfig();
        cfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        cfg.setDuration(2.0f);
        cfg.setDelay(0.0f);
        var whole = cfg.getWholeContainer();
        whole.setEffect(WholeContainerAnimationConfig.Effect.FLY);
        whole.setDustPreset(DustPreset.COLOSSAL_IMPACT);

        // AUTO + non-bounce enter -> window end (1.0 + 2.0 = 3.0)
        assertEquals(3.0f, WholeContainerDust.eventTime(cfg, 1.0f, 5.0f, false), 1e-4f);
        // AUTO + exit -> window start (1.0)
        assertEquals(1.0f, WholeContainerDust.eventTime(cfg, 1.0f, 5.0f, true), 1e-4f);

        // AUTO + BOUNCE enter -> first ground contact at phase 0.40 (1.0 + 0.4 * 2.0 = 1.8)
        whole.setMotion(WholeContainerAnimationConfig.Motion.BOUNCE);
        whole.setMotionStrength(1.0f);
        assertEquals(1.8f, WholeContainerDust.eventTime(cfg, 1.0f, 5.0f, false), 1e-4f);

        // START / END / CUSTOM + time offset
        whole.setEffectTrigger(WholeContainerAnimationConfig.EffectTrigger.START);
        assertEquals(1.0f, WholeContainerDust.eventTime(cfg, 1.0f, 5.0f, false), 1e-4f);
        whole.setEffectTrigger(WholeContainerAnimationConfig.EffectTrigger.END);
        assertEquals(3.0f, WholeContainerDust.eventTime(cfg, 1.0f, 5.0f, false), 1e-4f);
        whole.setEffectTrigger(WholeContainerAnimationConfig.EffectTrigger.CUSTOM);
        whole.setEffectTriggerProgress(0.25f);
        whole.setEffectTimeOffset(-0.20f);
        assertEquals(1.3f, WholeContainerDust.eventTime(cfg, 1.0f, 5.0f, false), 1e-4f);
    }

    @Test
    void effectDurationScalesWaveDelaysAndParticleLifetimes() {
        List<BlockPos> blocks = cube(6, 5, 6);
        WholeContainerAnimationConfig shortCfg = new WholeContainerAnimationConfig();
        shortCfg.setDustPreset(DustPreset.ROLLING_SMOKE);
        shortCfg.setEffectDuration(0.6f);

        WholeContainerAnimationConfig longCfg = new WholeContainerAnimationConfig();
        longCfg.setDustPreset(DustPreset.ROLLING_SMOKE);
        longCfg.setEffectDuration(3.0f);

        List<Wave> shortWaves = WholeContainerCinematicBurst.buildWaves(blocks, shortCfg, 11L);
        List<Wave> longWaves = WholeContainerCinematicBurst.buildWaves(blocks, longCfg, 11L);

        assertTrue(longWaves.getLast().delaySeconds() > shortWaves.getLast().delaySeconds() * 2.0f);
        int shortAvgAge = shortWaves.get(1).particles().getFirst().maxAgeTicks();
        int longAvgAge = longWaves.get(1).particles().getFirst().maxAgeTicks();
        assertTrue(longAvgAge > shortAvgAge * 2);
    }

    @Test
    void upgradedPerBlockPresetsCoverAllSixEffectTypesAndAdaptExitTiming() {
        var presets = com.director.core.animation.effect.preset.EffectPresetRegistry.getPresets();
        assertEquals(6, presets.size());

        var usedTypes = EnumSet.noneOf(com.director.core.animation.effect.EffectType.class);
        for (var preset : presets) {
            ClipAnimationConfig cfg = ClipAnimationConfig.defaultConfig();
            preset.applyTo(cfg);
            assertFalse(cfg.getEffects().isEmpty(), preset.getClass().getSimpleName() + " must add effects");
            for (var inst : cfg.getEffects()) {
                usedTypes.add(inst.getType());
                assertFalse(inst.getParams().isEmpty(), "Effect must initialize default params");
            }
        }
        assertEquals(EnumSet.allOf(com.director.core.animation.effect.EffectType.class), usedTypes,
                "All 6 block EffectTypes should be represented across the 6 presets");

        // HeavyImpact & ConstructionDust adapt to early trigger on EXIT (demolition)
        ClipAnimationConfig exitCfg = ClipAnimationConfig.defaultConfig();
        exitCfg.setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        new com.director.core.animation.effect.preset.HeavyImpactPreset().applyTo(exitCfg);
        assertTrue(exitCfg.getEffects().stream().allMatch(e -> e.getStartOffset() < 0.1f));
    }

    @Test
    void voxelDebris3dIsDeterministicReversibleAndRespectsGroundFloor() {
        List<BlockPos> blocks = cube(6, 5, 6);
        WholeContainerAnimationConfig cfg = new WholeContainerAnimationConfig();
        cfg.setDustPreset(DustPreset.COLOSSAL_IMPACT);
        cfg.setEffectDuration(1.8f);
        assertTrue(cfg.isDebris3dEnabled());

        // Before trigger & after duration -> empty
        assertTrue(WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 1.99f).isEmpty());
        assertTrue(WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 3.85f).isEmpty());

        // Mid-flight sample at 2.35s
        var at235 = WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 2.35f);
        assertFalse(at235.isEmpty());
        assertTrue(at235.size() <= WholeContainerVoxelDebris.MAX_SHARDS);
        for (var shard : at235) {
            assertTrue(shard.y() >= 64.0 + shard.scale() * 0.5 - 1e-4, "Shard must not tunnel below bottomY");
            assertTrue(shard.scale() > 0.01f && shard.scale() <= 0.70f);
        }

        // Advance forward to 2.90s, then scrub backward to 2.35s -> exact identical poses
        var at290 = WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 2.90f);
        assertFalse(at290.isEmpty());
        assertNotEquals(at235, at290);
        var backTo235 = WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 2.35f);
        assertEquals(at235, backTo235, "Backward scrubbing must reproduce bit-identical 3D debris poses");

        // Export context produces exact same 3D debris poses as preview
        TimelineSamplingContext.run(TimelineSamplingContext.EXPORT, () -> {
            var exportAt235 = WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 2.35f);
            assertEquals(at235, exportAt235);
        });

        // Toggling off disables 3D debris cleanly
        cfg.setDebris3dEnabled(false);
        assertTrue(WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 2.35f).isEmpty());

        // Standalone 3D debris works even when DustPreset == NONE (no vanilla smoke particles)
        cfg.setDustPreset(DustPreset.NONE);
        cfg.setDebris3dEnabled(true);
        assertFalse(cfg.isDustEnabled());
        assertFalse(WholeContainerVoxelDebris.sample(blocks, cfg, 123L, 2.0f, 2.35f).isEmpty());
    }

    @Test
    void wholeContainerCameraShakeIsDeterministicSyncedToBounceAndRespectsMuteAndExport() {
        var model = new com.director.timeline.model.TimelineModel(
                new com.director.timeline.model.TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var track = new com.director.timeline.model.TimelineTrack("Blocks",
                com.director.timeline.model.TrackType.CONTAINER);
        model.addTrack(track);

        var clip = new com.director.timeline.model.TimelineClip("Tower", 1.0f, 5.0f, 0);
        java.util.UUID containerId = java.util.UUID.randomUUID();
        clip.bindToContainer(containerId, "Tower");
        var cfg = clip.getAnimationConfigForEditing();
        cfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        cfg.setDuration(2.0f);
        var whole = cfg.getWholeContainer();
        whole.setEffect(WholeContainerAnimationConfig.Effect.FLY);
        whole.setMotion(WholeContainerAnimationConfig.Motion.BOUNCE);
        whole.setMotionStrength(1.0f);
        whole.setDustPreset(DustPreset.COLOSSAL_IMPACT);
        whole.setCameraShakeIntensity(1.2f);
        whole.setCameraShakeDuration(0.50f);
        assertTrue(whole.isCameraShakeEnabled());
        track.addClip(clip);

        // Bounce first contact is at 1.0 + 0.4 * 2.0 = 1.80s
        var base = new com.director.timeline.playback.camera.CameraSample(
                new net.minecraft.util.math.Vec3d(0, 70, 10), 0f, 0f, 0f, 70f, 0.05f, 1000f, false, 10f, 1.4f);

        // Before impact (1.75s) and after duration (2.35s) -> exact base sample untouched
        assertSame(base, WholeContainerCameraShake.apply(model, base, 1.75f, id -> true));
        assertSame(base, WholeContainerCameraShake.apply(model, base, 2.35f, id -> true));

        // During impact window (1.85s) -> deterministic rotational + positional shake
        var s1 = WholeContainerCameraShake.apply(model, base, 1.85f, id -> true);
        var s2 = WholeContainerCameraShake.apply(model, base, 1.85f, id -> true);
        assertEquals(s1, s2);
        assertNotEquals(base.yaw(), s1.yaw());
        assertNotEquals(base.pitch(), s1.pitch());
        assertNotEquals(base.position().y, s1.position().y);
        // Preserves FOV, DOF, clipping planes
        assertEquals(base.fov(), s1.fov());
        assertEquals(base.depthOfFieldEnabled(), s1.depthOfFieldEnabled());
        assertEquals(base.nearPlane(), s1.nearPlane());
        assertEquals(base.farPlane(), s1.farPlane());

        // Invalid/missing container reference never shakes
        assertSame(base, WholeContainerCameraShake.apply(model, base, 1.85f, id -> false));

        // Muted or hidden track suppresses camera shake
        track.setMuted(true);
        assertSame(base, WholeContainerCameraShake.apply(model, base, 1.85f, id -> true));
        track.setMuted(false);
        track.setVisible(false);
        assertSame(base, WholeContainerCameraShake.apply(model, base, 1.85f, id -> true));
        track.setVisible(true);

        // Works standalone even when DustPreset == NONE
        whole.setDustPreset(DustPreset.NONE);
        whole.setCameraShakeEnabled(true);
        assertNotEquals(base, WholeContainerCameraShake.apply(model, base, 1.85f, id -> true));

        // Multi-container simultaneous impact stays bounded via 1/sqrt(N) normalization
        var clip2 = new com.director.timeline.model.TimelineClip("Tower2", 1.0f, 5.0f, 0);
        clip2.bindToContainer(java.util.UUID.randomUUID(), "Tower2");
        clip2.setAnimationConfig(cfg.copy());
        track.addClip(clip2);
        var dual = WholeContainerCameraShake.apply(model, base, 1.85f, id -> true);
        assertTrue(Math.abs(dual.yaw() - base.yaw()) < 5.0f && Math.abs(dual.pitch() - base.pitch()) < 5.0f);
    }

    @Test
    void allEightIndependentWholeContainerCombinationsAndLegacyJsonDefaultsWorkCleanly() {
        List<BlockPos> blocks = cube(4, 4, 4);
        var base = new com.director.timeline.playback.camera.CameraSample(
                new net.minecraft.util.math.Vec3d(0, 70, 10), 0f, 0f, 0f, 70f, 0.05f, 1000f, false, 10f, 1.4f);

        for (int mask = 0; mask < 8; mask++) {
            boolean dustOn = (mask & 1) != 0;
            boolean debrisOn = (mask & 2) != 0;
            boolean shakeOn = (mask & 4) != 0;

            var model = new com.director.timeline.model.TimelineModel(
                    new com.director.timeline.model.TimelineViewportState(), false);
            var track = new com.director.timeline.model.TimelineTrack("C",
                    com.director.timeline.model.TrackType.CONTAINER);
            model.addTrack(track);
            var clip = new com.director.timeline.model.TimelineClip("Box", 0f, 2f, 0);
            clip.bindToContainer(java.util.UUID.randomUUID(), "Box");
            var cfg = clip.getAnimationConfigForEditing();
            cfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
            cfg.setDuration(1.0f);
            var w = cfg.getWholeContainer();
            w.setDustPreset(dustOn ? DustPreset.ROLLING_SMOKE : DustPreset.NONE);
            w.setDebris3dEnabled(debrisOn);
            w.setCameraShakeEnabled(shakeOn);
            // Explicitly set dustIntensity = 0 when dust is off to prove 3D debris has no implicit dependency
            if (!dustOn) w.setDustIntensity(0f);
            track.addClip(clip);

            assertEquals(dustOn, !WholeContainerCinematicBurst.buildWaves(blocks, w, 5L).isEmpty());
            assertEquals(debrisOn, !WholeContainerVoxelDebris.sample(blocks, w, 5L, 1.0f, 1.2f).isEmpty());
            var shaken = WholeContainerCameraShake.apply(model, base, 1.05f, id -> true);
            assertEquals(shakeOn, !shaken.equals(base));
        }

        // Legacy JSON missing cameraShakeEnabled & debris3dEnabled must default to false (no silent change)
        Gson gson = new Gson();
        WholeContainerAnimationConfig legacyShockwave = gson.fromJson(
                "{\"dustPreset\":\"SHOCKWAVE\",\"dustEnabled\":true}", WholeContainerAnimationConfig.class);
        assertFalse(legacyShockwave.isCameraShakeEnabled());
        assertFalse(legacyShockwave.isDebris3dEnabled());

        WholeContainerAnimationConfig legacyDebris = gson.fromJson(
                "{\"dustPreset\":\"DEBRIS_CLOUD\",\"dustEnabled\":true}", WholeContainerAnimationConfig.class);
        assertFalse(legacyDebris.isDebris3dEnabled());
        assertFalse(legacyDebris.isCameraShakeEnabled());
    }
}
