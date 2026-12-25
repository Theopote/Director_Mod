package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.prop.*;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityActionEvent;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-D.3.2 — props lifecycle, grip diagnostics, event identity (BEHAVIOR / CONTRACT).
 */
class Phase28D32ActorPropsEventsTest {

    ActorRegistry registry;
    TimelineModel model;
    TimelineTrack track;
    ActorTrack payload;
    Actor actor;
    EntitySpawnClip spawn;

    @BeforeEach
    void setUp() {
        registry = new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        actor = new Actor("Player", ActorType.PLAYER);
        registry.registerActor(actor);
        model = new TimelineModel(new TimelineViewportState());
        track = new TimelineTrack("Actor", TrackType.ACTOR);
        payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        spawn = new EntitySpawnClip("Spawn", 0f, 12f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0));
    }

    @AfterEach
    void tearDown() {
        ActorRegistryManager.setRegistry(null);
    }

    private EntityActionClip attach(float t, String prop, String slot) {
        var c = new EntityActionClip("Attach", t, t + 0.1f);
        c.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        c.setParams(Map.of("slot", slot, "propId", prop));
        payload.addClip(c);
        track.addClip(new EntityTimelineClip(c, 0));
        return c;
    }

    private ActorPropTimelineSampler.Snapshot sample(float t) {
        return ActorPropTimelineSampler.sample(payload, t, at -> new Vec3d(at, 0, 0));
    }

    @Test
    void t01_t02_propAppearsWithSpawnAndClearsWhenMutedOrRemoved() {
        var c = attach(1f, "stone", "MAIN_HAND");
        assertFalse(sample(2f).held().isEmpty());
        assertTrue(sample(0.5f).held().isEmpty());
        c.setMuted(true);
        assertTrue(sample(2f).held().isEmpty());
        c.setMuted(false);
        payload.removeClip(c.getId());
        assertTrue(sample(2f).held().isEmpty());
    }

    @Test
    void t03_t04_multiSpawnAndMultiActorIsolation() {
        var spawnB = new EntitySpawnClip("SpawnB", 20f, 30f);
        payload.addClip(spawnB);
        track.addClip(new EntityTimelineClip(spawnB, 0));
        attach(2f, "stone", "MAIN_HAND");
        // Other actor track
        var other = new Actor("Other", ActorType.PLAYER);
        registry.registerActor(other);
        var track2 = new TimelineTrack("Actor2", TrackType.ACTOR);
        var payload2 = new ActorTrack();
        payload2.setActorRef(new ActorRef(other.getActorId()));
        track2.setActorTrackPayload(payload2);
        model.addTrack(track2);
        var spawn2 = new EntitySpawnClip("S2", 0f, 10f);
        payload2.addClip(spawn2);
        track2.addClip(new EntityTimelineClip(spawn2, 0));
        var c2 = new EntityActionClip("A2", 1f, 1.1f);
        c2.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
        c2.setParams(Map.of("slot", "OFF_HAND", "propId", "dirt"));
        payload2.addClip(c2);
        track2.addClip(new EntityTimelineClip(c2, 0));
        assertEquals("stone", sample(3f).held().get(ActorPropSlot.MAIN_HAND).propId());
        var otherSnap = ActorPropTimelineSampler.sample(payload2, 3f, at -> new Vec3d(0, 0, 0));
        assertEquals("dirt", otherSnap.held().get(ActorPropSlot.OFF_HAND).propId());
        assertFalse(otherSnap.held().containsKey(ActorPropSlot.MAIN_HAND));
    }

    @Test
    void t05_runtimeDisposeClearsHeldAndFlights() {
        attach(1f, "stone", "MAIN_HAND");
        var runtime = new ActorPropRuntime();
        runtime.sync(sample(2f));
        assertTrue(runtime.hasProp(ActorPropSlot.MAIN_HAND));
        runtime.dispose();
        assertTrue(runtime.getAllProps().isEmpty());
    }

    @Test
    void t10_t13_t14_gripUnsupportedZeroWeightAndPartialReasons() {
        var customRig = new RigDefinition("test:box", "Box",
                List.of(new BoneDefinition("root", "Root", -1, BoneTransform.identity(), BoneCapabilities.full())));
        var pose = new RigPose(customRig);
        var grip = new ActorGripSettings(true, 1f, 0.2f, 0, 0, -0.2f, 0, 0, 0, 1, 0);
        var att = new ActorPropTimelineSampler.Attachment("stone", 0, 0, 0, 0, 0, 0, 1f, null, grip);
        var unsupported = ActorHandGripConstraint.applyWithStatus(pose, new Vector3f(), new Vector3f(),
                new Vector3f(1, 1, 1), false, att);
        assertFalse(unsupported.applied());
        assertEquals("unsupported_rig", unsupported.reason());

        var human = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var zeroGrip = new ActorGripSettings(true, 0f, 0.2f, 0, 0, -0.2f, 0, 0, 0, 1, 0);
        var zeroAtt = new ActorPropTimelineSampler.Attachment("stone", 0, 0, 0, 0, 0, 0, 1f, null, zeroGrip);
        var zero = ActorHandGripConstraint.applyWithStatus(human, new Vector3f(), new Vector3f(),
                new Vector3f(1, 1, 1), true, zeroAtt);
        assertFalse(zero.applied());
        assertEquals("disabled", zero.reason());
        var before = human.copy();
        assertTrue(before.localTransform(0).toMatrix()
                .equals(zero.pose().localTransform(0).toMatrix(), 1e-6f));
    }

    @Test
    void t18_t19_propParamsPersistThroughDto() {
        var c = attach(1f, "stone", "MAIN_HAND");
        c.setParam("offsetX", 0.5f);
        c.setParam("propScale", 1.2f);
        c.setParam("gripEnabled", true);
        c.setParam("gripWeight", 0.8f);
        var dto = TimelineModelPersistence.entityClipToDTO(c);
        var restored = (EntityActionClip) TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(EntityActionClip.ActionType.ATTACH_PROP, restored.getActionType());
        assertEquals("stone", restored.getParams().get("propId"));
        assertEquals(0.5, ((Number) restored.getParams().get("offsetX")).doubleValue(), 1e-5);
        assertEquals(1.2, ((Number) restored.getParams().get("propScale")).doubleValue(), 1e-5);
    }

    @Test
    void t20_t21_t22_eventIdsStableAndSeekDoesNotDuplicateCollect() {
        var sound = new EntityActionClip("Snd", 2f, 2.1f);
        sound.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        sound.setParams(Map.of("soundId", "minecraft:block.stone.place"));
        payload.addClip(sound);
        track.addClip(new EntityTimelineClip(sound, 0));
        var a = ActorEventSources.collect(payload, 0f, 5f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        var b = ActorEventSources.collect(payload, 0f, 5f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        assertEquals(1, a.size());
        assertEquals(a.get(0).id(), b.get(0).id());
        assertEquals(a.get(0).time(), b.get(0).time(), 1e-6f);
        // Seek window that starts after the event → empty (no re-fire from collect alone)
        assertTrue(ActorEventSources.collect(payload, 2.5f, 5f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).isEmpty());
        // Crossing again from before → same single occurrence
        var again = ActorEventSources.collect(payload, 0f, 3f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        assertEquals(1, again.size());
        assertEquals(a.get(0).id(), again.get(0).id());
    }

    @Test
    void t06_t07_handAttachmentFollowsActorWorldTransform() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var identity = new org.joml.Matrix4f();
        var rotated = new org.joml.Matrix4f().translate(2f, 1f, 0f).rotateY((float) Math.toRadians(90));
        var handA = ActorPropSocketResolver.resolve(pose, identity, ActorPropSlot.MAIN_HAND,
                new Vector3f(0.1f, 0, 0), new Vector3f()).orElseThrow().getTranslation(new Vector3f());
        var handB = ActorPropSocketResolver.resolve(pose, rotated, ActorPropSlot.MAIN_HAND,
                new Vector3f(0.1f, 0, 0), new Vector3f()).orElseThrow().getTranslation(new Vector3f());
        assertTrue(handA.distanceSquared(handB) > 0.01f, "actor world transform must move hand socket");
        var scaled = new org.joml.Matrix4f().scale(2f);
        var handScaled = ActorPropSocketResolver.resolve(pose, scaled, ActorPropSlot.MAIN_HAND,
                new Vector3f(), new Vector3f()).orElseThrow().getTranslation(new Vector3f());
        var handBase = ActorPropSocketResolver.resolve(pose, identity, ActorPropSlot.MAIN_HAND,
                new Vector3f(), new Vector3f()).orElseThrow().getTranslation(new Vector3f());
        assertTrue(handScaled.distanceSquared(handBase) > 0.01f, "actor scale must move hand socket");
    }

    @Test
    void t08_t09_missingBoneAndNonFiniteOffsetSafe() {
        var robot = new RigPose(BuiltInCustomRigs.SIMPLE_ROBOT);
        assertTrue(ActorPropSocketResolver.resolve(robot, new org.joml.Matrix4f(), ActorPropSlot.MAIN_HAND,
                new Vector3f(), new Vector3f()).isEmpty());
        var human = new RigPose(ArticulatedPlayerRig.DEFINITION);
        assertTrue(ActorPropSocketResolver.resolve(human, new org.joml.Matrix4f(), ActorPropSlot.MAIN_HAND,
                new Vector3f(Float.NaN, 0, 0), new Vector3f()).isEmpty());
        assertTrue(ActorPropSocketResolver.resolve(human, new org.joml.Matrix4f(), ActorPropSlot.MAIN_HAND,
                new Vector3f(), new Vector3f(Float.POSITIVE_INFINITY, 0, 0)).isEmpty());
    }

    @Test
    void t11_t12_bothHandsGripCanChangeArmsOrReportSatisfied() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var grip = new ActorGripSettings(true, 1f, 0.2f, 0, 0, -0.2f, 0, 0, 0, 1, 0);
        var att = new ActorPropTimelineSampler.Attachment("stone", 0, 0.4f, 0.5f, 0, 0, 0, 1f, null, grip);
        var beforeR = pose.localTransform(
                ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.RIGHT_ARM)).rotation();
        var beforeL = pose.localTransform(
                ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.LEFT_ARM)).rotation();
        var result = ActorHandGripConstraint.applyWithStatus(pose, new Vector3f(), new Vector3f(),
                new Vector3f(1, 1, 1), true, att);
        assertTrue(result.applied() || "solve_no_improve".equals(result.reason())
                || "invalid_target".equals(result.reason()),
                "grip must return a concrete reason: " + result.reason());
        if ("applied".equals(result.reason()) || result.reason().startsWith("partial")) {
            float dotR = Math.abs(beforeR.dot(result.pose().localTransform(
                    ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.RIGHT_ARM)).rotation()));
            float dotL = Math.abs(beforeL.dot(result.pose().localTransform(
                    ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.LEFT_ARM)).rotation()));
            assertTrue(dotR < 0.9999f || dotL < 0.9999f, "applied grip must change at least one arm");
        }
        if ("already_satisfied".equals(result.reason())) {
            assertTrue(result.applied());
            assertEquals(1f, result.weight(), 1e-5f);
        }
    }

    @Test
    void t23_reverseSeekThenReplayCollectsOncePerCrossing() {
        var sound = new EntityActionClip("Snd", 3f, 3.1f);
        sound.setActionType(EntityActionClip.ActionType.PLAY_SOUND);
        sound.setParams(Map.of("soundId", "minecraft:block.stone.place"));
        payload.addClip(sound);
        track.addClip(new EntityTimelineClip(sound, 0));
        assertEquals(1, ActorEventSources.collect(payload, 0f, 4f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).size());
        assertTrue(ActorEventSources.collect(payload, 3.5f, 5f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true).isEmpty());
        var again = ActorEventSources.collect(payload, 0f, 4f,
                t -> t == EntityActionClip.ActionType.PLAY_SOUND, true);
        assertEquals(1, again.size());
        assertEquals(sound.getId().toString(), again.get(0).id());
    }

    @Test
    void t24_simultaneousAttachThenDetachEndsEmpty() {
        attach(1f, "stone", "MAIN_HAND");
        var detach = new EntityActionClip("Detach", 1f, 1.1f);
        detach.setActionType(EntityActionClip.ActionType.DETACH_PROP);
        detach.setParams(Map.of("slot", "MAIN_HAND"));
        payload.addClip(detach);
        track.addClip(new EntityTimelineClip(detach, 0));
        // Production sort: ATTACH(0) then DETACH(2) at equal time → empty after both.
        assertTrue(sample(1.05f).held().isEmpty());
        assertEquals(sample(1.05f), sample(1.05f));
    }

    @Test
    void t25_propReplayRewindClearsHeldDeterministically() {
        attach(1f, "stone", "MAIN_HAND");
        assertFalse(sample(2f).held().isEmpty());
        assertTrue(sample(0.5f).held().isEmpty());
        assertFalse(sample(2f).held().isEmpty());
    }

    @Test
    void t26_gripDiagnosisDoesNotMutatePose() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var before = pose.localTransform(ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.RIGHT_ARM)).toMatrix();
        var grip = new ActorGripSettings(false, 1f, 0.2f, 0, 0, -0.2f, 0, 0, 0, 1, 0);
        var att = new ActorPropTimelineSampler.Attachment("stone", 0, 0, 0, 0, 0, 0, 1f, null, grip);
        var result = ActorHandGripConstraint.applyWithStatus(pose, new Vector3f(), new Vector3f(),
                new Vector3f(1, 1, 1), true, att);
        assertFalse(result.applied());
        ActorRuntimeController.gripFeedbackMessage(result);
        assertTrue(before.equals(pose.localTransform(
                ArticulatedPlayerRig.DEFINITION.requireBoneIndex(HumanoidRig.RIGHT_ARM)).toMatrix(), 1e-6f));
    }

    @Test
    void perf_propSampleHeldBatch() {
        attach(0.5f, "stone", "MAIN_HAND");
        sample(1f);
        long[] ns = new long[3];
        int[] counts = {1, 20, 50};
        for (int i = 0; i < counts.length; i++) {
            long t0 = System.nanoTime();
            for (int n = 0; n < counts[i]; n++) sample(1f + n * 0.01f);
            ns[i] = System.nanoTime() - t0;
        }
        System.out.printf(java.util.Locale.ROOT,
                "[D32-PERF] propSample 1/20/50: %.3f / %.3f / %.3f ms%n",
                ns[0] / 1e6, ns[1] / 1e6, ns[2] / 1e6);
        assertTrue(ns[2] > 0);
    }
}
