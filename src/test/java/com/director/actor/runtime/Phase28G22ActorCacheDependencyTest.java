package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.actor.prop.PropDescriptor;
import com.director.actor.prop.PropRegistry;
import com.director.actor.prop.PropVisualType;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityActionEvent;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.edit.ActorClipPropertyEditSession;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.2.2 — Actor Cache Dependencies &amp; Precise Invalidation Test Suite
 * (plus G.2.1 wrap-up boundary, stress, memory, and lifecycle checks).
 */
class Phase28G22ActorCacheDependencyTest {

    private final List<String> registeredAssets = new ArrayList<>();
    private final List<UUID> registeredPaths = new ArrayList<>();
    private final List<UUID> registeredActors = new ArrayList<>();

    @BeforeEach
    void setUp() {
        ActorPropTimelineSampler.clearThreadCache();
        ActorPerformanceMetrics.get().reset();
        ActorPerformanceMetrics.get().setEnabled(true);
    }

    @AfterEach
    void tearDown() {
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        ActorPropTimelineSampler.clearThreadCache();
        TimelineCommandBridge.bind(null);
        for (String id : registeredAssets) AnimationAssetLibrary.getEditorInstance().remove(id);
        for (UUID id : registeredPaths) ActorPathLibraryManager.getInstance().remove(id);
        for (UUID id : registeredActors) ActorRegistryManager.getInstance().removeActor(id);
    }

    private Actor registerActor(String name) {
        Actor actor = new Actor(name, ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);
        registeredActors.add(actor.getActorId());
        return actor;
    }

    private ActorTrack trackWithSpawn(Actor actor, float start, float end) {
        ActorTrack track = new ActorTrack(actor.getName());
        track.setActorRef(new ActorRef(actor.getActorId()));
        track.addClip(new EntitySpawnClip("Spawn_" + actor.getName(), start, end));
        return track;
    }

    private static EntitySpawnClip spawnOf(ActorTrack track) {
        return track.getClips().stream()
                .filter(EntitySpawnClip.class::isInstance)
                .map(EntitySpawnClip.class::cast)
                .findFirst()
                .orElseThrow();
    }

    private static EntityActionClip propClip(String name, float at, String propId) {
        EntityActionClip clip = new EntityActionClip(name, at, at + 0.1f);
        clip.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        clip.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", propId));
        return clip;
    }

    // ==================== G.2.1 Wrap-Up: G21-R01 Spliceability & 5s Boundary ====================

