package com.director.lighting;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.2 numerical equivalence tests (all 4 light types + edge cases + superposition)
 * and repeatable multi-round Headless CPU A/B stress benchmarks (G2-D, G2-E, G2-G, G2-H).
 */
class Phase210G2SpatialMathAndBenchmarkTest {

    @AfterEach
    void tearDown() {
        PointLightRuntime.clear();
    }

    private static List<PointLight> createMixedScene(int count, long seed) {
        Random rng = new Random(seed);
        List<PointLight> lights = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double x = (rng.nextDouble() - 0.5) * 32.0;
            double y = 60.0 + rng.nextDouble() * 16.0;
            double z = (rng.nextDouble() - 0.5) * 32.0;
            float brightness = 4.0f + rng.nextFloat() * 11.0f;
            float range = 4.0f + rng.nextFloat() * 14.0f;
            float[] falloffs = { 0.5f, 1.0f, 1.5f, 2.0f, 3.0f };
            float falloff = falloffs[i % falloffs.length];
            float yaw = rng.nextFloat() * 360f - 180f;
            float pitch = rng.nextFloat() * 180f - 90f;

            int kind = i % 4;
            if (kind == 0) {
                // POINT
                lights.add(new PointLight(UUID.randomUUID(), "Pt" + i, x, y, z,
                        brightness, range, falloff, true));
            } else if (kind == 1) {
                // SPOTLIGHT
                float angle = 15f + rng.nextFloat() * 90f;
                float softness = (i % 8 == 1) ? 0f : rng.nextFloat();
                lights.add(new PointLight(UUID.randomUUID(), "Spot" + i, x, y, z,
                        brightness, range, falloff, true,
                        LightType.POINT, List.of(), 2f, 2f, yaw, pitch, "",
                        new LightRig(true, angle, softness, 0f, null)));
            } else if (kind == 2) {
                // LINE (including a zero-length degenerate segment to test edge-case safety)
                List<LightPoint> anchors = List.of(
                        new LightPoint(0, 0, 0),
                        new LightPoint(0, 0, 0), // degenerate zero-length segment
                        new LightPoint(2.5, 1.0, -1.5),
                        new LightPoint(4.0, -0.5, 2.0));
                lights.add(new PointLight(UUID.randomUUID(), "Line" + i, x, y, z,
                        brightness, range, falloff, true,
                        LightType.LINE, anchors, 2f, 2f, yaw, pitch, "", LightRig.DEFAULT));
            } else {
                // AREA
                float w = 1.0f + rng.nextFloat() * 6.0f;
                float h = 1.0f + rng.nextFloat() * 4.0f;
                lights.add(new PointLight(UUID.randomUUID(), "Area" + i, x, y, z,
                        brightness, range, falloff, true,
                        LightType.AREA, List.of(), w, h, yaw, pitch, "", LightRig.DEFAULT));
            }
        }
        return lights;
    }

    @Test
    void preparedLightSnapshotMatchesLegacyMathAcrossAllFourLightTypesAndEdgeCases() {
        List<PointLight> scene = createMixedScene(32, 20261230L);
        // Add explicit boundary cases: disabled light, brightness=0, spotlight softness=0 & 1, min range=1
        scene.add(new PointLight(UUID.randomUUID(), "Disabled", 0, 64, 0, 15f, 10f, 1f, false));
        scene.add(new PointLight(UUID.randomUUID(), "ZeroBright", 0, 64, 0, 0f, 10f, 1f, true));
        scene.add(new PointLight(UUID.randomUUID(), "HardSpot", 0, 64, 0, 15f, 12f, 1f, true,
                LightType.POINT, List.of(), 2f, 2f, 0f, -90f, "", new LightRig(true, 10f, 0f, 0f, null)));
        scene.add(new PointLight(UUID.randomUUID(), "SoftSpot", 0, 64, 0, 15f, 1f, 4f, true,
                LightType.POINT, List.of(), 2f, 2f, 45f, 30f, "", new LightRig(true, 120f, 1f, 0f, null)));

        PreparedLightSnapshot prepared = PointLightSampler.prepare(scene);
        assertTrue(prepared.hasActiveLights());
        assertEquals(34, prepared.activeCount(), "Disabled and zero-brightness lights must be filtered out");

        // Empty scene fast-exit
        assertFalse(PreparedLightSnapshot.EMPTY.hasActiveLights());
        assertEquals(0.0, PointLightSampler.level(PreparedLightSnapshot.EMPTY, 0, 64, 0));
        int vanilla = 0x00F0_0030;
        assertEquals(vanilla, PointLightSampler.packed(PreparedLightSnapshot.EMPTY, vanilla, 0, 64, 0));

        // Sample 2,000 points including exact light origins
        Random rng = new Random(991122L);
        double maxAbsDiff = 0.0;
        int packedDiffs = 0;

        // Exact origins first (dx=dy=dz=0 edge case)
        for (PointLight l : scene) {
            double legacy = PointLightSampler.level(scene, l.x(), l.y(), l.z());
            double opt = PointLightSampler.level(prepared, l.x(), l.y(), l.z());
            assertTrue(Double.isFinite(opt), "Optimized level must be finite at light origin");
            maxAbsDiff = Math.max(maxAbsDiff, Math.abs(legacy - opt));
            if (PointLightSampler.packed(scene, vanilla, l.x(), l.y(), l.z())
                    != PointLightSampler.packed(prepared, vanilla, l.x(), l.y(), l.z())) {
                packedDiffs++;
            }
        }

        // Random grid points across the 3D volume
        for (int i = 0; i < 2000; i++) {
            double px = (rng.nextDouble() - 0.5) * 48.0;
            double py = 54.0 + rng.nextDouble() * 28.0;
            double pz = (rng.nextDouble() - 0.5) * 48.0;
            double legacy = PointLightSampler.level(scene, px, py, pz);
            double opt = PointLightSampler.level(prepared, px, py, pz);
            assertTrue(Double.isFinite(opt), "Optimized level must never be NaN or Infinity");
            maxAbsDiff = Math.max(maxAbsDiff, Math.abs(legacy - opt));
            if (PointLightSampler.packed(scene, vanilla, px, py, pz)
                    != PointLightSampler.packed(prepared, vanilla, px, py, pz)) {
                packedDiffs++;
            }
        }

        System.out.printf(Locale.ROOT,
                "[G2-D Numerical Equivalence] 36 mixed lights x 2036 samples | maxAbsDiff=%.3e | packedDiffs=%d%n",
                maxAbsDiff, packedDiffs);
        assertTrue(maxAbsDiff < 1e-11, "Max floating-point error exceeded tolerance: " + maxAbsDiff);
        assertEquals(0, packedDiffs, "Packed Minecraft lightmap output must be 100% identical");
    }

    @Test
    void repeatableMultiRoundHeadlessCpuBenchmarksForSpatialSamplingAndActorBoundLights() {
        final int warmupRounds = 3;
        final int measureRounds = 7;

        System.out.println("[G2-H Spatial Light Sampling CPU A/B Benchmark (4,096 block samples / section, 7 rounds)]");
        int[] lightCounts = { 0, 16, 32, 60, 128 };
        for (int lightCount : lightCounts) {
            List<PointLight> scene = createMixedScene(lightCount, 4242L + lightCount);
            PreparedLightSnapshot prepared = PointLightSampler.prepare(scene);

            double[] legacyMs = new double[measureRounds];
            double[] optMs = new double[measureRounds];
            double maxErr = 0.0;

            for (int r = -warmupRounds; r < measureRounds; r++) {
                long t0 = System.nanoTime();
                double legacySink = 0.0;
                for (int bx = 0; bx < 16; bx++) {
                    for (int by = 0; by < 16; by++) {
                        for (int bz = 0; bz < 16; bz++) {
                            legacySink += PointLightSampler.level(scene, bx - 8 + 0.5, 60 + by + 0.5, bz - 8 + 0.5);
                        }
                    }
                }
                long t1 = System.nanoTime();

                long t2 = System.nanoTime();
                double optSink = 0.0;
                for (int bx = 0; bx < 16; bx++) {
                    for (int by = 0; by < 16; by++) {
                        for (int bz = 0; bz < 16; bz++) {
                            optSink += PointLightSampler.level(prepared, bx - 8 + 0.5, 60 + by + 0.5, bz - 8 + 0.5);
                        }
                    }
                }
                long t3 = System.nanoTime();

                maxErr = Math.max(maxErr, Math.abs(legacySink - optSink));
                if (r >= 0) {
                    legacyMs[r] = (t1 - t0) / 1e6;
                    optMs[r] = (t3 - t2) / 1e6;
                }
            }

            Arrays.sort(legacyMs);
            Arrays.sort(optMs);
            System.out.printf(Locale.ROOT,
                    "  lights=%3d | legacy med=%.3f ms [%.3f..%.3f] | opt med=%.3f ms [%.3f..%.3f] | sumErr=%.3e%n",
                    lightCount,
                    legacyMs[measureRounds / 2], legacyMs[0], legacyMs[measureRounds - 1],
                    optMs[measureRounds / 2], optMs[0], optMs[measureRounds - 1],
                    maxErr);
            assertTrue(maxErr < 1e-8, "Sum equivalence drifted for lights=" + lightCount + ": " + maxErr);
        }

        System.out.println("[G2-H Actor-Bound Lighting Evaluation CPU Benchmark (60 ticks per round, 7 rounds)]");
        runActorBoundScenario("60L -> 1A (paused stationary)", 60, 1, false, warmupRounds, measureRounds);
        runActorBoundScenario("60L -> 1A (moving)", 60, 1, true, warmupRounds, measureRounds);
        runActorBoundScenario("60L -> 8A (moving)", 60, 8, true, warmupRounds, measureRounds);
        runActorBoundScenario("60L -> 32A (moving)", 60, 32, true, warmupRounds, measureRounds);
        runActorBoundScenario("60L -> 64A (moving)", 60, 64, true, warmupRounds, measureRounds);
    }

    private static void runActorBoundScenario(String label, int lightCount, int actorCount, boolean moving,
                                              int warmupRounds, int measureRounds) {
        List<UUID> actors = new ArrayList<>(actorCount);
        for (int i = 0; i < actorCount; i++) actors.add(UUID.randomUUID());

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        TimelineTrack track = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(track);
        for (int i = 0; i < lightCount; i++) {
            UUID actorId = actors.get(i % actorCount);
            PointLight light = new PointLight(UUID.randomUUID(), "BL" + i,
                    0.5, 1.5, 0.0, 14f, 10f, 1f, true,
                    LightType.POINT, List.of(), 2f, 2f, 0f, 0f, "",
                    new LightRig(true, 45f, 0.3f, 0f, actorId));
            model.replacePointLight(light.id(), light);
            track.addClip(new LightTimelineClip(light.name(), 0f, 20f, light.id()));
        }
        model.setCurrentTime(1.0f);

        Map<UUID, LightAttachments.ResolvedPose> poses = new HashMap<>(actorCount * 2);
        for (int i = 0; i < actorCount; i++) {
            poses.put(actors.get(i), new LightAttachments.ResolvedPose(true, i * 2.0, 64.0, 0.0, 0f, 0f));
        }
        LightAttachments.PoseResolver resolver = (m, target, exp) ->
                poses.getOrDefault(target, LightAttachments.ResolvedPose.ABSENT);

        double[] optMs = new double[measureRounds];
        double[] legacyMs = new double[measureRounds];
        long optPoseSamples = 0, optTransforms = 0, optRebuilds = 0;

        for (int r = -warmupRounds; r < measureRounds; r++) {
            // Legacy simulation: every tick runs LightTimelineSampler.sample + resolves & transforms every light
            long lt0 = System.nanoTime();
            int legacyCount = 0;
            for (int tick = 0; tick < 60; tick++) {
                if (moving) {
                    model.setCurrentTime(1.0f + tick * 0.05f);
                    for (int a = 0; a < actorCount; a++) {
                        poses.put(actors.get(a), new LightAttachments.ResolvedPose(true, a * 2.0 + tick * 0.1, 64.0, 0.0, tick * 1.5f, 0f));
                    }
                }
                List<PointLight> sampled = LightTimelineSampler.sample(model, model.getCurrentTime());
                List<PointLight> out = new ArrayList<>(sampled.size());
                for (PointLight l : sampled) {
                    LightAttachments.ResolvedPose p = resolver.resolve(model, l.rig().actorId(), false);
                    if (p.present()) {
                        out.add(LightAttachments.transform(l, p.x(), p.y(), p.z(), p.yaw(), p.pitch()));
                    }
                }
                legacyCount += out.size();
            }
            long lt1 = System.nanoTime();

            // Optimized path: PointLightRuntime.evaluateLightsIncremental
            PointLightRuntime.clear();
            model.setCurrentTime(1.0f);
            for (int a = 0; a < actorCount; a++) {
                poses.put(actors.get(a), new LightAttachments.ResolvedPose(true, a * 2.0, 64.0, 0.0, 0f, 0f));
            }
            long p0 = PointLightRuntime.attachmentPoseSampleCount();
            long tr0 = PointLightRuntime.attachmentTransformCount();
            long rb0 = PointLightRuntime.lightCacheRebuildCount();

            long ot0 = System.nanoTime();
            int optCount = 0;
            for (int tick = 0; tick < 60; tick++) {
                if (moving) {
                    model.setCurrentTime(1.0f + tick * 0.05f);
                    for (int a = 0; a < actorCount; a++) {
                        poses.put(actors.get(a), new LightAttachments.ResolvedPose(true, a * 2.0 + tick * 0.1, 64.0, 0.0, tick * 1.5f, 0f));
                    }
                }
                optCount += PointLightRuntime.evaluateLightsIncremental(model, true, resolver, false).size();
            }
            long ot1 = System.nanoTime();

            assertEquals(legacyCount, optCount);
            if (r >= 0) {
                legacyMs[r] = (lt1 - lt0) / 1e6;
                optMs[r] = (ot1 - ot0) / 1e6;
                optPoseSamples = PointLightRuntime.attachmentPoseSampleCount() - p0;
                optTransforms = PointLightRuntime.attachmentTransformCount() - tr0;
                optRebuilds = PointLightRuntime.lightCacheRebuildCount() - rb0;
            }
        }

        Arrays.sort(legacyMs);
        Arrays.sort(optMs);
        System.out.printf(Locale.ROOT,
                "  %-30s | legacy med=%.3f ms [%.3f..%.3f] | opt med=%.3f ms [%.3f..%.3f] | poses=%d transforms=%d rebuilds=%d%n",
                label,
                legacyMs[measureRounds / 2], legacyMs[0], legacyMs[measureRounds - 1],
                optMs[measureRounds / 2], optMs[0], optMs[measureRounds - 1],
                optPoseSamples, optTransforms, optRebuilds);
    }
}
