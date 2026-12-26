package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.1 pure-Java performance measurement &amp; audit harness (Tasks 03, 05, 06).
 *
 * <p>No machine-dependent absolute millisecond assertions — records deterministic avg / P50 / P95 / max
 * timings and exact cache hit/miss/invalidation counts to stdout for the G.1 baseline report.</p>
 */
class Phase28G1ActorPerformanceAuditBenchmarkTest {

    @BeforeEach
    void setUp() {
        ActorPerformanceMetrics.get().reset();
        ActorPerformanceMetrics.get().setEnabled(true);
    }

    @AfterEach
    void tearDown() {
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorPathLibraryManager.getInstance().clear();
    }

    private record Stats(double avgMs, double p50Ms, double p95Ms, double maxMs, int samples) {
        static Stats ofNanos(long[] nanos) {
            long[] copy = nanos.clone();
            Arrays.sort(copy);
            long sum = 0L;
            for (long n : copy) sum += n;
            double avg = (sum / 1_000_000.0) / copy.length;
            double p50 = copy[copy.length / 2] / 1_000_000.0;
            double p95 = copy[Math.min(copy.length - 1, (int) Math.floor(copy.length * 0.95))] / 1_000_000.0;
            double max = copy[copy.length - 1] / 1_000_000.0;
            return new Stats(avg, p50, p95, max, copy.length);
        }

        String format() {
            return String.format(Locale.ROOT, "avg=%.4fms p50=%.4fms p95=%.4fms max=%.4fms (n=%d)",
                    avgMs, p50Ms, p95Ms, maxMs, samples);
        }
    }

    // ==================== Task 03: Prop History Reconstruction Scaling ====================

