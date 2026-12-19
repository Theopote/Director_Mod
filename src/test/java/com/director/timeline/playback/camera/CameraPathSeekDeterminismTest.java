package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-027-01: PathClip seek / scrub determinism without free-look player fallback. */
class CameraPathSeekDeterminismTest {

    @AfterEach
    void resetRuntime() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static CameraKeyframe key(float time, float x) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 0, 0));
        k.setRotation(new Vector3f(0, 0, 0));
        k.setFov(70);
        return k;
    }

    private static void assertCameraClose(CameraSample a, CameraSample b) {
        assertEquals(a.position().x, b.position().x, 1e-5);
        assertEquals(a.position().y, b.position().y, 1e-5);
        assertEquals(a.position().z, b.position().z, 1e-5);
        assertEquals(a.yaw(), b.yaw(), 1e-3f);
        assertEquals(a.pitch(), b.pitch(), 1e-3f);
        assertEquals(a.fov(), b.fov(), 1e-3f);
    }

    @Test
    void anchoredDollySeekMatchesSequentialPlayAndSnapshot() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var dolly = new DollyPathClip("d", 0, 2);
        dolly.setStartPosition(new Vec3d(0, 64, 0));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDistance(10);
        track.addCameraPathClip(dolly);

        var sequential = new CameraTrackSampler(() -> 70d);
        sequential.setCameraTrack(track);
        for (float t = 0f; t <= 1f; t += 0.25f) {
            sequential.sample(t);
        }
        var played = sequential.sample(1f).orElseThrow();

        var jumped = new CameraTrackSampler(() -> 70d);
        jumped.setCameraTrack(track);
        jumped.setAllowRuntimeSeed(false);
        var seek = jumped.sample(1f).orElseThrow();

        var reverse = new CameraTrackSampler(() -> 70d);
        reverse.setCameraTrack(track);
        reverse.setAllowRuntimeSeed(false);
        reverse.sample(2f);
        reverse.sample(1.5f);
        var scrubbed = reverse.sample(1f).orElseThrow();

        var snap = new CameraTrackSampler(() -> 70d)
                .sampleSnapshot(track, List.of(), 1f).orElseThrow();

        assertCameraClose(played, seek);
        assertCameraClose(played, scrubbed);
        assertCameraClose(played, snap);
        assertEquals(new Vec3d(0, 64, 5), played.position());
    }

    @Test
    void scrubAndSnapshotRefusePlayerPoseFallbackWhileLivePlayMayAlign() {
        CameraRuntime.getInstance().reset();
        var playerPose = new CameraSample(new Vec3d(99, 88, 77), 10, 20, 0, 70, 0.1f, 1000, false, 10, 2.8f);
        CameraRuntime.getInstance().updateCurrentSample(playerPose);

        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(new DollyPathClip("relative", 0, 2));

        var scrub = new CameraTrackSampler(() -> 70d);
        scrub.setCameraTrack(track);
        scrub.setAllowRuntimeSeed(false);
        assertTrue(scrub.sample(1f).isEmpty(), "scrub must not borrow free-look as PathClip entry");
        assertTrue(scrub.sampleSnapshot(track, List.of(), 1f).isEmpty());

        // Sequential play with allowRuntimeSeed may align to the live camera (existing product).
        var play = new CameraTrackSampler(() -> 70d);
        play.setCameraTrack(track);
        play.setAllowRuntimeSeed(true);
        assertEquals(99, play.sample(0f).orElseThrow().position().x, 1e-5);
    }

    @Test
    void craneAndOrbitWithKeyEntryMatchSeekAndPlay() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var crane = new CranePathClip("crane", 0, 2);
        crane.setHeightDelta(8);
        track.addCameraPathClip(crane);
        var orbit = new OrbitPathClip("orbit", 2, 4, new Vec3d(0, 64, 0), 5, 90);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        track.addCameraPathClip(orbit);
        var keys = List.of(key(0, 0));

        var sequential = new CameraTrackSampler(() -> 70d);
        sequential.setCameraTrack(track);
        sequential.setKeyframes(keys);
        sequential.sample(1f);
        sequential.sample(2f);
        var played = sequential.sample(3f).orElseThrow();

        var seek = new CameraTrackSampler(() -> 70d);
        seek.setCameraTrack(track);
        seek.setKeyframes(keys);
        seek.setAllowRuntimeSeed(false);
        var jumped = seek.sample(3f).orElseThrow();

        assertCameraClose(played, jumped);
        assertCameraClose(played, new CameraTrackSampler(() -> 70d)
                .sampleSnapshot(track, keys, 3f).orElseThrow());
    }
}
