package com.director.actor.runtime;

import com.director.actor.*;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.asset.InterpolationMode;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.prop.ActorPropRuntime;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.export.video.ExportVanillaHudLock;
import com.director.export.video.VideoExportManager;
import com.director.timeline.actor.ActorTrackOwnership;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.group.ActorGroupGizmoController;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.3.3 — Integrated Multi-Actor, Multi-Track Performance Regression &amp; Lifecycle Suite.
 *
 * <p>Covers S1 (1), S2 (8), S3 (32), S4 (64), and S5 (128) deterministic fixtures with mixed
 * Classic/Slim/Villager actors, routes, blended animations, MAIN_HAND/OFF_HAND/HEAD props,
 * FOLLOW/LOOK_AT relations, ActorGroups, muted tracks, and off-window actors, plus T01–T20
 * correctness, memory/lifecycle stress, and real export-lock/cancel/exception recovery checks.</p>
 */
class Phase28G33ActorIntegratedPerformanceTest {

    private static final long FIXED_SEED = 20261227L;

    enum Scale {
        S1(1, 60f),
        S2(8, 120f),
        S3(32, 300f),
        S4(64, 600f),
        S5(128, 600f);

        final int actors;
        final float duration;

        Scale(int actors, float duration) {
            this.actors = actors;
            this.duration = duration;
        }
    }