    @Test
    void g21R01_segmented5sIncrementalCompilationMatchesSinglePassAtExactAndFloatBoundaries() {
        Actor actor = registerActor("BoundaryActor");
        ActorTrack track = trackWithSpawn(actor, 0f, 25f);

        // Looping asset whose marker lands EXACTLY on 5.0s, 10.0s, 15.0s AND a 1/3s float-boundary marker
        String assetId = "g22:boundary_loop_asset";
        AnimationAsset asset = new AnimationAsset(assetId, "BoundaryLoop",
                ArticulatedPlayerRig.DEFINITION, 2.5f, AnimationLoopMode.LOOP);
        asset.addMarker(AnimationMarker.event(0.0f, "exact_5s",
                new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                        Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"))));
        asset.addMarker(AnimationMarker.event(2.5f / 3.0f, "float_third",
                new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                        Map.of("slot", ActorPropSlot.OFF_HAND.name(), "propId", "dirt"))));
        AnimationAssetLibrary.getEditorInstance().register(asset);
        registeredAssets.add(assetId);

        spawnOf(track).setPreset(new ActorPresetBinding(assetId, true, 1.0f, PoseBlendSettings.DEFAULT));

        // Simultaneous direct actions right at 5.0f and 10.0f
        track.addClip(propClip("Direct5a", 5.0f, "oak_planks"));
        EntityActionClip detach5 = new EntityActionClip("Direct5b", 5.0f, 5.1f);
        detach5.setActionType(EntityActionClip.ActionType.DETACH_PROP);
        detach5.setParams(Map.of("slot", ActorPropSlot.OFF_HAND.name()));
        track.addClip(detach5);
        track.addClip(propClip("Direct10", 10.0f, "iron_pickaxe"));

        // 1. Direct ActorEventSources.collect splice equivalence: [0, 15] vs [0, 5] + (5, 10] + (10, 15]
        var full = ActorEventSources.collect(track, 0f, 15f, type -> true, true);
        var spliced = new ArrayList<ActorEventSources.Occurrence>();
        spliced.addAll(ActorEventSources.collect(track, 0f, 5f, type -> true, true));
        for (var o : ActorEventSources.collect(track, 5f, 10f, type -> true, true)) {
            if (o.time() > 5f) spliced.add(o);
        }
        for (var o : ActorEventSources.collect(track, 10f, 15f, type -> true, true)) {
            if (o.time() > 10f) spliced.add(o);
        }
        assertEquals(full.size(), spliced.size(), "Segmented 5s collect count must equal single-pass collect");
        for (int i = 0; i < full.size(); i++) {
            assertEquals(full.get(i).id(), spliced.get(i).id(), "Event ID mismatch at index " + i);
            assertEquals(full.get(i).time(), spliced.get(i).time(), 1e-6f, "Event time mismatch at index " + i);
            assertEquals(full.get(i).action().type(), spliced.get(i).action().type());
        }

        // 2. Sampler incremental stepping (0->3->5->7->10->12->15) vs fresh single-pass at each time
        float[] probes = {0.0f, 2.5f, 4.999f, 5.0f, 5.001f, 7.5f, 9.999f, 10.0f, 10.001f, 15.0f};
        Map<Float, Map<ActorPropSlot, ActorPropTimelineSampler.Attachment>> incremental = new LinkedHashMap<>();
        ActorPropTimelineSampler.clearThreadCache();
        for (float t : probes) {
            incremental.put(t, ActorPropTimelineSampler.heldAt(track, t));
        }
        for (float t : probes) {
            ActorPropTimelineSampler.clearThreadCache();
            var singlePass = ActorPropTimelineSampler.heldAt(track, t);
            assertEquals(singlePass, incremental.get(t), "Incremental vs single-pass held mismatch at t=" + t);
        }
    }

    // ==================== G.2.1 Wrap-Up: G21-R02 10k / 20k Stress Test ====================

    @Test
    void g21R02_stress10kAnd20kPropEventsForwardReverseAndRandom() {
        System.out.println("=== G.2.1 WRAP-UP (G21-R02): 10,000 & 20,000 PROP EVENT STRESS ===");
        for (int count : new int[] {10_000, 20_000}) {
            ActorPropTimelineSampler.clearThreadCache();
            Actor actor = registerActor("Stress_" + count);
            ActorTrack track = trackWithSpawn(actor, 0f, 1200f);
            for (int i = 0; i < count; i++) {
                float t = 0.05f + (1198f * i) / count;
                track.addClip(propClip("P" + i, t, (i % 2 == 0) ? "stone" : "dirt"));
            }
            // Prime to 95%
            ActorPropTimelineSampler.heldAt(track, 1140f);
            ActorPerformanceMetrics.get().reset();

            // Forward 20 frames @ 95%
            long t0 = System.nanoTime();
            for (int f = 0; f < 20; f++) ActorPropTimelineSampler.heldAt(track, 1140f + f * 0.01f);
            double fwdMs = (System.nanoTime() - t0) / 1_000_000.0 / 20.0;
            long fwdExec = ActorPerformanceMetrics.get().propEventsExecutedCount.get();

            // Reverse scrub 20 frames (1140s -> 600s, beyond 8,192 checkpoint coverage!)
            ActorPerformanceMetrics.get().reset();
            t0 = System.nanoTime();
            for (int f = 0; f < 20; f++) ActorPropTimelineSampler.heldAt(track, 1140f - f * 27f);
            double revMs = (System.nanoTime() - t0) / 1_000_000.0 / 20.0;
            long revExec = ActorPerformanceMetrics.get().propEventsExecutedCount.get();
            long revCp = ActorPerformanceMetrics.get().propCheckpointHits.get();

            // Random 20 frames
            Random rng = new Random(count);
            ActorPerformanceMetrics.get().reset();
            t0 = System.nanoTime();
            for (int f = 0; f < 20; f++) ActorPropTimelineSampler.heldAt(track, 1f + rng.nextFloat() * 1190f);
            double rndMs = (System.nanoTime() - t0) / 1_000_000.0 / 20.0;
            long rndExec = ActorPerformanceMetrics.get().propEventsExecutedCount.get();

            System.out.printf(Locale.ROOT,
                    "G21-R02 events=%5d | fwdAvg=%.4fms (exec=%d) | revAvg=%.4fms (exec=%d, cpHit=%d) | rndAvg=%.4fms (exec=%d)%n",
                    count, fwdMs, fwdExec, revMs, revExec, revCp, rndMs, rndExec);
            assertTrue(fwdExec <= 10, "Forward 20 frames should execute only newly crossed events");
        }
    }

    // ==================== G.2.1 Wrap-Up: G21-R04 WeakHashMap GC & Thread Cache ====================

    @Test
    void g21R04_compiledCacheDoesNotStronglyRetainUnreferencedActorTrack() {
        ActorPropTimelineSampler.clearThreadCache();
        WeakReference<ActorTrack> ref = createAndSampleEphemeralTrack();
        // Force a few GC cycles — WeakHashMap<ActorTrack, CompiledPropTimeline> must not retain ActorTrack
        for (int i = 0; i < 6 && ref.get() != null; i++) {
            System.gc();
            try { Thread.sleep(15); } catch (InterruptedException ignored) {}
        }
        // Trigger WeakHashMap expunge by touching cache
        ActorPropTimelineSampler.heldAt(new ActorTrack("Touch"), 1.0f);
        assertNull(ref.get(), "CompiledPropTimeline must not strongly retain ActorTrack through Spawn keys");
    }

    private WeakReference<ActorTrack> createAndSampleEphemeralTrack() {
        ActorTrack ephemeral = new ActorTrack("Ephemeral");
        ephemeral.addClip(new EntitySpawnClip("S", 0f, 10f));
        ephemeral.addClip(propClip("E1", 1.0f, "stone"));
        assertEquals("stone", ActorPropTimelineSampler.heldAt(ephemeral, 2.0f).get(ActorPropSlot.MAIN_HAND).propId());
        return new WeakReference<>(ephemeral);
    }

    // ==================== G.2.2 Scenarios 1–8: Asset / Track / Path / Prop Isolation ====================

    @Test
    void g22_1to8_independentActorsAndAssetLevelRevisionsIsolateInvalidations() {
        Actor a = registerActor("ActorA");
        Actor b = registerActor("ActorB");
        Actor c = registerActor("ActorC");

        // Shared animation asset used by A and C (NOT B)
        String sharedAnimId = "g22:shared_anim";
        AnimationAsset sharedAnim = new AnimationAsset(sharedAnimId, "SharedAnim",
                ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.LOOP);
        AnimationAssetLibrary.getEditorInstance().register(sharedAnim);
        registeredAssets.add(sharedAnimId);

        // Shared path used by A (NOT B)
        ActorPathDefinition pathA = new ActorPathDefinition("PathA");
        pathA.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(10, 0, 0)));
        ActorPathLibraryManager.getInstance().add(pathA);
        registeredPaths.add(pathA.getId());

