package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.playback.camera.TimelineCameraController.CameraWorkMode;
import com.director.ui.timeline.commands.AddPathClipCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-A.2 Regression Suite:
 * Static sample provenance validation, Program Preview mode, and multi-camera sampling consistency.
 */
class Phase29A2CameraProgramPreviewTest {

    private final TimelineCameraController controller = TimelineCameraController.getInstance();

    @AfterEach
    void tearDown() {
        controller.onTimelineUiClosed();
        controller.init(null);
        CameraRuntime.getInstance().reset();
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setDuration(duration);
        return m;
    }

    private static CustomPathClip customClip(String name, float start, float end,
                                             Vector3f p0, Vector3f r0, float fov0,
                                             Vector3f p1, Vector3f r1, float fov1) {
        CustomPathClip clip = new CustomPathClip(name, start, end);
        CameraKeyframe k0 = new CameraKeyframe(name + "_0", start);
        k0.setPosition(p0);
        k0.setRotation(r0);
        k0.setFov(fov0);
        k0.setNearPlane(0.15f);
        k0.setFarPlane(800f);
        k0.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);

        CameraKeyframe k1 = new CameraKeyframe(name + "_1", end);
        k1.setPosition(p1);
        k1.setRotation(r1);
        k1.setFov(fov1);
        k1.setNearPlane(0.15f);
        k1.setFarPlane(800f);
        k1.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);

        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        return clip;
    }

    private static float angleDeltaDeg(float a, float b) {
        float d = (a - b) % 360f;
        if (d > 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return Math.abs(d);
    }

    private static void assertSamplesMatch(CameraSample expected, CameraSample actual, String ctx) {
        assertNotNull(expected, "expected null: " + ctx);
        assertNotNull(actual, "actual null: " + ctx);
        assertEquals(expected.position().x, actual.position().x, 1e-3, "pos.x " + ctx);
        assertEquals(expected.position().y, actual.position().y, 1e-3, "pos.y " + ctx);
        assertEquals(expected.position().z, actual.position().z, 1e-3, "pos.z " + ctx);
        assertTrue(angleDeltaDeg(expected.yaw(), actual.yaw()) <= 1e-2f,
                "yaw mismatch " + ctx + ": " + expected.yaw() + " vs " + actual.yaw());
        assertEquals(expected.pitch(), actual.pitch(), 1e-2f, "pitch " + ctx);
        assertTrue(angleDeltaDeg(expected.roll(), actual.roll()) <= 1e-2f,
                "roll mismatch " + ctx + ": " + expected.roll() + " vs " + actual.roll());
        assertEquals(expected.fov(), actual.fov(), 1e-2f, "fov " + ctx);
        assertEquals(expected.nearPlane(), actual.nearPlane(), 1e-3f, "near " + ctx);
        assertEquals(expected.farPlane(), actual.farPlane(), 1e-2f, "far " + ctx);
    }

    @Test
    void t01_twoWorkModesGapBehaviorAndExportMatch() {
        TimelineModel model = newModel(15f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        cam.addCameraPathClip(customClip("A", 2f, 5f,
                new Vector3f(0f, 64f, 0f), new Vector3f(5f, 179f, 12f), 55f,
                new Vector3f(10f, 66f, 0f), new Vector3f(-5f, -179f, -12f), 75f));
        cam.addCameraPathClip(customClip("B", 8f, 11f,
                new Vector3f(20f, 70f, 0f), new Vector3f(0f, 90f, 8f), 85f,
                new Vector3f(30f, 72f, 0f), new Vector3f(10f, 120f, 15f), 105f));
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);
        assertEquals(CameraWorkMode.FREE_EDIT, controller.getWorkMode());

        // FREE_EDIT: leading gap releases to PLAYER; trailing gap holds last clip end frame until user moves
        model.setPlaying(true);
        model.setCurrentTime(1.0f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        model.setCurrentTime(13.0f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(30.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
        model.setPlaying(false);

        // PROGRAM_PREVIEW: leading, mid, trailing gaps, scrub, pause & reverse jump match export exactly
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);
        assertTrue(controller.isProgramPreviewMode());
        float[] probes = {0.5f, 2.0f, 3.5f, 6.5f, 9.5f, 13.0f, 1.0f};
        for (float t : probes) {
            model.setPlaying(true);
            model.setCurrentTime(t);
            controller.updateOwnerAndSample();
            assertTrue(CameraRuntime.getInstance().isTimelineOwner(), "Program preview owns camera @" + t);
            assertFalse(controller.isProgramPreviewUnavailable());
            CameraSample previewSample = CameraRuntime.getInstance().getCurrentSample();

            CameraSample exportQuery = controller.resolveExportSample(t).orElseThrow();
            assertSamplesMatch(exportQuery, previewSample, "programPreview vs resolveExport @" + t);

            // Scrubbing in PROGRAM_PREVIEW also matches export
            model.setPlaying(false);
            model.setScrubbing(true);
            model.setCurrentTime(t);
            controller.updateScrubbing(t);
            assertSamplesMatch(exportQuery, CameraRuntime.getInstance().getCurrentSample(), "scrub @" + t);
            model.setScrubbing(false);
            controller.endScrubbing(t);
            assertSamplesMatch(exportQuery, CameraRuntime.getInstance().getCurrentSample(), "paused @" + t);
        }
    }

    @Test
    void t02_crossTrackProvenanceIsolation() {
        TimelineModel model = newModel(15f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(customClip("ClipA", 0f, 5f,
                new Vector3f(10f, 64f, 0f), new Vector3f(0f, 0f, 5f), 60f,
                new Vector3f(20f, 64f, 0f), new Vector3f(0f, 0f, 5f), 60f));
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        CustomPathClip clipB = customClip("ClipB", 0f, 5f,
                new Vector3f(100f, 80f, 0f), new Vector3f(0f, 180f, -10f), 95f,
                new Vector3f(120f, 80f, 0f), new Vector3f(0f, 180f, -10f), 95f);
        clipB.setEnabled(false); // Disabled so B cannot sample deterministically
        camB.addCameraPathClip(clipB);

        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);
        controller.setActiveCameraTrack(camA);

        // Play CamA to populate live provenance
        model.setPlaying(true);
        model.setCurrentTime(4.9f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(19.8, CameraRuntime.getInstance().getCurrentSample().position().x, 0.2);

        // Switch active track to CamB and stop right at 5.0s -> MUST NOT inherit CamA's sample
        controller.setActiveCameraTrack(camB);
        model.setCurrentTime(5.0f);
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(),
                "Track B must NEVER retain Track A's stale live sample");
    }

    @Test
    void t03_deterministicClipEndRetentionPrecision() {
        TimelineModel model = newModel(15f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip clip = customClip("Shot", 0f, 5f,
                new Vector3f(0f, 64f, 0f), new Vector3f(0f, 45f, 10f), 65f,
                new Vector3f(50f, 74f, 0f), new Vector3f(15f, 90f, 20f), 95f);
        cam.addCameraPathClip(clip);
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);

        model.setPlaying(true);
        model.setCurrentTime(4.98f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());

        // Stop right at endTime 5.0s -> retains exact deterministic end pose (pos=50, y=74, roll=20, fov=95)
        model.setCurrentTime(5.0f);
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        CameraSample retained = CameraRuntime.getInstance().getCurrentSample();
        assertEquals(50.0, retained.position().x, 0.05);
        assertEquals(74.0, retained.position().y, 0.05);
        assertEquals(20f, retained.roll(), 0.1f);
        assertEquals(95f, retained.fov(), 0.1f);

        // Stopping past clip end (5.2s) -> holds deterministic end pose (x=50, fov=95), never stale mid frame
        model.setPlaying(true);
        model.setCurrentTime(2.5f);
        controller.startPlayback();
        model.setCurrentTime(5.2f);
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(50.0, CameraRuntime.getInstance().getCurrentSample().position().x, 0.05);
        assertEquals(95f, CameraRuntime.getInstance().getCurrentSample().fov(), 0.1f);
    }

    @Test
    void t04_programPreviewUnavailableFallbackAndNoStaleReuse() {
        TimelineModel model = newModel(10f);
        TimelineTrack emptyCam = new TimelineTrack("EmptyCam", TrackType.CAMERA);
        model.addTrack(emptyCam);

        controller.init(model);
        controller.setActiveCameraTrack(emptyCam);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);

        model.setPlaying(true);
        model.setCurrentTime(3.0f);
        controller.updateOwnerAndSample();

        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        assertTrue(controller.isProgramPreviewUnavailable(),
                "Program preview must report unavailable when no camera shot can be resolved");
    }

    @Test
    void t05_modeToggleControlRecoveryAndNoDirtyFlag() {
        TimelineModel model = newModel(10f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        cam.addCameraPathClip(customClip("A", 3f, 6f,
                new Vector3f(5f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f,
                new Vector3f(15f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f));
        model.addTrack(cam);
        model.setCurrentTime(1.0f); // Leading gap

        var changeEvents = new java.util.concurrent.atomic.AtomicInteger();
        model.addModelChangeListener(reason -> changeEvents.incrementAndGet());

        controller.init(model);
        controller.setActiveCameraTrack(cam);
        assertEquals(0, changeEvents.get());

        // Enter PROGRAM_PREVIEW at leading gap -> takes ownership at Clip A start, zero model mutations/dirty
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(5.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
        assertEquals(0, changeEvents.get(), "Switching to PROGRAM_PREVIEW must NOT fire model change / dirty");

        // Exit back to FREE_EDIT -> releases ownership back to PLAYER, zero model mutations/dirty
        controller.setWorkMode(CameraWorkMode.FREE_EDIT);
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(),
                "Exiting PROGRAM_PREVIEW in a gap must restore free-edit PLAYER ownership");
        assertEquals(0, changeEvents.get(), "Switching back to FREE_EDIT must NOT fire model change / dirty");
    }

    @Test
    void t06_projectSwitchAndUiCloseResetWorkMode() {
        TimelineModel projA = newModel(10f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(customClip("A", 0f, 10f,
                new Vector3f(1f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f,
                new Vector3f(1f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f));
        projA.addTrack(camA);

        controller.init(projA);
        controller.setActiveCameraTrack(camA);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);
        assertTrue(controller.isProgramPreviewMode());

        // Switch A -> B resets mode to FREE_EDIT
        TimelineModel projB = newModel(10f);
        controller.init(projB);
        assertEquals(CameraWorkMode.FREE_EDIT, controller.getWorkMode());
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());

        // Switch B -> A and close Director UI resets mode to FREE_EDIT
        controller.init(projA);
        controller.setActiveCameraTrack(camA);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);
        controller.onTimelineUiClosed();
        assertEquals(CameraWorkMode.FREE_EDIT, controller.getWorkMode());
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }

    @Test
    void t07_recordingExitsProgramPreview() {
        TimelineModel model = newModel(10f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        cam.addCameraPathClip(customClip("A", 0f, 10f,
                new Vector3f(5f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f,
                new Vector3f(5f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f));
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);
        assertTrue(controller.isProgramPreviewMode());
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());

        controller.exitProgramPreviewForRecording();
        assertEquals(CameraWorkMode.FREE_EDIT, controller.getWorkMode());
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }

    @Test
    void t08_exportSaveAndRestorePreservesWorkMode() {
        TimelineModel model = newModel(10f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        cam.addCameraPathClip(customClip("A", 2f, 8f,
                new Vector3f(0f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f,
                new Vector3f(10f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f));
        model.addTrack(cam);
        model.setCurrentTime(1.0f);

        controller.init(model);
        controller.setActiveCameraTrack(cam);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);

        var saved = controller.saveStateForExport();
        assertEquals(CameraWorkMode.PROGRAM_PREVIEW, saved.workMode());

        // Simulate export applying frame and then completing/cancelling
        controller.applySampleForExport(5.0f);
        controller.setWorkMode(CameraWorkMode.FREE_EDIT);
        controller.restoreStateAfterExport(saved);

        assertEquals(CameraWorkMode.PROGRAM_PREVIEW, controller.getWorkMode(),
                "Export restore must preserve prior PROGRAM_PREVIEW mode");
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
    }

    @Test
    void t09_multiTrackRelativeChainsFullParameterConsistency() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(customClip("CustomA", 0f, 4f,
                new Vector3f(0f, 64f, 0f), new Vector3f(5f, 175f, 15f), 60f,
                new Vector3f(4f, 64f, 0f), new Vector3f(5f, -175f, 15f), 60f));

        DollyPathClip dolly = new DollyPathClip("DollyA", 4f, 8f);
        dolly.setDistance(6f);
        dolly.setAlignStartToCurrentPosition(true);
        dolly.setFovOverride(75f);
        camA.addCameraPathClip(dolly);

        CranePathClip crane = new CranePathClip("CraneA", 8f, 12f);
        crane.setHeightDelta(5f);
        crane.setAlignStartToCurrentPosition(true);
        crane.setFovOverride(85f);
        camA.addCameraPathClip(crane);

        OrbitPathClip orbit = new OrbitPathClip("OrbitA", 12f, 16f, new Vec3d(10, 69, 0), 4f, 69f);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orbit.setFovOverride(95f);
        camA.addCameraPathClip(orbit);

        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        camB.addCameraPathClip(customClip("CustomB", 0f, 10f,
                new Vector3f(50f, 70f, 0f), new Vector3f(-10f, 90f, -12f), 50f,
                new Vector3f(60f, 70f, 0f), new Vector3f(-10f, 90f, -12f), 50f));
        DollyPathClip dollyB = new DollyPathClip("DollyB", 10f, 18f);
        dollyB.setDistance(8f);
        dollyB.setAlignStartToCurrentPosition(true);
        dollyB.setFovOverride(110f);
        camB.addCameraPathClip(dollyB);

        // Multi-track cuts (including same-timestamp cut at 10.0s where camA wins)
        camA.setCameraCutTimes(List.of(0f, 10f));
        camB.setCameraCutTimes(List.of(10f, 14f));

        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);
        controller.setActiveCameraTrack(camA);

        float[] times = {1f, 3.5f, 5f, 9f, 10.5f, 13f, 15f, 17f};
        CameraSample[] baseline = new CameraSample[times.length];
        for (int i = 0; i < times.length; i++) {
            baseline[i] = controller.resolveExportSample(times[i]).orElseThrow();
            controller.applySampleForExport(times[i]);
            assertSamplesMatch(baseline[i], CameraRuntime.getInstance().getCurrentSample(), "export @" + times[i]);
        }

        // Reverse & seeded random sampling match baseline exactly (including Roll, Yaw wrap, FOV)
        for (int i = times.length - 1; i >= 0; i--) {
            assertSamplesMatch(baseline[i], controller.resolveExportSample(times[i]).orElseThrow(), "rev @" + times[i]);
        }
        Random rng = new Random(20260209L);
        for (int k = 0; k < 40; k++) {
            int idx = rng.nextInt(times.length);
            assertSamplesMatch(baseline[idx], controller.resolveExportSample(times[idx]).orElseThrow(), "rnd @" + times[idx]);
        }

        // Cut move / delete & track mute / restore & Undo/Redo (at 10.5s camB is inside DollyB with fov=110)
        camA.setMuted(true);
        assertEquals(110f, controller.resolveExportSample(10.5f).orElseThrow().fov(), 1e-2f);
        camA.setMuted(false);
        assertSamplesMatch(baseline[4], controller.resolveExportSample(10.5f).orElseThrow(), "unmute restore");

        // Undo/Redo adding a clip on camB restores exact sampling
        TimelineCommandHistory history = new TimelineCommandHistory();
        CustomPathClip extra = customClip("ExtraB", 18f, 20f,
                new Vector3f(80f, 70f, 0f), new Vector3f(0f, 0f, 0f), 40f,
                new Vector3f(82f, 70f, 0f), new Vector3f(0f, 0f, 0f), 40f);
        history.executeCommand(new AddPathClipCommand(model, camB, extra));
        assertEquals(40f, controller.resolveExportSample(19f).orElseThrow().fov(), 1e-2f);
        history.undo();
        assertEquals(110f, controller.resolveExportSample(19f).orElseThrow().fov(), 1e-2f);
        history.redo();
        assertEquals(40f, controller.resolveExportSample(19f).orElseThrow().fov(), 1e-2f);
    }

    @Test
    void t10_offlineQueryOnTrackBDoesNotPolluteTrackAPlayback() {
        TimelineModel model = newModel(15f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(customClip("A", 0f, 15f,
                new Vector3f(0f, 64f, 0f), new Vector3f(0f, 0f, 0f), 65f,
                new Vector3f(150f, 64f, 0f), new Vector3f(0f, 0f, 0f), 65f));

        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        camB.addCameraPathClip(customClip("B0", 0f, 5f,
                new Vector3f(500f, 80f, 0f), new Vector3f(0f, 90f, 0f), 100f,
                new Vector3f(510f, 80f, 0f), new Vector3f(0f, 90f, 0f), 100f));
        DollyPathClip dollyB = new DollyPathClip("DollyB", 5f, 12f);
        dollyB.setDistance(10f);
        dollyB.setAlignStartToCurrentPosition(true);
        dollyB.setFovOverride(120f);
        camB.addCameraPathClip(dollyB);
        camB.setCameraCutTimes(List.of(6f));

        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);
        controller.setActiveCameraTrack(camA);

        // Start playing CamA at t=2.0s
        model.setPlaying(true);
        model.setCurrentTime(2.0f);
        controller.startPlayback();

        boolean ownerBefore = CameraRuntime.getInstance().isTimelineOwner();
        CameraSample sampleBefore = CameraRuntime.getInstance().getCurrentSample();
        TimelineTrack activeBefore = controller.getActiveCameraTrack();
        boolean allowRuntimeBefore = controller.sampler().allowsRuntimeSeed();

        // Offline query into Track B's relative Dolly at t=8.0s
        CameraSample bExport = controller.resolveExportSample(8.0f).orElseThrow();
        assertEquals(120f, bExport.fov(), 1e-2f);
        CameraSample bSnap = controller.sampleSnapshot(8.0f).orElseThrow();
        assertEquals(120f, bSnap.fov(), 1e-2f);

        // Live state for Track A must be 100% untouched
        assertEquals(ownerBefore, CameraRuntime.getInstance().isTimelineOwner());
        assertSamplesMatch(sampleBefore, CameraRuntime.getInstance().getCurrentSample(), "live sample untouched");
        assertSame(activeBefore, controller.getActiveCameraTrack());
        assertEquals(allowRuntimeBefore, controller.sampler().allowsRuntimeSeed());

        // Next playback frame on Track A at t=3.0s must advance smoothly on Track A
        model.setCurrentTime(3.0f);
        controller.updateOwnerAndSample();
        CameraSample nextFrame = CameraRuntime.getInstance().getCurrentSample();
        assertEquals(30.0, nextFrame.position().x, 1e-2, "Next frame on Track A must stay on Track A");
        assertEquals(65f, nextFrame.fov(), 1e-2f);
    }

    // ==================== R1.1 / R1.3 / R1.4 Expanded Regression Suite ====================

    @Test
    void t11_sameClipStaleSampleTimeRejectedOnDiscontinuousJump() {
        TimelineModel model = newModel(15f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        // Relative Dolly without deterministic predecessor (only runtime seed during live play)
        DollyPathClip relDolly = new DollyPathClip("RelDolly", 0f, 10f);
        relDolly.setDistance(10f);
        relDolly.setAlignStartToCurrentPosition(true);
        cam.addCameraPathClip(relDolly);
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);

        // Seed player view so live play can enter relative Dolly at t=2.0s
        CameraRuntime.getInstance().updateFromGameCamera(new Vec3d(0, 64, 0), 0f, 0f, 70f);
        model.setPlaying(true);
        model.setCurrentTime(2.0f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());

        // Case A: Normal continuous pause right at t=2.0s -> MUST retain live frame (no snap-back)
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner(),
                "Normal pause on unanchored relative Dolly must stay on current frame");

        // Case B: Discontinuous jump from t=2.0s to t=10.0s (clip end) -> MUST reject stale t=2.0s sample!
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateFromGameCamera(new Vec3d(0, 64, 0), 0f, 0f, 70f);
        model.setPlaying(true);
        model.setCurrentTime(2.0f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());

        model.setCurrentTime(10.0f); // Discontinuous 8.0s jump without sampling intermediate frames
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(),
                "Discontinuous jump from 2.0s to 10.0s must NOT retain stale 2.0s sample");
    }

    @Test
    void t12_cutMoveDeleteAndUndoRedoResampleAccurately() {
        TimelineModel model = newModel(15f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(customClip("A", 0f, 15f,
                new Vector3f(10f, 64f, 0f), new Vector3f(0f, 0f, 5f), 60f,
                new Vector3f(10f, 64f, 0f), new Vector3f(0f, 0f, 5f), 60f));

        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        camB.addCameraPathClip(customClip("B", 0f, 15f,
                new Vector3f(50f, 72f, 0f), new Vector3f(0f, 90f, -15f), 100f,
                new Vector3f(50f, 72f, 0f), new Vector3f(0f, 90f, -15f), 100f));

        camA.setCameraCutTimes(List.of(0f));
        camB.setCameraCutTimes(List.of(5f));
        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);
        controller.setActiveCameraTrack(camA);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);

        // Initially at t=6s -> camB (fov 100, roll -15)
        model.setCurrentTime(6f);
        controller.updateOwnerAndSample();
        assertEquals(100f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-2f);
        assertEquals(-15f, CameraRuntime.getInstance().getCurrentSample().roll(), 1e-2f);

        TimelineCommandHistory history = new TimelineCommandHistory();
        // Move cut on camB from 5s -> 8s via StateChangeCommand (Undo/Redo)
        List<Float> beforeMove = List.copyOf(camB.getCameraCutTimes());
        List<Float> afterMove = List.of(8f);
        history.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(model, "Move cut",
                () -> { camB.setCameraCutTimes(beforeMove); controller.onKeyframeChanged(); },
                () -> { camB.setCameraCutTimes(afterMove); controller.onKeyframeChanged(); }));

        // Now at t=6s -> camA (fov 60), at t=9s -> camB (fov 100)
        assertEquals(60f, controller.resolveExportSample(6f).orElseThrow().fov(), 1e-2f);
        assertEquals(100f, controller.resolveExportSample(9f).orElseThrow().fov(), 1e-2f);

        // Undo cut move -> t=6s returns to camB (fov 100)
        history.undo();
        assertEquals(100f, controller.resolveExportSample(6f).orElseThrow().fov(), 1e-2f);
        // Redo cut move -> t=6s returns to camA (fov 60)
        history.redo();
        assertEquals(60f, controller.resolveExportSample(6f).orElseThrow().fov(), 1e-2f);

        // Delete cut on camB with Undo/Redo
        List<Float> beforeDel = List.copyOf(camB.getCameraCutTimes());
        history.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(model, "Delete cut",
                () -> { camB.setCameraCutTimes(beforeDel); controller.onKeyframeChanged(); },
                () -> { camB.setCameraCutTimes(List.of()); controller.onKeyframeChanged(); }));
        assertEquals(60f, controller.resolveExportSample(9f).orElseThrow().fov(), 1e-2f);
        history.undo();
        assertEquals(100f, controller.resolveExportSample(9f).orElseThrow().fov(), 1e-2f);
        history.redo();
        assertEquals(60f, controller.resolveExportSample(9f).orElseThrow().fov(), 1e-2f);
    }

    @Test
    void t13_dynamicClipDisableDeleteAndTrackMuteInProgramPreview() {
        TimelineModel model = newModel(12f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip clipA = customClip("A", 0f, 5f,
                new Vector3f(10f, 64f, 0f), new Vector3f(0f, 0f, 0f), 60f,
                new Vector3f(20f, 64f, 0f), new Vector3f(0f, 0f, 0f), 60f);
        CustomPathClip clipB = customClip("B", 6f, 10f,
                new Vector3f(40f, 64f, 0f), new Vector3f(0f, 90f, 0f), 90f,
                new Vector3f(50f, 64f, 0f), new Vector3f(0f, 90f, 0f), 90f);
        cam.addCameraPathClip(clipA);
        cam.addCameraPathClip(clipB);
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);

        // Active on clipA at t=2s
        model.setPlaying(true);
        model.setCurrentTime(2f);
        controller.updateOwnerAndSample();
        assertEquals(60f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-2f);

        // Disable clipA -> Program Preview falls forward to clipB start (fov 90)
        clipA.setEnabled(false);
        controller.onKeyframeChanged();
        controller.updateOwnerAndSample();
        assertEquals(90f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-2f);

        // Restore clipA -> back to clipA (fov 60)
        clipA.setEnabled(true);
        controller.onKeyframeChanged();
        controller.updateOwnerAndSample();
        assertEquals(60f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-2f);

        // Delete clipA -> falls forward to clipB start (fov 90)
        cam.removeCameraPathClip(clipA);
        controller.onKeyframeChanged();
        controller.updateOwnerAndSample();
        assertEquals(90f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-2f);

        // Mute track in Program Preview -> releases cleanly & marks unavailable
        cam.setMuted(true);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        assertTrue(controller.isProgramPreviewUnavailable());

        // Unmute track -> recovers immediately
        cam.setMuted(false);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertFalse(controller.isProgramPreviewUnavailable());
        assertEquals(90f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-2f);
    }

    @Test
    void t14_programPreviewLiveRuntimeMatchesMultiTrackExportAndControlConflicts() {
        TimelineModel model = newModel(16f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(customClip("A", 0f, 4f,
                new Vector3f(0f, 64f, 0f), new Vector3f(0f, 178f, 12f), 60f,
                new Vector3f(8f, 64f, 0f), new Vector3f(0f, -178f, 12f), 60f));
        DollyPathClip dollyA = new DollyPathClip("DollyA", 4f, 8f);
        dollyA.setDistance(6f);
        dollyA.setAlignStartToCurrentPosition(true);
        dollyA.setFovOverride(80f);
        camA.addCameraPathClip(dollyA);

        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        camB.addCameraPathClip(customClip("B", 0f, 8f,
                new Vector3f(30f, 70f, 0f), new Vector3f(10f, 45f, -8f), 95f,
                new Vector3f(40f, 70f, 0f), new Vector3f(10f, 45f, -8f), 95f));
        CranePathClip craneB = new CranePathClip("CraneB", 8f, 14f);
        craneB.setHeightDelta(5f);
        craneB.setAlignStartToCurrentPosition(true);
        craneB.setFovOverride(110f);
        camB.addCameraPathClip(craneB);

        camA.setCameraCutTimes(List.of(0f));
        camB.setCameraCutTimes(List.of(9f));
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        controller.setActiveCameraTrack(camA);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);

        // Live runtime samples in PROGRAM_PREVIEW must match applySampleForExport across all params
        float[] times = {2f, 6f, 11f, 15f};
        for (float t : times) {
            model.setPlaying(true);
            model.setCurrentTime(t);
            controller.updateOwnerAndSample();
            CameraSample liveProgram = CameraRuntime.getInstance().getCurrentSample();

            controller.applySampleForExport(t);
            CameraSample exported = CameraRuntime.getInstance().getCurrentSample();
            assertSamplesMatch(exported, liveProgram, "programPreview live vs export @" + t);
        }
        model.setPlaying(false);

        // R1.4: Pausing in PROGRAM_PREVIEW and manually releasing camera must NOT be stolen back next frame
        model.setCurrentTime(2f);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        controller.releaseCameraToPlayer();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(),
                "Manual free-look after pausing in PROGRAM_PREVIEW must not be stolen back on next tick");

        // R1.4: PlayerCameraRecorder.request() must automatically exit PROGRAM_PREVIEW
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);
        assertTrue(controller.isProgramPreviewMode());
        com.director.client.camera.PlayerCameraRecorder.request(model, camA, new TimelineCommandHistory(), false);
        assertEquals(CameraWorkMode.FREE_EDIT, controller.getWorkMode(),
                "Actual PlayerCameraRecorder.request() must exit PROGRAM_PREVIEW");
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
    }

    @Test
    void t15_relativePathLivePlaybackUnpollutedByOtherTrackOfflineQuery() {
        TimelineModel model = newModel(16f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(customClip("A0", 0f, 4f,
                new Vector3f(0f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f,
                new Vector3f(4f, 64f, 0f), new Vector3f(0f, 0f, 0f), 70f));
        DollyPathClip dollyA = new DollyPathClip("DollyA", 4f, 12f);
        dollyA.setDistance(8f);
        dollyA.setAlignStartToCurrentPosition(true);
        dollyA.setFovOverride(72f);
        camA.addCameraPathClip(dollyA);

        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        camB.addCameraPathClip(customClip("B0", 0f, 4f,
                new Vector3f(200f, 90f, 0f), new Vector3f(0f, 90f, 0f), 105f,
                new Vector3f(210f, 90f, 0f), new Vector3f(0f, 90f, 0f), 105f));
        CranePathClip craneB = new CranePathClip("CraneB", 4f, 12f);
        craneB.setHeightDelta(12f);
        craneB.setAlignStartToCurrentPosition(true);
        craneB.setFovOverride(115f);
        camB.addCameraPathClip(craneB);
        camB.setCameraCutTimes(List.of(10f));

        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);
        controller.setActiveCameraTrack(camA);

        // Play inside relative DollyA at t=6.0s
        model.setPlaying(true);
        model.setCurrentTime(6.0f);
        controller.startPlayback();
        CameraSample beforeQuery = CameraRuntime.getInstance().getCurrentSample();
        boolean allowRuntimeBefore = controller.sampler().allowsRuntimeSeed();
        assertEquals(72f, beforeQuery.fov(), 1e-2f);

        // Offline query into CamB's relative CraneB at t=11.0s
        CameraSample bExport = controller.resolveExportSample(11.0f).orElseThrow();
        assertEquals(115f, bExport.fov(), 1e-2f);

        assertEquals(allowRuntimeBefore, controller.sampler().allowsRuntimeSeed());
        assertSamplesMatch(beforeQuery, CameraRuntime.getInstance().getCurrentSample(), "DollyA live untouched");

        // Advance DollyA to t=8.0s and compare against pure deterministic snapshot of DollyA at t=8.0s
        model.setCurrentTime(8.0f);
        controller.updateOwnerAndSample();
        CameraSample liveNext = CameraRuntime.getInstance().getCurrentSample();
        CameraSample expectedNext = controller.sampleSnapshot(8.0f).orElseThrow();
        assertSamplesMatch(expectedNext, liveNext, "DollyA next frame unpolluted after CamB offline query");
    }

    @Test
    void t16_programPreviewPerformanceBenchmarksR12() {
        // 1) 10 / 100 / 500 cuts (Custom control)
        for (int cuts : new int[]{10, 100, 500}) {
            float dur = cuts + 2f;
            TimelineModel m = newModel(dur);
            TimelineTrack a = new TimelineTrack("CamA", TrackType.CAMERA);
            TimelineTrack b = new TimelineTrack("CamB", TrackType.CAMERA);
            a.addCameraPathClip(customClip("A", 0f, dur,
                    new Vector3f(0f, 64f, 0f), new Vector3f(0f, 0f, 0f), 60f,
                    new Vector3f(10f, 64f, 0f), new Vector3f(0f, 0f, 0f), 60f));
            b.addCameraPathClip(customClip("B", 0f, dur,
                    new Vector3f(20f, 64f, 0f), new Vector3f(0f, 90f, 0f), 90f,
                    new Vector3f(30f, 64f, 0f), new Vector3f(0f, 90f, 0f), 90f));
            java.util.List<Float> ca = new java.util.ArrayList<>();
            java.util.List<Float> cb = new java.util.ArrayList<>();
            for (int i = 0; i < cuts; i++) {
                if ((i & 1) == 0) ca.add(i + 0.5f);
                else cb.add(i + 0.5f);
            }
            a.setCameraCutTimes(ca);
            b.setCameraCutTimes(cb);
            m.addTrack(a);
            m.addTrack(b);
            runProgramPreviewBenchmark("CustomCuts_" + cuts, m, a, cuts - 0.25f, 60);
        }

        // 2) Mixed Custom + Dolly + Crane + Orbit continuous chain + multi-track relative switching
        TimelineModel mixed = newModel(24f);
        TimelineTrack mA = new TimelineTrack("MixA", TrackType.CAMERA);
        mA.addCameraPathClip(customClip("C0", 0f, 4f,
                new Vector3f(0f, 64f, 0f), new Vector3f(0f, 0f, 0f), 65f,
                new Vector3f(4f, 64f, 0f), new Vector3f(0f, 0f, 0f), 65f));
        DollyPathClip d1 = new DollyPathClip("D1", 4f, 8f);
        d1.setDistance(6f); d1.setAlignStartToCurrentPosition(true); d1.setFovOverride(75f);
        mA.addCameraPathClip(d1);
        CranePathClip c2 = new CranePathClip("Cr2", 8f, 12f);
        c2.setHeightDelta(5f); c2.setAlignStartToCurrentPosition(true); c2.setFovOverride(85f);
        mA.addCameraPathClip(c2);
        OrbitPathClip o3 = new OrbitPathClip("O3", 12f, 18f, new Vec3d(10, 69, 0), 5f, 69f);
        o3.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        o3.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        o3.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        o3.setFovOverride(95f);
        mA.addCameraPathClip(o3);

        TimelineTrack mB = new TimelineTrack("MixB", TrackType.CAMERA);
        mB.addCameraPathClip(customClip("B0", 0f, 10f,
                new Vector3f(40f, 70f, 0f), new Vector3f(0f, 90f, 0f), 55f,
                new Vector3f(50f, 70f, 0f), new Vector3f(0f, 90f, 0f), 55f));
        DollyPathClip dB = new DollyPathClip("DB", 10f, 22f);
        dB.setDistance(10f); dB.setAlignStartToCurrentPosition(true); dB.setFovOverride(100f);
        mB.addCameraPathClip(dB);
        mA.setCameraCutTimes(List.of(0f, 12f));
        mB.setCameraCutTimes(List.of(6f, 16f));
        mixed.addTrack(mA);
        mixed.addTrack(mB);
        runProgramPreviewBenchmark("MixedRelativeMultiTrack", mixed, mA, 17f, 60);

        // 3) Follow path with fallback/actor target
        TimelineModel followModel = newModel(12f);
        TimelineTrack fTrack = new TimelineTrack("FollowCam", TrackType.CAMERA);
        var follow = new com.director.timeline.model.camera.path.FollowPathClip("Follow1", 0f, 10f);
        follow.fallback = new Vec3d(12, 66, 12);
        follow.setFovOverride(80f);
        fTrack.addCameraPathClip(follow);
        followModel.addTrack(fTrack);
        runProgramPreviewBenchmark("FollowPath", followModel, fTrack, 2f, 60);
    }

    private void runProgramPreviewBenchmark(String label, TimelineModel model, TimelineTrack active,
                                            float startTime, int frames) {
        controller.init(model);
        controller.setActiveCameraTrack(active);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);

        long coldStart = System.nanoTime();
        model.setPlaying(true);
        model.setCurrentTime(startTime);
        controller.updateOwnerAndSample();
        double coldMs = (System.nanoTime() - coldStart) / 1_000_000.0;

        double[] samplesMs = new double[frames];
        for (int i = 0; i < frames; i++) {
            float t = Math.min(model.getDuration() - 0.01f, startTime + i * 0.016f);
            long s = System.nanoTime();
            model.setCurrentTime(t);
            controller.updateOwnerAndSample();
            samplesMs[i] = (System.nanoTime() - s) / 1_000_000.0;
        }
        // Reverse jump & random query check
        Random rng = new Random(20260209L);
        long rndStart = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            float rt = rng.nextFloat() * Math.max(0.5f, model.getDuration() - 0.1f);
            model.setCurrentTime(rt);
            controller.updateOwnerAndSample();
        }
        double rndAvgMs = ((System.nanoTime() - rndStart) / 20.0) / 1_000_000.0;
        model.setPlaying(false);

        double sum = 0;
        for (double v : samplesMs) sum += v;
        double avgMs = sum / frames;
        java.util.Arrays.sort(samplesMs);
        double p95Ms = samplesMs[(int) Math.min(frames - 1, Math.floor(frames * 0.95))];
        double p99Ms = samplesMs[(int) Math.min(frames - 1, Math.floor(frames * 0.99))];

        System.out.printf(java.util.Locale.ROOT,
                "[R12Bench] %-24s | cold=%.3f ms | avg=%.4f ms | p95=%.4f ms | p99=%.4f ms | rndAvg=%.4f ms%n",
                label, coldMs, avgMs, p95Ms, p99Ms, rndAvgMs);
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
    }
}

