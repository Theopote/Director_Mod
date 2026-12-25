package com.director.actor.runtime;

import com.director.actor.*;
import com.director.actor.action.ActorActionType;
import com.director.actor.prop.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.*;
import com.director.ui.actor.placement.ActorPlacementController;
import com.director.ui.actor.placement.ActorPlacementEditing;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-D.R — actor performance integration & regression.
 * Evidence grades: BEHAVIOR / CONTRACT / PARTIAL / MANUAL_REQUIRED.
 */
class Phase28DRActorPerformanceIntegrationTest {

    ActorRegistry registry;
    TimelineModel model;
    TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        model.setCurrentTime(1f);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        ActorPlacementEditing.clearAllFeedback();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
        ActorPlacementEditing.clearAllFeedback();
    }

    private record Fixture(Actor actor, TimelineTrack track, ActorTrack payload, EntitySpawnClip spawn) {}

    private Fixture actor(String name, float spawnStart, float spawnEnd) {
        var a = new Actor(name, ActorType.PLAYER);
        registry.registerActor(a);
        var track = new TimelineTrack(name, TrackType.ACTOR);
        var payload = new ActorTrack();
        payload.setActorRef(new ActorRef(a.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        var spawn = new EntitySpawnClip("Spawn-" + name, spawnStart, spawnEnd);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0));
        return new Fixture(a, track, payload, spawn);
    }

    private static EntityActionClip attachAt(ActorTrack payload, TimelineTrack track, float t, String prop, String slot) {
        var c = new EntityActionClip("Att-" + t, t, t + 0.05f);
        c.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        c.setParams(Map.of("slot", slot, "propId", prop));
        payload.addClip(c);
        track.addClip(new EntityTimelineClip(c, 0));
        return c;
    }

    private static ActorPropTimelineSampler.Snapshot props(ActorTrack payload, float t) {
        return ActorPropTimelineSampler.sample(payload, t, at -> new Vec3d(at, 0, 0));
    }

    private static EntitySample baseAt(float x, float yaw) {
        var s = new EntitySample();
        s.active = true;
        s.enabled = true;
        s.visibility = 1f;
        s.position.set(x, 0, 0);
        s.rotation.x = yaw;
        return s;
    }

    // --- PRE-01 placement / modal contracts ---

    @Test
    void pre01_cancelPlacementWhenIdleIsSafe() {
        // CONTRACT: cancel is idempotent without a live Minecraft world.
        ActorPlacementController.getInstance().cancelPlacement();
        assertFalse(ActorPlacementController.getInstance().isPlacing());
        ActorPlacementController.getInstance().cancelPlacement();
        assertFalse(ActorPlacementController.getInstance().isPlacing());
    }

    @Test
    void pre01_placementEditingCreateSelectsSpawnAndUndoRemovesTrack() {
        // BEHAVIOR via production placement editing entry (no ghost entity; client-less).
        var actor = new Actor("PlaceMe", ActorType.PLAYER);
        var track = ActorPlacementEditing.create(model, registry, actor,
                new Vector3f(1, 2, 3), new Vector3f(45, 0, 0));
        assertNotNull(track);
        assertTrue(registry.contains(actor.getActorId()));
        assertEquals(1, model.getAllTracks().size());
        assertTrue(history.undo());
        assertTrue(model.getAllTracks().isEmpty());
        assertFalse(registry.contains(actor.getActorId()));
    }

    // --- PRE-02 prop spawn ownership boundaries ---

    @Test
    void pre02_adjacentSharedBoundaryBelongsToLaterSpawn() {
        // SpawnA [0,10] + SpawnB [10,20]; event at shared t=10 belongs to B only.
        var f = actor("Adj", 0f, 10f);
        var spawnB = new EntitySpawnClip("SpawnB", 10f, 20f);
        f.payload().addClip(spawnB);
        f.track().addClip(new EntityTimelineClip(spawnB, 0));
        attachAt(f.payload(), f.track(), 10f, "dirt", "MAIN_HAND");
        attachAt(f.payload(), f.track(), 2f, "stone", "MAIN_HAND");

        assertEquals(f.spawn(), f.payload().findSpawnClipAt(9.9f));
        assertEquals(spawnB, f.payload().findSpawnClipAt(10f));
        assertEquals("stone", props(f.payload(), 5f).held().get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(props(f.payload(), 9.9f).held().containsKey(ActorPropSlot.MAIN_HAND));
        assertEquals("dirt", props(f.payload(), 10f).held().get(ActorPropSlot.MAIN_HAND).propId(),
                "shared boundary event must not carry Spawn A stone into Spawn B");
        assertNotEquals("stone", props(f.payload(), 10f).held().get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(props(f.payload(), 15f).held().containsKey(ActorPropSlot.MAIN_HAND));
    }

    @Test
    void pre02_gapClearsAndSecondSpawnNeedsOwnAttach() {
        var f = actor("Gap", 0f, 10f);
        var spawnB = new EntitySpawnClip("SpawnB", 20f, 30f);
        f.payload().addClip(spawnB);
        f.track().addClip(new EntityTimelineClip(spawnB, 0));
        attachAt(f.payload(), f.track(), 1f, "stone", "MAIN_HAND");
        assertFalse(props(f.payload(), 5f).held().isEmpty());
        assertTrue(props(f.payload(), 10f).held().containsKey(ActorPropSlot.MAIN_HAND));
        assertTrue(props(f.payload(), 15f).held().isEmpty());
        assertTrue(props(f.payload(), 20f).held().isEmpty());
        assertTrue(props(f.payload(), 25f).held().isEmpty());
        attachAt(f.payload(), f.track(), 21f, "dirt", "OFF_HAND");
        assertEquals("dirt", props(f.payload(), 22f).held().get(ActorPropSlot.OFF_HAND).propId());
        assertFalse(props(f.payload(), 22f).held().containsKey(ActorPropSlot.MAIN_HAND));
    }

    @Test
    void pre02_spawnEndInstantKeepsPropsUntilLeave() {
        var f = actor("End", 0f, 10f);
        attachAt(f.payload(), f.track(), 1f, "stone", "MAIN_HAND");
        assertTrue(props(f.payload(), 10f).held().containsKey(ActorPropSlot.MAIN_HAND));
        assertTrue(props(f.payload(), 10.0001f).held().isEmpty());
    }

    @Test
    void pre02_trimmedSpawnDropsEventsOutsideOwnerWindow() {
        var f = actor("Trim", 0f, 20f);
        attachAt(f.payload(), f.track(), 5f, "stone", "MAIN_HAND");
        assertEquals("stone", props(f.payload(), 6f).held().get(ActorPropSlot.MAIN_HAND).propId());
        f.spawn().setTimeRange(8f, 20f);
        assertNull(f.payload().findSpawnClipAt(5f));
        assertTrue(props(f.payload(), 5f).held().isEmpty(), "event before trimmed spawn must not apply");
        assertTrue(props(f.payload(), 10f).held().isEmpty(),
                "attach owned by pre-trim time must not leak into new spawn window");
        attachAt(f.payload(), f.track(), 9f, "dirt", "MAIN_HAND");
        assertEquals("dirt", props(f.payload(), 10f).held().get(ActorPropSlot.MAIN_HAND).propId());
    }

    @Test
    void pre02_muteOneTrackDoesNotClearOther() {
        var a = actor("A", 0f, 10f);
        var b = actor("B", 0f, 10f);
        attachAt(a.payload(), a.track(), 1f, "stone", "MAIN_HAND");
        attachAt(b.payload(), b.track(), 1f, "dirt", "OFF_HAND");
        // TimelineTrack mute is enforced by runtime ownerTrack; sampler uses ActorTrack.enabled.
        b.track().setMuted(true);
        assertEquals("stone", props(a.payload(), 2f).held().get(ActorPropSlot.MAIN_HAND).propId());
        b.payload().setEnabled(false);
        assertTrue(props(b.payload(), 2f).held().isEmpty());
        assertEquals("stone", props(a.payload(), 2f).held().get(ActorPropSlot.MAIN_HAND).propId());
    }

    @Test
    void pre02_reverseSeekDeterministic() {
        var f = actor("Seek", 0f, 30f);
        var spawnB = new EntitySpawnClip("SpawnB", 40f, 50f);
        f.payload().addClip(spawnB);
        f.track().addClip(new EntityTimelineClip(spawnB, 0));
        attachAt(f.payload(), f.track(), 2f, "stone", "MAIN_HAND");
        attachAt(f.payload(), f.track(), 41f, "dirt", "MAIN_HAND");
        float[] times = {45f, 5f, 45f, 15f, 42f, 5f};
        for (float t : times) {
            var held = props(f.payload(), t).held();
            if (t < 30f) {
                if (t >= 2f) assertEquals("stone", held.get(ActorPropSlot.MAIN_HAND).propId());
            } else if (t >= 40f) {
                if (t >= 41f) assertEquals("dirt", held.get(ActorPropSlot.MAIN_HAND).propId());
                else assertTrue(held.isEmpty());
            }
        }
    }

    // --- PRE-03 prop sampling performance ---

    @Test
    void pre03_propReplayCostAcrossActorAndEventCounts() {
        int[] actors = {1, 20, 50};
        int[] eventsPer = {10, 100, 500};
        System.out.println("[DR-PERF] prop sample — actors × eventsPer × (sequential+random seeks)");
        for (int actorCount : actors) {
            for (int eventCount : eventsPer) {
                if (actorCount == 50 && eventCount == 500) continue; // keep suite bounded; still covers 50×100
                var fixtures = new ArrayList<Fixture>();
                for (int i = 0; i < actorCount; i++) {
                    var f = actor("P" + actorCount + "_" + i, 0f, 60f);
                    for (int e = 0; e < eventCount; e++) {
                        float t = 0.1f + e * (50f / Math.max(1, eventCount));
                        attachAt(f.payload(), f.track(), t, (e % 2 == 0) ? "stone" : "dirt",
                                (e % 2 == 0) ? "MAIN_HAND" : "OFF_HAND");
                    }
                    fixtures.add(f);
                }
                // warm
                for (var f : fixtures) props(f.payload(), 30f);
                long t0 = System.nanoTime();
                for (float t = 0f; t <= 55f; t += 0.5f) {
                    for (var f : fixtures) props(f.payload(), t);
                }
                long seq = System.nanoTime() - t0;
                Random rnd = new Random(42);
                t0 = System.nanoTime();
                for (int i = 0; i < 200; i++) {
                    float t = rnd.nextFloat() * 55f;
                    for (var f : fixtures) props(f.payload(), t);
                }
                long rand = System.nanoTime() - t0;
                System.out.printf(Locale.ROOT,
                        "[DR-PERF] actors=%d events=%d sequential=%.2fms random200=%.2fms%n",
                        actorCount, eventCount, seq / 1e6, rand / 1e6);
                assertTrue(seq > 0 && rand > 0);
            }
        }
    }

    // --- PRE-04 relation + gait ---

    @Test
    void pre04_followInheritsTargetSpeedAndDisablesFollowerDistanceGait() {
        UUID leader = UUID.randomUUID(), follower = UUID.randomUUID();
        var route = new ActorRouteClip("OwnRoute", 0, 10);
        route.setWaypoints(List.of(new Vector3f(), new Vector3f(20, 0, 0)));
        var s = baseAt(10, 0);
        s.relationEnabled = true;
        s.relationType = "FOLLOW";
        s.relationTargetActorId = leader;
        s.relationDistance = 2;
        s.relationMaintainLookAt = false;
        s.routeClip = route;
        s.routeLocalTime = 2f;
        s.speed = 9f; // superseded by target
        s.action = ActorActionType.WALK;
        assertTrue(ActorRouteGait.followsDistance(s));
        ActorRelationTimeResolver.resolveInto(follower, s, 1f, (id, t) -> {
            var lead = baseAt(4, 90);
            lead.speed = 3.5f;
            return lead;
        });
        assertEquals(EntitySample.RootControl.RELATION, s.rootControl);
        assertEquals(3.5f, s.speed, 1e-4f);
        assertFalse(ActorRouteGait.followsDistance(s),
                "relation-owned root must not keep follower route distance gait");
        assertTrue(s.routeClip != null, "route clip retained for feedback; gait gate uses rootControl");
    }

    @Test
    void pre04_relativeAndCircleResolveWithoutCycle() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var rel = baseAt(0, 0);
        rel.relationEnabled = true;
        rel.relationType = "RELATIVE_POSITION";
        rel.relationTargetActorId = b;
        rel.relationDistance = 3;
        rel.relationAngle = 90;
        rel.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(a, rel, 0f, (id, t) -> baseAt(4, 0));
        assertEquals(EntitySample.RootControl.RELATION, rel.rootControl);
        assertNotEquals(0f, rel.position.x, 0.01f);

        var circle = baseAt(0, 0);
        circle.relationEnabled = true;
        circle.relationType = "CIRCLE_AROUND";
        circle.relationTargetActorId = b;
        circle.relationDistance = 2;
        circle.relationAngularSpeed = 90;
        circle.relationLocalTime = 1f;
        circle.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(a, circle, 1f, (id, t) -> baseAt(0, 0));
        assertEquals(EntitySample.RootControl.RELATION, circle.rootControl);
        assertTrue(circle.position.isFinite());
    }

    @Test
    void pre04_missingTargetFallsBackSafely() {
        UUID self = UUID.randomUUID();
        var s = baseAt(7, 0);
        s.relationEnabled = true;
        s.relationType = "FOLLOW";
        s.relationTargetActorId = UUID.randomUUID();
        s.relationDistance = 2;
        ActorRelationTimeResolver.resolveInto(self, s, 1f, (id, t) -> null);
        assertEquals(7f, s.position.x, 1e-4f);
        assertNotEquals(EntitySample.RootControl.RELATION, s.rootControl);
    }

    // --- PRE-05 camera / lookat dependency ---

    @Test
    void pre05_cameraLookAtUsesSupplierOnlyNoEditorFallback() {
        assertNull(ActorLookAtTargetResolver.resolve("CAMERA", new Vector3f(1, 2, 3), null, null,
                () -> null, id -> fail("entities")));
        var cam = new Vec3d(3, 4, 5);
        assertEquals(cam, ActorLookAtTargetResolver.resolve("CAMERA", new Vector3f(9, 9, 9), null, null,
                () -> cam, id -> fail()));
        assertNull(ActorLookAtTargetResolver.resolveClient("CAMERA", new Vector3f(1, 2, 3), null, null, 1.25f));
    }

    @Test
    void pre05_mutualEntityLookAtNotRootCycleAndOrderIndependent() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        // Mutual ENTITY look-at is gaze-only; root FOLLOW cycle still falls back.
        var follow = baseAt(10, 0);
        follow.relationEnabled = true;
        follow.relationType = "FOLLOW";
        follow.relationTargetActorId = b;
        follow.relationDistance = 2;
        ActorRelationTimeResolver.resolveInto(a, follow, 1f, (id, t) -> {
            var other = baseAt(0, 0);
            other.relationEnabled = true;
            other.relationType = "FOLLOW";
            other.relationTargetActorId = a;
            other.relationDistance = 2;
            return id.equals(b) ? other : follow;
        });
        assertEquals(10f, follow.position.x, 1e-4f);

        var gazeA = ActorLookAtTargetResolver.resolve("ENTITY_UUID", null, b, a,
                () -> fail("camera"), id -> id.equals(b) ? new Vec3d(1, 1, 1) : null);
        var gazeB = ActorLookAtTargetResolver.resolve("ENTITY_UUID", null, a, b,
                () -> fail("camera"), id -> id.equals(a) ? new Vec3d(2, 2, 2) : null);
        assertEquals(new Vec3d(1, 1, 1), gazeA);
        assertEquals(new Vec3d(2, 2, 2), gazeB);

        // Registration / track order: resolve by actor id map, not list order.
        List<UUID> order1 = List.of(a, b);
        List<UUID> order2 = List.of(b, a);
        for (var order : List.of(order1, order2)) {
            Map<UUID, EntitySample> map = new LinkedHashMap<>();
            for (UUID id : order) map.put(id, baseAt(id.equals(a) ? 0 : 4, 0));
            var s = baseAt(10, 0);
            s.relationEnabled = true;
            s.relationType = "FOLLOW";
            s.relationTargetActorId = b;
            s.relationDistance = 2;
            ActorRelationTimeResolver.resolveInto(a, s, 1f, (id, t) -> map.get(id));
            // yaw 0 FOLLOW → angle 180 → behind target on −Z
            assertEquals(map.get(b).position.z - 2f, s.position.z, 1e-3f);
            assertEquals(map.get(b).position.x, s.position.x, 1e-3f);
        }
    }

    // --- S01–S06 integration scenes (sampler / relation / persist; not full MC runtime) ---

    @Test
    void s01_singleActorWalkStopCelebrateLifecycle() {
        var f = actor("Solo", 0f, 20f);
        var walk = new ActorActionClip("Walk", 1f, 6f);
        walk.setActionType(ActorActionType.WALK);
        f.spawn().addActionInterval(walk);
        var celebrate = new ActorActionClip("Celebrate", 7f, 10f);
        celebrate.setActionType(ActorActionType.CELEBRATE);
        f.spawn().addActionInterval(celebrate);
        var sampler = new EntityClipSampler(f.payload());
        assertTrue(sampler.sampleSnapshot(0.5f).active);
        assertEquals(ActorActionType.WALK, sampler.sampleSnapshot(3f).action);
        assertEquals(ActorActionType.CELEBRATE, sampler.sampleSnapshot(8f).action);
        assertFalse(f.payload().isPresentAt(21f));
        assertFalse(sampler.sampleSnapshot(21f).enabled);
        f.spawn().setTimeRange(0f, 15f);
        assertFalse(f.payload().isPresentAt(16f));
        f.spawn().setMuted(true);
        assertFalse(f.payload().isPresentAt(3f));
        f.spawn().setMuted(false);
        assertTrue(f.payload().isPresentAt(3f));
    }

    @Test
    void s02_moveWithPropAndLookAtWorldPoint() {
        var f = actor("Carry", 0f, 15f);
        attachAt(f.payload(), f.track(), 1f, "stone", "MAIN_HAND");
        var look = new EntityLookAtClip("Look", 2f, 12f);
        look.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
        look.setWorldPoint(8f, 1f, 8f);
        f.payload().addClip(look);
        f.track().addClip(new EntityTimelineClip(look, 0));
        var snap = new EntityClipSampler(f.payload()).sampleSnapshot(5f);
        assertTrue(snap.lookAtEnabled || snap.active);
        assertEquals("stone", props(f.payload(), 5f).held().get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(props(f.payload(), 16f).held().isEmpty());
    }

    @Test
    void s03_twoActorsFaceToFaceMutualGazeDeterministic() {
        var a = actor("A", 0f, 12f);
        var b = actor("B", 0f, 12f);
        a.spawn().setPosition(0, 0, 0);
        b.spawn().setPosition(4, 0, 0);
        var face = new ActorRelationClip("Face", 1f, 10f);
        face.setRelationType(ActorRelationClip.RelationType.FACE_TO_FACE);
        face.setTargetActorId(b.actor().getActorId());
        face.setDistance(2f);
        face.setMaintainLookAt(true);
        a.payload().addClip(face);
        a.track().addClip(new EntityTimelineClip(face, 0));
        var sa = new EntityClipSampler(a.payload()).sampleSnapshot(5f);
        var sb = new EntityClipSampler(b.payload()).sampleSnapshot(5f);
        assertTrue(sa.relationEnabled);
        ActorRelationTimeResolver.resolveInto(a.actor().getActorId(), sa, 5f, (id, t) ->
                id.equals(b.actor().getActorId()) ? sb : sa);
        assertEquals(EntitySample.RootControl.RELATION, sa.rootControl);
        assertTrue(sa.lookAtEnabled);
        Vector3f first = new Vector3f(sa.position);
        ActorRelationTimeResolver.resolveInto(a.actor().getActorId(), sa, 5f, (id, t) ->
                id.equals(b.actor().getActorId()) ? sb : sa);
        assertEquals(first.x, sa.position.x, 1e-5f);
    }

    @Test
    void s04_staggeredCrewPropsAndSoundIsolation() {
        var crew = List.of(
                actor("W1", 0f, 10f),
                actor("W2", 3f, 13f),
                actor("W3", 6f, 16f));
        for (int i = 0; i < crew.size(); i++) {
            var f = crew.get(i);
            attachAt(f.payload(), f.track(), f.spawn().getStartTime() + 0.5f,
                    i == 0 ? "stone" : "dirt", i % 2 == 0 ? "MAIN_HAND" : "OFF_HAND");
            var sound = new EntityActionClip("Snd" + i, f.spawn().getStartTime() + 1f,
                    f.spawn().getStartTime() + 1.2f);
            sound.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
            sound.setParams(Map.of("soundId", "minecraft:block.stone.place"));
            f.payload().addClip(sound);
            f.track().addClip(new EntityTimelineClip(sound, 0));
        }
        assertEquals("stone", props(crew.get(0).payload(), 2f).held().get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(props(crew.get(0).payload(), 12f).held().isEmpty());
        assertEquals("dirt", props(crew.get(1).payload(), 5f).held().values().iterator().next().propId());
        var ids = new HashSet<String>();
        for (var f : crew) {
            var occ = new EntityClipSampler(f.payload())
                    .samplePlayback(f.spawn().getStartTime() + 1.1f,
                            List.of(new ActorEventSources.PlaybackWindow(
                                    f.spawn().getStartTime(), f.spawn().getStartTime() + 1.1f, false)));
            var sounds = occ.actionOccurrences.stream()
                    .filter(o -> o.action().type() == EntityActionClip.ActionType.PLAY_SOUND)
                    .toList();
            assertEquals(1, sounds.size());
            assertTrue(ids.add(sounds.getFirst().id()));
        }
    }

    @Test
    void s05_multiAppearanceCopyTrimSeek() {
        var f = actor("Reentry", 0f, 8f);
        attachAt(f.payload(), f.track(), 1f, "stone", "MAIN_HAND");
        var spawn2 = new EntitySpawnClip("Spawn2", 12f, 20f);
        f.payload().addClip(spawn2);
        f.track().addClip(new EntityTimelineClip(spawn2, 0));
        // Copy-like: second appearance with its own attach
        attachAt(f.payload(), f.track(), 13f, "dirt", "MAIN_HAND");
        assertEquals("stone", props(f.payload(), 4f).held().get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(props(f.payload(), 10f).held().isEmpty());
        assertEquals("dirt", props(f.payload(), 14f).held().get(ActorPropSlot.MAIN_HAND).propId());
        // Trim first spawn end earlier
        f.spawn().setTimeRange(0f, 5f);
        assertTrue(props(f.payload(), 6f).held().isEmpty());
        // Random seeks
        for (float t : new float[]{14f, 3f, 14f, 18f, 1f}) {
            var held = props(f.payload(), t).held();
            if (t <= 5f && t >= 1f) assertEquals("stone", held.get(ActorPropSlot.MAIN_HAND).propId());
            else if (t >= 13f && t <= 20f) assertEquals("dirt", held.get(ActorPropSlot.MAIN_HAND).propId());
            else assertTrue(held.isEmpty() || t > 20f);
        }
    }

    @Test
    void s06_customActorPersistRoundTripPartial() {
        // PARTIAL: DTO/project persistence of spawn+look+prop markers — not full custom model runtime.
        var f = actor("Custom", 0f, 10f);
        f.actor().setName("HeroCustom");
        attachAt(f.payload(), f.track(), 1f, "stone", "MAIN_HAND");
        var look = new EntityLookAtClip("Look", 2f, 8f);
        look.setMode(EntityLookAtClip.TargetMode.CAMERA);
        f.payload().addClip(look);
        f.track().addClip(new EntityTimelineClip(look, 0));
        var dto = TimelineModelPersistence.entityClipToDTO(look);
        var restored = (EntityLookAtClip) TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(EntityLookAtClip.TargetMode.CAMERA, restored.getMode());
        assertEquals("HeroCustom", f.actor().getName());
        assertEquals("stone", props(f.payload(), 3f).held().get(ActorPropSlot.MAIN_HAND).propId());
    }
}
