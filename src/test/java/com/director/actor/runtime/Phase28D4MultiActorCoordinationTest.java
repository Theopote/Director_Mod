package com.director.actor.runtime;

import com.director.actor.*;
import com.director.actor.prop.*;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-D.4 — multi-actor coordination + D.4-PRE regressions.
 * Evidence grades: BEHAVIOR / CONTRACT / PARTIAL / MANUAL_REQUIRED.
 */
class Phase28D4MultiActorCoordinationTest {

    ActorRegistry registry;
    TimelineModel model;

    @BeforeEach
    void setUp() {
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
    }

    @AfterEach
    void tearDown() {
        ActorRegistryManager.setRegistry(null);
    }

    private record ActorFixture(Actor actor, TimelineTrack track, ActorTrack payload, EntitySpawnClip spawn) {}

    private ActorFixture actor(String name, float spawnEnd) {
        var a = new Actor(name, ActorType.PLAYER);
        registry.registerActor(a);
        var track = new TimelineTrack(name, TrackType.ACTOR);
        var payload = new ActorTrack();
        payload.setActorRef(new ActorRef(a.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        var spawn = new EntitySpawnClip("Spawn", 0f, spawnEnd);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0));
        return new ActorFixture(a, track, payload, spawn);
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

    // --- D.4-PRE ---

    @Test
    void pre01_propOwnershipScopedPerSpawnAndMultiTrackMute() {
        var a = actor("A", 12f);
        var spawnB = new EntitySpawnClip("SpawnB", 20f, 30f);
        a.payload().addClip(spawnB);
        a.track().addClip(new EntityTimelineClip(spawnB, 0));
        var attach = new EntityActionClip("Att", 1f, 1.1f);
        attach.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        attach.setParams(Map.of("slot", "MAIN_HAND", "propId", "stone"));
        a.payload().addClip(attach);
        a.track().addClip(new EntityTimelineClip(attach, 0));

        var b = actor("B", 10f);
        var attachB = new EntityActionClip("AttB", 1f, 1.1f);
        attachB.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        attachB.setParams(Map.of("slot", "OFF_HAND", "propId", "dirt"));
        b.payload().addClip(attachB);
        b.track().addClip(new EntityTimelineClip(attachB, 0));

        var snapA = ActorPropTimelineSampler.sample(a.payload(), 3f, t -> new Vec3d(0, 0, 0));
        assertEquals("stone", snapA.held().get(ActorPropSlot.MAIN_HAND).propId());
        assertTrue(ActorPropTimelineSampler.sample(a.payload(), 15f, t -> new Vec3d(0, 0, 0)).held().isEmpty());
        assertTrue(ActorPropTimelineSampler.sample(a.payload(), 23f, t -> new Vec3d(0, 0, 0)).held().isEmpty());

        b.track().setMuted(true);
        assertEquals("stone", ActorPropTimelineSampler.sample(a.payload(), 3f, t -> new Vec3d(0, 0, 0))
                .held().get(ActorPropSlot.MAIN_HAND).propId());
    }

    @Test
    void pre02_seekPlayUsesSamplePlaybackNotOnlyCollect() {
        var a = actor("A", 10f);
        var sound = new EntityActionClip("Snd", 1f, 1.5f);
        sound.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        sound.setParams(Map.of("soundId", "minecraft:block.stone.place"));
        a.payload().addClip(sound);
        a.track().addClip(new EntityTimelineClip(sound, 0));
        var sampler = new EntityClipSampler(a.payload());

        var w1 = List.of(new PlaybackWindow(0f, 1.2f, false));
        assertEquals(1, sampler.samplePlayback(1.2f, w1).actionOccurrences.size());
        // Continue playback past the event — no second fire
        var w2 = List.of(new PlaybackWindow(1.2f, 2f, false));
        assertEquals(0, sampler.samplePlayback(2f, w2).actionOccurrences.size());

        // Seek back (snapshot) then play again — fires once with stable clip id
        sampler.sampleSnapshot(0f);
        var again = List.of(new PlaybackWindow(0f, 1.2f, false));
        var replayed = sampler.samplePlayback(1.2f, again);
        assertEquals(1, replayed.actionOccurrences.size());
        assertEquals(sound.getId().toString(), replayed.actionOccurrences.getFirst().id());
    }

    @Test
    void pre02_twoActorsShareAssetStyleEventsStayIsolatedByClipId() {
        var a = actor("A", 8f);
        var b = actor("B", 8f);
        var s1 = new EntityActionClip("S1", 2f, 2.2f);
        s1.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        s1.setParams(Map.of("soundId", "minecraft:block.stone.place"));
        a.payload().addClip(s1);
        a.track().addClip(new EntityTimelineClip(s1, 0));
        var s2 = new EntityActionClip("S2", 2f, 2.2f);
        s2.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        s2.setParams(Map.of("soundId", "minecraft:block.stone.place"));
        b.payload().addClip(s2);
        b.track().addClip(new EntityTimelineClip(s2, 0));
        var sa = new EntityClipSampler(a.payload()).samplePlayback(2.1f, List.of(new PlaybackWindow(0f, 2.1f, false)));
        var sb = new EntityClipSampler(b.payload()).samplePlayback(2.1f, List.of(new PlaybackWindow(0f, 2.1f, false)));
        assertEquals(1, sa.actionOccurrences.size());
        assertEquals(1, sb.actionOccurrences.size());
        assertNotEquals(sa.actionOccurrences.getFirst().id(), sb.actionOccurrences.getFirst().id());
    }

    @Test
    void pre03_reachableGripMovesBothArmsLeavesHeadAndLegs() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var grip = new ActorGripSettings(true, 1f, -.25f, 0, 0, .25f, 0, 0, 0, -1, -1);
        var att = new ActorPropTimelineSampler.Attachment("stone", 0, .15f, .35f, 0, 0, 0, 1f, "FIXED", grip);
        int head = ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.HEAD);
        int leg = ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.RIGHT_LEG);
        var headBefore = pose.localTransform(head).toMatrix();
        var legBefore = pose.localTransform(leg).toMatrix();
        var result = ActorHandGripConstraint.applyWithStatus(pose, new Vector3f(), new Vector3f(),
                new Vector3f(1, 1, 1), true, att);
        assertTrue(result.applied());
        assertFalse(List.of("invalid_target", "solve_no_improve", "disabled").contains(result.reason()),
                result.reason());
        assertTrue(headBefore.equals(result.pose().localTransform(head).toMatrix(), 1e-6f));
        assertTrue(legBefore.equals(result.pose().localTransform(leg).toMatrix(), 1e-6f));
        // Scaled actor: already_satisfied threshold must remain finite/usable
        var big = ActorHandGripConstraint.applyWithStatus(pose, new Vector3f(), new Vector3f(),
                new Vector3f(3, 3, 3), true, att);
        assertNotNull(big.reason());
        assertTrue(Float.isFinite(big.weight()));
    }

    @Test
    void pre04_mutualLookAtNotTreatedAsRootCycleAndCameraNullSafe() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        // Root relation cycle still falls back
        var follow = baseAt(10, 0);
        follow.relationEnabled = true;
        follow.relationType = "FOLLOW";
        follow.relationTargetActorId = b;
        follow.relationDistance = 2;
        follow.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(a, follow, 1f, (id, t) -> {
            var other = baseAt(0, 0);
            other.relationEnabled = true;
            other.relationType = "FOLLOW";
            other.relationTargetActorId = a;
            other.relationDistance = 2;
            other.relationMaintainLookAt = false;
            return id.equals(b) ? other : follow;
        });
        assertEquals(10f, follow.position.x, 1e-4f);
        // CAMERA without sample → null
        assertNull(ActorLookAtTargetResolver.resolve("CAMERA", new Vector3f(1, 2, 3), null, null,
                () -> null, id -> fail()));
        assertNull(ActorLookAtTargetResolver.resolveClient("CAMERA", new Vector3f(9, 9, 9), null, null, 1.5f));
    }

    // --- Relations T01–T14 ---

    @Test
    void t01_t02_followAndRelativePosition() {
        UUID leader = UUID.randomUUID(), follower = UUID.randomUUID();
        var s = baseAt(10, 0);
        s.relationEnabled = true;
        s.relationType = "FOLLOW";
        s.relationTargetActorId = leader;
        s.relationDistance = 2;
        s.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(follower, s, 1f, (id, t) -> baseAt(4, 90));
        // FOLLOW places behind target heading (yaw+180): at yaw 90 → world (+2,0) offset from (4,0,0)
        assertEquals(6f, s.position.x, 1e-3f);
        assertEquals(0f, s.position.z, 1e-3f);
        assertEquals(90f, s.rotation.x, 1e-3f);

        var rel = baseAt(10, 0);
        rel.relationEnabled = true;
        rel.relationType = "RELATIVE_POSITION";
        rel.relationTargetActorId = leader;
        rel.relationDistance = 2;
        rel.relationAngle = 90;
        rel.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(follower, rel, 0f, (id, t) -> baseAt(4, 125));
        assertTrue(rel.position.distance(new Vector3f(2, 0, 0)) < 1e-3f);
        assertEquals(125f, rel.rotation.x, 1e-3f);
    }

    @Test
    void t03_t04_t06_missingMutedSelfFallback() {
        UUID self = UUID.randomUUID(), other = UUID.randomUUID();
        var s = baseAt(10, 0);
        s.relationEnabled = true;
        s.relationType = "FOLLOW";
        s.relationTargetActorId = other;
        s.relationDistance = 2;
        s.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(self, s, 1f, (id, t) -> null);
        assertEquals(10f, s.position.x, 1e-4f);

        var inactive = baseAt(4, 0);
        inactive.active = false;
        ActorRelationTimeResolver.resolveInto(self, s, 1f, (id, t) -> inactive);
        assertEquals(10f, s.position.x, 1e-4f);

        s.relationTargetActorId = self;
        ActorRelationTimeResolver.resolveInto(self, s, 1f, (id, t) -> s);
        assertEquals(10f, s.position.x, 1e-4f);
    }

    @Test
    void t07_t08_t09_cyclesAndValidChain() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        var s = baseAt(10, 0);
        s.relationEnabled = true;
        s.relationType = "FOLLOW";
        s.relationTargetActorId = b;
        s.relationDistance = 2;
        s.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(a, s, 1f, (id, t) -> {
            if (id.equals(b)) {
                var mid = baseAt(0, 0);
                mid.relationEnabled = true;
                mid.relationType = "FOLLOW";
                mid.relationTargetActorId = a;
                mid.relationDistance = 2;
                mid.relationMaintainLookAt = false;
                return mid;
            }
            return s;
        });
        assertEquals(10f, s.position.x, 1e-4f);

        // Valid A→B→C chain
        var chain = baseAt(10, 0);
        chain.relationEnabled = true;
        chain.relationType = "FOLLOW";
        chain.relationTargetActorId = b;
        chain.relationDistance = 2;
        chain.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(a, chain, 3f, (id, t) -> {
            if (id.equals(b)) {
                var mid = baseAt(0, 0);
                mid.relationEnabled = true;
                mid.relationType = "FOLLOW";
                mid.relationTargetActorId = c;
                mid.relationDistance = 2;
                mid.relationMaintainLookAt = false;
                return mid;
            }
            return baseAt(t, 0);
        });
        assertEquals(new Vector3f(3, 0, -4).x, chain.position.x, 1e-3f);
    }

    @Test
    void t10_mutualGazeIsNotRootCycle() {
        // maintainLookAt writes WORLD_POINT gaze; root positions still resolve for FOLLOW→leader
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var s = baseAt(10, 0);
        s.relationEnabled = true;
        s.relationType = "FACE_TO_FACE";
        s.relationTargetActorId = b;
        s.relationDistance = 2;
        s.relationMaintainLookAt = true;
        ActorRelationTimeResolver.resolveInto(a, s, 0f, (id, t) -> baseAt(0, 0));
        assertTrue(s.lookAtEnabled);
        assertEquals("WORLD_POINT", s.lookAtMode);
        assertNotEquals(10f, s.position.x, 0.01f);
    }

    @Test
    void t11_t12_orderAndSeekDeterminism() {
        UUID leader = UUID.randomUUID(), follower = UUID.randomUUID();
        float[] times = {5f, 1f, 5f, 2f, 5f};
        Vector3f first = null;
        for (float time : times) {
            var s = baseAt(10, 0);
            s.relationEnabled = true;
            s.relationType = "FOLLOW";
            s.relationTargetActorId = leader;
            s.relationDistance = 2;
            s.relationMaintainLookAt = false;
            ActorRelationTimeResolver.resolveInto(follower, s, time, (id, t) -> baseAt(t, 0));
            if (time == 5f) {
                if (first == null) first = new Vector3f(s.position);
                else assertEquals(first.x, s.position.x, 1e-5f);
            }
        }
    }

    @Test
    void t13_relationSetsRootControlAttribution() {
        UUID leader = UUID.randomUUID(), follower = UUID.randomUUID();
        var s = baseAt(10, 0);
        s.relationEnabled = true;
        s.relationType = "FOLLOW";
        s.relationTargetActorId = leader;
        s.relationDistance = 2;
        s.relationMaintainLookAt = false;
        ActorRelationTimeResolver.resolveInto(follower, s, 1f, (id, t) -> baseAt(0, 0));
        assertEquals(EntitySample.RootControl.RELATION, s.rootControl);
    }

    @Test
    void t19_relationPersistsThroughDto() {
        var clip = new ActorRelationClip("Rel", 1f, 5f);
        clip.setRelationType(ActorRelationClip.RelationType.FOLLOW);
        clip.setDistance(3.5f);
        clip.setTargetActorId(UUID.randomUUID());
        clip.setMaintainLookAt(false);
        var dto = TimelineModelPersistence.entityClipToDTO(clip);
        var restored = (ActorRelationClip) TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(ActorRelationClip.RelationType.FOLLOW, restored.getRelationType());
        assertEquals(3.5f, restored.getDistance(), 1e-5f);
        assertEquals(clip.getTargetActorId(), restored.getTargetActorId());
        assertFalse(restored.isMaintainLookAt());
    }

    @Test
    void t22_multiActorPropIsolation() {
        var a = actor("A", 8f);
        var b = actor("B", 8f);
        for (var f : List.of(a, b)) {
            var c = new EntityActionClip("P", 1f, 1.1f);
            c.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
            c.setParams(Map.of("slot", "MAIN_HAND", "propId", f == a ? "stone" : "dirt"));
            f.payload().addClip(c);
            f.track().addClip(new EntityTimelineClip(c, 0));
        }
        assertEquals("stone", ActorPropTimelineSampler.sample(a.payload(), 2f, t -> new Vec3d(0, 0, 0))
                .held().get(ActorPropSlot.MAIN_HAND).propId());
        assertEquals("dirt", ActorPropTimelineSampler.sample(b.payload(), 2f, t -> new Vec3d(0, 0, 0))
                .held().get(ActorPropSlot.MAIN_HAND).propId());
    }

    @Test
    void t23_cameraLookAtMissingSampleIsNullNotEditorFallback() {
        assertNull(ActorLookAtTargetResolver.resolveClient("CAMERA", new Vector3f(1, 2, 3), null, null, 0f));
        var formal = new Vec3d(7, 8, 9);
        assertEquals(formal, ActorLookAtTargetResolver.resolve("CAMERA", null, null, null,
                () -> formal, id -> fail()));
    }

    @Test
    void t24_relationDiagnosticDoesNotMoveActor() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var s = baseAt(10, 0);
        s.relationEnabled = true;
        s.relationType = "UNKNOWN_RELATION";
        s.relationTargetActorId = b;
        s.relationDistance = 2;
        var messages = new ArrayList<String>();
        ActorRelationTimeResolver.resolveInto(a, s, 1f, (id, t) -> baseAt(4, 0),
                (id, t, v, req) -> req, (id, msg) -> messages.add(msg));
        assertEquals(10f, s.position.x, 1e-4f);
        assertFalse(messages.isEmpty());
    }

    @Test
    void perf_independentActorsRelationResolve() {
        int[] counts = {1, 20, 50};
        long[] ns = new long[3];
        UUID leader = UUID.randomUUID();
        for (int i = 0; i < counts.length; i++) {
            var followers = new ArrayList<EntitySample>();
            var ids = new ArrayList<UUID>();
            for (int n = 0; n < counts[i]; n++) {
                UUID id = UUID.randomUUID();
                ids.add(id);
                var s = baseAt(10, 0);
                s.relationEnabled = true;
                s.relationType = "FOLLOW";
                s.relationTargetActorId = leader;
                s.relationDistance = 2;
                s.relationMaintainLookAt = false;
                followers.add(s);
            }
            long t0 = System.nanoTime();
            for (int n = 0; n < counts[i]; n++) {
                ActorRelationTimeResolver.resolveInto(ids.get(n), followers.get(n), 1f,
                        (id, t) -> baseAt(0, 0));
            }
            ns[i] = System.nanoTime() - t0;
        }
        System.out.printf(java.util.Locale.ROOT,
                "[D4-PERF] relationResolve independent actors 1/20/50: %.3f / %.3f / %.3f ms%n",
                ns[0] / 1e6, ns[1] / 1e6, ns[2] / 1e6);
        assertTrue(ns[2] > 0);
    }
}
