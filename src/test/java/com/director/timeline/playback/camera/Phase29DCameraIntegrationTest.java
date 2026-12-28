package com.director.timeline.playback.camera;

import com.director.client.camera.PlayerCameraRecorder;
import com.director.client.renderer.CameraHudOverlayRenderer;
import com.director.client.renderer.CameraPathRenderer;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.camera.path.CameraLookAtTargetPicker;
import com.director.ui.properties.adapters.CameraClipPropertyClipboard;
import com.director.ui.timeline.commands.ConvertProceduralCameraToCustomCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-D: Camera System Integration Review & Final Stabilization regression suite.
 * <p>
 * Covers D-01 through D-08 using a 60-second 6-camera integration timeline
 * (0-8s Dolly, 8-20s Orbit, 20-30s Crane, 30-40s Follow, 40-50s Recorded, 50-60s Custom).
 */
class Phase29DCameraIntegrationTest {

    private TimelineCommandHistory history;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        PlayerCameraRecorder.cancelForProjectSwitch();
        CameraClipPropertyClipboard.clear();
        CameraLookAtTargetPicker.getInstance().cancel();
        CameraHudOverlayRenderer.setCompositionGuideMode(CameraHudOverlayRenderer.CompositionGuideMode.OFF);
        CameraPathRenderer.getInstance().setEnabled(true);
    }

    @AfterEach
    void tearDown() {
        PlayerCameraRecorder.cancelForProjectSwitch();
        CameraClipPropertyClipboard.clear();
        CameraLookAtTargetPicker.getInstance().cancel();
        CameraHudOverlayRenderer.setCompositionGuideMode(CameraHudOverlayRenderer.CompositionGuideMode.OFF);
        CameraPathRenderer.getInstance().setEnabled(false);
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
                                     CameraKeyframe.SegmentPathType type,
                                     CameraKeyframe.TimeEasing easing) {
        CameraKeyframe k = new CameraKeyframe("KF_" + time, time);
        k.setPosition(new Vector3f(x, y, z));
        k.setRotation(new Vector3f(pitch, yaw, roll));
        k.setFov(fov);
        k.setSegmentPathType(type);
        k.setTimeEasing(easing);
        return k;
    }

    private static RecordedPathClip makeRecordedShot(String name, float start, float duration, int frameCount) {
        List<RecordedPathClip.Frame> frames = new ArrayList<>(frameCount);
        for (int i = 0; i < frameCount; i++) {
            float u = i / (float) (frameCount - 1);
            float sec = u * duration;
            double x = 10.0 + u * 25.0;
            double y = 72.0 + Math.sin(u * Math.PI * 2.0) * 2.5;
            double z = -8.0 + Math.cos(u * Math.PI) * 6.0;
            // Smoothly crosses ±180° boundary
            float yaw = MathHelper.wrapDegrees(165f + u * 35f);
            float pitch = -8f + u * 16f;
            float fov = 72f - u * 12f;
            frames.add(new RecordedPathClip.Frame(sec, new Vec3d(x, y, z), yaw, pitch, fov));
        }
        return new RecordedPathClip(name, start, frames);
    }

    private record DemoScene(
            TimelineModel model,
            TimelineTrack cam1,
            TimelineTrack cam2,
            DollyPathClip dolly,
            OrbitPathClip orbit,
            CranePathClip crane,
            FollowPathClip follow,
            RecordedPathClip recorded,
            CustomPathClip custom,
            UUID heroActorId
    ) {}

    /**
     * Builds the 60-second Director Camera Integration Demo:
     * 0-8s Dolly (Cam 1), 8-20s Orbit (Cam 1), 20-30s Crane (Cam 2),
     * 30-40s Follow (Cam 2), 40-50s Recorded (Cam 1), 50-60s Custom (Cam 1).
     */
    private static DemoScene buildSixtySecondDemo() {
        TimelineModel model = newModel(60f);
        TimelineTrack cam1 = new TimelineTrack("Camera 1", TrackType.CAMERA);
        TimelineTrack cam2 = new TimelineTrack("Camera 2", TrackType.CAMERA);
        model.addTrack(cam1);
        model.addTrack(cam2);

        // 0-8s: Dolly pushing toward building
        DollyPathClip dolly = new DollyPathClip("Dolly_0_8", 0f, 8f);
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setStartPosition(new Vec3d(0, 68, -20));
        dolly.setDirectionMode(DollyPathClip.DirectionMode.FIXED_DIRECTION);
        dolly.setFixedDirection(new Vec3d(0, 0, 1));
        dolly.setDistance(18f);
        dolly.setEntryYaw(0f);
        dolly.setEntryPitch(-5f);
        dolly.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        dolly.setFovOverride(65f);
        cam1.addCameraPathClip(dolly);

        // 8-20s: Orbit around building
        OrbitPathClip orbit = new OrbitPathClip("Orbit_8_20", 8f, 20f, new Vec3d(0, 70, 10), 16f, 76f);
        orbit.setLookAt(new Vec3d(0, 70, 10));
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setStartAngle(0f);
        orbit.setEndAngle(240f);
        orbit.setClockwise(true);
        orbit.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        orbit.setKeepLevelHorizon(true);
        cam1.addCameraPathClip(orbit);

        // 20-30s: Crane ascending on Camera 2
        CranePathClip crane = new CranePathClip("Crane_20_30", 20f, 30f);
        crane.setAlignStartToCurrentPosition(false);
        crane.setStartPosition(new Vec3d(-12, 65, 10));
        crane.setHeightDelta(22f);
        crane.setEntryYaw(-90f);
        crane.setEntryPitch(12f);
        crane.setMotionEasing(CameraKeyframe.TimeEasing.EASE_OUT);
        crane.setFovOverride(70f);
        cam2.addCameraPathClip(crane);

        // 30-40s: Follow moving actor on Camera 2 (baked deterministic motion table)
        UUID heroActorId = UUID.randomUUID();
        FollowPathClip follow = new FollowPathClip("Follow_30_40", 30f, 40f);
        follow.bindEntity(heroActorId);
        follow.offset = new Vec3d(0, 2.5, -5.0);
        follow.local = true;
        follow.setSmoothing(0.25f);
        follow.put(0f, new Vec3d(0, 2.5, -5.0));
        follow.put(10f, new Vec3d(3.0, 3.0, -4.0));
        for (int i = 0; i <= 100; i++) {
            float sec = i * 0.1f;
            double x = sec * 2.0;
            double z = 10.0 + Math.sin(sec * 0.5) * 3.0;
            float yaw = MathHelper.wrapDegrees(170f + sec * 4f);
            follow.record(sec, new FollowPathClip.Target(
                    new Vec3d(x, 64.0, z),
                    new Vec3d(x, 65.62, z),
                    yaw));
        }
        cam2.addCameraPathClip(follow);

        // 40-50s: Recorded handheld walkthrough on Camera 1 (trimmed + smoothed)
        RecordedPathClip recorded = makeRecordedShot("Recorded_40_50", 40f, 12f, 121);
        recorded.trim(1f, 11f);
        recorded.smooth(0.3f);
        recorded.setEndTime(50f);
        recorded.dynamicFov = true;
        cam1.addCameraPathClip(recorded);

        // 50-60s: Custom panoramic finale on Camera 1 (Bezier + uniform arc length + keep level)
        CustomPathClip custom = new CustomPathClip("Custom_50_60", 50f, 60f);
        custom.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        custom.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_POSITION);
        custom.setLookAtPosition(new Vec3d(0, 72, 10));
        custom.setHorizonMode(CustomPathClip.HorizonMode.LEVEL_HORIZON);
        custom.addKeyframe(kf(50f, 35f, 76f, -10f, 0f, 160f, 10f, 68f,
                CameraKeyframe.SegmentPathType.BEZIER, CameraKeyframe.TimeEasing.EASE_IN_OUT));
        custom.addKeyframe(kf(55f, 20f, 84f, -24f, 0f, -170f, -8f, 60f,
                CameraKeyframe.SegmentPathType.BEZIER, CameraKeyframe.TimeEasing.EASE_IN_OUT));
        custom.addKeyframe(kf(60f, 0f, 92f, -35f, 0f, -140f, 0f, 55f,
                CameraKeyframe.SegmentPathType.BEZIER, CameraKeyframe.TimeEasing.LINEAR));
        cam1.addCameraPathClip(custom);

        return new DemoScene(model, cam1, cam2, dolly, orbit, crane, follow, recorded, custom, heroActorId);
    }

    private static void assertSamplesMatch(CameraSample expected, CameraSample actual, String context) {
        assertNotNull(expected, context + ": expected sample is null");
        assertNotNull(actual, context + ": actual sample is null");
        assertTrue(Double.isFinite(actual.position().x) && Double.isFinite(actual.position().y)
                && Double.isFinite(actual.position().z), context + ": non-finite position");
        assertTrue(Float.isFinite(actual.yaw()) && Float.isFinite(actual.pitch())
                && Float.isFinite(actual.roll()) && Float.isFinite(actual.fov()), context + ": non-finite optics");
        assertEquals(expected.position().x, actual.position().x, 1e-3, context + " X");
        assertEquals(expected.position().y, actual.position().y, 1e-3, context + " Y");
        assertEquals(expected.position().z, actual.position().z, 1e-3, context + " Z");
        assertEquals(0f, MathHelper.wrapDegrees(expected.yaw() - actual.yaw()), 0.05f, context + " Yaw");
        assertEquals(expected.pitch(), actual.pitch(), 0.05f, context + " Pitch");
        assertEquals(expected.roll(), actual.roll(), 0.05f, context + " Roll");
        assertEquals(expected.fov(), actual.fov(), 0.05f, context + " FOV");
    }

    // D-06: 60s 6-camera demo deterministic parity across forward, reverse, random, Program Preview, and Export at 24/30/60 FPS
    @Test
    void t01_sixtySecondSixCameraIntegrationDemoDeterministicConsistency() {
        DemoScene demo = buildSixtySecondDemo();
        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(demo.model());
        ctrl.setActiveCameraTrack(demo.cam1());

        // Representative timestamps covering 24/30/60 FPS + boundaries across Camera 1 shots
        List<Float> cam1Times = new ArrayList<>();
        for (int fps : new int[]{24, 30, 60}) {
            cam1Times.add(0f);
            cam1Times.add(Math.round(4f * fps) / (float) fps);   // Dolly mid
            cam1Times.add(Math.round(14f * fps) / (float) fps);  // Orbit mid
            cam1Times.add(Math.round(45f * fps) / (float) fps);  // Recorded mid
            cam1Times.add(Math.round(55f * fps) / (float) fps);  // Custom mid
            cam1Times.add(60f);
        }
        cam1Times.add(8f);
        cam1Times.add(20f);
        cam1Times.add(40f);
        cam1Times.add(50f);

        // 1. Export baseline (forward)
        List<CameraSample> exportBaseline = new ArrayList<>();
        for (float t : cam1Times) {
            Optional<CameraSample> s = ctrl.resolveExportSample(t);
            assertTrue(s.isPresent(), "Expected export sample at t=" + t);
            exportBaseline.add(s.get());
        }

        // 2. Reverse order export query
        for (int i = cam1Times.size() - 1; i >= 0; i--) {
            float t = cam1Times.get(i);
            CameraSample actual = ctrl.resolveExportSample(t).orElse(null);
            assertSamplesMatch(exportBaseline.get(i), actual, "Reverse export @ t=" + t);
        }

        // 3. Random order + Program Preview live parity
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < cam1Times.size(); i++) order.add(i);
        Collections.shuffle(order, new Random(202629L));

        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
        for (int idx : order) {
            float t = cam1Times.get(idx);
            demo.model().setCurrentTime(t);
            ctrl.updateOwnerAndSample();
            CameraSample live = CameraRuntime.getInstance().getCurrentSample();
            assertSamplesMatch(exportBaseline.get(idx), live, "Program Preview @ t=" + t);
        }

        // 4. Switch active track to Camera 2 (Crane 20-30s + Follow 30-40s) and verify forward/reverse/export parity
        ctrl.setActiveCameraTrack(demo.cam2());
        float[] cam2Times = {0f, 20f, 25f, 30f, 35f, 40f, 60f};
        List<CameraSample> cam2Export = new ArrayList<>();
        for (float t : cam2Times) {
            Optional<CameraSample> s = ctrl.resolveExportSample(t);
            assertTrue(s.isPresent(), "Expected Cam2 export sample at t=" + t);
            cam2Export.add(s.get());
        }
        for (int i = cam2Times.length - 1; i >= 0; i--) {
            demo.model().setCurrentTime(cam2Times[i]);
            ctrl.updateOwnerAndSample();
            assertSamplesMatch(cam2Export.get(i), CameraRuntime.getInstance().getCurrentSample(),
                    "Cam2 Program Preview reverse @ t=" + cam2Times[i]);
        }
        // Keep-level horizon on Custom shot must force Roll == 0
        ctrl.setActiveCameraTrack(demo.cam1());
        CameraSample customMid = ctrl.resolveExportSample(55f).orElseThrow();
        assertEquals(0f, customMid.roll(), 1e-4f, "KEEP_LEVEL Custom shot must keep roll at 0");
    }

    // D-02: Multi-track gaps, disabled clips, muted/locked tracks, and in-place conversion + Undo/Redo
    @Test
    void t02_multiTrackEditingGapsDisabledMutedLockedAndUndoRedo() {
        DemoScene demo = buildSixtySecondDemo();
        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(demo.model());
        ctrl.setActiveCameraTrack(demo.cam1());

        // Gap between 20s and 40s on Cam1 holds deterministic predecessor pose in Export/Program Preview
        CameraSample atOrbitEnd = ctrl.resolveExportSample(20f).orElseThrow();
        CameraSample inGap = ctrl.resolveExportSample(30f).orElseThrow();
        assertSamplesMatch(atOrbitEnd, inGap, "Uncovered gap 20..40s must hold Orbit end pose");

        // Muted track yields empty export sample
        demo.cam1().setMuted(true);
        assertTrue(ctrl.resolveExportSample(10f).isEmpty(), "Muted camera track must produce empty export sample");
        demo.cam1().setMuted(false);

        // Locked track still plays and exports normally
        demo.cam1().setLocked(true);
        assertTrue(ctrl.resolveExportSample(10f).isPresent(), "Locked camera track must remain playable/exportable");
        demo.cam1().setLocked(false);

        // Disabled clip is skipped cleanly
        demo.dolly().setEnabled(false);
        ctrl.onKeyframeChanged();
        CameraSample preFirst = ctrl.resolveExportSample(4f).orElseThrow();
        CameraSample orbitStart = ctrl.resolveExportSample(8f).orElseThrow();
        assertSamplesMatch(orbitStart, preFirst, "When Dolly is disabled, 4s must hold Orbit start pose");
        demo.dolly().setEnabled(true);
        ctrl.onKeyframeChanged();

        // In-place conversion of Orbit -> Custom + Undo/Redo preserves exact clip list & sampling
        CameraSample beforeConvert = ctrl.resolveExportSample(14f).orElseThrow();
        var convertCmd = new ConvertProceduralCameraToCustomCommand(demo.model(), demo.cam1(), demo.orbit());
        assertEquals(com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED, history.executeCommand(convertCmd));
        assertFalse(demo.cam1().getCameraPathClips().contains(demo.orbit()));
        assertTrue(ctrl.resolveExportSample(14f).isPresent());

        assertTrue(history.undo());
        assertTrue(demo.cam1().getCameraPathClips().contains(demo.orbit()));
        assertSamplesMatch(beforeConvert, ctrl.resolveExportSample(14f).orElseThrow(), "Undo conversion restores exact Orbit sample");

        assertTrue(history.redo());
        assertFalse(demo.cam1().getCameraPathClips().contains(demo.orbit()));
    }

    // D-03: Camera + Actor synergy (moving target, missing/despawned fallback, deterministic same-time sync)
    @Test
    void t03_cameraActorSynergyMovingTurningAndMissingTargetFallback() {
        UUID actorId = UUID.randomUUID();
        TimelineTrack track = new TimelineTrack("ActorCam", TrackType.CAMERA);

        CustomPathClip lookAtActor = new CustomPathClip("LookHero", 0f, 10f);
        lookAtActor.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_ACTOR);
        lookAtActor.setLookAtActorId(actorId);
        lookAtActor.setHorizonMode(CustomPathClip.HorizonMode.LEVEL_HORIZON);
        lookAtActor.addKeyframe(kf(0f, 0f, 68f, 0f, 0f, 0f, 0f, 70f,
                CameraKeyframe.SegmentPathType.LINEAR, CameraKeyframe.TimeEasing.LINEAR));
        lookAtActor.addKeyframe(kf(10f, 0f, 68f, 0f, 0f, 0f, 0f, 70f,
                CameraKeyframe.SegmentPathType.LINEAR, CameraKeyframe.TimeEasing.LINEAR));
        track.addCameraPathClip(lookAtActor);

        // Moving actor visible on [0, 6s], despawned/missing on (6s, 10s]
        CameraTrackSampler sampler = new CameraTrackSampler(() -> 70f, (id, t) -> {
            if (!actorId.equals(id) || t > 6.0f) return null;
            return new Vec3d(Math.sin(t) * 10.0, 68.0, Math.cos(t) * 10.0);
        });
        sampler.setCameraTrack(track);

        CameraSample t1a = sampler.sampleSnapshot(track, List.of(), 2.0f).orElseThrow();
        CameraSample t1b = sampler.sampleSnapshot(track, List.of(), 2.0f).orElseThrow();
        assertSamplesMatch(t1a, t1b, "Dynamic actor target sampling must be deterministic");

        // At t=0 actor is at (0, 68, +10) -> yaw ≈ 0°; at t=PI/2 actor is at (+10, 68, 0) -> yaw ≈ -90°
        CameraSample atZero = sampler.sampleSnapshot(track, List.of(), 0f).orElseThrow();
        assertEquals(0f, MathHelper.wrapDegrees(atZero.yaw()), 0.5f);
        CameraSample atHalfPi = sampler.sampleSnapshot(track, List.of(), (float) (Math.PI * 0.5)).orElseThrow();
        assertEquals(-90f, MathHelper.wrapDegrees(atHalfPi.yaw()), 1.0f);

        // Missing/despawned actor at t=8s must degrade safely with finite orientation (no NaN/exception)
        CameraSample missing = sampler.sampleSnapshot(track, List.of(), 8.0f).orElseThrow();
        assertTrue(Float.isFinite(missing.yaw()) && Float.isFinite(missing.pitch()) && Float.isFinite(missing.roll()));
        assertEquals(0f, missing.roll(), 1e-4f);
    }

    // D-05: Overlay isolation in Program Preview & composition guide non-dirty guarantee
    @Test
    void t04_programPreviewOverlayIsolationAndCompositionGuideNonDirty() {
        DemoScene demo = buildSixtySecondDemo();
        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(demo.model());
        ctrl.setActiveCameraTrack(demo.cam1());

        CameraPathRenderer.getInstance().setEnabled(true);
        assertTrue(CameraPathRenderer.getInstance().shouldRenderEditingOverlay(),
                "Editing overlay should be allowed in FREE_EDIT");

        long editRevBefore = demo.model().getEditRevision();
        ctrl.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
        assertFalse(CameraPathRenderer.getInstance().shouldRenderEditingOverlay(),
                "Editing overlay must be suppressed in PROGRAM_PREVIEW");

        // Cycling composition guide must not dirty the TimelineModel
        CameraHudOverlayRenderer.cycleCompositionGuideMode();
        CameraHudOverlayRenderer.cycleCompositionGuideMode();
        assertEquals(editRevBefore, demo.model().getEditRevision(),
                "Composition guide toggle and Program Preview must not dirty the project");
    }

    // D-01-F1 / D-01-F2 / D-08: Clipboard no-op guard & cross-project static leak cleanup
    @Test
    void t05_clipboardNoOpGuardAndCrossProjectLeakPrevention() {
        TimelineModel projectA = newModel(20f);
        TimelineTrack trackA = new TimelineTrack("CamA", TrackType.CAMERA);
        projectA.addTrack(trackA);
        CustomPathClip srcA = new CustomPathClip("SrcA", 0f, 5f);
        UUID actorInProjectA = UUID.randomUUID();
        srcA.setFovOverride(52f);
        srcA.setLookAtActorId(actorInProjectA);
        srcA.setMotionEasing(CameraKeyframe.TimeEasing.EASE_IN_OUT);
        srcA.setKeepLevelHorizon(true);
        srcA.setSpeedMode(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH);
        srcA.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_ACTOR);
        trackA.addCameraPathClip(srcA);

        CustomPathClip dstA = new CustomPathClip("DstA", 6f, 12f);
        trackA.addCameraPathClip(dstA);

        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(projectA);

        // First paste changes target and returns true
        CameraClipPropertyClipboard.copyFrom(srcA);
        assertTrue(CameraClipPropertyClipboard.hasData());
        assertTrue(CameraClipPropertyClipboard.pasteTo(dstA), "First paste with differing properties must return true");
        assertEquals(52f, dstA.getFovOverride());
        assertEquals(actorInProjectA, dstA.getLookAtActorId());
        assertEquals(CustomPathClip.SpeedMode.UNIFORM_ARC_LENGTH, dstA.getSpeedMode());

        // Immediate repeat paste is a true no-op and must return false (no empty Undo / Dirty)
        assertFalse(CameraClipPropertyClipboard.pasteTo(dstA), "Identical repeat paste must return false (no-op)");

        // Direct switch from Project A to Project B must clear clipboard, recorder, picker, and overlay cache
        TimelineModel projectB = newModel(20f);
        TimelineTrack trackB = new TimelineTrack("CamB", TrackType.CAMERA);
        projectB.addTrack(trackB);
        ctrl.init(projectB);
        assertFalse(CameraClipPropertyClipboard.hasData(),
                "Switching directly to Project B must clear CameraClipPropertyClipboard to prevent dangling actor UUIDs");

        // Detach to null also clears clipboard
        CameraClipPropertyClipboard.copyFrom(srcA);
        assertTrue(CameraClipPropertyClipboard.hasData());
        ctrl.init(null);
        assertFalse(CameraClipPropertyClipboard.hasData(),
                "Detaching model must clear CameraClipPropertyClipboard");
    }

    // D-07: Long-session high-frequency seeks, repeated project switches, and repeated record/cancel stability
    @Test
    void t06_longSessionHighFrequencySeekAndProjectSwitchStability() {
        DemoScene demoA = buildSixtySecondDemo();
        DemoScene demoB = buildSixtySecondDemo();
        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(demoA.model());
        ctrl.setActiveCameraTrack(demoA.cam1());

        Random rng = new Random(202609L);
        long startNanos = System.nanoTime();
        for (int i = 0; i < 2000; i++) {
            float t = rng.nextFloat() * 60f;
            Optional<CameraSample> s = ctrl.resolveExportSample(t);
            assertTrue(s.isPresent(), "Sample must remain valid at seek #" + i + " t=" + t);
            assertTrue(Double.isFinite(s.get().position().lengthSquared()));
            assertTrue(Float.isFinite(s.get().yaw()) && Float.isFinite(s.get().pitch()) && Float.isFinite(s.get().fov()));
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(elapsedMs < 5000L, "2000 high-frequency seeks should stay fast, took " + elapsedMs + "ms");

        // 50 repeated project switches + record/cancel cycles leave zero residual state
        for (int i = 0; i < 50; i++) {
            DemoScene cur = (i % 2 == 0) ? demoA : demoB;
            ctrl.init(cur.model());
            PlayerCameraRecorder.request(cur.model(), cur.cam1(), history, false);
            PlayerCameraRecorder.cancel(null);
            assertFalse(PlayerCameraRecorder.active());
            assertEquals(0, PlayerCameraRecorder.bufferedSampleCount());
        }
        ctrl.init(null);
        assertFalse(PlayerCameraRecorder.active());
        assertFalse(CameraClipPropertyClipboard.hasData());
    }

    // D-08: Full 60s 6-camera project persistence round-trip & sampling parity
    @Test
    void t07_sixtySecondSixCameraFullPersistenceRoundTripAndSamplingParity() {
        DemoScene demo = buildSixtySecondDemo();
        TimelineCameraController ctrl = TimelineCameraController.getInstance();
        ctrl.init(demo.model());
        ctrl.setActiveCameraTrack(demo.cam2()); // Non-default active track must persist too

        float[] checkTimes = {0f, 4f, 8f, 14f, 20f, 25f, 30f, 35f, 40f, 45f, 50f, 55f, 60f};
        List<CameraSample> cam1Before = new ArrayList<>();
        List<CameraSample> cam2Before = new ArrayList<>();
        ctrl.setActiveCameraTrack(demo.cam1());
        for (float t : checkTimes) cam1Before.add(ctrl.resolveExportSample(t).orElseThrow());
        ctrl.setActiveCameraTrack(demo.cam2());
        for (float t : checkTimes) cam2Before.add(ctrl.resolveExportSample(t).orElseThrow());

        TimelineViewportState vpSave = new TimelineViewportState();
        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(demo.model(), vpSave));
        TimelineViewportState vpReload = new TimelineViewportState();
        TimelineModel restored = newModel(60f);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), restored, vpReload);
        assertNotNull(restored);
        assertEquals(demo.cam2().getId(), restored.getActiveCameraTrackId(), "Active camera track ID must persist");

        ctrl.init(restored);
        assertNotNull(ctrl.getActiveCameraTrack());
        assertEquals(demo.cam2().getId(), ctrl.getActiveCameraTrack().getId(),
                "Controller must restore persisted active camera track");

        TimelineTrack restoredCam1 = restored.getTracks().stream()
                .filter(t -> t.getType() == TrackType.CAMERA && "Camera 1".equals(t.getName()))
                .findFirst().orElseThrow();
        TimelineTrack restoredCam2 = restored.getTracks().stream()
                .filter(t -> t.getType() == TrackType.CAMERA && "Camera 2".equals(t.getName()))
                .findFirst().orElseThrow();

        // Verify all 6 camera types survived round-trip
        assertEquals(4, restoredCam1.getCameraPathClips().size());
        assertEquals(2, restoredCam2.getCameraPathClips().size());

        ctrl.setActiveCameraTrack(restoredCam1);
        for (int i = 0; i < checkTimes.length; i++) {
            assertSamplesMatch(cam1Before.get(i), ctrl.resolveExportSample(checkTimes[i]).orElseThrow(),
                    "Restored Cam1 @ t=" + checkTimes[i]);
        }
        ctrl.setActiveCameraTrack(restoredCam2);
        for (int i = 0; i < checkTimes.length; i++) {
            assertSamplesMatch(cam2Before.get(i), ctrl.resolveExportSample(checkTimes[i]).orElseThrow(),
                    "Restored Cam2 @ t=" + checkTimes[i]);
        }
    }
}
