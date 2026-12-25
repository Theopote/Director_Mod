package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.animation.ActorPresetCapability;
import com.director.actor.animation.ActorPresetCategory;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.entity.EntitySample;
import com.director.ui.actor.path.ActorRouteMotionParams;
import com.director.ui.actor.pose.ActorAnimationCatalog;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.8-D.3.1 — LookAt targets, coordination, determinism (BEHAVIOR / CONTRACT).
 */
class Phase28D31ActorLookAtTest {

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
        model.setCurrentTime(5f);
        track = new TimelineTrack("Actor", TrackType.ACTOR);
        payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload);
        model.addTrack(track);
        spawn = new EntitySpawnClip("Spawn", 0f, 20f);
        spawn.setPosition(0, 0, 0);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0));
    }

    @AfterEach
    void tearDown() {
        ActorRegistryManager.setRegistry(null);
    }

    private EntitySample sampleAt(float t) {
        return new EntityClipSampler(payload).sample(t);
    }

    private static EntityLookAtClip worldLook(float start, float end, float x, float y, float z, float strength) {
        var look = new EntityLookAtClip("Look", start, end);
        look.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
        look.setWorldPoint(x, y, z);
        look.setStrength(strength);
        return look;
    }

    private ActorWorldPoseEvaluator.Result gazeAt(RigPose input, Vector3f eyeOrigin, Vector3f target,
                                                    float strength, ActorGazeSettings settings) {
        return ActorWorldPoseEvaluator.evaluate(input, eyeOrigin, new Vector3f(0, 0, 0),
                new Vector3f(1, 1, 1), true, true, target, strength, settings);
    }

    @Test
    void t01_worldPointChangesHeadOrientation() {
        var base = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var before = base.localTransform(HumanoidRig.HEAD).rotation();
        var result = gazeAt(base, new Vector3f(0, 0, 0), new Vector3f(10, 1.6f, 0), 1f, ActorGazeSettings.DEFAULT);
        assertTrue(result.gazeApplied());
        assertFalse(before.equals(result.pose().localTransform(HumanoidRig.HEAD).rotation(), 1e-4f));
    }

    @Test
    void t02_movingActorTargetUsesStableId() {
        var targetId = UUID.randomUUID();
        var source = actor.getActorId();
        AtomicInteger calls = new AtomicInteger();
        for (int t = 0; t < 4; t++) {
            int frame = t;
            var pos = new Vec3d(frame, 1.6, 2);
            var resolved = ActorLookAtTargetResolver.resolve("ENTITY_UUID", new Vector3f(99), targetId, source,
                    () -> { fail("camera"); return null; },
                    id -> { assertEquals(targetId, id); calls.incrementAndGet(); return pos; });
            assertEquals(pos, resolved);
        }
        assertEquals(4, calls.get());
    }

    @Test
    void t03_t04_missingMutedDeletedTargetsSafeFallback() {
        var look = worldLook(0, 10, 5, 2, 5, 1f);
        look.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
        look.setTargetEntityUuid(UUID.randomUUID());
        payload.addClip(look);
        track.addClip(new EntityTimelineClip(look, 0));
        var sample = sampleAt(5f);
        assertTrue(sample.lookAtEnabled);
        assertNull(ActorLookAtTargetResolver.resolve(sample.lookAtMode, sample.lookAtPoint,
                sample.lookAtEntityUuid, actor.getActorId(), () -> null, id -> null));
        // Self target
        assertNull(ActorLookAtTargetResolver.resolve("ENTITY_UUID", new Vector3f(), actor.getActorId(),
                actor.getActorId(), () -> null, id -> new Vec3d(1, 1, 1)));
        // Deleted actor id still keeps authored reference on clip
        assertEquals(look.getTargetEntityUuid(), sample.lookAtEntityUuid);
    }

    @Test
    void t06_t07_mutualLookAtUsesPreGazeEyesNoRecursion() {
        var a = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var b = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var worldA = ActorWorldPoseEvaluator.resolve(a, new Vector3f(0, 0, 0), 0f, new Vector3f(1, 1, 1), true);
        var worldB = ActorWorldPoseEvaluator.resolve(b, new Vector3f(4, 0, 0), 0f, new Vector3f(1, 1, 1), true);
        var eyeA = ActorWorldPoseEvaluator.eyePosition(a, worldA, true);
        var eyeB = ActorWorldPoseEvaluator.eyePosition(b, worldB, true);
        assertNotNull(eyeA);
        assertNotNull(eyeB);
        // Mutual: each aims at the other's pre-gaze eye — no second evaluate needed.
        var aLooks = gazeAt(a, new Vector3f(0, 0, 0), eyeB, 1f, ActorGazeSettings.DEFAULT);
        var bLooks = gazeAt(b, new Vector3f(4, 0, 0), eyeA, 1f, ActorGazeSettings.DEFAULT);
        assertTrue(aLooks.gazeApplied());
        assertTrue(bLooks.gazeApplied());
        // Re-read eyes from originals still match (inputs untouched).
        assertEquals(eyeA.x, ActorWorldPoseEvaluator.eyePosition(a, worldA, true).x, 1e-5f);
    }

    @Test
    void t08_t09_routePlusLookAtKeepsWorldPositionAndLegs() {
        var route = new ActorRouteClip("Path", 1f, 15f);
        route.setWaypoints(List.of(new Vector3f(0, 0, 0), new Vector3f(20, 0, 0)));
        assertTrue(ActorRouteMotionParams.setOnceSourceDuration(route, 14f));
        payload.addClip(route);
        track.addClip(new EntityTimelineClip(route, 0));
        var look = worldLook(0, 20, 0, 2, 10, 1f);
        spawn.addLookTarget(look);
        var sample = sampleAt(8f);
        assertTrue(sample.lookAtEnabled);
        assertTrue(sample.speed > 0.05f);
        float x = sample.position.x;
        // Pose evaluate without gaze vs with gaze — legs from gait path unchanged by head constraint.
        var rig = ArticulatedPlayerRig.DEFINITION;
        var profile = actor.getRigProfile();
        var base = ActorRouteGait.settle(ActorRouteGait.sample(sample, profile, new ActorRuntime()).pose, sample, profile);
        var noGaze = ActorPoseEvaluator.evaluate(ActorType.PLAYER, profile, rig, base, sample, null, null, null,
                actor.getLimbBendMode());
        var withGaze = ActorWorldPoseEvaluator.evaluate(noGaze.pose(),
                new Vector3f(sample.position), sample.rotation, new Vector3f(sample.scale),
                true, true, new Vector3f(0, 2, 10), 1f, ActorGazeSettings.DEFAULT);
        assertTrue(withGaze.gazeApplied());
        int left = rig.requireBoneIndex(HumanoidRig.LEFT_LEG);
        int right = rig.requireBoneIndex(HumanoidRig.RIGHT_LEG);
        assertTrue(noGaze.pose().localTransform(left).rotation()
                .equals(withGaze.pose().localTransform(left).rotation(), 1e-5f));
        assertTrue(noGaze.pose().localTransform(right).rotation()
                .equals(withGaze.pose().localTransform(right).rotation(), 1e-5f));
        assertEquals(x, sample.position.x, 1e-5f);
    }

    @Test
    void t10_wavePlusLookAtKeepsArm() {
        spawn.setPreset(new ActorPresetBinding("wave", true, 1f,
                new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE, 1f, RigPose.ALL_CHANNELS, false,
                        Set.of(HumanoidRig.BODY, HumanoidRig.RIGHT_ARM))));
        var look = worldLook(0, 20, 8, 2, 0, 1f);
        spawn.addLookTarget(look);
        var sample = sampleAt(5f);
        var rig = ArticulatedPlayerRig.DEFINITION;
        var profile = actor.getRigProfile();
        var base = ActorRouteGait.settle(ActorRouteGait.sample(sample, profile, new ActorRuntime()).pose, sample, profile);
        ActorPoseEvaluator.Layer preset = null;
        if (sample.presetAnimation != null || sample.animationId != null) {
            var layer = sample.presetAnimation != null ? sample.presetAnimation
                    : com.director.timeline.playback.entity.ActorAnimationLayerSample.from(sample);
            var resolved = ActorPresetClock.resolve(layer, sample, profile);
            if (resolved != null) {
                var pose = resolved.sample(rig);
                if (pose != null) preset = new ActorPoseEvaluator.Layer(pose, resolved.settings(), resolved.envelope());
            }
        }
        var composed = ActorPoseEvaluator.evaluate(ActorType.PLAYER, profile, rig, base, sample, preset, null, null,
                actor.getLimbBendMode());
        int arm = rig.requireBoneIndex(HumanoidRig.RIGHT_ARM);
        var armBefore = composed.pose().localTransform(arm).rotation();
        var gazed = ActorWorldPoseEvaluator.evaluate(composed.pose(), new Vector3f(), sample.rotation,
                new Vector3f(1, 1, 1), true, true, new Vector3f(8, 2, 0), 1f, ActorGazeSettings.DEFAULT);
        assertTrue(gazed.gazeApplied());
        assertTrue(armBefore.equals(gazed.pose().localTransform(arm).rotation(), 1e-5f),
                "LookAt must not overwrite Wave arm");
    }

    @Test
    void t12_bodyAssistPreservesPitchRoll() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var authored = new Quaternionf().rotateXYZ(0.35f, 0.2f, -0.28f);
        pose.setLocalTransform(HumanoidRig.BODY, pose.localTransform(HumanoidRig.BODY).withRotation(authored));
        var settings = new ActorGazeSettings(false, 80, 60, 0.5f);
        var result = gazeAt(pose, new Vector3f(0, 0, 0), new Vector3f(10, 1.5f, 2), 1f, settings);
        assertTrue(result.bodyApplied());
        var after = result.pose().localTransform(HumanoidRig.BODY).rotation().getEulerAnglesXYZ(new Vector3f());
        // Pure-Y slerp bug would collapse pitch/roll toward 0; delta-yaw must keep a clear pitch/roll signal.
        assertTrue(java.lang.Math.abs(after.x) > 0.15f || java.lang.Math.abs(after.z) > 0.15f,
                "body pitch/roll must survive yaw assist");
    }

    @Test
    void t13_zeroStrengthPreservesPose() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        pose.setLocalTransform(HumanoidRig.HEAD,
                pose.localTransform(HumanoidRig.HEAD).withRotation(new Quaternionf().rotateXYZ(0.2f, -0.3f, 0.1f)));
        var before = pose.localTransform(HumanoidRig.HEAD).toMatrix();
        var result = gazeAt(pose, new Vector3f(), new Vector3f(5, 2, 5), 0f, ActorGazeSettings.DEFAULT);
        assertFalse(result.gazeApplied());
        assertTrue(before.equals(pose.localTransform(HumanoidRig.HEAD).toMatrix(), 1e-6f));
    }

    @Test
    void t15_t16_angleWrapAndCoincidentStable() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        // Behind actor (±180) — must apply without NaN
        var behind = gazeAt(pose.copy(), new Vector3f(0, 0, 0), new Vector3f(0, 1.6f, 10), 1f,
                ActorGazeSettings.DEFAULT);
        assertTrue(behind.gazeApplied());
        assertTrue(behind.pose().localTransform(HumanoidRig.HEAD).rotation().isFinite());
        // Vertical above
        var up = gazeAt(pose.copy(), new Vector3f(0, 0, 0), new Vector3f(0, 20, 0.5f), 1f, ActorGazeSettings.DEFAULT);
        assertTrue(up.gazeApplied());
        assertTrue(up.pose().localTransform(HumanoidRig.HEAD).rotation().isFinite());
        // Coincident with eye → no NaN; may refuse apply when direction length ~0
        var coincident = gazeAt(pose.copy(), new Vector3f(0, 0, 0), new Vector3f(0, 1.62f, 0), 1f, ActorGazeSettings.DEFAULT);
        assertTrue(coincident.pose().localTransform(HumanoidRig.HEAD).rotation().isFinite());
        assertFalse(Float.isNaN(coincident.pose().localTransform(HumanoidRig.HEAD).rotation().x));
    }

    @Test
    void t18_t19_seekDeterministic() {
        var look = worldLook(0, 20, 6, 2, 3, 1f);
        spawn.addLookTarget(look);
        var a = sampleAt(7f);
        var b = sampleAt(7f);
        assertEquals(a.lookAtMode, b.lookAtMode);
        assertEquals(a.lookAtStrength, b.lookAtStrength, 1e-6f);
        assertEquals(a.lookAtPoint.x, b.lookAtPoint.x, 1e-6f);
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var r1 = gazeAt(pose, new Vector3f(a.position), new Vector3f(6, 2, 3), 1f, a.gazeSettings);
        var r2 = gazeAt(pose, new Vector3f(a.position), new Vector3f(6, 2, 3), 1f, a.gazeSettings);
        assertTrue(r1.pose().localTransform(HumanoidRig.HEAD).rotation()
                .equals(r2.pose().localTransform(HumanoidRig.HEAD).rotation(), 1e-6f));
    }

    @Test
    void t20_persistenceRoundTripLookAt() {
        var look = worldLook(2, 8, 1, 2, 3, 0.75f);
        look.setGazeSettings(new ActorGazeSettings(true, 55, 40, 0.4f));
        look.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
        look.setTargetEntityUuid(actor.getActorId());
        spawn.addLookTarget(look);
        var dto = TimelineModelPersistence.entityClipToDTO(spawn);
        var restored = (EntitySpawnClip) TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(1, restored.getLookTargets().size());
        var r = restored.getLookTargets().get(0);
        assertEquals(EntityLookAtClip.TargetMode.ENTITY_UUID, r.getMode());
        assertEquals(actor.getActorId(), r.getTargetEntityUuid());
        assertEquals(0.75f, r.getStrength(), 1e-5f);
        assertEquals(55f, r.getGazeSettings().maxYaw(), 1e-4f);
        assertEquals(0.4f, r.getGazeSettings().bodyShare(), 1e-4f);
    }

    @Test
    void t22_diagnosisDoesNotMutatePose() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var result = gazeAt(pose, new Vector3f(), new Vector3f(4, 2, 1), 1f, ActorGazeSettings.DEFAULT);
        var head = result.pose().localTransform(HumanoidRig.HEAD).rotation();
        var feedback = new ActorPoseFeedback(5, 1, java.util.Map.of(), List.of(), "x", false, 0f, null);
        feedback = feedback.withGaze(result.gazeApplied() ? "注视已生效" : "x", result.gazeApplied(), 1f);
        ActorControlAttribution.tipsForBone(feedback, HumanoidRig.HEAD);
        assertTrue(head.equals(result.pose().localTransform(HumanoidRig.HEAD).rotation(), 1e-7f));
    }

    @Test
    void perf_gazeEvaluateBatch() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var target = new Vector3f(5, 2, 3);
        var settings = new ActorGazeSettings(false, 80, 60, 0.35f);
        gazeAt(pose, new Vector3f(), target, 1f, settings); // warmup
        int[] counts = {1, 20, 50};
        long[] ns = new long[3];
        for (int i = 0; i < counts.length; i++) {
            long t0 = System.nanoTime();
            for (int n = 0; n < counts[i]; n++) gazeAt(pose, new Vector3f(), target, 1f, settings);
            ns[i] = System.nanoTime() - t0;
        }
        System.out.printf(java.util.Locale.ROOT,
                "[D31-PERF] gazeEvaluate 1/20/50: %.3f / %.3f / %.3f ms%n",
                ns[0] / 1e6, ns[1] / 1e6, ns[2] / 1e6);
        // Mutual: two evaluates using precomputed eyes — O(1) per actor, not O(N²) search.
        long m0 = System.nanoTime();
        for (int i = 0; i < 50; i++) {
            var eye = ActorWorldPoseEvaluator.eyePosition(pose,
                    ActorWorldPoseEvaluator.resolve(pose, new Vector3f(i, 0, 0), 0f, new Vector3f(1, 1, 1), true), true);
            gazeAt(pose, new Vector3f(i, 0, 0), eye == null ? target : eye, 1f, settings);
        }
        System.out.printf(java.util.Locale.ROOT, "[D31-PERF] mutual-style 50 gazes: %.3f ms%n",
                (System.nanoTime() - m0) / 1e6);
        assertTrue(ns[2] > 0);
    }

    @Test
    void pre02_capabilityMatchesProductionTopology() {
        var inventory = ActorPresetCapability.inventory();
        var graze = inventory.stream().filter(c -> "graze".equals(c.id())).findFirst().orElseThrow();
        assertEquals(QuadrupedRig.DEFINITION.id(), graze.skeletonTopology());
        assertTrue(graze.actorTypes().contains(ActorType.COW));
        var wave = inventory.stream().filter(c -> "wave".equals(c.id())).findFirst().orElseThrow();
        assertEquals(ActorPresetCapability.DefaultBodyPart.UPPER, wave.defaultBodyPart());
        assertEquals(HumanoidRig.DEFINITION.id(), wave.skeletonTopology());
        var attack = inventory.stream().filter(c -> "attack".equals(c.id())).findFirst().orElseThrow();
        assertEquals(ActorPresetCapability.DefaultBodyPart.CUSTOM, attack.defaultBodyPart());
        // Spawn picker: POSE category empty when only static poses exist
        var catalog = ActorAnimationCatalog.entries(
                com.director.actor.animation.asset.AnimationAssetLibrary.getInstance(),
                com.director.actor.animation.AnimationLibrary.getInstance().getAllAnimations(), actor);
        var poseCat = ActorAnimationCatalog.filter(catalog, "", null, null, ActorPresetCategory.POSE, true, null)
                .stream().filter(e -> !e.isPose()).toList();
        assertTrue(poseCat.isEmpty(), "spawn-compatible POSE actions should be empty");
    }
}
