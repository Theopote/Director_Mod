package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R2 (DIR-073-F02, F03, F05):
 * - Quaternion-to-Euler round-trip & gimbal lock at pitch ±90° (F02)
 * - Pitch > 90° mathematical equivalence with Minecraft camera basis (F03)
 * - Same-timestamp hard-cut tangent isolation in Catmull-Rom, Bezier, SQUAD (F05)
 */
class Phase273R2CameraRotationAndHardCutTest {

    /** Matches TimelineCameraPathManager.eulerToQuat: intrinsic Y(yaw) -> X(pitch) -> Z(roll). */
    private static Quaternionf directorQuat(float yawDeg, float pitchDeg, float rollDeg) {
        return new Quaternionf()
                .rotateY((float) Math.toRadians(yawDeg))
                .rotateX((float) Math.toRadians(pitchDeg))
                .rotateZ((float) Math.toRadians(rollDeg))
                .normalize();
    }

    /** Matches Minecraft Camera.setRotation(yaw, pitch) + CameraMixin rotateZ(roll). */
    private static Quaternionf minecraftCameraQuat(float yawDeg, float pitchDeg, float rollDeg) {
        return new Quaternionf()
                .rotationYXZ((float) Math.PI - (float) Math.toRadians(yawDeg), -(float) Math.toRadians(pitchDeg), 0f)
                .rotateZ((float) Math.toRadians(rollDeg))
                .normalize();
    }

    private static CameraKeyframe kf(float time, float x, float y, float z, float yaw, float pitch, float roll,
                                     CameraKeyframe.SegmentPathType seg) {
        CameraKeyframe k = new CameraKeyframe("k@" + time, time);
        k.setPosition(new Vector3f(x, y, z));
        k.setRotation(new Vector3f(pitch, yaw, roll));
        k.setSegmentType(seg);
        return k;
    }

    @Test
    void quaternionRoundTripAndGimbalLockPreserveRotationAndRoll() {
        float[] pitches = {0f, 45f, -45f, 89f, -89f, 89.999f, -89.999f, 90f, -90f};
        float[] yaws = {0f, 45f, -135f, 179f, -179f};
        float[] rolls = {0f, 25f, -40f};

        for (float pitch : pitches) {
            for (float yaw : yaws) {
                for (float roll : rolls) {
                    TimelineCameraPathManager mgr = new TimelineCameraPathManager();
                    mgr.setKeyframes(List.of(
                            kf(0f, 0, 0, 0, yaw, pitch, roll, CameraKeyframe.SegmentPathType.LINEAR),
                            kf(2f, 0, 0, 0, yaw, pitch, roll, CameraKeyframe.SegmentPathType.LINEAR)
                    ));
                    CameraSample mid = mgr.sample(1.0f).orElseThrow();
                    assertTrue(Float.isFinite(mid.yaw()) && Float.isFinite(mid.pitch()) && Float.isFinite(mid.roll()),
                            "Rotation must stay finite at pitch=" + pitch + " yaw=" + yaw + " roll=" + roll);

                    Quaternionf expected = directorQuat(yaw, pitch, roll);
                    Quaternionf actual = directorQuat(mid.yaw(), mid.pitch(), mid.roll());
                    assertTrue(Math.abs(expected.dot(actual)) > 0.9999f,
                            "Quaternion mismatch at pitch=" + pitch + " yaw=" + yaw + " roll=" + roll
                                    + " got (" + mid.yaw() + ", " + mid.pitch() + ", " + mid.roll() + ")");

                    // Verify Minecraft camera forward & up vectors also match
                    Vector3f expFwd = new Vector3f(0, 0, 1).rotate(minecraftCameraQuat(yaw, pitch, roll));
                    Vector3f actFwd = new Vector3f(0, 0, 1).rotate(minecraftCameraQuat(mid.yaw(), mid.pitch(), mid.roll()));
                    Vector3f expUp = new Vector3f(0, 1, 0).rotate(minecraftCameraQuat(yaw, pitch, roll));
                    Vector3f actUp = new Vector3f(0, 1, 0).rotate(minecraftCameraQuat(mid.yaw(), mid.pitch(), mid.roll()));
                    assertEquals(0f, expFwd.distance(actFwd), 1e-3f, "MC forward vector mismatch at pitch=" + pitch);
                    assertEquals(0f, expUp.distance(actUp), 1e-3f, "MC up vector mismatch at pitch=" + pitch);
                }
            }
        }
    }

