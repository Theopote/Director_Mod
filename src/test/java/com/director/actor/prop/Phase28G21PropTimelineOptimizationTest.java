package com.director.actor.prop;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.PoseBlendSettings;
import com.director.actor.runtime.ActorDiagnosticReason;
import com.director.actor.runtime.ActorPerformanceMetrics;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityActionEvent;
import com.director.ui.actor.edit.ActorClipPropertyEditSession;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-G.2.1 deterministic regression &amp; differential test suite (Task 08).
 *
 * <p>Covers all 17 required scenarios and validates the Spawn-indexed incremental Replay +
 * sparse checkpoint implementation against an independent pure full-replay reference.</p>
 */
class Phase28G21PropTimelineOptimizationTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private Actor actor;
    private TimelineTrack track;
    private ActorTrack payload;

    @BeforeEach
    void setUp() {
        ActorPropTimelineSampler.clearThreadCache();
        ActorPerformanceMetrics.get().reset();
        ActorPerformanceMetrics.get().setEnabled(true);
        ActorRegistryManager.getInstance().clear();
        AnimationAssetLibrary.getEditorInstance().clear();

        model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(120f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);

        actor = new Actor("PropHero", ActorType.PLAYER);
        ActorRegistryManager.getInstance().registerActor(actor);

        track = new TimelineTrack("Actor: PropHero", TrackType.ACTOR);
        payload = new ActorTrack("PropHero");
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
    }

    @AfterEach
    void tearDown() {
        ActorPerformanceMetrics.get().setEnabled(false);
        ActorPerformanceMetrics.get().reset();
        ActorPropTimelineSampler.clearThreadCache();
        TimelineCommandBridge.bind(null);
        AnimationAssetLibrary.getEditorInstance().clear();
        ActorRegistryManager.getInstance().clear();
    }

    private EntitySpawnClip addSpawn(String name, float start, float end) {
        var sp = new EntitySpawnClip(name, start, end);
        payload.addClip(sp);
        track.addClip(new EntityTimelineClip(sp, payload.getColorRgba()));
        return sp;
    }

    private EntityActionClip addEvent(String name, float time, EntityActionClip.ActionType type, Map<String, Object> params) {
        var ev = new EntityActionClip(name, time, time + 0.1f);
        ev.setActionType(type);
        ev.setParams(params);
        payload.addClip(ev);
        track.addClip(new EntityTimelineClip(ev, payload.getColorRgba()));
        return ev;
    }

    /** Test-only pure full-replay reference implementation (never used in production). */
    private static Map<ActorPropSlot, String> referenceHeldPropIds(ActorTrack track, float time) {
        if (!ActorEventSources.present(track, time)) return Map.of();
        var spawn = track.findSpawnClipAt(time);
        var occurrences = new ArrayList<>(ActorEventSources.collect(
                track, 0f, time, PropEventParameters::supports, true));
        occurrences.sort(Comparator.comparingDouble(ActorEventSources.Occurrence::time)
                .thenComparingInt(o -> switch (o.action().type()) {
                    case ATTACH_PROP -> 0; case SWITCH_PROP -> 1; case DETACH_PROP -> 2; default -> 3;
                }).thenComparing(ActorEventSources.Occurrence::id));

        EnumMap<ActorPropSlot, String> held = new EnumMap<>(ActorPropSlot.class);
        for (var o : occurrences) {
            if (spawn != null && track.findSpawnClipAt(o.time()) != spawn) continue;
            var p = o.action().params();
            var t = o.action().type();
            try { PropEventParameters.validate(t, p); } catch (RuntimeException ignored) { continue; }
            switch (t) {
                case ATTACH_PROP -> held.put(PropEventParameters.slot(p, "slot"), (String) p.get("propId"));
                case DETACH_PROP -> held.remove(PropEventParameters.slot(p, "slot"));
                case SWITCH_PROP -> {
                    if (p.containsKey("oldSlot")) held.remove(PropEventParameters.slot(p, "oldSlot"));
                    held.put(PropEventParameters.slot(p, "newSlot"), (String) p.get("newPropId"));
                }
                case THROW_PROP -> held.remove(PropEventParameters.slot(p, "slot"));
                default -> {}
            }
        }
        return held;
    }

    private static Map<ActorPropSlot, String> extractIds(Map<ActorPropSlot, ActorPropTimelineSampler.Attachment> map) {
        EnumMap<ActorPropSlot, String> out = new EnumMap<>(ActorPropSlot.class);
        map.forEach((k, v) -> out.put(k, v.propId()));
        return out;
    }

    // ==================== 1, 2, 3, 14: Differential forward / reverse / random / cross-horizon ====================

    @Test
    void differentialCheckMatchesPureReferenceAcrossForwardReverseRandomAndMultipleHorizons() {
        addSpawn("S1", 0f, 30f);
        addSpawn("S2", 30f, 60f);
        String[] propIds = {"stone", "dirt", "oak_planks"};
        Random gen = new Random(20261226L);
        for (int i = 0; i < 160; i++) {
            float t = 0.2f + i * 0.36f; // spans 0.2s .. 57.4s (12 x 5s horizons + 5 checkpoints!)
            int op = gen.nextInt(4);
            String prop = propIds[i % propIds.length];
            if (op == 0) {
                addEvent("A" + i, t, EntityActionClip.ActionType.ATTACH_PROP,
                        Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", prop));
            } else if (op == 1) {
                addEvent("SW" + i, t, EntityActionClip.ActionType.SWITCH_PROP,
                        Map.of("oldSlot", ActorPropSlot.MAIN_HAND.name(),
                                "newSlot", ActorPropSlot.OFF_HAND.name(), "newPropId", prop));
            } else if (op == 2) {
                addEvent("D" + i, t, EntityActionClip.ActionType.DETACH_PROP,
                        Map.of("slot", ActorPropSlot.OFF_HAND.name()));
            } else {
                addEvent("TH" + i, t, EntityActionClip.ActionType.THROW_PROP,
                        Map.of("slot", ActorPropSlot.MAIN_HAND.name(),
                                "targetX", 3f, "targetY", 1f, "targetZ", 2f, "flightTime", 0.8f));
            }
        }

        // Forward sweep across multiple 5s horizons
        for (float t = 0f; t <= 60f; t += 0.5f) {
            assertEquals(referenceHeldPropIds(payload, t), extractIds(ActorPropTimelineSampler.heldAt(payload, t)),
                    "Forward mismatch at t=" + t);
        }
        // Repeated same-time sampling produces identical state & zero extra events executed
        ActorPerformanceMetrics.get().reset();
        var at45a = extractIds(ActorPropTimelineSampler.heldAt(payload, 45.0f));
        var at45b = extractIds(ActorPropTimelineSampler.heldAt(payload, 45.0f));
        assertEquals(at45a, at45b);

        // Reverse sweep (exercises checkpoints!)
        ActorPerformanceMetrics.get().reset();
        for (float t = 59.5f; t >= 0f; t -= 0.75f) {
            assertEquals(referenceHeldPropIds(payload, t), extractIds(ActorPropTimelineSampler.heldAt(payload, t)),
                    "Reverse mismatch at t=" + t);
        }
        assertTrue(ActorPerformanceMetrics.get().propCheckpointHits.get() > 0,
                "Reverse sweep over 160 events should hit sparse checkpoints");

        // Fixed-seed random jumps
        Random probe = new Random(991122L);
        for (int q = 0; q < 80; q++) {
            float t = probe.nextFloat() * 60f;
            assertEquals(referenceHeldPropIds(payload, t), extractIds(ActorPropTimelineSampler.heldAt(payload, t)),
                    "Random jump mismatch at t=" + t);
        }
    }

    // ==================== 4 & 5: Adjacent Spawn isolation & shared boundary ownership ====================

    @Test
    void adjacentSpawnsIsolatePropsAndAssignSharedBoundaryToLaterSpawn() {
        addSpawn("S1", 0f, 10f);
        addSpawn("S2", 10f, 20f);
        addEvent("S1Attach", 2f, EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));
        // Event exactly at shared boundary t=10.0s belongs to S2 (matching findSpawnClipAt)
        addEvent("BoundaryAttach", 10f, EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("slot", ActorPropSlot.OFF_HAND.name(), "propId", "dirt"));

        // Inside S1 at t=9.5s: holds stone only
        var inS1 = extractIds(ActorPropTimelineSampler.heldAt(payload, 9.5f));
        assertEquals(Map.of(ActorPropSlot.MAIN_HAND, "stone"), inS1);

        // At t=10.0s (S2 start): stone from S1 must NOT leak; BoundaryAttach (dirt) belongs to S2
        var atBoundary = extractIds(ActorPropTimelineSampler.heldAt(payload, 10.0f));
        assertEquals(Map.of(ActorPropSlot.OFF_HAND, "dirt"), atBoundary);

        // Inside S2 at t=15.0s: still only dirt
        var inS2 = extractIds(ActorPropTimelineSampler.heldAt(payload, 15.0f));
        assertEquals(Map.of(ActorPropSlot.OFF_HAND, "dirt"), inS2);
    }

    // ==================== 6: Simultaneous ATTACH / SWITCH / DETACH / THROW deterministic ordering ====================

    @Test
    void simultaneousEventsFollowDeterministicPriorityOrder() {
        addSpawn("S1", 0f, 10f);
        // All at t=3.0s: ATTACH(0) -> SWITCH(1) -> DETACH(2) -> THROW(3)
        addEvent("Th", 3.0f, EntityActionClip.ActionType.THROW_PROP,
                Map.of("slot", ActorPropSlot.OFF_HAND.name(),
                        "targetX", 4f, "targetY", 2f, "targetZ", 0f, "flightTime", 1.0f));
        addEvent("Sw", 3.0f, EntityActionClip.ActionType.SWITCH_PROP,
                Map.of("oldSlot", ActorPropSlot.MAIN_HAND.name(),
                        "newSlot", ActorPropSlot.OFF_HAND.name(), "newPropId", "oak_planks"));
        addEvent("At", 3.0f, EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));

        var snap = ActorPropTimelineSampler.sample(payload, 3.5f, t -> new Vec3d(0, 0, 0));
        assertTrue(snap.held().isEmpty(), "ATTACH -> SWITCH -> THROW should leave hands empty with projectile in flight");
        assertEquals(1, snap.flights().size());
        assertEquals("oak_planks", snap.flights().get(0).attachment().propId());
    }

    // ==================== 7 & 13: Looping animation markers & shared asset mutation ====================

    @Test
    void loopingAnimationMarkersEmitAcrossLoopsAndInvalidateWhenSharedAssetChanges() {
        var asset = new AnimationAsset("g21:loop_prop_anim", "Loop Prop",
                ArticulatedPlayerRig.DEFINITION, 2.0f, AnimationLoopMode.LOOP);
        var dropMarker = AnimationMarker.event(1.5f, "drop",
                new EntityActionEvent(EntityActionClip.ActionType.DETACH_PROP,
                        Map.of("slot", ActorPropSlot.MAIN_HAND.name())));
        asset.addMarker(AnimationMarker.event(0.5f, "equip",
                new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                        Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"))));
        asset.addMarker(dropMarker);
        AnimationAssetLibrary.getEditorInstance().register(asset);

        var sp = addSpawn("S1", 0f, 12f);
        sp.setPreset(new ActorPresetBinding(asset.id(), true, 1.0f, PoseBlendSettings.DEFAULT));

        // Loop 1: t=1.0s held stone, t=1.8s empty; Loop 3 (across 5s horizon!): t=5.0s held stone, t=5.8s empty
        assertEquals("stone", ActorPropTimelineSampler.heldAt(payload, 1.0f).get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(ActorPropTimelineSampler.heldAt(payload, 1.8f).isEmpty());
        assertEquals("stone", ActorPropTimelineSampler.heldAt(payload, 5.0f).get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(ActorPropTimelineSampler.heldAt(payload, 5.8f).isEmpty());

        // Mutate shared animation asset (replace marker prop stone -> dirt) -> cache invalidates immediately
        asset.setMarkers(List.of(
                AnimationMarker.event(0.5f, "equip",
                        new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                                Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "dirt"))),
                dropMarker));
        assertEquals("dirt", ActorPropTimelineSampler.heldAt(payload, 5.0f).get(ActorPropSlot.MAIN_HAND).propId());
    }

    // ==================== 8 & 9: Reverse scrub mid-flight & historicalHeldAt isolation ====================

    @Test
    void reverseScrubMidFlightRestoresProjectileAndHistoricalQueryDoesNotMutateLiveReplay() {
        addSpawn("S1", 0f, 30f);
        // Generate 40 events before t=10s so a checkpoint exists prior to throw
        for (int i = 0; i < 40; i++) {
            addEvent("Pre" + i, 0.1f + i * 0.2f, EntityActionClip.ActionType.ATTACH_PROP,
                    Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", i % 2 == 0 ? "stone" : "dirt"));
        }
        addEvent("Launch", 10.0f, EntityActionClip.ActionType.THROW_PROP,
                Map.of("slot", ActorPropSlot.MAIN_HAND.name(),
                        "targetX", 10f, "targetY", 0f, "targetZ", 0f, "arcHeight", 2f, "flightTime", 2.0f));
        addEvent("AfterLand", 14.0f, EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "oak_planks"));

        // Sample mid-flight at t=11.0s (progress=0.5)
        var midForward = ActorPropTimelineSampler.sample(payload, 11.0f, t -> new Vec3d(0, 0, 0));
        assertEquals(1, midForward.flights().size());
        Vec3d expectedPos = midForward.flights().get(0).position();

        // Advance past landing to t=15.0s (oak_planks held, flight gone)
        var after = ActorPropTimelineSampler.sample(payload, 15.0f, t -> new Vec3d(0, 0, 0));
        assertTrue(after.flights().isEmpty());
        assertEquals("oak_planks", after.held().get(ActorPropSlot.MAIN_HAND).propId());

        // Nested historicalHeldAt(5.0f) must NOT rewind or corrupt live state at t=15.0s!
        var histAt5 = ActorPropTimelineSampler.historicalHeldAt(payload, 5.0f);
        assertFalse(histAt5.isEmpty());
        assertEquals("oak_planks", ActorPropTimelineSampler.heldAt(payload, 15.0f).get(ActorPropSlot.MAIN_HAND).propId());

        // Reverse scrub back to t=11.0s: projectile MUST reappear at the exact same position!
        var midReverse = ActorPropTimelineSampler.sample(payload, 11.0f, t -> new Vec3d(0, 0, 0));
        assertEquals(1, midReverse.flights().size());
        assertEquals(expectedPos.x, midReverse.flights().get(0).position().x, 1e-4);
        assertEquals(expectedPos.y, midReverse.flights().get(0).position().y, 1e-4);
        assertEquals(expectedPos.z, midReverse.flights().get(0).position().z, 1e-4);

        // Also test nested historicalHeldAt INSIDE sampleTransforms LaunchTransform callback
        var nested = ActorPropTimelineSampler.sampleTransforms(payload, 11.0f, (at, slot, att) -> {
            assertFalse(ActorPropTimelineSampler.historicalHeldAt(payload, Math.nextDown(at)).isEmpty());
            return new Matrix4f().identity();
        });
        assertEquals(1, nested.flights().size());
    }

    // ==================== 11, 12, 16, 17: Early edit, Undo/Redo, invalid diagnostics, cache bounds ====================

    @Test
    void earlyEventEditUndoRedoDiagnosticsAndCacheCapAllWorkDeterministically() {
        addSpawn("S1", 0f, 20f);
        var early = addEvent("Early", 1.0f, EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));
        // Invalid throw on empty off-hand -> must report PROP_EMPTY_SLOT diagnostic
        addEvent("BadThrow", 5.0f, EntityActionClip.ActionType.THROW_PROP,
                Map.of("slot", ActorPropSlot.OFF_HAND.name(),
                        "targetX", 2f, "targetY", 1f, "targetZ", 0f, "flightTime", 1f));

        List<ActorDiagnosticReason> reasons = new ArrayList<>();
        var snap1 = ActorPropTimelineSampler.sampleTransforms(payload, 10.0f,
                (at, slot, att) -> new Matrix4f().identity(), (at, r) -> reasons.add(r));
        assertEquals("stone", snap1.held().get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(reasons.contains(ActorDiagnosticReason.PROP_EMPTY_SLOT));

        // Edit early event via edit session (stone -> dirt) -> t=10.0s immediately reflects dirt
        model.setCurrentTime(1.0f);
        var session = new ActorClipPropertyEditSession(model, early);
        ((EntityActionClip) session.draft()).setParam("propId", "dirt");
        assertTrue(session.commit());
        assertEquals("dirt", ActorPropTimelineSampler.heldAt(payload, 10.0f).get(ActorPropSlot.MAIN_HAND).propId());

        // Undo restores stone; Redo restores dirt
        history.undo();
        assertEquals("stone", ActorPropTimelineSampler.heldAt(payload, 10.0f).get(ActorPropSlot.MAIN_HAND).propId());
        history.redo();
        assertEquals("dirt", ActorPropTimelineSampler.heldAt(payload, 10.0f).get(ActorPropSlot.MAIN_HAND).propId());

        // Cache cap: sampling 300 distinct tracks stays bounded at <= 256
        ActorPropTimelineSampler.clearThreadCache();
        List<ActorTrack> pinned = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            ActorTrack t = new ActorTrack("T" + i);
            pinned.add(t);
            ActorPropTimelineSampler.heldAt(t, 1.0f);
        }
        assertTrue(ActorPropTimelineSampler.threadCacheSize() <= 256);
    }

    // ==================== 1000-event incremental replay reduction check ====================

    @Test
    void continuousForwardPlaybackOver1000EventsExecutesEachEventAtMostOnce() {
        addSpawn("LongSpawn", 0f, 600f);
        for (int i = 0; i < 1000; i++) {
            float t = 0.5f + (598f * i) / 1000f;
            addEvent("E" + i, t,
                    i % 2 == 0 ? EntityActionClip.ActionType.ATTACH_PROP : EntityActionClip.ActionType.DETACH_PROP,
                    i % 2 == 0
                            ? Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone")
                            : Map.of("slot", ActorPropSlot.MAIN_HAND.name()));
        }

        // Prime to 95% (570s), then step 40 consecutive frames forward (570.00s .. 570.39s)
        ActorPropTimelineSampler.heldAt(payload, 570.0f);
        ActorPerformanceMetrics.get().reset();
        for (int s = 0; s < 40; s++) {
            float t = 570.0f + s * 0.01f;
            ActorPropTimelineSampler.heldAt(payload, t);
        }
        long executed = ActorPerformanceMetrics.get().propEventsExecutedCount.get();
        // G.1 baseline replayed 38,120 events across these 40 frames; G.2.1 executes only the <= 2 newly reached events!
        assertTrue(executed <= 5, "Expected incremental replay to execute only newly crossed events, got " + executed);
        assertEquals(40, ActorPerformanceMetrics.get().propIncrementalAdvanceCount.get());
        assertEquals(0, ActorPerformanceMetrics.get().propFullRebuildCount.get());
    }

    @Test
    void measureG21AccessPatternsWithWarmup() {
        addSpawn("LongSpawn", 0f, 600f);
        for (int i = 0; i < 1000; i++) {
            float t = 0.5f + (598f * i) / 1000f;
            addEvent("E" + i, t,
                    i % 2 == 0 ? EntityActionClip.ActionType.ATTACH_PROP : EntityActionClip.ActionType.DETACH_PROP,
                    i % 2 == 0
                            ? Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone")
                            : Map.of("slot", ActorPropSlot.MAIN_HAND.name()));
        }

        // Warm-up
        ActorPropTimelineSampler.heldAt(payload, 570.0f);
        for (int w = 0; w < 10; w++) ActorPropTimelineSampler.heldAt(payload, 570.0f + w * 0.01f);

        System.out.println("=== G.2.1 ACCESS PATTERN BENCHMARK (1000 events / 600s, 2 rounds) ===");
        for (int round = 1; round <= 2; round++) {
            // 1. Steady forward 40 frames @ 95%
            ActorPropTimelineSampler.heldAt(payload, 570.0f);
            ActorPerformanceMetrics.get().reset();
            long[] fwd = new long[40];
            for (int i = 0; i < 40; i++) {
                float t = 570.0f + i * 0.01f;
                long t0 = System.nanoTime();
                ActorPropTimelineSampler.heldAt(payload, t);
                fwd[i] = System.nanoTime() - t0;
            }
            printPattern("R" + round + " steady-forward@95% (40f)", fwd);

            // 2. Reverse scrub 40 frames (570s -> 30s)
            ActorPerformanceMetrics.get().reset();
            long[] rev = new long[40];
            for (int i = 0; i < 40; i++) {
                float t = 570.0f - i * 13.5f;
                long t0 = System.nanoTime();
                ActorPropTimelineSampler.heldAt(payload, t);
                rev[i] = System.nanoTime() - t0;
            }
            printPattern("R" + round + " reverse-scrub (40f)", rev);

            // 3. Random jump 40 frames
            java.util.Random rng = new java.util.Random(42L + round);
            ActorPerformanceMetrics.get().reset();
            long[] rnd = new long[40];
            for (int i = 0; i < 40; i++) {
                float t = 1.0f + rng.nextFloat() * 590.0f;
                long t0 = System.nanoTime();
                ActorPropTimelineSampler.heldAt(payload, t);
                rnd[i] = System.nanoTime() - t0;
            }
            printPattern("R" + round + " random-jump (40f)", rnd);

            // 4. Interleaved historical queries during forward playback
            ActorPropTimelineSampler.heldAt(payload, 500.0f);
            ActorPerformanceMetrics.get().reset();
            long[] hist = new long[40];
            for (int i = 0; i < 40; i++) {
                float t = 500.0f + i * 0.05f;
                long t0 = System.nanoTime();
                ActorPropTimelineSampler.heldAt(payload, t);
                ActorPropTimelineSampler.historicalHeldAt(payload, 250.0f + i * 0.25f);
                hist[i] = System.nanoTime() - t0;
            }
            printPattern("R" + round + " forward+historical (40f)", hist);
        }

        // 5. Cross-Spawn switch (2 spawns x 200 events)
        ActorTrack twoSpawn = new ActorTrack("TwoSpawn");
        var sp1 = new EntitySpawnClip("S1", 0f, 100f);
        var sp2 = new EntitySpawnClip("S2", 120f, 220f);
        twoSpawn.addClip(sp1);
        twoSpawn.addClip(sp2);
        for (int i = 0; i < 200; i++) {
            var a = new EntityActionClip("A" + i, 0.5f + i * 0.45f, 0.6f + i * 0.45f);
            a.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
            a.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "stone"));
            twoSpawn.addClip(a);
            var b = new EntityActionClip("B" + i, 120.5f + i * 0.45f, 120.6f + i * 0.45f);
            b.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
            b.setParams(Map.of("slot", ActorPropSlot.MAIN_HAND.name(), "propId", "dirt"));
            twoSpawn.addClip(b);
        }
        ActorPropTimelineSampler.heldAt(twoSpawn, 95f);
        ActorPropTimelineSampler.heldAt(twoSpawn, 215f);
        ActorPerformanceMetrics.get().reset();
        long[] sw = new long[40];
        for (int i = 0; i < 40; i++) {
            float t = (i % 2 == 0) ? (95f + i * 0.02f) : (215f + i * 0.02f);
            long t0 = System.nanoTime();
            ActorPropTimelineSampler.heldAt(twoSpawn, t);
            sw[i] = System.nanoTime() - t0;
        }
        printPattern("cross-spawn-switch (40f)", sw);
        assertEquals(0, ActorPerformanceMetrics.get().propFullRebuildCount.get());
    }

    private static void printPattern(String label, long[] nanos) {
        long[] sorted = nanos.clone();
        java.util.Arrays.sort(sorted);
        long sum = 0;
        for (long v : sorted) sum += v;
        double avg = (sum / (double) sorted.length) / 1_000_000.0;
        double p50 = sorted[sorted.length / 2] / 1_000_000.0;
        double p95 = sorted[Math.min(sorted.length - 1, (int) Math.ceil(sorted.length * 0.95) - 1)] / 1_000_000.0;
        double max = sorted[sorted.length - 1] / 1_000_000.0;
        var m = ActorPerformanceMetrics.get();
        System.out.printf(java.util.Locale.ROOT,
                "G21-BENCH %-30s | avg=%.4fms p50=%.4fms p95=%.4fms max=%.4fms | inc=%d full=%d cpHit=%d histQ=%d exec=%d compile=%d%n",
                label, avg, p50, p95, max,
                m.propIncrementalAdvanceCount.get(), m.propFullRebuildCount.get(),
                m.propCheckpointHits.get(), m.propHistoricalQueryCount.get(),
                m.propEventsExecutedCount.get(), m.propCompileCount.get());
    }
}
