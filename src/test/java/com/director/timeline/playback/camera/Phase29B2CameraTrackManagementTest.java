package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.AddPathClipCommand;
import com.director.ui.timeline.commands.DeleteTrackCommand;
import com.director.ui.timeline.commands.MoveTrackCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.commands.ToggleTrackLockCommand;
import com.director.ui.timeline.commands.ToggleTrackMuteCommand;
import com.director.ui.timeline.commands.ToggleTrackSoloCommand;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-B.2 — 多摄像机轨道管理与输出权专项回归测试。
 */
class Phase29B2CameraTrackManagementTest {

    private final TimelineCameraController controller = TimelineCameraController.getInstance();

    @AfterEach
    void tearDown() {
        controller.init(null);
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    private static TimelineTrack makeCustomCameraTrack(
            String name, float start, float end, Vector3f posA, Vector3f posB, float yaw, float fov) {
        TimelineTrack track = new TimelineTrack(name, TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip(name + "_Shot", start, end);
        CameraKeyframe k0 = new CameraKeyframe("k0", start);
        k0.setPosition(new Vector3f(posA));
        k0.setRotation(new Vector3f(yaw, 0f, 0f));
        k0.setFov(fov);
        CameraKeyframe k1 = new CameraKeyframe("k1", end);
        k1.setPosition(new Vector3f(posB));
        k1.setRotation(new Vector3f(yaw, 0f, 0f));
        k1.setFov(fov);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        track.addCameraPathClip(clip);
        return track;
    }

    @Test
    void t01_activeCameraTrackUniquenessAndForeignRejection() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(100, 15, 0), new Vector3f(100, 15, 10), 90f, 50f);
        TimelineTrack foreign = makeCustomCameraTrack("Foreign", 0f, 10f, new Vector3f(50, 5, 0), new Vector3f(50, 5, 10), 0f, 60f);
        TimelineTrack actor = new TimelineTrack("Actor1", TrackType.ACTOR);
        model.addTrack(camA);
        model.addTrack(camB);
        model.addTrack(actor);

        controller.init(model);
        assertSame(camA, controller.getActiveCameraTrack());
        assertEquals(camA.getId(), model.getActiveCameraTrackId());

        // Switching to CamB replaces CamA atomically
        controller.setActiveCameraTrack(camB);
        assertSame(camB, controller.getActiveCameraTrack());
        assertEquals(camB.getId(), model.getActiveCameraTrackId());

        // Foreign track (not in model) & non-camera track are rejected
        controller.setActiveCameraTrack(foreign);
        assertSame(camB, controller.getActiveCameraTrack());
        controller.setActiveCameraTrack(actor);
        assertSame(camB, controller.getActiveCameraTrack());
    }

    @Test
    void t02_activationIndependentFromSelection() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(80, 10, 0), new Vector3f(80, 10, 10), 45f, 55f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        assertSame(camA, controller.getActiveCameraTrack());