    @Test
    void continuousPassThroughVerticalPitchAndYawWrapStayContinuous() {
        TimelineCameraPathManager mgr = new TimelineCameraPathManager();
        mgr.setKeyframes(List.of(
                kf(0f, 0, 0, 0, 170f, 80f, 15f, CameraKeyframe.SegmentPathType.LINEAR),
                kf(2f, 0, 0, 0, -170f, 90f, 15f, CameraKeyframe.SegmentPathType.LINEAR),
                kf(4f, 0, 0, 0, -160f, 80f, 15f, CameraKeyframe.SegmentPathType.LINEAR)
        ));

        Quaternionf prev = null;
        for (int i = 0; i <= 40; i++) {
            float t = i * 0.1f;
            CameraSample s = mgr.sample(t).orElseThrow();
            assertTrue(Float.isFinite(s.yaw()) && Float.isFinite(s.pitch()) && Float.isFinite(s.roll()));
            Quaternionf cur = directorQuat(s.yaw(), s.pitch(), s.roll());
            if (prev != null) {
                assertTrue(Math.abs(prev.dot(cur)) > 0.99f,
                        "Discontinuous rotation jump at t=" + t + " dot=" + Math.abs(prev.dot(cur)));
            }
            prev = cur;
        }
    }

    @Test
    void pitchBeyond90DirectAndInterpolatedRepresentEquivalentSpatialRotation() {
        // DIR-073-F03: verify whether pitch=120° direct sample vs interpolated sample is spatially identical
        TimelineCameraPathManager mgr = new TimelineCameraPathManager();
        mgr.setKeyframes(List.of(
                kf(0f, 0, 0, 0, 0f, 120f, 0f, CameraKeyframe.SegmentPathType.LINEAR),
                kf(2f, 0, 0, 0, 0f, 120f, 0f, CameraKeyframe.SegmentPathType.LINEAR)
        ));
        CameraSample at0 = mgr.sample(0f).orElseThrow();
        CameraSample at1 = mgr.sample(1f).orElseThrow();

        Quaternionf q0 = directorQuat(at0.yaw(), at0.pitch(), at0.roll());
        Quaternionf q1 = directorQuat(at1.yaw(), at1.pitch(), at1.roll());
        assertTrue(Math.abs(q0.dot(q1)) > 0.9999f, "Director quaternions must be equivalent");

        Quaternionf mc0 = minecraftCameraQuat(at0.yaw(), at0.pitch(), at0.roll());
        Quaternionf mc1 = minecraftCameraQuat(at1.yaw(), at1.pitch(), at1.roll());
        assertTrue(Math.abs(mc0.dot(mc1)) > 0.9999f, "Minecraft camera quaternions must be equivalent");
    }

    @Test
    void sameTimestampHardCutIsolatesCatmullRomBezierAndSquadTangents() {
        for (CameraKeyframe.SegmentPathType seg : List.of(
                CameraKeyframe.SegmentPathType.CATMULL_ROM,
                CameraKeyframe.SegmentPathType.BEZIER)) {
            TimelineCameraPathManager mgr = new TimelineCameraPathManager();
            // Hard cut at t=2: A(0, yaw=0) -> B(100, yaw=90), then hold to C(100, yaw=90) at t=4
            mgr.setKeyframes(List.of(
                    kf(0f, 0, 0, 0, 0f, 0f, 0f, seg),
                    kf(2f, 0, 0, 0, 0f, 0f, 0f, seg),
                    kf(2f, 100, 0, 0, 90f, 0f, 0f, seg),
                    kf(4f, 100, 0, 0, 90f, 0f, 0f, seg)
            ));

            // Before cut: [0, 2) must stay at x=0, yaw=0 without being pulled toward x=100
            CameraSample preCut = mgr.sample(1.5f).orElseThrow();
            assertEquals(0.0, preCut.position().x, 1e-3, seg + " pre-cut segment polluted by post-cut key");
            assertEquals(0f, preCut.yaw(), 1e-2f, seg + " pre-cut rotation polluted by post-cut key");

            // At cut t=2.0: switches to B (x=100, yaw=90)
            CameraSample atCut = mgr.sample(2.0f).orElseThrow();
            assertEquals(100.0, atCut.position().x, 1e-3);
            assertEquals(90f, atCut.yaw(), 1e-2f);

            // After cut: (2, 4] must stay at x=100, yaw=90 without overshoot from A
            CameraSample postCut = mgr.sample(2.5f).orElseThrow();
            assertEquals(100.0, postCut.position().x, 1e-3, seg + " post-cut segment overshot due to pre-cut key");
            assertEquals(90f, postCut.yaw(), 1e-2f, seg + " post-cut rotation overshot due to pre-cut key");
        }
    }

