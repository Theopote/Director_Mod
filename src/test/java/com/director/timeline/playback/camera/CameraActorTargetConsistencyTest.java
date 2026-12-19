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
}