        // Selecting CamB or its clip must NOT switch active camera output
        model.selectItem(camB, false);
        assertSame(camA, controller.getActiveCameraTrack());
        model.selectItem(camB.getCameraPathClips().getFirst(), false);
        assertSame(camA, controller.getActiveCameraTrack());
    }

    @Test
    void t03_trackReorderingPreservesActiveTrack() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(80, 10, 0), new Vector3f(80, 10, 10), 45f, 55f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        controller.setActiveCameraTrack(camB);
        assertSame(camB, controller.getActiveCameraTrack());

        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new MoveTrackCommand(model, 1, 0));
        assertSame(camB, model.getTrackAt(0));
        assertSame(camB, controller.getActiveCameraTrack());
        assertEquals(camB.getId(), model.getActiveCameraTrackId());

        history.undo();
        assertSame(camB, model.getTrackAt(1));
        assertSame(camB, controller.getActiveCameraTrack());
    }

    @Test
    void t04_switchActiveTrackUpdatesSamplingAndClearsCache() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 10f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(100, 20, 0), new Vector3f(100, 20, 10), 90f, 45f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        CameraSample sA = controller.sampleSnapshot(5f).orElseThrow();
        assertEquals(0.0, sA.position().x, 1e-3);
        assertEquals(70f, sA.fov(), 1e-3f);

        controller.setActiveCameraTrack(camB);
        CameraSample sB = controller.sampleSnapshot(5f).orElseThrow();
        assertEquals(100.0, sB.position().x, 1e-3);
        assertEquals(20.0, sB.position().y, 1e-3);
        assertEquals(45f, sB.fov(), 1e-3f);
    }

    @Test
    void t05_muteAndActiveCombinations() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(50, 5, 0), new Vector3f(50, 5, 10), 0f, 60f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        TimelineCommandHistory history = new TimelineCommandHistory();

        // Muting inactive track does not affect active output
        history.executeCommand(new ToggleTrackMuteCommand(model, camB));
        assertTrue(camB.isMuted());
        assertTrue(controller.sampleSnapshot(5f).isPresent());
        assertEquals(0.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);

        // Muting active track stops camera output without silently switching to another track
        history.executeCommand(new ToggleTrackMuteCommand(model, camA));
        assertSame(camA, controller.getActiveCameraTrack());
        assertTrue(controller.sampleSnapshot(5f).isEmpty());

        // Activating an already-muted track keeps it muted (no silent unmute) and produces no output
        controller.setActiveCameraTrack(camB);
        assertSame(camB, controller.getActiveCameraTrack());
        assertTrue(camB.isMuted());
        assertTrue(controller.sampleSnapshot(5f).isEmpty());

        // Unmuting active track restores output immediately
        history.executeCommand(new ToggleTrackMuteCommand(model, camB));
        assertFalse(camB.isMuted());
        assertEquals(50.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);
    }

    @Test
    void t06_soloDoesNotOverrideActiveCameraAndNonCameraSoloUnaffected() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(80, 5, 0), new Vector3f(80, 5, 10), 0f, 55f);
        TimelineTrack audio = new TimelineTrack("Audio1", TrackType.AUDIO);
        model.addTrack(camA);
        model.addTrack(camB);
        model.addTrack(audio);

        controller.init(model);
        TimelineCommandHistory history = new TimelineCommandHistory();

        // Solo on CamB or non-camera track must NOT hijack active camera output from CamA
        history.executeCommand(new ToggleTrackSoloCommand(model, camB));
        history.executeCommand(new ToggleTrackSoloCommand(model, audio));
        assertSame(camA, controller.getActiveCameraTrack());
        assertEquals(0.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);
    }

    @Test
    void t07_lockedCameraTrackCanActivateAndSample() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(60, 12, 0), new Vector3f(60, 12, 10), 30f, 50f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new ToggleTrackLockCommand(model, camB));
        assertTrue(camB.isLocked());

        // Locked camera track can still be activated and sampled
        controller.setActiveCameraTrack(camB);
        assertSame(camB, controller.getActiveCameraTrack());
        CameraSample s = controller.sampleSnapshot(5f).orElseThrow();
        assertEquals(60.0, s.position().x, 1e-3);
        assertEquals(50f, s.fov(), 1e-3f);
    }

    @Test
    void t08_inactiveUnlockedCameraTrackRemainsEditableWithoutHijackingActive() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        assertSame(camA, controller.getActiveCameraTrack());

        TimelineCommandHistory history = new TimelineCommandHistory();
        CustomPathClip newClip = new CustomPathClip("NewOnB", 2f, 6f);
        history.executeCommand(new AddPathClipCommand(model, camB, newClip));
        assertTrue(camB.getCameraPathClips().contains(newClip));
        assertSame(camA, controller.getActiveCameraTrack(), "Editing inactive track must not change active camera");
    }

    @Test
    void t09_deleteActiveCameraTrackAndUndoRedoRestoresActivation() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(90, 5, 0), new Vector3f(90, 5, 10), 0f, 55f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        controller.setActiveCameraTrack(camB);
        assertSame(camB, controller.getActiveCameraTrack());

        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new DeleteTrackCommand(model, camB, model.getTracks()));
        assertFalse(model.getTracks().contains(camB));
        assertSame(camA, controller.getActiveCameraTrack());
        assertEquals(0.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);

        // Undo restores CamB and its active output status
        history.undo();
        assertTrue(model.getTracks().contains(camB));
        assertSame(camB, controller.getActiveCameraTrack());
        assertEquals(90.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);

        // Redo deletes CamB again and falls back cleanly to CamA
        history.redo();
        assertFalse(model.getTracks().contains(camB));
        assertSame(camA, controller.getActiveCameraTrack());
    }

    @Test
    void t10_deleteLastCameraTrackReleasesOwnershipSafely() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        model.addTrack(camA);

        controller.init(model);
        assertSame(camA, controller.getActiveCameraTrack());

        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new DeleteTrackCommand(model, camA, model.getTracks()));
        assertNull(controller.getActiveCameraTrack());
        assertNull(model.getActiveCameraTrackId());
        assertTrue(controller.sampleSnapshot(5f).isEmpty());

        history.undo();
        assertSame(camA, controller.getActiveCameraTrack());
        assertEquals(camA.getId(), model.getActiveCameraTrackId());
    }

    @Test
    void t11_activeCameraTrackIdAndTrackUuidPersistAcrossReload(@TempDir Path tempDir) {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 0f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(75, 12, 0), new Vector3f(75, 12, 10), 60f, 48f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        controller.setActiveCameraTrack(camB);
        UUID savedCamBId = camB.getId();
        assertEquals(savedCamBId, model.getActiveCameraTrackId());

        Path file = tempDir.resolve("timeline_b2.json");
        assertTrue(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));

        // Reload into a brand-new model and re-init controller
        TimelineModel reloaded = newModel(10f);
        assertNotNull(TimelineModelPersistence.loadFromFile(reloaded, reloaded.getViewportState(), file));
        assertEquals(savedCamBId, reloaded.getActiveCameraTrackId());

        controller.init(reloaded);
        assertNotNull(controller.getActiveCameraTrack());
        assertEquals(savedCamBId, controller.getActiveCameraTrack().getId());
        assertEquals("CamB", controller.getActiveCameraTrack().getName());
        assertEquals(75.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);
    }

    @Test
    void t12_projectSwitchClearsPreviousActiveTrackAndCache() {
        TimelineModel proj1 = newModel(10f);
        TimelineTrack cam1 = makeCustomCameraTrack("P1_Cam", 0f, 10f, new Vector3f(10, 5, 0), new Vector3f(10, 5, 10), 0f, 70f);
        proj1.addTrack(cam1);
        controller.init(proj1);
        assertEquals(10.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);

        // Switch to empty project 2 -> no stale active camera or sample
        TimelineModel proj2 = newModel(10f);
        controller.init(proj2);
        assertNull(controller.getActiveCameraTrack());
        assertTrue(controller.sampleSnapshot(5f).isEmpty());

        // Switch to project 3 -> clean activation
        TimelineModel proj3 = newModel(10f);
        TimelineTrack cam3 = makeCustomCameraTrack("P3_Cam", 0f, 10f, new Vector3f(300, 8, 0), new Vector3f(300, 8, 10), 0f, 65f);
        proj3.addTrack(cam3);
        controller.init(proj3);
        assertSame(cam3, controller.getActiveCameraTrack());
        assertEquals(300.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-3);
    }

    @Test
    void t13_cameraSamplingCacheIsolatedAcrossTrackSwitch() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(1, 2, 3), new Vector3f(1, 2, 13), 15f, 72f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(200, 30, 40), new Vector3f(200, 30, 50), 120f, 40f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        controller.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
        controller.previewAt(4f);
        assertEquals(1.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-3);

        // Switch active track -> static preview & cache must immediately reflect CamB, never stale CamA
        controller.setActiveCameraTrack(camB);
        assertEquals(200.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-3);
        assertEquals(40f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-3f);
    }

    @Test
    void t14_livePlaybackAndProgramPreviewConsistencyAcrossActiveSwitch() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 20), 20f, 75f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(50, 15, 0), new Vector3f(50, 15, 20), 80f, 45f);
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        for (TimelineTrack target : new TimelineTrack[]{camA, camB}) {
            controller.setActiveCameraTrack(target);
            controller.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
            CameraSample live = controller.sampleSnapshot(5f).orElseThrow();

            controller.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
            controller.previewAt(5f);
            CameraSample program = CameraRuntime.getInstance().getCurrentSample();
            assertNotNull(program);
            assertEquals(live.position().x, program.position().x, 1e-3);
            assertEquals(live.position().y, program.position().y, 1e-3);
            assertEquals(live.position().z, program.position().z, 1e-3);
            assertEquals(live.yaw(), program.yaw(), 1e-3f);
            assertEquals(live.fov(), program.fov(), 1e-3f);
        }
    }

    @Test
    void t15_programPreviewAndExportConsistencyAndCuts() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 10f, 70f);
        TimelineTrack camB = makeCustomCameraTrack("CamB", 0f, 10f, new Vector3f(100, 20, 0), new Vector3f(100, 20, 10), 90f, 50f);
        camB.setCameraCutTimes(java.util.List.of(5f));
        model.addTrack(camA);
        model.addTrack(camB);

        controller.init(model);
        assertSame(camA, controller.getActiveCameraTrack());

        // Before cut (t=2s): CamA
        CameraSample previewBefore = controller.resolveExportSample(2f).orElseThrow();
        controller.applySampleForExport(2f);
        CameraSample exportBefore = CameraRuntime.getInstance().getCurrentSample();
        assertEquals(0.0, previewBefore.position().x, 1e-3);
        assertEquals(previewBefore.position(), exportBefore.position());
        assertEquals(previewBefore.fov(), exportBefore.fov(), 1e-3f);

        // After cut (t=7s): scheduled cut on CamB takes output cleanly in both preview and export
        CameraSample previewAfter = controller.resolveExportSample(7f).orElseThrow();
        controller.applySampleForExport(7f);
        CameraSample exportAfter = CameraRuntime.getInstance().getCurrentSample();
        assertEquals(100.0, previewAfter.position().x, 1e-3);
        assertEquals(previewAfter.position(), exportAfter.position());
        assertEquals(previewAfter.fov(), exportAfter.fov(), 1e-3f);
    }

    @Test
    void t16_visibleFlagDoesNotAffectFinalCameraOutput() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCustomCameraTrack("CamA", 0f, 10f, new Vector3f(12, 8, 0), new Vector3f(12, 8, 10), 0f, 68f);
        model.addTrack(camA);

        controller.init(model);
        camA.setVisible(false);
        assertFalse(camA.isVisible());

        // Visible flag is auxiliary only — must never block final camera output
        CameraSample sample = controller.sampleSnapshot(5f).orElseThrow();
        assertEquals(12.0, sample.position().x, 1e-3);
        assertEquals(68f, sample.fov(), 1e-3f);
    }
}