    @Test
    void threeSameTimestampKeyframesAndReloadPreserveHardCutSemantics() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        track.addAutomationKeyframe(kf(2f, 0, 0, 0, 0f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
        track.addAutomationKeyframe(kf(2f, 50, 0, 0, 45f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
        track.addAutomationKeyframe(kf(2f, 100, 0, 0, 90f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
        track.addAutomationKeyframe(kf(4f, 100, 0, 0, 90f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM));
        model.addTrack(track);

        List<CameraKeyframe> keys = track.getAutomationKeyframes().stream()
                .filter(CameraKeyframe.class::isInstance).map(CameraKeyframe.class::cast).toList();
        CameraTrackSampler sampler = new CameraTrackSampler(() -> 0.0);
        // Forward, reverse, direct seek
        assertEquals(100.0, sampler.sampleSnapshot(track, keys, 2.5f).orElseThrow().position().x, 1e-3);
        assertEquals(100.0, sampler.sampleSnapshot(track, keys, 3.5f).orElseThrow().position().x, 1e-3);
        assertEquals(100.0, sampler.sampleSnapshot(track, keys, 2.5f).orElseThrow().position().x, 1e-3);

        // Save/reload parity
        Gson gson = new Gson();
        var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModel reloaded = new TimelineModel(new TimelineViewportState(), false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class),
                reloaded, reloaded.getViewportState());
        TimelineTrack reloadedTrack = reloaded.getTracks().getFirst();
        List<CameraKeyframe> reloadedKeys = reloadedTrack.getAutomationKeyframes().stream()
                .filter(CameraKeyframe.class::isInstance).map(CameraKeyframe.class::cast).toList();
        assertEquals(100.0, sampler.sampleSnapshot(reloadedTrack, reloadedKeys, 2.5f).orElseThrow().position().x, 1e-3);
    }

    @Test
    void normalCatmullRomAndManualBezierHandlesAreNotDegraded() {
        // Normal Catmull-Rom (distinct timestamps) must still curve smoothly (non-linear)
        TimelineCameraPathManager cr = new TimelineCameraPathManager();
        cr.setKeyframes(List.of(
                kf(0f, 0, 0, 0, 0f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM),
                kf(1f, 10, 10, 0, 0f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM),
                kf(2f, 20, 10, 0, 0f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM),
                kf(3f, 30, 0, 0, 0f, 0f, 0f, CameraKeyframe.SegmentPathType.CATMULL_ROM)
        ));
        CameraSample mid = cr.sample(1.5f).orElseThrow();
        assertTrue(mid.position().y > 10.5, "Normal Catmull-Rom artistic arch/overshoot must be preserved");

        // Manual Bezier handle must still be honored
        TimelineCameraPathManager bz = new TimelineCameraPathManager();
        CameraKeyframe k0 = kf(0f, 0, 0, 0, 0f, 0f, 0f, CameraKeyframe.SegmentPathType.BEZIER);
        k0.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        k0.setHandleMode(CameraKeyframe.HandleMode.FREE);
        k0.setBezierOut(new Vector3f(0f, 20f, 0f));
        CameraKeyframe k1 = kf(2f, 10, 0, 0, 0f, 0f, 0f, CameraKeyframe.SegmentPathType.BEZIER);
        bz.setKeyframes(List.of(k0, k1));
        CameraSample bzMid = bz.sample(1.0f).orElseThrow();
        assertTrue(bzMid.position().y > 5.0, "Manual Bezier out-handle must remain active");
    }
}
