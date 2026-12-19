package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-032-01: lookAt-null orientation must not depend on contaminated lastSample history. */
class CameraOrientationHistoryDependencyTest {

    @AfterEach
    void resetRuntime() {
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static CameraKeyframe key(float time, float x, float yaw, float pitch) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, 64, 0));
        k.setRotation(new Vector3f(pitch, yaw, 0f));
        k.setFov(70);
        return k;
    }

    private static DollyPathClip anchoredDolly(float start, float end) {
        var dolly = new DollyPathClip("anchored", start, end);
        dolly.setStartPosition(new Vec3d(0, 64, 0));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setDistance(10);
        return dolly;
    }

    private static void assertPoseClose(CameraSample a, CameraSample b) {
        assertEquals(a.position().x, b.position().x, 1e-5, "x");
        assertEquals(a.position().y, b.position().y, 1e-5, "y");
        assertEquals(a.position().z, b.position().z, 1e-5, "z");
        assertEquals(0f, angularDelta(a.yaw(), b.yaw()), 1e-2f, "yaw");
        assertEquals(a.pitch(), b.pitch(), 1e-2f, "pitch");
        assertEquals(a.fov(), b.fov(), 1e-3f, "fov");
    }

    private static float angularDelta(float a, float b) {
        float d = (a - b) % 360f;
        if (d > 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return Math.abs(d);
    }

    @Test
    void deterministicSampleIgnoresContaminatedLastSampleAfterRuntimeDiscard() {
        CameraRuntime.getInstance().updateCurrentSample(
                new CameraSample(new Vec3d(9, 8, 7), 90f, -20f, 0f, 70f,
                        0.1f, 1000f, false, 10f, 2.8f));

        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(anchoredDolly(0, 2));

        var contaminated = new CameraTrackSampler(() -> 70d);
        contaminated.setCameraTrack(track);
        contaminated.setAllowRuntimeSeed(true);
        var runtimeHit = contaminated.sample(1f).orElseThrow();
        assertEquals(90f, runtimeHit.yaw(), 1e-2f);

        // Switching to deterministic mode clears RUNTIME entry caches + entryOrientation,
        // but historically kept lastSample — that must not become yaw/pitch for export.
        contaminated.setAllowRuntimeSeed(false);
        var after = contaminated.sample(1f).orElseThrow();

        var cold = new CameraTrackSampler(() -> 70d);
        cold.setCameraTrack(track);
        cold.setAllowRuntimeSeed(false);
        var expected = cold.sample(1f).orElseThrow();

        assertPoseClose(expected, after);
        assertTrue(angularDelta(after.yaw(), 90f) > 1f,
                "must not keep contaminated runtime yaw=90; was " + after.yaw());
    }

    @Test
    void customThenDollySequentialMatchesReverseSeekAndSnapshot() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var custom = new CustomPathClip("A", 0, 5);
        custom.addKeyframe(key(0, 0, 45f, -10f));
        custom.addKeyframe(key(5, 10, 45f, -10f));
        track.addCameraPathClip(custom);
        track.addCameraPathClip(anchoredDolly(5, 10));

        var sequential = new CameraTrackSampler(() -> 70d);
        sequential.setCameraTrack(track);
        sequential.setAllowRuntimeSeed(false);
        for (float t = 0f; t <= 8f; t += 0.5f) {
            sequential.sample(t);
        }
        var played = sequential.sample(8f).orElseThrow();

        var reverse = new CameraTrackSampler(() -> 70d);
        reverse.setCameraTrack(track);
        reverse.setAllowRuntimeSeed(false);
        reverse.sample(10f);
        reverse.sample(9f);
        var scrubbed = reverse.sample(8f).orElseThrow();

        var jumped = new CameraTrackSampler(() -> 70d);
        jumped.setCameraTrack(track);
        jumped.setAllowRuntimeSeed(false);
        var seek = jumped.sample(8f).orElseThrow();

        var snap = new CameraTrackSampler(() -> 70d)
                .sampleSnapshot(track, List.of(), 8f).orElseThrow();

        assertPoseClose(played, scrubbed);
        assertPoseClose(played, seek);
        assertPoseClose(played, snap);
        assertEquals(45f, played.yaw(), 1e-2f);
        assertEquals(-10f, played.pitch(), 1e-2f);
    }

    @Test
    void onStopRetainedLastSampleDoesNotPoisonDeterministicDollyOrientation() {
        CameraRuntime.getInstance().updateCurrentSample(
                new CameraSample(new Vec3d(1, 2, 3), 75f, 12f, 0f, 70f,
                        0.1f, 1000f, false, 10f, 2.8f));

        var track = new TimelineTrack("cam", TrackType.CAMERA);
        track.addCameraPathClip(anchoredDolly(0, 3));

        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setAllowRuntimeSeed(true);
        sampler.sample(1f);
        sampler.onStop();

        sampler.setAllowRuntimeSeed(false);
        var afterStop = sampler.sample(1.5f).orElseThrow();

        var cold = new CameraTrackSampler(() -> 70d);
        cold.setCameraTrack(track);
        cold.setAllowRuntimeSeed(false);
        assertPoseClose(cold.sample(1.5f).orElseThrow(), afterStop);
    }

    @Test
    void craneLookAtNullUsesPredecessorNotForeignHistory() {
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        var custom = new CustomPathClip("A", 0, 4);
        custom.addKeyframe(key(0, 0, -30f, 5f));
        custom.addKeyframe(key(4, 4, -30f, 5f));
        track.addCameraPathClip(custom);
        var crane = new CranePathClip("B", 4, 8);
        crane.setStartPosition(new Vec3d(4, 64, 0));
        crane.setAlignStartToCurrentPosition(false);
        crane.setHeightDelta(6);
        track.addCameraPathClip(crane);

        var a = new CameraTrackSampler(() -> 70d);
        a.setCameraTrack(track);
        a.setAllowRuntimeSeed(false);
        a.sample(2f);
        a.sample(6f);
        var sequential = a.sample(6f).orElseThrow();

        var b = new CameraTrackSampler(() -> 70d);
        b.setCameraTrack(track);
        b.setAllowRuntimeSeed(false);
        var cold = b.sample(6f).orElseThrow();

        assertPoseClose(sequential, cold);
        assertEquals(-30f, cold.yaw(), 1e-2f);
        assertEquals(5f, cold.pitch(), 1e-2f);
    }
}
