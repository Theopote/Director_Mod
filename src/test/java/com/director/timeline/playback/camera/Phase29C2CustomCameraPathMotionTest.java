package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.camera.path.CameraPathEditController;
import com.director.ui.timeline.commands.RedistributeCameraKeyframesByDistanceCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-C.2: Custom Camera Path Refinement & Motion Control regression suite.
 */
class Phase29C2CustomCameraPathMotionTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        CameraPathEditController.getInstance().discardUncommittedGizmoEdit();
    }

    @AfterEach
    void tearDown() {
        CameraPathEditController.getInstance().discardUncommittedGizmoEdit();
        TimelineCommandBridge.bind(null);
        TimelineCameraController.getInstance().init(null);
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    private static CameraKeyframe kf(float time, float x, float y, float z,
                                     float pitch, float yaw, float roll, float fov,
                                     CameraKeyframe.SegmentPathType type) {
        CameraKeyframe k = new CameraKeyframe("KF_" + time, time);
        k.setPosition(new Vector3f(x, y, z));
        k.setRotation(new Vector3f(pitch, yaw, roll));
        k.setFov(fov);
        k.setSegmentPathType(type);
        return k;
    }

    // 1. Linear path arc-length sampling matches original & endpoints exact
    @Test
    void t01_linearPathArcLengthMatchesOriginalAndEndpointsExact() {
        CustomPathClip clip = new CustomPathClip("LinearTest", 0f, 10f);
        clip.addKeyframe(kf(0f, 0f, 10f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        clip.addKeyframe(kf(4f, 20f, 10f, 0f, 10f, 45f, 0f, 60f, CameraKeyframe.SegmentPathType.LINEAR));
        clip.addKeyframe(kf(10f, 20f, 20f, 30f, -10f, 90f, 5f, 50f, CameraKeyframe.SegmentPathType.LINEAR));

        for (float t = 0f; t <= 10f; t += 0.5f) {
            clip.setSpeedMode(CustomPathClip.SpeedMode.ORIGINAL);
            CameraSample orig = clip.sampleCamera(t, null);
            clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
            CameraSample unif = clip.sampleCamera(t, null);

            assertNotNull(orig);
            assertNotNull(unif);
            assertEquals(orig.position().x, unif.position().x, 1e-3, "X mismatch at t=" + t);
            assertEquals(orig.position().y, unif.position().y, 1e-3, "Y mismatch at t=" + t);
            assertEquals(orig.position().z, unif.position().z, 1e-3, "Z mismatch at t=" + t);
        }

        clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        CameraSample start = clip.sampleCamera(0f, null);
        CameraSample end = clip.sampleCamera(10f, null);
        assertEquals(0.0, start.position().x, 1e-5);
        assertEquals(10.0, start.position().y, 1e-5);
        assertEquals(20.0, end.position().x, 1e-5);
        assertEquals(20.0, end.position().y, 1e-5);
        assertEquals(30.0, end.position().z, 1e-5);
    }

    // 2. Nonlinear (Catmull-Rom & Bezier) uniform arc-length reduces speed variance
    @Test
    void t02_nonlinearCatmullRomAndBezierUniformArcLengthReducesSpeedVariance() {
        assertUniformArcLengthReducesVariance(CameraKeyframe.SegmentPathType.CATMULL_ROM);
        assertUniformArcLengthReducesVariance(CameraKeyframe.SegmentPathType.BEZIER);
    }

    private void assertUniformArcLengthReducesVariance(CameraKeyframe.SegmentPathType type) {
        CustomPathClip clip = new CustomPathClip("Curve-" + type, 0f, 10f);
        // Control points chosen so segment [2s..8s] has strong parametric speed distortion
        clip.addKeyframe(kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, type));
        clip.addKeyframe(kf(2f, 1f, 0f, 0f, 0f, 0f, 0f, 70f, type));
        clip.addKeyframe(kf(8f, 20f, 5f, 0f, 0f, 0f, 0f, 70f, type));
        clip.addKeyframe(kf(10f, 120f, 0f, 0f, 0f, 0f, 0f, 70f, type));

        int steps = 12;
        clip.setSpeedMode(CustomPathClip.SpeedMode.ORIGINAL);
        double origCv = chordLengthCv(clip, 2f, 8f, steps);

        clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        double unifCv = chordLengthCv(clip, 2f, 8f, steps);

        assertTrue(unifCv < origCv * 0.5,
                type + ": expected uniform arc-length CV (" + unifCv + ") to be much smaller than original CV (" + origCv + ")");

        // Endpoints remain exact
        CameraSample s0 = clip.sampleCamera(2f, null);
        CameraSample s1 = clip.sampleCamera(8f, null);
        assertEquals(1.0, s0.position().x, 1e-4);
        assertEquals(20.0, s1.position().x, 1e-4);
        assertEquals(5.0, s1.position().y, 1e-4);
    }

    private double chordLengthCv(CustomPathClip clip, float tStart, float tEnd, int steps) {
        List<Double> chords = new ArrayList<>();
        Vec3d prev = clip.sampleCamera(tStart, null).position();
        for (int i = 1; i <= steps; i++) {
            float t = tStart + (tEnd - tStart) * (i / (float) steps);
            Vec3d curr = clip.sampleCamera(t, null).position();
            chords.add(curr.distanceTo(prev));
            prev = curr;
        }
        double mean = chords.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double variance = chords.stream().mapToDouble(d -> (d - mean) * (d - mean)).average().orElse(0.0);
        return mean > 1e-9 ? Math.sqrt(variance) / mean : 0.0;
    }

    // 3. Zero-length path, coincident keyframes, and tiny time intervals are safe
    @Test
    void t03_zeroLengthAndCoincidentKeyframesSafeNoNaNOrInfinity() {
        for (CameraKeyframe.SegmentPathType type : CameraKeyframe.SegmentPathType.values()) {
            CustomPathClip clip = new CustomPathClip("Zero-" + type, 0f, 5f);
            CameraKeyframe k0 = kf(0f, 5f, 6f, 7f, 10f, 20f, 0f, 70f, type);
            k0.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
            CameraKeyframe k1 = kf(1e-5f, 5f, 6f, 7f, 10f, 20f, 0f, 70f, type);
            CameraKeyframe k2 = kf(5f, 5f, 6f, 7f, 10f, 20f, 0f, 70f, type);
            clip.addKeyframe(k0);
            clip.addKeyframe(k1);
            clip.addKeyframe(k2);
            clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);

            for (float t : new float[]{0f, 5e-6f, 1e-5f, 2.5f, 5f}) {
                CameraSample s = clip.sampleCamera(t, null);
                assertNotNull(s);
                assertTrue(Double.isFinite(s.position().x) && Double.isFinite(s.position().y) && Double.isFinite(s.position().z));
                assertTrue(Float.isFinite(s.yaw()) && Float.isFinite(s.pitch()) && Float.isFinite(s.roll()) && Float.isFinite(s.fov()));
                assertEquals(5.0, s.position().x, 1e-4);
                assertEquals(6.0, s.position().y, 1e-4);
                assertEquals(7.0, s.position().z, 1e-4);
            }
        }
    }

    // 4. TimeEasing decoupled from spatial geometry & no double easing on Bezier rotation
    @Test
    void t04_timeEasingDecoupledFromSpatialPathAndNoDoubleEasing() {
        TimelineCameraPathManager mgr = new TimelineCameraPathManager();
        CameraKeyframe k0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.BEZIER);
        k0.setRotationInterpolation(CameraKeyframe.RotationInterpolation.BEZIER);
        CameraKeyframe k1 = kf(4f, 10f, 5f, 0f, 0f, 100f, 0f, 70f, CameraKeyframe.SegmentPathType.BEZIER);
        CameraKeyframe k2 = kf(8f, 20f, 0f, 0f, 0f, 100f, 0f, 70f, CameraKeyframe.SegmentPathType.BEZIER);
        mgr.setKeyframes(List.of(k0, k1, k2));

        List<Vec3d> baselinePoints = new ArrayList<>(mgr.getPathPointsForDebug());

        // Changing TimeEasing must NOT alter spatial path geometry
        k0.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        mgr.setKeyframes(List.of(k0, k1, k2));
        List<Vec3d> easedPoints = mgr.getPathPointsForDebug();
        assertEquals(baselinePoints.size(), easedPoints.size());
        for (int i = 0; i < baselinePoints.size(); i++) {
            assertEquals(baselinePoints.get(i).x, easedPoints.get(i).x, 1e-5);
            assertEquals(baselinePoints.get(i).y, easedPoints.get(i).y, 1e-5);
            assertEquals(baselinePoints.get(i).z, easedPoints.get(i).z, 1e-5);
        }

        // At t=1.0s (u = 0.25 of [0..4s]), EASE_IN_OUT gives 3*(0.25)^2 - 2*(0.25)^3 = 0.15625
        // Rotation yaw should be 100 * 0.15625 = 15.625 (NOT double-eased smoothstep(0.15625) * 100 = 6.56)
        CameraSample sampleInOut = mgr.sample(1.0f).orElseThrow();
        assertEquals(15.625f, sampleInOut.yaw(), 0.2f,
                "Bezier rotation must not double-apply smoothstep when TimeEasing is active");

        // Verify EASE_IN < LINEAR < EASE_OUT at u = 0.25 on a linear spatial path
        TimelineCameraPathManager linMgr = new TimelineCameraPathManager();
        CameraKeyframe l0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe l1 = kf(4f, 100f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        linMgr.setKeyframes(List.of(l0, l1));

        l0.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN);
        double xIn = linMgr.sample(1.0f).orElseThrow().position().x;
        l0.setTimeEasing(CameraKeyframe.TimeEasing.LINEAR);
        double xLin = linMgr.sample(1.0f).orElseThrow().position().x;
        l0.setTimeEasing(CameraKeyframe.TimeEasing.EASE_OUT);
        double xOut = linMgr.sample(1.0f).orElseThrow().position().x;

        assertTrue(xIn < xLin && xLin < xOut,
                "Expected EASE_IN (" + xIn + ") < LINEAR (" + xLin + ") < EASE_OUT (" + xOut + ")");
    }

    // 5. Uniform arc-length combined with TimeEasing
    @Test
    void t05_uniformArcLengthCombinedWithTimeEasing() {
        CustomPathClip clip = new CustomPathClip("ArcPlusEase", 0f, 10f);
        CameraKeyframe k0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        CameraKeyframe k1 = kf(2f, 2f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        k1.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        CameraKeyframe k2 = kf(8f, 22f, 6f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        CameraKeyframe k3 = kf(10f, 90f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        clip.addKeyframe(k3);
        clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);

        CameraSample sStart = clip.sampleCamera(2f, null);
        CameraSample sQuarter = clip.sampleCamera(3.5f, null);
        CameraSample sMid = clip.sampleCamera(5f, null);
        CameraSample sThreeQuarter = clip.sampleCamera(6.5f, null);
        CameraSample sEnd = clip.sampleCamera(8f, null);

        assertEquals(2.0, sStart.position().x, 1e-4);
        assertEquals(22.0, sEnd.position().x, 1e-4);
        double d1 = sQuarter.position().distanceTo(sStart.position());
        double d2 = sMid.position().distanceTo(sQuarter.position());
        double d3 = sThreeQuarter.position().distanceTo(sMid.position());
        double d4 = sEnd.position().distanceTo(sThreeQuarter.position());
        assertTrue(d1 < d2, "EASE_IN_OUT first quarter (" + d1 + ") should be slower than second quarter (" + d2 + ")");
        assertTrue(d4 < d3, "EASE_IN_OUT last quarter (" + d4 + ") should be slower than third quarter (" + d3 + ")");
    }

    // 6. Redistribute by distance: proportional spacing, fixed endpoints, single atomic Undo/Redo
    @Test
    void t06_redistributeByDistanceProportionalFixedEndpointsAndAtomicUndoRedo() {
        TimelineModel model = newModel(20f);
        TimelineTrack track = new TimelineTrack("Cam 1", TrackType.CAMERA);
        model.addTrack(track);
        CustomPathClip clip = new CustomPathClip("Redist", 0f, 10f);
        CameraKeyframe k0 = kf(0f, 0f, 0f, 0f, 1f, 2f, 3f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k1 = kf(5f, 10f, 0f, 0f, 4f, 5f, 6f, 65f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k2 = kf(10f, 40f, 0f, 0f, 7f, 8f, 9f, 60f, CameraKeyframe.SegmentPathType.LINEAR);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        track.addCameraPathClip(clip);

        RedistributeCameraKeyframesByDistanceCommand cmd =
                new RedistributeCameraKeyframesByDistanceCommand(model, track, clip);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(cmd), "Redistribute command should succeed");
        assertNull(cmd.getRejectReason());

        assertEquals(0f, k0.getTime(), 1e-4f, "First timestamp must remain fixed");
        // MIN_INTERVAL_SECONDS=0.05 reserved per segment; distributable=9.9 -> 0.05 + 9.9*(10/40) = 2.525s
        assertEquals(2.525f, k1.getTime(), 1e-3f, "Middle timestamp should be proportional");
        assertEquals(10f, k2.getTime(), 1e-4f, "Last timestamp must remain fixed");
        assertEquals(new Vector3f(10f, 0f, 0f), k1.getPosition());
        assertEquals(new Vector3f(4f, 5f, 6f), k1.getRotation());
        assertEquals(65f, k1.getFov(), 1e-5f);

        // Single Undo restores original time
        assertTrue(history.canUndo());
        history.undo();
        assertEquals(5f, k1.getTime(), 1e-4f);
        assertFalse(history.canUndo(), "Must be a single atomic Undo entry");

        // Single Redo reapplies redistributed time
        assertTrue(history.canRedo());
        history.redo();
        assertEquals(2.525f, k1.getTime(), 1e-3f);
    }

    // 7. Redistribute sub-range leaves outside keyframes untouched
    @Test
    void t07_redistributeSubRangeLeavesOutsideKeyframesUntouched() {
        TimelineModel model = newModel(20f);
        TimelineTrack track = new TimelineTrack("Cam 1", TrackType.CAMERA);
        model.addTrack(track);
        CustomPathClip clip = new CustomPathClip("SubRange", 0f, 12f);
        CameraKeyframe k0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k1 = kf(2f, 5f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k2 = kf(6f, 15f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k3 = kf(8f, 45f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k4 = kf(12f, 50f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        clip.addKeyframe(k3);
        clip.addKeyframe(k4);
        track.addCameraPathClip(clip);

        // Redistribute only [1..3] (span 2s..8s = 6s, minRequired=0.1, distributable=5.9 => k2 -> 2 + 0.05 + 5.9*(10/40) = 3.525s)
        RedistributeCameraKeyframesByDistanceCommand cmd =
                new RedistributeCameraKeyframesByDistanceCommand(model, track, clip, 1, 3);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(cmd));

        assertEquals(0f, k0.getTime(), 1e-4f);
        assertEquals(2f, k1.getTime(), 1e-4f);
        assertEquals(3.525f, k2.getTime(), 1e-3f);
        assertEquals(8f, k3.getTime(), 1e-4f);
        assertEquals(12f, k4.getTime(), 1e-4f);
    }

    // 8. Redistribute rejects locked track, min-interval violation, all-zero-length; handles partial zero-length safely
    @Test
    void t08_redistributeRejectsLockedTrackMinIntervalAndAllZeroLength() {
        TimelineModel model = newModel(20f);
        TimelineTrack track = new TimelineTrack("Cam 1", TrackType.CAMERA);
        model.addTrack(track);
        CustomPathClip clip = new CustomPathClip("Guards", 0f, 10f);
        CameraKeyframe k0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k1 = kf(5f, 10f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k2 = kf(10f, 40f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        track.addCameraPathClip(clip);

        // Locked track rejected
        track.setLocked(true);
        RedistributeCameraKeyframesByDistanceCommand lockedCmd =
                new RedistributeCameraKeyframesByDistanceCommand(model, track, clip);
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(lockedCmd));
        assertEquals("gui.director.camera.custom.redistribute_err_locked", lockedCmd.getRejectReason());
        assertEquals(5f, k1.getTime(), 1e-5f);
        track.setLocked(false);

        // Too-tight span (< 2 * 0.05s = 0.10s) rejected
        CustomPathClip tightClip = new CustomPathClip("Tight", 0f, 0.08f);
        tightClip.addKeyframe(kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        tightClip.addKeyframe(kf(0.04f, 10f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        tightClip.addKeyframe(kf(0.08f, 40f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        track.addCameraPathClip(tightClip);
        RedistributeCameraKeyframesByDistanceCommand tightCmd =
                new RedistributeCameraKeyframesByDistanceCommand(model, track, tightClip);
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(tightCmd));
        assertEquals("gui.director.camera.custom.redistribute_err_span_too_short", tightCmd.getRejectReason());

        // All zero-length rejected
        CustomPathClip zeroClip = new CustomPathClip("AllZero", 0f, 10f);
        zeroClip.addKeyframe(kf(0f, 1f, 2f, 3f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        zeroClip.addKeyframe(kf(5f, 1f, 2f, 3f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        zeroClip.addKeyframe(kf(10f, 1f, 2f, 3f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR));
        track.addCameraPathClip(zeroClip);
        RedistributeCameraKeyframesByDistanceCommand zeroCmd =
                new RedistributeCameraKeyframesByDistanceCommand(model, track, zeroClip);
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(zeroCmd));
        assertEquals("gui.director.camera.custom.redistribute_err_zero_length", zeroCmd.getRejectReason());

        // Partial zero-length segment succeeds safely and enforces MIN_INTERVAL_SECONDS
        CustomPathClip partialZero = new CustomPathClip("PartialZero", 0f, 10f);
        CameraKeyframe p0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe p1 = kf(4f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe p2 = kf(10f, 20f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.LINEAR);
        partialZero.addKeyframe(p0);
        partialZero.addKeyframe(p1);
        partialZero.addKeyframe(p2);
        track.addCameraPathClip(partialZero);
        RedistributeCameraKeyframesByDistanceCommand partialCmd =
                new RedistributeCameraKeyframesByDistanceCommand(model, track, partialZero);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(partialCmd));
        assertEquals(0f, p0.getTime(), 1e-5f);
        assertTrue(p1.getTime() >= RedistributeCameraKeyframesByDistanceCommand.MIN_INTERVAL_SECONDS - 1e-5f);
        assertTrue(p1.getTime() < p2.getTime());
        assertEquals(10f, p2.getTime(), 1e-5f);
    }

    // 9. Arc-length LUT cache invalidation & reuse (no per-frame rebuilds)
    @Test
    void t09_arcLengthCacheInvalidationAndReuse() {
        TimelineCameraPathManager mgr = new TimelineCameraPathManager();
        CameraKeyframe k0 = kf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        CameraKeyframe k1 = kf(4f, 10f, 5f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        CameraKeyframe k2 = kf(8f, 30f, 0f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        mgr.setKeyframes(List.of(k0, k1, k2));
        mgr.setUniformArcLength(true);

        assertEquals(0, mgr.getArcLengthBuildCount(), "LUT should be lazily built on first uniform sample");

        for (int i = 0; i < 50; i++) {
            float t = (i * 0.73f) % 8f;
            assertNotNull(mgr.sample(t));
        }
        // 2 segments -> each segment's LUT is lazily built at most once across 50 samples (never per frame)
        int buildsAfterWarmup = mgr.getArcLengthBuildCount();
        assertEquals(2, buildsAfterWarmup, "Each of the 2 segments should build its LUT exactly once across 50 samples");

        // Toggling speed mode back and forth must NOT invalidate LUT
        mgr.setUniformArcLength(false);
        mgr.sample(2f);
        mgr.setUniformArcLength(true);
        mgr.sample(2f);
        assertEquals(buildsAfterWarmup, mgr.getArcLengthBuildCount(), "Toggling speedMode must reuse cached LUT");

        // Geometry change invalidates and rebuilds lazily on next sample of each touched segment
        k1.setPosition(new Vector3f(12f, 8f, 0f));
        mgr.setKeyframes(List.of(k0, k1, k2));
        mgr.sample(2f);
        mgr.sample(2.5f);
        assertEquals(buildsAfterWarmup + 1, mgr.getArcLengthBuildCount(), "Sampling segment 0 after geometry change rebuilds only segment 0 once");
        mgr.sample(5f);
        mgr.sample(6f);
        assertEquals(buildsAfterWarmup + 2, mgr.getArcLengthBuildCount(), "Sampling segment 1 after geometry change rebuilds only segment 1 once");
    }

    // 10. Random / forward / reverse sampling determinism
    @Test
    void t10_randomForwardReverseSamplingDeterminism() {
        TimelineModel model = newModel(20f);
        TimelineTrack track = new TimelineTrack("Cam 1", TrackType.CAMERA);
        model.addTrack(track);
        CustomPathClip clip = new CustomPathClip("Det", 0f, 10f);
        clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        CameraKeyframe k0 = kf(0f, 0f, 2f, 0f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        k0.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        CameraKeyframe k1 = kf(3f, 10f, 6f, 4f, 5f, 40f, 2f, 60f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        k1.setTimeEasing(CameraKeyframe.TimeEasing.EASE_OUT);
        CameraKeyframe k2 = kf(10f, 40f, 3f, -5f, -5f, 110f, 0f, 50f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        track.addCameraPathClip(clip);

        CameraTrackSampler trackSampler = new CameraTrackSampler();
        List<Float> times = new ArrayList<>();
        // Active clip interval is half-open [0, 10)
        for (int i = 0; i < 40; i++) {
            times.add(i * 0.25f);
        }

        List<CameraSample> forward = new ArrayList<>();
        for (float t : times) {
            forward.add(trackSampler.sampleSnapshot(track, List.of(), t).orElseThrow());
        }

        List<Float> reverseTimes = new ArrayList<>(times);
        Collections.reverse(reverseTimes);
        for (int i = 0; i < reverseTimes.size(); i++) {
            float t = reverseTimes.get(i);
            CameraSample expected = forward.get(times.size() - 1 - i);
            CameraSample actual = trackSampler.sampleSnapshot(track, List.of(), t).orElseThrow();
            assertSamplesEqual(expected, actual, "Reverse mismatch at t=" + t);
        }

        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < times.size(); i++) indices.add(i);
        Collections.shuffle(indices, new Random(42L));
        for (int idx : indices) {
            CameraSample expected = forward.get(idx);
            CameraSample actual = trackSampler.sampleSnapshot(track, List.of(), times.get(idx)).orElseThrow();
            assertSamplesEqual(expected, actual, "Random mismatch at t=" + times.get(idx));
        }
    }

    private void assertSamplesEqual(CameraSample a, CameraSample b, String msg) {
        assertNotNull(a, msg);
        assertNotNull(b, msg);
        assertEquals(a.position().x, b.position().x, 1e-5, msg);
        assertEquals(a.position().y, b.position().y, 1e-5, msg);
        assertEquals(a.position().z, b.position().z, 1e-5, msg);
        assertEquals(a.yaw(), b.yaw(), 1e-4f, msg);
        assertEquals(a.pitch(), b.pitch(), 1e-4f, msg);
        assertEquals(a.roll(), b.roll(), 1e-4f, msg);
        assertEquals(a.fov(), b.fov(), 1e-4f, msg);
    }

    // 11. Persistence round-trip + legacy backward compatibility
    @Test
    void t11_persistenceRoundTripAndLegacyBackwardCompatibility() {
        TimelineViewportState vp = new TimelineViewportState();
        TimelineModel model = new TimelineModel(vp, false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack track = new TimelineTrack("Cam Persist", TrackType.CAMERA);
        model.addTrack(track);
        CustomPathClip clip = new CustomPathClip("CustomPersist", 1f, 9f);
        clip.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        CameraKeyframe k0 = kf(1f, 1f, 2f, 3f, 0f, 15f, 0f, 70f, CameraKeyframe.SegmentPathType.BEZIER);
        k0.setTimeEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        CameraKeyframe k1 = kf(9f, 11f, 12f, 13f, 5f, 45f, 0f, 55f, CameraKeyframe.SegmentPathType.BEZIER);
        k1.setTimeEasing(CameraKeyframe.TimeEasing.EASE_OUT);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        track.addCameraPathClip(clip);

        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(model, vp);
        String json = TimelineModelPersistence.toCompactJson(dto);
        assertTrue(json.contains("UNIFORM_ARC_LENGTH"));
        assertTrue(json.contains("EASE_IN_OUT"));

        TimelineViewportState vpReload = new TimelineViewportState();
        TimelineModel reloaded = new TimelineModel(vpReload, false);
        reloaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), reloaded, vpReload);

        CustomPathClip reloadedClip = (CustomPathClip) reloaded.getTracks().get(0).getCameraPathClips().get(0);
        assertEquals(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH, reloadedClip.getSpeedMode());
        assertEquals(CameraKeyframe.TimeEasing.EASE_IN_OUT, reloadedClip.getKeyframes().get(0).getTimeEasing());
        assertEquals(CameraKeyframe.TimeEasing.EASE_OUT, reloadedClip.getKeyframes().get(1).getTimeEasing());

        // Simulate legacy JSON lacking customSpeedMode and cameraTimeEasing
        String legacyJson = json
                .replace("\"customSpeedMode\":\"UNIFORM_ARC_LENGTH\",", "")
                .replace(",\"customSpeedMode\":\"UNIFORM_ARC_LENGTH\"", "")
                .replace("\"cameraTimeEasing\":\"EASE_IN_OUT\",", "")
                .replace(",\"cameraTimeEasing\":\"EASE_IN_OUT\"", "")
                .replace("\"cameraTimeEasing\":\"EASE_OUT\",", "")
                .replace(",\"cameraTimeEasing\":\"EASE_OUT\"", "");
        TimelineViewportState vpLegacy = new TimelineViewportState();
        TimelineModel legacyLoaded = new TimelineModel(vpLegacy, false);
        legacyLoaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(legacyJson), legacyLoaded, vpLegacy);

        CustomPathClip legacyClip = (CustomPathClip) legacyLoaded.getTracks().get(0).getCameraPathClips().get(0);
        assertEquals(CustomPathClip.SpeedMode.ORIGINAL, legacyClip.getSpeedMode());
        assertEquals(CameraKeyframe.TimeEasing.LINEAR, legacyClip.getKeyframes().get(0).getTimeEasing());
        assertEquals(CameraKeyframe.TimeEasing.LINEAR, legacyClip.getKeyframes().get(1).getTimeEasing());
    }

    // 12. Default ORIGINAL + LINEAR behavior & Gizmo cancel zero-Undo/zero-Dirty safety
    @Test
    void t12_defaultOriginalLinearAndGizmoCancelZeroDirtySafety() {
        CustomPathClip defaultClip = new CustomPathClip("Default", 0f, 5f);
        assertEquals(CustomPathClip.SpeedMode.ORIGINAL, defaultClip.getSpeedMode());
        CameraKeyframe kf = kf(0f, 10f, 20f, 30f, 0f, 0f, 0f, 70f, CameraKeyframe.SegmentPathType.CATMULL_ROM);
        assertEquals(CameraKeyframe.TimeEasing.LINEAR, kf.getTimeEasing());

        TimelineModel model = newModel(10f);
        long revBefore = model.getEditRevision();

        // Arm pending gizmo drag, mutate position, then cancel via discardUncommittedGizmoEdit()
        CameraPathEditController ctrl = CameraPathEditController.getInstance();
        ctrl.armPendingKeyframeGizmoForTests(kf);
        assertTrue(ctrl.hasPendingGizmoUndoForTests());
        kf.setPosition(new Vector3f(99f, 88f, 77f));
        ctrl.discardUncommittedGizmoEdit();

        assertFalse(ctrl.hasPendingGizmoUndoForTests());
        assertEquals(new Vector3f(10f, 20f, 30f), kf.getPosition(), "Cancel must restore pre-drag position");
        assertFalse(history.canUndo(), "Cancel must produce 0 Undo entries");
        assertEquals(revBefore, model.getEditRevision(), "Cancel must not bump edit revision / dirty");

        // Zero-delta commit must also produce 0 Undo entries and 0 editRevision bump
        ctrl.armPendingKeyframeGizmoForTests(kf);
        ctrl.commitGizmoUndoTransaction(model);
        assertFalse(history.canUndo(), "Zero-delta drag must produce 0 Undo entries");
        assertEquals(revBefore, model.getEditRevision(), "Zero-delta drag must not bump edit revision / dirty");
    }
}
