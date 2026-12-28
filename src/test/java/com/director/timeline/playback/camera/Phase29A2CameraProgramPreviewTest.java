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

        // FREE_EDIT: leading & trailing gaps release to PLAYER
        model.setPlaying(true);
        model.setCurrentTime(1.0f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
        model.setCurrentTime(13.0f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner());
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

        // Stopping beyond tight boundary (5.2s) -> must release cleanly to PLAYER
        model.setPlaying(true);
        model.setCurrentTime(4.98f);
        controller.startPlayback();
        model.setCurrentTime(5.2f);
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(),
                "Stopping 0.2s past clip end must not rely on wide tolerance");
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
}
