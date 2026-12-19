package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-026-03: same time → same camera sample across seek / snapshot / replay. */
class CameraSamplingDeterminismTest {

    private static CameraKeyframe key(float time, float x, float y, float z, float yaw, float pitch, float fov) {
        var k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, y, z));
        k.setRotation(new Vector3f(pitch, yaw, 0f));
        k.setFov(fov);
        k.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);
        return k;
    }

    @Test
    void keyframeOnlyTrackIsOrderIndependentAtTargetTime() {
        var keys = List.of(
                key(0f, 0, 64, 0, 0, 0, 70),
                key(15f, 30, 70, 10, 45, -10, 60),
                key(30f, 60, 80, 20, 90, -20, 50));
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        for (var k : keys) {
            track.addAutomationKeyframe(k);
        }

        var play = new CameraTrackSampler(() -> 70d);
        play.setCameraTrack(track);
        play.setKeyframes(keys);

        // Sequential play 0 → 15
        for (float t = 0f; t <= 15f; t += 0.5f) {
            play.sample(t);
        }
        var forward = play.sample(15f).orElseThrow();

        // Reverse seek 30 → 15
        for (float t = 30f; t >= 15f; t -= 0.5f) {
            play.sample(t);
        }
        var reverse = play.sample(15f).orElseThrow();

        // Fresh sampler + snapshot (must not consume playback entry state of `play`)
        var snap = new CameraTrackSampler(() -> 70d).sampleSnapshot(track, keys, 15f).orElseThrow();
        var direct = new CameraTrackSampler(() -> 70d);
        direct.setCameraTrack(track);
        direct.setKeyframes(keys);
        var jump = direct.sample(15f).orElseThrow();

        assertCameraClose(forward, reverse);
        assertCameraClose(forward, snap);
        assertCameraClose(forward, jump);
    }

    @Test
    void sampleSnapshotDoesNotMutateCallerPathState() {
        var keys = List.of(
                key(0f, 0, 64, 0, 0, 0, 70),
                key(10f, 10, 64, 10, 30, 0, 70));
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        for (var k : keys) {
            track.addAutomationKeyframe(k);
        }

        var sampler = new CameraTrackSampler(() -> 70d);
        sampler.setCameraTrack(track);
        sampler.setKeyframes(keys);
        sampler.sample(5f);
        var before = sampler.sample(5f).orElseThrow();

        assertTrue(sampler.sampleSnapshot(track, keys, 8f).isPresent());
        var after = sampler.sample(5f).orElseThrow();
        assertCameraClose(before, after);
    }

    @Test
    void multiFpsWallClockHitsSameKeyframeSample() {
        var keys = List.of(
                key(0f, 0, 0, 0, 0, 0, 70),
                key(1f, 10, 0, 0, 0, 0, 70));
        var track = new TimelineTrack("cam", TrackType.CAMERA);
        keys.forEach(track::addAutomationKeyframe);

        float target = 0.5f;
        List<CameraSample> hits = new ArrayList<>();
        for (float fps : new float[]{24f, 30f, 60f, 120f}) {
            var sampler = new CameraTrackSampler(() -> 70d);
            sampler.setCameraTrack(track);
            sampler.setKeyframes(keys);
            float dt = 1f / fps;
            float t = 0f;
            CameraSample last = null;
            while (t < target - 1e-6f) {
                t = Math.min(target, t + dt);
                last = sampler.sample(t).orElseThrow();
            }
            hits.add(last);
        }
        for (int i = 1; i < hits.size(); i++) {
            assertCameraClose(hits.getFirst(), hits.get(i));
        }
    }

    private static void assertCameraClose(CameraSample a, CameraSample b) {
        assertEquals(a.position().x, b.position().x, 1e-4);
        assertEquals(a.position().y, b.position().y, 1e-4);
        assertEquals(a.position().z, b.position().z, 1e-4);
        assertEquals(a.yaw(), b.yaw(), 1e-3f);
        assertEquals(a.pitch(), b.pitch(), 1e-3f);
        assertEquals(a.fov(), b.fov(), 1e-3f);
    }
}
