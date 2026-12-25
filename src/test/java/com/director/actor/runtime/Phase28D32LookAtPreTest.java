package com.director.actor.runtime;

import com.director.actor.Actor;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.entity.EntityClipSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** D.3.2-PRE — LookAt fade, camera determinism, bodyApplied, seek (BEHAVIOR / CONTRACT). */
class Phase28D32LookAtPreTest {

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
        spawn = new EntitySpawnClip("Spawn", 0f, 10f);
        payload.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn, 0));
    }

    @AfterEach
    void tearDown() {
        ActorRegistryManager.setRegistry(null);
    }

    @Test
    void pre01_fadeEnvelopeScalesStrengthAndPersists() {
        var look = EntityLookAtClip.authored("Look", 1f, 5f);
        look.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
        look.setWorldPoint(10, 2, 0);
        look.setStrength(1f);
        assertEquals(EntityLookAtClip.DEFAULT_NEW_FADE_IN, look.getFadeIn(), 1e-6f);
        spawn.addLookTarget(look);
        // Mid-clip full strength
        assertEquals(1f, look.effectiveStrengthAt(3f), 1e-3f);
        // Fade-in region
        float early = look.effectiveStrengthAt(1f + look.getFadeIn() * 0.5f);
        assertTrue(early > 0f && early < 1f, "mid fade-in must be partial");
        // At start edge
        assertEquals(0f, look.effectiveStrengthAt(1f), 1e-5f);
        // Legacy 0/0 instant
        var legacy = new EntityLookAtClip("Legacy", 1f, 5f);
        legacy.setStrength(0.8f);
        assertEquals(0f, legacy.getFadeIn(), 0f);
        assertEquals(0.8f, legacy.effectiveStrengthAt(1f), 1e-5f);
        assertEquals(0.8f, legacy.effectiveStrengthAt(3f), 1e-5f);
        // Sampler applies envelope
        var sample = new EntityClipSampler(payload).sample(1.05f);
        assertTrue(sample.lookAtEnabled);
        assertTrue(sample.lookAtStrength < 1f && sample.lookAtStrength > 0f);
        // Persistence round-trip
        var dto = TimelineModelPersistence.entityClipToDTO(spawn);
        var restored = (EntitySpawnClip) TimelineModelPersistence.entityClipFromDTO(dto);
        var r = restored.getLookTargets().get(0);
        assertEquals(look.getFadeIn(), r.getFadeIn(), 1e-5f);
        assertEquals(look.getFadeOut(), r.getFadeOut(), 1e-5f);
        // Missing fade fields on old DTO → 0
        dto.lookAtFadeIn = null;
        dto.lookAtFadeOut = null;
        // Direct clip DTO
        var lookDto = TimelineModelPersistence.entityClipToDTO(look);
        lookDto.lookAtFadeIn = null;
        lookDto.lookAtFadeOut = null;
        var loaded = (EntityLookAtClip) TimelineModelPersistence.entityClipFromDTO(lookDto);
        assertEquals(0f, loaded.getFadeIn(), 0f);
        assertEquals(0f, loaded.getFadeOut(), 0f);
    }

    @Test
    void pre02_cameraUsesInjectedPerformanceSampleNeverImplicit() {
        var formal = new Vec3d(3, 4, 5);
        assertEquals(formal, ActorLookAtTargetResolver.resolve("CAMERA", new Vector3f(99), null, null,
                () -> formal, id -> { fail(); return null; }));
        // Missing performance camera → null (no world-point / free-look fallback)
        assertNull(ActorLookAtTargetResolver.resolve("CAMERA", new Vector3f(1, 2, 3), null, null,
                () -> null, id -> { fail(); return null; }));
        // Unit-test resolveClient without services: still must not invent a target from world point
        assertNull(ActorLookAtTargetResolver.resolveClient("CAMERA", new Vector3f(9, 9, 9), null, null, 2f));
    }

    @Test
    void pre03_bodyAppliedRequiresMeaningfulYawDelta() {
        var settings = new ActorGazeSettings(false, 80, 60, 0.5f);
        // bodyShare>0 but strength 0 → not applied
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        var zero = ActorWorldPoseEvaluator.evaluate(pose, new Vector3f(0, 0, 0), new Vector3f(0, 0, 0),
                new Vector3f(1, 1, 1), true, true, new Vector3f(8, 1.5f, 1), 0f, settings);
        assertFalse(zero.bodyApplied());
        assertFalse(zero.gazeApplied());
        // Off to the side with strength → meaningful body assist retaining pitch/roll
        pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        pose.setLocalTransform(HumanoidRig.BODY,
                pose.localTransform(HumanoidRig.BODY).withRotation(new Quaternionf().rotateXYZ(0.3f, 0.1f, -0.2f)));
        var result = ActorWorldPoseEvaluator.evaluate(pose, new Vector3f(0, 0, 0), new Vector3f(0, 0, 0),
                new Vector3f(1, 1, 1), true, true, new Vector3f(8, 1.5f, 1), 1f, settings);
        assertTrue(result.bodyApplied());
        var eulers = result.pose().localTransform(HumanoidRig.BODY).rotation().getEulerAnglesXYZ(new Vector3f());
        assertTrue(java.lang.Math.abs(eulers.x) > 0.1f || java.lang.Math.abs(eulers.z) > 0.1f);
    }

    @Test
    void pre04_zeroStrengthFinalEqualsInputAndSeekOrder() {
        var base = new RigPose(ArticulatedPlayerRig.DEFINITION);
        base.setLocalTransform(HumanoidRig.HEAD,
                base.localTransform(HumanoidRig.HEAD).withRotation(new Quaternionf().rotateXYZ(0.15f, -0.2f, 0.05f)));
        var before = base.copy();
        var out = ActorWorldPoseEvaluator.evaluate(base, new Vector3f(), new Vector3f(), new Vector3f(1, 1, 1),
                true, true, new Vector3f(5, 2, 5), 0f, ActorGazeSettings.DEFAULT);
        assertFalse(out.gazeApplied());
        assertTrue(before.localTransform(HumanoidRig.HEAD).toMatrix()
                .equals(out.pose().localTransform(HumanoidRig.HEAD).toMatrix(), 1e-6f));
        // Fade envelope + out-of-order seek
        var look = new EntityLookAtClip("Look", 0, 8);
        look.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
        look.setWorldPoint(5, 2, 5);
        look.setStrength(1f);
        look.setFadeIn(1.5f);
        look.setFadeOut(1.5f);
        spawn.addLookTarget(look);
        // Asymmetric points in fade-in vs fade-out; mid plateau; re-seek mid for determinism
        float fadeIn = new EntityClipSampler(payload).sample(0.4f).lookAtStrength;
        float midA = new EntityClipSampler(payload).sample(4f).lookAtStrength;
        float fadeOut = new EntityClipSampler(payload).sample(7.5f).lookAtStrength;
        float midB = new EntityClipSampler(payload).sample(4f).lookAtStrength;
        assertEquals(midA, midB, 1e-6f);
        assertEquals(1f, midA, 1e-3f);
        assertTrue(fadeIn > 0f && fadeIn < 1f);
        assertTrue(fadeOut > 0f && fadeOut < 1f);
        assertNotEquals(fadeIn, fadeOut, 1e-3f);
    }
}