    @Test
    void measurePropHistoryReconstructionScalingAcrossEventCounts() {
        int[] counts = {10, 100, 500, 1000};
        float duration = 600f;
        int samplesPerPoint = 40;

        System.out.println("=== G.1 TASK 03: PROP HISTORY RECONSTRUCTION SCALING ===");
        for (int eventCount : counts) {
            ActorRegistryManager.getInstance().clear();
            Actor actor = new Actor("PropBench_" + eventCount, ActorType.PLAYER);
            ActorRegistryManager.getInstance().registerActor(actor);
            ActorTrack payload = new ActorTrack(actor.getName());
            payload.setActorRef(new ActorRef(actor.getActorId()));
            EntitySpawnClip spawn = new EntitySpawnClip("LongSpawn", 0f, duration);
            payload.addClip(spawn);

            for (int i = 0; i < eventCount; i++) {
                float t = 0.5f + ((duration - 2f) * i) / Math.max(1, eventCount);
                EntityActionClip ev = new EntityActionClip("E" + i, t, t + 0.1f);
                if (i % 2 == 0) {
                    ev.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
                    ev.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));
                } else {
                    ev.setActionType(EntityActionClip.ActionType.DETACH_PROP);
                    ev.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name()));
                }
                payload.addClip(ev);
            }

            // Warm up horizon compilation
            ActorPropTimelineSampler.heldAt(payload, duration - 1f);

            float[] probes = {duration * 0.05f, duration * 0.50f, duration * 0.95f};
            String[] labels = {"start(5%)", "mid(50%)", "end(95%)"};
            for (int p = 0; p < probes.length; p++) {
                ActorPerformanceMetrics.get().reset();
                long[] timings = new long[samplesPerPoint];
                for (int s = 0; s < samplesPerPoint; s++) {
                    float t = probes[p] + s * 0.01f;
                    long t0 = System.nanoTime();
                    var held = ActorPropTimelineSampler.heldAt(payload, t);
                    timings[s] = System.nanoTime() - t0;
                    assertNotNull(held);
                }
                Stats st = Stats.ofNanos(timings);
                System.out.printf(Locale.ROOT,
                        "events=%4d | %s | %s | rebuilds=%d | replayed=%d%n",
                        eventCount, labels[p], st.format(),
                        ActorPerformanceMetrics.get().propHistoryRebuildCount.get(),
                        ActorPerformanceMetrics.get().propEventsReplayedCount.get());
            }
        }
    }

    // ==================== Task 05: Cache Invalidation Audit ====================

    @Test
    void measureCacheInvalidationBlastRadiusAcrossActors() {
        var scene = ActorPerformanceStressFixture.build(ActorPerformanceStressFixture.Tier.S);
        int n = scene.payloads().size();
        ActorTrackSampleCache[] caches = new ActorTrackSampleCache[n];
        for (int i = 0; i < n; i++) {
            caches[i] = new ActorTrackSampleCache(scene.payloads().get(i),
                    new EntityClipSampler(scene.payloads().get(i)), ActorRegistryManager.getInstance());
        }

        // Prime clip, historical pose, and prop caches on all 5 actors at t=5.0s
        long pathRev = ActorPathLibraryManager.getInstance().geometryRevision();
        for (int i = 0; i < n; i++) {
            int idx = i;
            caches[i].sampleClips(5.0f, pathRev, false);
            caches[i].committedPose(5.0f, pathRev, 1, () -> new ActorTrackSampleCache.CommittedPose(scene.actors().get(idx), null, null));
            caches[i].propSnapshot(5.0f, pathRev, 1, () -> new ActorPropTimelineSampler.Snapshot(Map.of(), List.of()));
        }

        System.out.println("=== G.1 TASK 05: CACHE INVALIDATION AUDIT (5 actors, edit Actor 0) ===");

        // Scenario 1: Edit Actor 0's clip/spawn (bumps ActorTrack.globalSamplingRevision)
        ActorPerformanceMetrics.get().reset();
        scene.payloads().get(0).getClips().get(0).setName("RenamedSpawn");
        // Explicitly bump Actor 0 sampling revision by adding/removing a dummy clip
        var dummy = new EntityStateClip("Tmp", 1f, 2f);
        scene.payloads().get(0).addClip(dummy);
        scene.payloads().get(0).removeClip(dummy.getId());
        for (int i = 1; i < n; i++) {
            int idx = i;
            caches[i].sampleClips(5.0f, pathRev, false);
            caches[i].committedPose(5.0f, pathRev, 1, () -> new ActorTrackSampleCache.CommittedPose(scene.actors().get(idx), null, null));
            caches[i].propSnapshot(5.0f, pathRev, 1, () -> new ActorPropTimelineSampler.Snapshot(Map.of(), List.of()));
        }
        long otherClipInv = ActorPerformanceMetrics.get().clipCacheInvalidations.get();
        long otherPoseInv = ActorPerformanceMetrics.get().poseCacheInvalidations.get();
        long otherPropMiss = ActorPerformanceMetrics.get().propCacheMisses.get();
        System.out.printf(Locale.ROOT,
                "Edit Actor0 track -> other 4 actors: clipInv=%d, poseInv=%d, propMiss=%d%n",
                otherClipInv, otherPoseInv, otherPropMiss);
        // Phase 2.8-G.2.2: only actors with actual cross-actor relations (not independent actors) invalidate;
        // in Tier S (5 actors) without a scene resolver, the 1 independent actor stays valid (< 4).
        assertEquals(0, otherClipInv);
        assertTrue(otherPoseInv < n - 1, "At least one independent actor must not invalidate (got " + otherPoseInv + ")");
        assertTrue(otherPropMiss < n - 1, "At least one independent actor must not miss props (got " + otherPropMiss + ")");

        // Scenario 2: Edit an independent (unreferenced) AnimationAsset -> bumps AnimationAssetLibrary.revision()
        // First re-prime Actor0 so its Scenario 1 edit is not double-counted in Scenario 2.
        caches[0].sampleClips(5.0f, pathRev, false);
        caches[0].committedPose(5.0f, pathRev, 1, () -> new ActorTrackSampleCache.CommittedPose(scene.actors().get(0), null, null));
        caches[0].propSnapshot(5.0f, pathRev, 1, () -> new ActorPropTimelineSampler.Snapshot(Map.of(), List.of()));
        ActorPerformanceMetrics.get().reset();
        AnimationAsset unrelated = new AnimationAsset("g1:unrelated_asset", "Unrelated",
                ArticulatedPlayerRig.DEFINITION, 1.0f, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getEditorInstance().register(unrelated);
        for (int i = 0; i < n; i++) {
            int idx = i;
            caches[i].sampleClips(5.0f, pathRev, false);
            caches[i].committedPose(5.0f, pathRev, 1, () -> new ActorTrackSampleCache.CommittedPose(scene.actors().get(idx), null, null));
            caches[i].propSnapshot(5.0f, pathRev, 1, () -> new ActorPropTimelineSampler.Snapshot(Map.of(), List.of()));
        }
        System.out.printf(Locale.ROOT,
                "Register unrelated asset -> all 5 actors: clipInv=%d, poseInv=%d, propMiss=%d%n",
                ActorPerformanceMetrics.get().clipCacheInvalidations.get(),
                ActorPerformanceMetrics.get().poseCacheInvalidations.get(),
                ActorPerformanceMetrics.get().propCacheMisses.get());
        // Phase 2.8-G.2.2: registering an unreferenced AnimationAsset causes 0 invalidations across all 5 actors
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get());
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get());
        assertEquals(0, ActorPerformanceMetrics.get().propCacheMisses.get());
    }

    // ==================== Task 06: S / M / L / XL Pure-Java Stress Benchmark ====================

    @Test
    void measurePureJavaEvaluationAcrossSMLXLScenarios() {
        System.out.println("=== G.1 TASK 06: S / M / L / XL PURE-JAVA EVALUATION BASELINE ===");
        int framesPerTier = 30;
        for (var tier : ActorPerformanceStressFixture.Tier.values()) {
            var scene = ActorPerformanceStressFixture.build(tier);
            int actorCount = scene.payloads().size();
            ActorTrackSampleCache[] caches = new ActorTrackSampleCache[actorCount];
            for (int i = 0; i < actorCount; i++) {
                caches[i] = new ActorTrackSampleCache(scene.payloads().get(i),
                        new EntityClipSampler(scene.payloads().get(i)), ActorRegistryManager.getInstance());
            }
            long pathRev = ActorPathLibraryManager.getInstance().geometryRevision();

            // Warm-up 3 frames
            for (int w = 0; w < 3; w++) {
                evaluateAllActorsFrame(scene, caches, pathRev, 1.0f + w * 0.05f);
            }

            ActorPerformanceMetrics.get().reset();
            long[] frameNanos = new long[framesPerTier];
            float startT = tier.durationSeconds * 0.2f;
            for (int f = 0; f < framesPerTier; f++) {
                float t = startT + f * 0.05f; // 20 fps playback stepping
                long t0 = System.nanoTime();
                evaluateAllActorsFrame(scene, caches, pathRev, t);
                frameNanos[f] = System.nanoTime() - t0;
            }
            Stats st = Stats.ofNanos(frameNanos);
            var m = ActorPerformanceMetrics.get();
            System.out.printf(Locale.ROOT,
                    "Tier %-2s (actors=%3d, props=%3d, len=%4.0fs) | %s | clipHit/Miss=%d/%d | propHit/Miss=%d/%d | propRebuilds=%d replayed=%d%n",
                    tier.name(), tier.actors, tier.propEvents, tier.durationSeconds,
                    st.format(),
                    m.clipCacheHits.get(), m.clipCacheMisses.get(),
                    m.propCacheHits.get(), m.propCacheMisses.get(),
                    m.propHistoryRebuildCount.get(), m.propEventsReplayedCount.get());
        }
    }

    private static void evaluateAllActorsFrame(
            ActorPerformanceStressFixture.BuiltScene scene,
            ActorTrackSampleCache[] caches,
            long pathRev,
            float time) {
        int n = scene.payloads().size();
        for (int i = 0; i < n; i++) {
            ActorTrack payload = scene.payloads().get(i);
            var sample = caches[i].sampleClips(time, pathRev, true);
            assertNotNull(sample);
            var propSnap = caches[i].propSnapshot(time, pathRev, 1,
                    () -> ActorPropTimelineSampler.sampleTransforms(payload, time, (at, slot, att) -> null));
            assertNotNull(propSnap);
        }
    }
}