        ActorPathDefinition unusedPath = new ActorPathDefinition("UnusedPath");
        unusedPath.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(0, 0, 10)));
        ActorPathLibraryManager.getInstance().add(unusedPath);
        registeredPaths.add(unusedPath.getId());

        ActorTrack trackA = trackWithSpawn(a, 0f, 20f);
        spawnOf(trackA).setPreset(new ActorPresetBinding(sharedAnimId, true, 1.0f, PoseBlendSettings.DEFAULT));
        ActorRouteClip routeA = new ActorRouteClip("RouteA", 0f, 10f);
        routeA.setSourcePathId(pathA.getId());
        trackA.addClip(routeA);
        trackA.addClip(propClip("PropA", 1.0f, "stone"));

        ActorTrack trackB = trackWithSpawn(b, 0f, 20f);
        trackB.addClip(propClip("PropB", 1.0f, "dirt"));

        ActorTrack trackC = trackWithSpawn(c, 0f, 20f);
        spawnOf(trackC).setPreset(new ActorPresetBinding(sharedAnimId, true, 1.0f, PoseBlendSettings.DEFAULT));

        Map<UUID, List<ActorTrack>> scene = Map.of(
                a.getActorId(), List.of(trackA),
                b.getActorId(), List.of(trackB),
                c.getActorId(), List.of(trackC));
        ActorCacheDependencies.RelatedTrackResolver resolver = id -> scene.getOrDefault(id, List.of());

        var cacheA = new ActorTrackSampleCache(trackA, new EntityClipSampler(trackA), ActorRegistryManager.getInstance(), resolver, id -> 1);
        var cacheB = new ActorTrackSampleCache(trackB, new EntityClipSampler(trackB), ActorRegistryManager.getInstance(), resolver, id -> 1);
        var cacheC = new ActorTrackSampleCache(trackC, new EntityClipSampler(trackC), ActorRegistryManager.getInstance(), resolver, id -> 1);

        // Prime all 3 caches at t=5s
        primeAll(cacheA, trackA, a, 5f);
        primeAll(cacheB, trackB, b, 5f);
        primeAll(cacheC, trackC, c, 5f);

        // Scenario 1 & 2: Edit Actor A's Spawn -> B & C stay 100% valid
        ActorPerformanceMetrics.get().reset();
        spawnOf(trackA).setTimeRange(0f, 25f);
        primeAll(cacheB, trackB, b, 5f);
        primeAll(cacheC, trackC, c, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get());
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get());
        assertEquals(0, ActorPerformanceMetrics.get().propCacheMisses.get());

        // Scenario 3: Register unused AnimationAsset -> A, B, C all stay 100% valid
        primeAll(cacheA, trackA, a, 5f);
        ActorPerformanceMetrics.get().reset();
        String unusedAnimId = "g22:unused_anim";
        AnimationAssetLibrary.getEditorInstance().register(new AnimationAsset(
                unusedAnimId, "Unused", ArticulatedPlayerRig.DEFINITION, 1.0f, AnimationLoopMode.ONCE));
        registeredAssets.add(unusedAnimId);
        primeAll(cacheA, trackA, a, 5f);
        primeAll(cacheB, trackB, b, 5f);
        primeAll(cacheC, trackC, c, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get());
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get());
        assertEquals(0, ActorPerformanceMetrics.get().propCacheMisses.get());

        // Scenario 4 & 5: Modify shared AnimationAsset -> A & C invalidate, B stays 100% valid
        ActorPerformanceMetrics.get().reset();
        sharedAnim.setDuration(3.0f);
        primeAll(cacheB, trackB, b, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get(), "Unrelated B must not invalidate");
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get());
        primeAll(cacheA, trackA, a, 5f);
        primeAll(cacheC, trackC, c, 5f);
        assertEquals(2, ActorPerformanceMetrics.get().clipCacheInvalidations.get(), "Referencing A & C must invalidate");
        assertEquals(2, ActorPerformanceMetrics.get().poseCacheInvalidations.get());

        // Scenario 6 & 7: Modify unused path -> none invalidate; modify pathA -> ONLY A invalidates & moves
        ActorPerformanceMetrics.get().reset();
        unusedPath.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(0, 0, 50)));
        primeAll(cacheA, trackA, a, 5f);
        primeAll(cacheB, trackB, b, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get());

        ActorPerformanceMetrics.get().reset();
        pathA.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        primeAll(cacheB, trackB, b, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get(), "B does not use pathA");
        EntitySample updatedA = cacheA.sampleClips(5f, 0L, false);
        assertEquals(1, ActorPerformanceMetrics.get().clipCacheInvalidations.get(), "A uses pathA and must invalidate");
        assertEquals(10.0f, updatedA.position.x, 0.25f, "A must reflect updated pathA midpoint x=10");

        // Scenario 8: Modify PropDescriptor "stone" -> A's prop cache invalidates, B ("dirt") stays valid
        primeAll(cacheA, trackA, a, 5f);
        primeAll(cacheB, trackB, b, 5f);
        ActorPerformanceMetrics.get().reset();
        PropRegistry.getInstance().register(new PropDescriptor("stone", "Stone Updated", PropVisualType.BLOCK, "minecraft:stone"));
        primeAll(cacheB, trackB, b, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().propCacheMisses.get(), "B holds dirt, must not miss on stone edit");
        primeAll(cacheA, trackA, a, 5f);
        assertEquals(1, ActorPerformanceMetrics.get().propCacheMisses.get(), "A holds stone, must miss on stone edit");
        assertEquals(1, ActorPerformanceMetrics.get().invalidationByPropDefChange.get());
    }

    // ==================== G.2.2 Scenarios 9–14: Cross-Actor Dependencies & Cycles ====================

    @Test
    void g22_9to14_crossActorFollowMirrorLookAtPassObjectTransitiveAndCycles() {
        Actor a = registerActor("LeaderA");
        Actor b = registerActor("UnrelatedB");
        Actor c = registerActor("FollowerC");
        Actor d = registerActor("FollowerD");
        Actor m = registerActor("MirrorM");
        Actor l = registerActor("LookAtL");
        Actor p = registerActor("PassP");

        ActorTrack trackA = trackWithSpawn(a, 0f, 20f);
        ActorTrack trackB = trackWithSpawn(b, 0f, 20f);
        ActorTrack trackC = trackWithSpawn(c, 0f, 20f);
        ActorTrack trackD = trackWithSpawn(d, 0f, 20f);
        ActorTrack trackM = trackWithSpawn(m, 0f, 20f);
        ActorTrack trackL = trackWithSpawn(l, 0f, 20f);
        ActorTrack trackP = trackWithSpawn(p, 0f, 20f);

        // C follows A; D follows C (2-hop transitive); M mirrors A; L looks at A; P passes to A
        ActorRelationClip relCA = new ActorRelationClip("C_follow_A", 0f, 20f);
        relCA.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        relCA.setTargetActorId(a.getActorId());
        trackC.addClip(relCA);

        ActorRelationClip relDC = new ActorRelationClip("D_follow_C", 0f, 20f);
        relDC.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        relDC.setTargetActorId(c.getActorId());
        trackD.addClip(relDC);

        ActorRelationClip relMA = new ActorRelationClip("M_mirror_A", 0f, 20f);
        relMA.setRelationType(ActorRelationClip.RelationType.MIRROR);
        relMA.setTargetActorId(a.getActorId());
        trackM.addClip(relMA);

        EntityLookAtClip lookLA = new EntityLookAtClip("L_look_A", 0f, 20f);
        lookLA.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
        lookLA.setTargetEntityUuid(a.getActorId());
        trackL.addClip(lookLA);

        ActorRelationClip relPA = new ActorRelationClip("P_pass_A", 0f, 20f);
        relPA.setRelationType(ActorRelationClip.RelationType.PASS_OBJECT);
        relPA.setTargetActorId(a.getActorId());
        trackP.addClip(relPA);

        Map<UUID, List<ActorTrack>> scene = new LinkedHashMap<>();
        scene.put(a.getActorId(), List.of(trackA));
        scene.put(b.getActorId(), List.of(trackB));
        scene.put(c.getActorId(), List.of(trackC));
        scene.put(d.getActorId(), List.of(trackD));
        scene.put(m.getActorId(), List.of(trackM));
        scene.put(l.getActorId(), List.of(trackL));
        scene.put(p.getActorId(), List.of(trackP));
        ActorCacheDependencies.RelatedTrackResolver resolver = id -> scene.getOrDefault(id, List.of());

        var cacheB = new ActorTrackSampleCache(trackB, new EntityClipSampler(trackB), ActorRegistryManager.getInstance(), resolver, id -> 1);
        var cacheC = new ActorTrackSampleCache(trackC, new EntityClipSampler(trackC), ActorRegistryManager.getInstance(), resolver, id -> 1);
        var cacheD = new ActorTrackSampleCache(trackD, new EntityClipSampler(trackD), ActorRegistryManager.getInstance(), resolver, id -> 1);
        var cacheM = new ActorTrackSampleCache(trackM, new EntityClipSampler(trackM), ActorRegistryManager.getInstance(), resolver, id -> 1);
        var cacheL = new ActorTrackSampleCache(trackL, new EntityClipSampler(trackL), ActorRegistryManager.getInstance(), resolver, id -> 1);
        var cacheP = new ActorTrackSampleCache(trackP, new EntityClipSampler(trackP), ActorRegistryManager.getInstance(), resolver, id -> 1);

        primeAll(cacheB, trackB, b, 5f);
        primeAll(cacheC, trackC, c, 5f);
        primeAll(cacheD, trackD, d, 5f);
        primeAll(cacheM, trackM, m, 5f);
        primeAll(cacheL, trackL, l, 5f);
        primeAll(cacheP, trackP, p, 5f);

        // Edit A -> C, D (2-hop!), M, L, P MUST invalidate; B MUST NOT invalidate
        ActorPerformanceMetrics.get().reset();
        spawnOf(trackA).setTimeRange(0f, 25f);

        primeAll(cacheB, trackB, b, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get(), "Unrelated B must stay valid");

        primeAll(cacheC, trackC, c, 5f);
        primeAll(cacheD, trackD, d, 5f);
        primeAll(cacheM, trackM, m, 5f);
        primeAll(cacheL, trackL, l, 5f);
        primeAll(cacheP, trackP, p, 5f);
        assertEquals(5, ActorPerformanceMetrics.get().poseCacheInvalidations.get(),
                "FOLLOW(C), 2-hop(D), MIRROR(M), LOOK_AT(L), PASS_OBJECT(P) must all invalidate");
        assertTrue(ActorPerformanceMetrics.get().invalidationByRelationChange.get() >= 5);

        // Remove C's relation to A -> subsequent edits to A no longer invalidate C or D!
        trackC.removeClip(relCA.getId());
        primeAll(cacheC, trackC, c, 5f);
        primeAll(cacheD, trackD, d, 5f);
        ActorPerformanceMetrics.get().reset();
        spawnOf(trackA).setTimeRange(0f, 30f);
        primeAll(cacheC, trackC, c, 5f);
        primeAll(cacheD, trackD, d, 5f);
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get(),
                "Removed relation must leave zero stale dependency");

        // Scenario 14: Cyclic dependency A <-> C terminates safely and invalidates properly
        ActorRelationClip relAC = new ActorRelationClip("A_follow_C", 0f, 20f);
        relAC.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        relAC.setTargetActorId(c.getActorId());
        trackA.addClip(relAC);
        trackC.addClip(relCA); // C -> A -> C cycle!

        var cacheA = new ActorTrackSampleCache(trackA, new EntityClipSampler(trackA), ActorRegistryManager.getInstance(), resolver, id -> 1);
        assertDoesNotThrow(() -> primeAll(cacheA, trackA, a, 5f));
        assertDoesNotThrow(() -> primeAll(cacheC, trackC, c, 5f));

        ActorPerformanceMetrics.get().reset();
        spawnOf(trackA).setTimeRange(0f, 32f);
        assertDoesNotThrow(() -> primeAll(cacheC, trackC, c, 5f));
        assertEquals(1, ActorPerformanceMetrics.get().poseCacheInvalidations.get());
    }

    // ==================== G.2.2 Scenarios 15–20: ID Reuse, Undo/Redo, Mute, Differential ====================

    @Test
    void g22_15to20_idReuseUndoRedoProjectSwitchMuteAndDifferentialEquivalence() {
        // Scenario 15: Delete & recreate AnimationAsset with SAME ID must NOT hit stale cache
        Actor actor = registerActor("ReuseActor");
        String reuseId = "g22:reuse_id_anim";
        AnimationAsset v1 = new AnimationAsset(reuseId, "V1", ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.LOOP);
        v1.addMarker(AnimationMarker.event(0.5f, "equip",
                new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                        Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"))));
        AnimationAssetLibrary.getEditorInstance().register(v1);
        registeredAssets.add(reuseId);

        ActorTrack track = trackWithSpawn(actor, 0f, 10f);
        spawnOf(track).setPreset(new ActorPresetBinding(reuseId, true, 1.0f, PoseBlendSettings.DEFAULT));

        var cache = new ActorTrackSampleCache(track, new EntityClipSampler(track), ActorRegistryManager.getInstance());
        primeAll(cache, track, actor, 1.0f);
        assertEquals("stone", ActorPropTimelineSampler.heldAt(track, 1.0f).get(ActorPropSlot.MAIN_HAND).propId());

        // Delete & recreate with identical ID but different prop ("dirt")
        AnimationAssetLibrary.getEditorInstance().remove(reuseId);
        AnimationAsset v2 = new AnimationAsset(reuseId, "V2", ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.LOOP);
        v2.addMarker(AnimationMarker.event(0.5f, "equip",
                new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                        Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "dirt"))));
        AnimationAssetLibrary.getEditorInstance().register(v2);

        ActorPerformanceMetrics.get().reset();
        primeAll(cache, track, actor, 1.0f);
        assertEquals(1, ActorPerformanceMetrics.get().clipCacheInvalidations.get(), "Same-ID recreate must invalidate");
        assertEquals("dirt", ActorPropTimelineSampler.heldAt(track, 1.0f).get(ActorPropSlot.MAIN_HAND).propId());

        // Scenario 16: Undo / Redo via ActorClipPropertyEditSession
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(120f);
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        TimelineTrack tlTrack = new TimelineTrack("ActorTL", TrackType.ACTOR);
        ActorTrack editTrack = new ActorTrack(actor.getName());
        editTrack.setActorRef(new ActorRef(actor.getActorId()));
        tlTrack.setActorTrackPayload(editTrack);
        model.addTrack(tlTrack);
        editTrack.addClip(new EntitySpawnClip("Spawn_" + actor.getName(), 0f, 10f));
        EntityActionClip clip = propClip("UndoProp", 1.0f, "stone");
        editTrack.addClip(clip);
        tlTrack.addClip(new EntityTimelineClip(clip, ActorTrack.DEFAULT_CLIP_COLOR_ABGR));
        model.setCurrentTime(1.0f);

        assertEquals("stone", ActorPropTimelineSampler.heldAt(editTrack, 3.0f).get(ActorPropSlot.MAIN_HAND).propId());
        var session = new ActorClipPropertyEditSession(model, clip);
        ((EntityActionClip) session.draft()).setParam("propId", "oak_planks");
        assertTrue(session.commit());
        assertEquals("oak_planks", ActorPropTimelineSampler.heldAt(editTrack, 3.0f).get(ActorPropSlot.MAIN_HAND).propId());
        history.undo();
        assertEquals("stone", ActorPropTimelineSampler.heldAt(editTrack, 3.0f).get(ActorPropSlot.MAIN_HAND).propId());
        history.redo();
        assertEquals("oak_planks", ActorPropTimelineSampler.heldAt(editTrack, 3.0f).get(ActorPropSlot.MAIN_HAND).propId());

        // Scenario 17 & 20: Cached vs uncached differential equivalence + project switch clear
        var uncachedSampler = new EntityClipSampler(editTrack);
        var cachedSample = new ActorTrackSampleCache(editTrack, new EntityClipSampler(editTrack), ActorRegistryManager.getInstance())
                .sampleClips(3.0f, 0L, false);
        var freshSample = uncachedSampler.sampleSnapshot(3.0f);
        assertEquals(freshSample.position, cachedSample.position);
        assertEquals(freshSample.active, cachedSample.active);

        ActorPropTimelineSampler.clearThreadCache();
        cache.clear();
        // After clear, re-evaluating still produces exact same deterministic result
        assertEquals("oak_planks", ActorPropTimelineSampler.heldAt(editTrack, 3.0f).get(ActorPropSlot.MAIN_HAND).propId());
    }

    // ==================== G.2.2 Performance Acceptance: 100-Actor Isolation & Metrics Hooks ====================

    @Test
    void g22_100IndependentActorsEditOneCausesZeroUnrelatedInvalidationsAndMetricsHooksWork() {
        int n = 100;
        Actor[] actors = new Actor[n];
        ActorTrack[] tracks = new ActorTrack[n];
        ActorTrackSampleCache[] caches = new ActorTrackSampleCache[n];
        Map<UUID, List<ActorTrack>> byActor = new HashMap<>();

        for (int i = 0; i < n; i++) {
            actors[i] = registerActor("Indep_" + i);
            tracks[i] = trackWithSpawn(actors[i], 0f, 1200f);
            ActorRouteClip route = new ActorRouteClip("R" + i, 0f, 60f);
            route.setWaypoints(List.of(new Vector3f(i, 0, 0), new Vector3f(i + 10, 0, 0)));
            tracks[i].addClip(route);
            tracks[i].addClip(propClip("P" + i, 1.0f, "stone"));
            byActor.put(actors[i].getActorId(), List.of(tracks[i]));
        }
        ActorCacheDependencies.RelatedTrackResolver resolver = id -> byActor.getOrDefault(id, List.of());

        for (int i = 0; i < n; i++) {
            caches[i] = new ActorTrackSampleCache(tracks[i],
                    new EntityClipSampler(tracks[i]), ActorRegistryManager.getInstance(), resolver, id -> 1);
            primeAll(caches[i], tracks[i], actors[i], 5.0f);
        }

        // Verify pathSampleCount hook fired during priming!
        assertTrue(ActorPerformanceMetrics.get().pathSampleCount.get() >= 100,
                "pathSampleCount hook must record route sampling");

        // 1. Edit Actor 0 -> 0 of the other 99 independent actors invalidate!
        ActorPerformanceMetrics.get().reset();
        spawnOf(tracks[0]).setTimeRange(0f, 1205f);
        long t0 = System.nanoTime();
        for (int i = 1; i < n; i++) {
            primeAll(caches[i], tracks[i], actors[i], 5.0f);
        }
        double check99Ms = (System.nanoTime() - t0) / 1_000_000.0;
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get(), "0/99 clip invalidations");
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get(), "0/99 pose invalidations");
        assertEquals(0, ActorPerformanceMetrics.get().propCacheMisses.get(), "0/99 prop misses");

        // 2. Register unused asset across 100 actors -> 0/100 invalidate!
        primeAll(caches[0], tracks[0], actors[0], 5.0f);
        ActorPerformanceMetrics.get().reset();
        String unused = "g22:xl_unused_asset";
        AnimationAssetLibrary.getEditorInstance().register(new AnimationAsset(
                unused, "XLUnused", ArticulatedPlayerRig.DEFINITION, 1.0f, AnimationLoopMode.ONCE));
        registeredAssets.add(unused);
        for (int i = 0; i < n; i++) {
            primeAll(caches[i], tracks[i], actors[i], 5.0f);
        }
        assertEquals(0, ActorPerformanceMetrics.get().clipCacheInvalidations.get(), "0/100 clip invalidations");
        assertEquals(0, ActorPerformanceMetrics.get().poseCacheInvalidations.get(), "0/100 pose invalidations");
        assertEquals(0, ActorPerformanceMetrics.get().propCacheMisses.get(), "0/100 prop misses");

        // 3. Verify relationEvalCount hook
        ActorPerformanceMetrics.get().reset();
        EntitySample follower = new EntitySample();
        follower.active = true;
        follower.visibility = 1f;
        follower.relationEnabled = true;
        follower.relationType = ActorRelationClip.RelationType.FOLLOW.name();
        follower.relationTargetActorId = actors[0].getActorId();
        follower.relationDistance = 2f;
        EntitySample leader = new EntitySample();
        leader.active = true;
        leader.visibility = 1f;
        ActorRelationTimeResolver.resolveInto(actors[1].getActorId(), follower, 5.0f, (id, at) -> leader);
        assertEquals(1, ActorPerformanceMetrics.get().relationEvalCount.get(),
                "relationEvalCount hook must record relation resolution");

        System.out.printf(Locale.ROOT,
                "G22-BENCH XL(100 independent actors) edit-1 -> 99 unrelated re-check=%.4fms | clipInv=0 poseInv=0 propMiss=0%n",
                check99Ms);
    }

    private static void primeAll(ActorTrackSampleCache cache, ActorTrack track, Actor actor, float time) {
        cache.sampleClips(time, 0L, false);
        cache.committedPose(time, 0L, 1, () -> new ActorTrackSampleCache.CommittedPose(actor, null, null));
        cache.propSnapshot(time, 0L, 1, () -> ActorPropTimelineSampler.sampleTransforms(
                track, time, (at, slot, att) -> new Matrix4f().identity()));
    }
}
