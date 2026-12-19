package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-032-03: sequential / reverse / random / repeat / cold / snapshot agreement
 * for supported path clip families (deterministic mode, no runtime seed).
 */
class CameraPathConsistencyMatrixTest {

    @AfterEach
    void resetRuntime() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static CameraKeyframe key(float time, float x, float yaw, float pitch, float fov) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(pitch, yaw, 0f));
        k.setFov(fov);
        k.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);
        return k;
    }

    private static float angularDelta(float a, float b) {
        float d = (a - b) % 360f;
        if (d > 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return Math.abs(d);
    }

    private static void assertPoseClose(CameraSample a, CameraSample b, String label) {
        assertEquals(a.position().x, b.position().x, 1e-4, label + " x");
        assertEquals(a.position().y, b.position().y, 1e-4, label + " y");
        assertEquals(a.position().z, b.position().z, 1e-4, label + " z");
        assertEquals(0f, angularDelta(a.yaw(), b.yaw()), 1e-2f, label + " yaw");
        assertEquals(a.pitch(), b.pitch(), 1e-2f, label + " pitch");
        assertEquals(a.roll(), b.roll(), 1e-2f, label + " roll");
        assertEquals(a.fov(), b.fov(), 1e-3f, label + " fov");
    }

    private static void assertAccessPathsAgree(TimelineTrack track, float target) {
        var sequential = new CameraTrackSampler(() -> 70d);
        sequential.setCameraTrack(track);
        sequential.setAllowRuntimeSeed(false);
        float start = Math.max(0f, target - 2f);
        for (float t = start; t <= target + 1e-4f; t += 0.25f) {
            sequential.sample(Math.min(t, target));
        }
        var played = sequential.sample(target).orElseThrow();

        var reverse = new CameraTrackSampler(() -> 70d);
        reverse.setCameraTrack(track);
        reverse.setAllowRuntimeSeed(false);
        for (float t = target + 1.5f; t >= target - 1e-4f; t -= 0.25f) {
            reverse.sample(Math.max(t, target));
        }
        var scrubbed = reverse.sample(target).orElseThrow();

        var random = new CameraTrackSampler(() -> 70d);
        random.setCameraTrack(track);
        random.setAllowRuntimeSeed(false);
        for (float t : new float[]{target + 0.7f, Math.max(0f, target - 1.1f), target + 0.2f, target}) {
            random.sample(Math.max(0f, t));
        }
        var scrambled = random.sample(target).orElseThrow();

        var cold = new CameraTrackSampler(() -> 70d);
        cold.setCameraTrack(track);
        cold.setAllowRuntimeSeed(false);
        var jumped = cold.sample(target).orElseThrow();

        CameraSample repeated = null;
        for (int i = 0; i < 10; i++) {
            repeated = cold.sample(target).orElseThrow();
        }

        var snap = new CameraTrackSampler(() -> 70d)
                .sampleSnapshot(track, List.of(), target).orElseThrow();

        assertPoseClose(played, scrubbed, "seq vs reverse");
        assertPoseClose(played, scrambled, "seq vs random");
        assertPoseClose(played, jumped, "seq vs cold");
        assertPoseClose(played, repeated, "seq vs repeat×10");
        assertPoseClose(played, snap, "seq vs snapshot");
    }

    @Test
    void customPathAccessPathsAgree() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var clip = new CustomPathClip("Custom", 0, 6);
        clip.addKeyframe(key(0, 0, 0, 0, 70));
        clip.addKeyframe(key(6, 12, 40, -8, 55));
        track.addCameraPathClip(clip);
        assertAccessPathsAgree(track, 3f);
        assertAccessPathsAgree(track, 0f);
        assertAccessPathsAgree(track, 5.99f);
    }

    @Test
    void recordedPathAccessPathsAgree() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new RecordedPathClip("REC", 0, List.of(
                new RecordedPathClip.Frame(0, new Vec3d(0, 64, 0), 10, -5, 70),
                new RecordedPathClip.Frame(1, new Vec3d(4, 66, 2), 40, 5, 60),
                new RecordedPathClip.Frame(2, new Vec3d(8, 64, 4), 70, -2, 50))));
        assertAccessPathsAgree(track, 1f);
        assertAccessPathsAgree(track, 0.5f);
    }

    @Test
    void anchoredDollyAndCraneAccessPathsAgree() {
        var dollyTrack = new TimelineTrack("dolly", TrackType.CAMERA);
        var dolly = new DollyPathClip("D", 0, 4);
        dolly.setStartPosition(new Vec3d(0, 64, 0));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDistance(8);
        dollyTrack.addCameraPathClip(dolly);
        assertAccessPathsAgree(dollyTrack, 2f);

        var craneTrack = new TimelineTrack("crane", TrackType.CAMERA);
        var crane = new CranePathClip("C", 0, 4);
        crane.setStartPosition(new Vec3d(0, 64, 0));
        crane.setAlignStartToCurrentPosition(false);
        crane.setHeightDelta(10);
        craneTrack.addCameraPathClip(crane);
        assertAccessPathsAgree(craneTrack, 2f);
    }

    @Test
    void absoluteOrbitAccessPathsAgree() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var orbit = new OrbitPathClip("O", 0, 4, new Vec3d(0, 64, 0), 6, 70);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setStartAngle(0);
        orbit.setEndAngle(90);
        track.addCameraPathClip(orbit);
        assertAccessPathsAgree(track, 2f);
    }

    @Test
    void followAccessPathsAgreeWithDeterministicTargets() {
        var actorId = UUID.randomUUID();
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var follow = new FollowPathClip("F", 0, 6);
        follow.bindEntity(actorId);
        follow.anchor = FollowPathClip.Anchor.EYES;
        follow.offset = new Vec3d(0, 0, -4);
        follow.setSmoothing(0);
        follow.record(0, new FollowPathClip.Target(new Vec3d(0, 0, 0), new Vec3d(0, 2, 0), 0));
        follow.record(1, new FollowPathClip.Target(new Vec3d(10, 0, 0), new Vec3d(10, 2, 0), 90));
        track.addCameraPathClip(follow);
        assertAccessPathsAgree(track, 3f);
        assertAccessPathsAgree(track, 0.1f);
    }

    @Test
    void gapAndEndpointProbesMatchAcrossAccessPaths() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var a = new CustomPathClip("A", 0, 2);
        a.addKeyframe(key(0, 0, 15, 0, 70));
        a.addKeyframe(key(2, 4, 15, 0, 70));
        track.addCameraPathClip(a);
        var b = new CustomPathClip("B", 4, 6);
        b.addKeyframe(key(4, 8, 45, -5, 65));
        b.addKeyframe(key(6, 12, 45, -5, 65));
        track.addCameraPathClip(b);

        // Internal gap hold (sampleGap) — only when a following clip exists.
        assertAccessPathsAgree(track, 3f);
        // Inside second clip + near end.
        assertAccessPathsAgree(track, 5f);
        assertAccessPathsAgree(track, 5.99f);
    }
}