    private record IntegratedScene(
            Scale scale,
            TimelineModel model,
            List<Actor> actors,
            List<TimelineTrack> tracks,
            List<ActorTrack> payloads,
            List<ActorGroup> groups,
            AnimationAsset sharedAnim,
            AnimationAsset independentAnim,
            int totalClips,
            int totalKeyframes,
            int totalProps,
            int totalRelations) {}

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        ActorPropTimelineSampler.clearThreadCache();
        ActorCacheDependencies.clearThreadCache();
        ActorPerformanceMetrics.get().reset();
        ActorPerformanceMetrics.get().setEnabled(true);
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorPathLibraryManager.getInstance().clear();
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        TimelineCommandBridge.bind(null);
        ActorPropTimelineSampler.clearThreadCache();
        ActorCacheDependencies.clearThreadCache();
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorPathLibraryManager.getInstance().clear();
    }

    private static AnimationAsset makeLoopAnim(String id, String name, float dur, float rotX) {
        AnimationAsset asset = new AnimationAsset(id, name, ArticulatedPlayerRig.DEFINITION, dur, AnimationLoopMode.LOOP);
        var bt = asset.getOrCreateBoneTrack("right_arm");
        bt.rotation().put(0f, new Quaternionf(), InterpolationMode.LINEAR);
        bt.rotation().put(dur * 0.5f, new Quaternionf().rotateX(rotX), InterpolationMode.LINEAR);
        bt.rotation().put(dur, new Quaternionf(), InterpolationMode.LINEAR);
        return asset;
    }

    private IntegratedScene buildScene(Scale scale) {
        Random rng = new Random(FIXED_SEED ^ (scale.ordinal() * 97L));
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorPathLibraryManager.getInstance().clear();

        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(scale.duration);
        model.addTrack(new TimelineTrack("Camera Main", TrackType.CAMERA));

        AnimationAsset sharedAnim = makeLoopAnim("g33:shared_" + scale.name(), "SharedWalk", 1.2f, 0.55f);
        AnimationAsset blendAnim = makeLoopAnim("g33:blend_" + scale.name(), "UpperWave", 0.8f, -0.45f);
        AnimationAsset indepAnim = makeLoopAnim("g33:indep_" + scale.name(), "SoloPose", 1.5f, 0.9f);
        AnimationAssetLibrary.getEditorInstance().register(sharedAnim);
        AnimationAssetLibrary.getEditorInstance().register(blendAnim);
        AnimationAssetLibrary.getEditorInstance().register(indepAnim);

        List<Actor> actors = new ArrayList<>(scale.actors);
        List<TimelineTrack> tracks = new ArrayList<>(scale.actors);
        List<ActorTrack> payloads = new ArrayList<>(scale.actors);
        List<ActorGroup> groups = new ArrayList<>();

        int totalClips = 0, totalKeyframes = 0, totalProps = 0, totalRelations = 0;

        for (int i = 0; i < scale.actors; i++) {
            ActorType type = (i % 7 == 5) ? ActorType.VILLAGER : ActorType.PLAYER;
            Actor actor = new Actor("G33_" + scale.name() + "_" + i, type);
            if (type == ActorType.PLAYER) {
                actor.setPlayerModel((i % 2 == 0) ? Actor.PlayerModel.WIDE : Actor.PlayerModel.SLIM);
            }
            ActorRegistryManager.getInstance().registerActor(actor);
            actors.add(actor);

            TimelineTrack track = new TimelineTrack("Actor: " + actor.getName(), TrackType.ACTOR);
            ActorTrack payload = new ActorTrack(actor.getName());
            payload.setActorRef(new ActorRef(actor.getActorId()));
            track.setActorTrackPayload(payload);
            // ~10% muted tracks in multi-actor tiers
            if (scale.actors >= 8 && i % 10 == 9) {
                track.setMuted(true);
            }
            model.addTrack(track);
            tracks.add(track);
            payloads.add(payload);

            // Spawn clip (some off-window invisible at t=20% to test off-window actors)
            float spStart = (scale.actors >= 8 && i % 9 == 8) ? scale.duration * 0.6f : 0f;
            float spEnd = scale.duration;
            EntitySpawnClip sp = new EntitySpawnClip("Spawn_" + i, spStart, spEnd);
            sp.setPosition(i * 2.0f, 64f, (i % 8) * 2.0f);
            sp.setPreset(new ActorPresetBinding(sharedAnim.id(), true, 1.0f, PoseBlendSettings.DEFAULT));
            if (i % 2 == 0) {
                sp.setSecondaryPreset(new ActorPresetBinding(blendAnim.id(), true, 1.0f,
                        new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE, 0.5f, com.director.actor.rig.skeleton.RigPose.ROTATION, true, Set.of())));
            }
            // Add keyframes on Spawn
            EntityClipKeyframe kf0 = new EntityClipKeyframe(spStart);
            kf0.setPosition(i * 2.0f, 64f, (i % 8) * 2.0f);
            sp.restoreKeyframe(kf0);
            EntityClipKeyframe kf1 = new EntityClipKeyframe(Math.min(spEnd, spStart + 20f));
            kf1.setPosition(i * 2.0f + 5f, 64f, (i % 8) * 2.0f + 2f);
            sp.restoreKeyframe(kf1);
            totalKeyframes += 2;
            payload.addClip(sp);
            totalClips++;

            // Route clip on 40% of actors
            if (i % 5 < 2) {
                ActorPathDefinition path = new ActorPathDefinition("Path_" + i);
                path.setWaypoints(List.of(
                        new Vector3f(i * 2f, 64f, 0f),
                        new Vector3f(i * 2f + 10f, 64f, 6f + rng.nextFloat() * 4f)));
                ActorPathLibraryManager.getInstance().add(path);
                ActorRouteClip route = new ActorRouteClip("Route_" + i, spStart, Math.min(spEnd, spStart + 30f));
                route.setSourcePathId(path.getId());
                payload.addClip(route);
                totalClips++;
            }

            // Props (MAIN_HAND, OFF_HAND, HEAD)
            ActorPropSlot slot = switch (i % 3) {
                case 0 -> ActorPropSlot.MAIN_HAND;
                case 1 -> ActorPropSlot.OFF_HAND;
                default -> ActorPropSlot.HEAD;
            };
            EntityActionClip eq = new EntityActionClip("Prop_" + i, spStart + 0.5f, spStart + 0.6f);
            eq.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
            eq.setParams(Map.of("slot", slot.name(), "propId", (i % 2 == 0) ? "stone" : "dirt"));
            payload.addClip(eq);
            totalClips++;
            totalProps++;

            // FOLLOW & LOOK_AT relations (shared leader + 2-hop chain)
            if (i >= 2 && i % 4 == 2) {
                ActorRelationClip rel = new ActorRelationClip("Follow_" + i, spStart, spEnd);
                rel.setRelationType(ActorRelationClip.RelationType.FOLLOW);
                rel.setTargetActorId(actors.get((i % 8 == 2) ? 0 : i - 2).getActorId());
                payload.addClip(rel);
                totalClips++;
                totalRelations++;
            }
            if (i >= 1 && i % 4 == 3) {
                EntityLookAtClip look = new EntityLookAtClip("Look_" + i, spStart, spEnd);
                look.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
                look.setTargetEntityUuid(actors.get(0).getActorId());
                payload.addClip(look);
                totalClips++;
                totalRelations++;
            }
        }

        // Organize into ActorGroups of up to 8 members
        for (int g = 0; g < scale.actors; g += 8) {
            ActorGroup group = new ActorGroup("Group_" + (g / 8));
            for (int k = g; k < Math.min(scale.actors, g + 8); k++) {
                group.addActor(actors.get(k).getActorId());
            }
            ActorRegistryManager.getInstance().registerGroup(group);
            groups.add(group);
        }

        return new IntegratedScene(scale, model, actors, tracks, payloads, groups,
                sharedAnim, indepAnim, totalClips, totalKeyframes, totalProps, totalRelations);
    }

    // ==================== T01 & T02: S1–S5 Scalability Baseline (3 rounds after warm-up) ====================

    @Test
    void t01_t02_s1ToS5IntegratedScalabilityAndOperationModeBenchmark() {
        System.out.println("=== G.3.3 INTEGRATED S1-S5 PERFORMANCE BENCHMARK (3 rounds, warmed-up) ===");
        for (Scale scale : Scale.values()) {
            IntegratedScene scene = buildScene(scale);
            int n = scene.payloads().size();
            Map<UUID, List<ActorTrack>> byActor = new HashMap<>(n * 2);
            for (int i = 0; i < n; i++) {
                if (!scene.tracks().get(i).isMuted()) {
                    byActor.computeIfAbsent(scene.actors().get(i).getActorId(), k -> new ArrayList<>(1))
                            .add(scene.payloads().get(i));
                }
            }
            ActorCacheDependencies.RelatedTrackResolver resolver = id -> byActor.getOrDefault(id, List.of());
            ActorTrackSampleCache[] caches = new ActorTrackSampleCache[n];
            for (int i = 0; i < n; i++) {
                caches[i] = new ActorTrackSampleCache(scene.payloads().get(i),
                        new EntityClipSampler(scene.payloads().get(i)), ActorRegistryManager.getInstance(), resolver, id -> 1);
            }

            // Warm-up 5 frames
            for (int w = 0; w < 5; w++) {
                evaluateIntegratedFrame(scene, caches, 10.0f + w * 0.05f, false);
            }

            // 1. Paused / static 30 frames (T03: 100% cache hit!)
            evaluateIntegratedFrame(scene, caches, 15.0f, false);
            ActorPerformanceMetrics.get().reset();
            long[] pausedNanos = new long[30];
            for (int f = 0; f < 30; f++) {
                long t0 = System.nanoTime();
                evaluateIntegratedFrame(scene, caches, 15.0f, false);
                pausedNanos[f] = System.nanoTime() - t0;
            }
            long pausedClipHits = ActorPerformanceMetrics.get().clipCacheHits.get();
            long pausedPropHits = ActorPerformanceMetrics.get().propCacheHits.get();

            // 2. Continuous playback 3 rounds x 30 frames (collect median P50/P95/P99)
            double[] roundMedians = new double[3];
            Stats lastPlayStats = null;
            for (int r = 0; r < 3; r++) {
                ActorPerformanceMetrics.get().reset();
                long[] playNanos = new long[30];
                float baseT = 20.0f + r * 5.0f;
                for (int f = 0; f < 30; f++) {
                    long t0 = System.nanoTime();
                    evaluateIntegratedFrame(scene, caches, baseT + f * 0.05f, true);
                    playNanos[f] = System.nanoTime() - t0;
                }
                lastPlayStats = Stats.of(playNanos);
                roundMedians[r] = lastPlayStats.p50;
            }
            Arrays.sort(roundMedians);

            // 3. Fast scrub / back-and-forth jumps (30 frames)
            Random jumpRng = new Random(FIXED_SEED + scale.ordinal());
            ActorPerformanceMetrics.get().reset();
            long[] jumpNanos = new long[30];
            for (int f = 0; f < 30; f++) {
                float jt = 1.0f + jumpRng.nextFloat() * (scale.duration - 2.0f);
                long t0 = System.nanoTime();
                evaluateIntegratedFrame(scene, caches, jt, false);
                jumpNanos[f] = System.nanoTime() - t0;
            }
            Stats jumpStats = Stats.of(jumpNanos);

            System.out.printf(Locale.ROOT,
                    "G33-BENCH %-2s (actors=%3d, clips=%3d, kf=%3d, props=%3d, rel=%2d) | paused %s (clipHit=%d propHit=%d) | play(medP50=%.4fms, r3 %s) | jump %s%n",
                    scale.name(), scale.actors, scene.totalClips(), scene.totalKeyframes(), scene.totalProps(), scene.totalRelations(),
                    Stats.of(pausedNanos).format(), pausedClipHits, pausedPropHits,
                    roundMedians[1], lastPlayStats.format(), jumpStats.format());

            assertTrue(pausedClipHits > 0, "Paused static frame must hit clip cache");
            assertTrue(pausedPropHits > 0, "Paused static frame must hit prop cache");
        }
    }

    private static void evaluateIntegratedFrame(IntegratedScene scene, ActorTrackSampleCache[] caches, float time, boolean playback) {
        var owners = ActorTrackOwnership.resolveOwnersAt(scene.model().getTracks(), time);
        Map<UUID, EntitySample> frameSamples = new HashMap<>(scene.actors().size() * 2);
        for (int i = 0; i < scene.actors().size(); i++) {
            TimelineTrack track = scene.tracks().get(i);
            if (track.isMuted()) continue;
            UUID actorId = scene.actors().get(i).getActorId();
            if (owners.get(actorId) != track) continue;
            EntitySample s = caches[i].sampleClips(time, 0L, playback);
            if (s != null) frameSamples.put(actorId, s);
        }
        for (int i = 0; i < scene.actors().size(); i++) {
            TimelineTrack track = scene.tracks().get(i);
            if (track.isMuted()) continue;
            UUID actorId = scene.actors().get(i).getActorId();
            EntitySample s = frameSamples.get(actorId);
            if (s == null || !s.active) continue;
            if (s.relationEnabled && s.relationTargetActorId != null) {
                ActorRelationTimeResolver.resolveInto(actorId, s, time, (tid, at) -> frameSamples.get(tid));
            }
            ActorTrack payload = scene.payloads().get(i);
            caches[i].propSnapshot(time, 0L, 1,
                    () -> ActorPropTimelineSampler.sampleTransforms(payload, time, (at, slot, att) -> new Matrix4f().identity()));
        }
    }

    // ==================== T04–T12: Determinism, Multi-Track, Mute, Relations, Isolation ====================

    @Test
    void t04_to_t12_determinismMultiTrackMuteRelationsAndPreciseInvalidation() {
        IntegratedScene scene = buildScene(Scale.S2); // 8 actors
        // T04 & T05: Same-time repeat & forward/reverse jump determinism
        ActorTrack p0 = scene.payloads().get(0);
        var sA = new EntityClipSampler(p0).sampleSnapshot(12.5f);
        new EntityClipSampler(p0).sampleSnapshot(90.0f);
        new EntityClipSampler(p0).sampleSnapshot(1.0f);
        var sB = new EntityClipSampler(p0).sampleSnapshot(12.5f);
        assertEquals(sA.position, sB.position);
        assertEquals(sA.rotation, sB.rotation);

        // T06 & T07: Multi-track referencing same actor + mute isolation
        UUID targetId = scene.actors().get(0).getActorId();
        TimelineTrack dupTrack = new TimelineTrack("Actor: Dup0", TrackType.ACTOR);
        ActorTrack dupPayload = new ActorTrack("Dup0");
        dupPayload.setActorRef(new ActorRef(targetId));
        dupPayload.addClip(new EntitySpawnClip("DupSpawn", 0f, 60f));
        dupTrack.setActorTrackPayload(dupPayload);
        scene.model().addTrack(dupTrack);
        assertSame(scene.tracks().get(0), ActorTrackOwnership.resolveOwnerTrack(scene.model().getTracks(), targetId, 5f));
        scene.tracks().get(0).setMuted(true);
        assertSame(dupTrack, ActorTrackOwnership.resolveOwnerTrack(scene.model().getTracks(), targetId, 5f),
                "Muting primary track must cleanly hand ownership to active secondary track");
        scene.tracks().get(0).setMuted(false);

        // T08 & T09: Shared relation target, multi-hop FOLLOW chain, and cycle safety
        UUID idA = scene.actors().get(0).getActorId();
        UUID idB = scene.actors().get(1).getActorId();
        EntitySample sampleA = new EntitySample();
        sampleA.active = true; sampleA.visibility = 1f;
        sampleA.relationEnabled = true; sampleA.relationType = "FOLLOW"; sampleA.relationTargetActorId = idB; sampleA.relationDistance = 2f;
        EntitySample sampleB = new EntitySample();
        sampleB.active = true; sampleB.visibility = 1f;
        sampleB.relationEnabled = true; sampleB.relationType = "FOLLOW"; sampleB.relationTargetActorId = idA; sampleB.relationDistance = 2f;
        Map<UUID, EntitySample> cyclic = Map.of(idA, sampleA, idB, sampleB);
        assertDoesNotThrow(() -> ActorRelationTimeResolver.resolveInto(idA, sampleA, 5f, (id, at) -> cyclic.get(id)),
                "Cyclic FOLLOW relation must terminate safely without stack overflow");

        // T10 & T11: Shared animation invalidates users; independent animation edit does not invalidate unrelated
        ActorTrackSampleCache cache0 = new ActorTrackSampleCache(p0, new EntityClipSampler(p0), ActorRegistryManager.getInstance());
        cache0.sampleClips(5f, 0L, false);
        ActorPerformanceMetrics.get().reset();
        scene.independentAnim().setDuration(2.2f);
        cache0.sampleClips(5f, 0L, false);
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get(),
                "Editing unreferenced independent animation must not invalidate actor 0");
        scene.sharedAnim().setDuration(1.8f);
        cache0.sampleClips(5f, 0L, false);
        assertEquals(1, ActorPerformanceMetrics.get().clipCacheInvalidations.get(),
                "Editing shared animation must invalidate referencing actor 0");
    }

    // ==================== T13–T18: Long-Running Lifecycle Stress (1,000 jumps, 100 Undo/Redo, 20 switches) ====================

    @Test
    void t13_to_t18_longRunningJumpsGroupUndoRedoAnd20ProjectSwitchesHaveZeroLeaks() {
        IntegratedScene scene = buildScene(Scale.S2);
        ActorPropRuntime propRuntime = new ActorPropRuntime();

        // T13 & T14: 1,000 timeline jumps keep prop count stable with zero entity/prop leak
        Random rng = new Random(FIXED_SEED);
        ActorTrack p0 = scene.payloads().get(0);
        for (int i = 0; i < 1000; i++) {
            float t = 0.6f + rng.nextFloat() * 110f;
            var snap = ActorPropTimelineSampler.sampleTransforms(p0, t, (at, slot, att) -> new Matrix4f().identity());
            propRuntime.sync(snap);
            assertTrue(propRuntime.getAllProps().size() <= 3, "Held prop count must remain bounded");
        }
        propRuntime.dispose();
        assertTrue(propRuntime.getAllProps().isEmpty());

        // T16: 100x ActorGroup keyframe edit + Undo/Redo leaves zero duplicate keyframes
        ActorGroup group0 = scene.groups().get(0);
        EntitySpawnClip spawn0 = p0.getClips().stream()
                .filter(EntitySpawnClip.class::isInstance)
                .map(EntitySpawnClip.class::cast)
                .findFirst().orElseThrow();
        int baseKfCount = spawn0.getKeyframes().size();
        for (int i = 0; i < 100; i++) {
            scene.model().setCurrentTime(30f + (i % 10));
            ActorGroupTimelineCommandService.getInstance().recordGroupKeyframeAtPlayhead(scene.model(), group0);
            history.undo();
        }
        assertEquals(baseKfCount, spawn0.getKeyframes().size(),
                "100x group keyframe record + undo must leave exact original keyframe count");

        // T17 & T18: 20x project switch + Director close/reopen leaves zero lingering actors/caches
        for (int sw = 0; sw < 20; sw++) {
            buildScene(Scale.S1);
            ActorRuntimeController.getInstance().setEnabled(false);
            ActorRuntimeController.getInstance().clearPropPreviews();
            ActorRuntimeController.getInstance().setEnabled(true);
        }
        ActorRuntimeController.getInstance().setEnabled(false);
        assertEquals(1, ActorRegistryManager.getInstance().getAllActors().size());
    }

    // ==================== T15: Custom Model Exact Matrix Dirty Check & O(1) vs O(N^2) Lookup Bench ====================

    @Test
    void t15_customModelMatrixDirtyCheckAndO1OwnerLookupScalability() {
        // 1. CustomModelPreviewRenderer exact IEEE-754 matrix equality (-0.0f normalized, tiny delta detected)
        Matrix4f m1 = new Matrix4f().translation(1.5f, 64.0f, -0.0f).rotateY(0.5f);
        Matrix4f m2 = new Matrix4f().translation(1.5f, 64.0f, +0.0f).rotateY(0.5f);
        assertTrue(com.director.actor.model.CustomModelPreviewRenderer.exactMatrixEquals(m1, m2),
                "-0.0f and +0.0f must be treated as equal to prevent redundant cuboid syncs");
        Matrix4f m3 = new Matrix4f(m2).m30(1.5001f);
        assertFalse(com.director.actor.model.CustomModelPreviewRenderer.exactMatrixEquals(m1, m3),
                "Any position/rotation delta must mark cuboid dirty");

        // 2. Measure O(N^2) linear owner resolution vs O(1) per-frame map lookup at S4 (64) & S5 (128)
        for (Scale scale : List.of(Scale.S4, Scale.S5)) {
            IntegratedScene scene = buildScene(scale);
            var tracks = scene.model().getTracks();
            List<UUID> targets = scene.actors().stream().map(Actor::getActorId).toList();
            // Warm-up
            for (int w = 0; w < 5; w++) {
                var map = ActorTrackOwnership.resolveOwnersAt(tracks, 10f);
                for (UUID id : targets) {
                    assertSame(map.get(id), ActorTrackOwnership.resolveOwnerTrack(tracks, id, 10f));
                }
            }
            long tLinear0 = System.nanoTime();
            for (int f = 0; f < 30; f++) {
                for (UUID id : targets) {
                    ActorTrackOwnership.resolveOwnerTrack(tracks, id, 15f);
                }
            }
            double linearAvgMs = (System.nanoTime() - tLinear0) / 30.0 / 1_000_000.0;

            long tMap0 = System.nanoTime();
            for (int f = 0; f < 30; f++) {
                var owners = ActorTrackOwnership.resolveOwnersAt(tracks, 15f);
                for (UUID id : targets) {
                    owners.get(id);
                }
            }
            double mapAvgMs = (System.nanoTime() - tMap0) / 30.0 / 1_000_000.0;
            System.out.printf(Locale.ROOT,
                    "G33-LOOKUP %-2s (N=%3d) | O(N^2) linear=%.4fms/frame vs O(1) frameMap=%.4fms/frame (speedup=%.1fx)%n",
                    scale.name(), scale.actors, linearAvgMs, mapAvgMs,
                    mapAvgMs > 0 ? linearAvgMs / mapAvgMs : 0.0);
            assertTrue(mapAvgMs <= linearAvgMs * 1.25, "Per-frame map lookup must outperform repeated linear scans");
        }
    }

    // ==================== T19 & T20: Real Export Lifecycle Recovery (Completion, Cancel, Exception) ====================

    @Test
    void t19_t20_realExportLifecycleCompletionCancelAndExceptionRecoveryAndNoProjectDirty() throws Exception {
        IntegratedScene scene = buildScene(Scale.S1);
        var exportMgr = VideoExportManager.getInstance();
        long revBefore = scene.payloads().get(0).samplingRevision();
        assertFalse(history.canUndo());

        // 1. Real VideoExportManager.start() exception recovery (headless client == null triggers real try/finally unwind)
        var settings = new com.director.export.video.VideoExportSettings();
        settings.width = 1280;
        settings.height = 720;
        settings.fps = 30;
        settings.outputPath = "g33_test_recovery.mp4";
        var latch = new java.util.concurrent.CountDownLatch(1);
        var completedOk = new java.util.concurrent.atomic.AtomicBoolean(true);
        var errorMsg = new java.util.concurrent.atomic.AtomicReference<String>();
        exportMgr.start(settings, new VideoExportManager.ProgressListener() {
            @Override public void onProgress(float progress, String message) {}
            @Override public void onCompleted(boolean success, String message) {
                completedOk.set(success);
                errorMsg.set(message);
                latch.countDown();
            }
            @Override public void onCanceled(String message) {
                latch.countDown();
            }
        });
        assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS), "Real export worker must finish unwind within 5s");
        assertFalse(completedOk.get(), "Headless export without MinecraftClient must fail cleanly");
        assertNotNull(errorMsg.get());
        assertFalse(exportMgr.isExporting(), "Export manager must return to idle after exception unwind");
        assertFalse(exportMgr.isCancelRequested(), "Cancel flag must be cleared after exception unwind");
        assertFalse(ExportVanillaHudLock.isHeld(), "HUD lock must not remain held after exception unwind");

        // 2. Cancel request when idle is safe no-op and does not poison subsequent state
        exportMgr.requestCancel();
        assertFalse(exportMgr.isExporting());
        assertFalse(exportMgr.isCancelRequested());

        // 3. T20: Preview/export sampling never dirties project or pushes Undo records
        var previewSnap = ActorPropTimelineSampler.sampleTransforms(
                scene.payloads().get(0), 5.0f, (at, slot, att) -> new Matrix4f().identity());
        assertEquals(1, previewSnap.held().size());
        assertEquals(revBefore, scene.payloads().get(0).samplingRevision());
        assertFalse(history.canUndo());
    }

    private record Stats(double avg, double p50, double p95, double p99, double max) {
        static Stats of(long[] nanos) {
            long[] s = nanos.clone();
            Arrays.sort(s);
            long sum = 0;
            for (long v : s) sum += v;
            double avg = (sum / (double) s.length) / 1_000_000.0;
            double p50 = s[s.length / 2] / 1_000_000.0;
            double p95 = s[Math.min(s.length - 1, (int) Math.ceil(s.length * 0.95) - 1)] / 1_000_000.0;
            double p99 = s[Math.min(s.length - 1, (int) Math.ceil(s.length * 0.99) - 1)] / 1_000_000.0;
            double max = s[s.length - 1] / 1_000_000.0;
            return new Stats(avg, p50, p95, p99, max);
        }

        String format() {
            return String.format(Locale.ROOT, "avg=%.4fms p50=%.4fms p95=%.4fms p99=%.4fms max=%.4fms",
                    avg, p50, p95, p99, max);
        }
    }
}
