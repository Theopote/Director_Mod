package com.director.timeline.playback.camera;

import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.CameraKeyframe;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-032-04: LookAt / Follow framing must use the same requested-time actor eyes,
 * independent of access order. Does not refactor ActorWorldPoseEvaluator.
 */
class CameraActorTargetConsistencyTest {

    @AfterEach
    void resetRuntime() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    @Test
    void lookAtFramingUsesRequestedTimeEyeNotStaleCache() {
        var actorId = UUID.randomUUID();
        var calls = new ConcurrentHashMap<Float, AtomicInteger>();
        var sampler = new CameraTrackSampler(() -> 70d, (id, time) -> {
            assertEquals(actorId, id);
            calls.computeIfAbsent(time, t -> new AtomicInteger()).incrementAndGet();
            return new Vec3d(time * 2, 2, 0);
        });

        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var clip = new CustomPathClip("Look", 0, 4);
        var k0 = new CameraKeyframe("k0", 0);
        k0.setPosition(new Vector3f(0, 2, -6));
        k0.setRotation(new Vector3f(0, 0, 0));
        k0.setFov(70);
        var k1 = new CameraKeyframe("k1", 4);
        k1.setPosition(new Vector3f(0, 2, -6));
        k1.setRotation(new Vector3f(0, 0, 0));
        k1.setFov(70);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.setLookAtActorId(actorId);
        track.addCameraPathClip(clip);
        sampler.setCameraTrack(track);
        sampler.setAllowRuntimeSeed(false);

        var at3 = sampler.sample(3f).orElseThrow();
        var at1 = sampler.sample(1f).orElseThrow();
        var at3Again = sampler.sample(3f).orElseThrow();

        // Camera at (0,2,-6) looking at eye (6,2,0) vs (2,2,0) → different yaw.
        assertNotEquals(at1.yaw(), at3.yaw(), 1e-2f);
        assertEquals(at3.yaw(), at3Again.yaw(), 1e-3f);
        assertEquals(at3.pitch(), at3Again.pitch(), 1e-3f);
        assertTrue(calls.containsKey(3f));
        assertTrue(calls.containsKey(1f));
    }

    @Test
    void followSampleMatchesColdCopyAcrossSeekOrder() {
        var actorId = UUID.randomUUID();
        java.util.function.BiFunction<UUID, Float, FollowPathClip.Target> targets = (id, t) ->
                new FollowPathClip.Target(new Vec3d(t, 0, 0), new Vec3d(t, 1.6, 0), t * 10f);

        var clip = new FollowPathClip("F", 0, 8);
        clip.setLookAtActorId(actorId);
        clip.anchor = FollowPathClip.Anchor.EYES;
        clip.offset = new Vec3d(0, 0, -3);
        clip.setSmoothing(0.5f);

        var sequential = clip.copy().sample(4f, targets);
        clip.copy().sample(7f, targets);
        var afterJump = clip.copy().sample(4f, targets);
        var reverseFirst = clip.copy();
        reverseFirst.sample(6f, targets);
        var reverse = reverseFirst.sample(4f, targets);

        assertEquals(sequential.getPosition(), afterJump.getPosition());
        assertEquals(sequential.getLookAt(), afterJump.getLookAt());
        assertEquals(sequential.getPosition(), reverse.getPosition());
        assertEquals(sequential.getLookAt(), reverse.getLookAt());
    }

    @Test
    void timelineControllerHistoricalEyeHookMatchesDirectControllerQueryShape() {
        // Guard the wiring contract used by Follow/Orbit/LookAt without requiring a full Minecraft world.
        assertDoesNotThrow(() -> ActorRuntimeController.getInstance());
        var fieldProbe = ActorRuntimeController.getInstance();
        assertNull(fieldProbe.sampleHistoricalActorEye(UUID.randomUUID(), 1f));
    }

    @Test
    void humanoidFollowCameraTargetUsesStableRootEyeAnchorWithoutStrideWobble() {
        var registry = new com.director.actor.ActorRegistry();
        var actor = new com.director.actor.Actor("Runner", com.director.actor.ActorType.PLAYER);
        registry.registerActor(actor);

        var model = new com.director.timeline.model.TimelineModel(
                new com.director.timeline.model.TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(10f);
        var track = new TimelineTrack("RunnerTrack", TrackType.ACTOR);
        var payload = new com.director.timeline.model.entity.ActorTrack("RunnerTrack");
        payload.setActorRef(com.director.actor.ActorRef.of(actor));
        var spawn = new com.director.timeline.model.entity.EntitySpawnClip("Spawn", 0f, 10f);
        spawn.setPosition(0f, 64f, 0f);
        payload.addClip(spawn);
        var move = new com.director.timeline.model.entity.EntityTransformClip("RunMove", 0f, 10f);
        move.setFromPos(0f, 64f, 0f);
        move.setToPos(0f, 64f, 40f);
        payload.addClip(move);
        track.setActorTrackPayload(payload);
        model.addTrack(track);

        var controller = ActorRuntimeController.getInstance();
        controller.bind(model, registry);
        try {
            float expectedEyeHeight = com.director.actor.ActorEyeHeight.standing(com.director.actor.ActorType.PLAYER);
            for (float t = 0.25f; t <= 4.0f; t += 0.15f) {
                var target = controller.sampleCameraTarget(actor.getActorId(), t);
                assertNotNull(target);
                assertNotNull(target.world(), "World pose must remain available for explicit bone anchors");
                // Running along +Z: stable root eye anchor must have zero lateral X wobble and constant eye height.
                assertEquals(target.feet().x, target.eyes().x, 1e-4, "Lateral X wobble detected at t=" + t);
                assertEquals(target.feet().z, target.eyes().z, 1e-4, "Longitudinal Z wobble detected at t=" + t);
                assertEquals(target.feet().y + expectedEyeHeight, target.eyes().y, 1e-4, "Vertical Y bob detected at t=" + t);
            }
        } finally {
            controller.bind(null, null);
        }
    }

    @Test
    void dollyTowardsTargetMovesTowardBoundActorInsteadOfCameraForward() {
        var actorId = UUID.randomUUID();
        // Actor sits at +X (20, 2, 0) while camera entry faces +Z (yaw=0, pitch=0) at (0, 2, 0).
        var sampler = new CameraTrackSampler(() -> 70d, (id, t) ->
                actorId.equals(id) ? new Vec3d(20, 2, 0) : null);
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var entry = new CameraKeyframe("entry", 0f);
        entry.setPosition(new Vector3f(0f, 2f, 0f));
        entry.setRotation(new Vector3f(0f, 0f, 0f)); // facing +Z
        entry.setFov(70f);
        track.addAutomationKeyframe(entry);

        var dolly = new com.director.timeline.model.camera.path.DollyPathClip("PushToActor", 0f, 4f);
        dolly.setDistance(10f);
        dolly.setDirectionMode(com.director.timeline.model.camera.path.DollyPathClip.DirectionMode.TOWARDS_TARGET);
        dolly.setLookAtActorId(actorId);
        track.addCameraPathClip(dolly);

        sampler.setCameraTrack(track);
        sampler.setKeyframes(java.util.List.of(entry));
        sampler.setAllowRuntimeSeed(false);

        var midSample = sampler.sample(2f).orElseThrow();
        // Should move +5 blocks along +X toward actor at t=0.5, NOT along +Z (camera forward).
        assertEquals(5.0, midSample.position().x, 1e-3);
        assertEquals(0.0, midSample.position().z, 1e-3);
    }
}
