package com.director.ui.properties.adapters;

import com.director.client.renderer.CameraPathRenderer;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-B.3 — 摄像机属性面板与视觉交互专项自动化测试。
 */
class Phase29B3CameraInspectorInteractionTest {

    private final TimelineCameraController controller = TimelineCameraController.getInstance();
    private final CameraPathRenderer pathRenderer = CameraPathRenderer.getInstance();

    @AfterEach
    void tearDown() {
        controller.init(null);
        pathRenderer.setEnabled(true);
        pathRenderer.clearOverlayCache();
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    private static TimelineTrack makeCameraTrack(
            String name, float start, float end, Vector3f p0, Vector3f p1, float fov) {
        TimelineTrack track = new TimelineTrack(name, TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip(name + "_Shot", start, end);
        CameraKeyframe k0 = new CameraKeyframe("k0", start);
        k0.setPosition(new Vector3f(p0));
        k0.setRotation(new Vector3f(0f, 0f, 0f));
        k0.setFov(fov);
        CameraKeyframe k1 = new CameraKeyframe("k1", end);
        k1.setPosition(new Vector3f(p1));
        k1.setRotation(new Vector3f(0f, 0f, 0f));
        k1.setFov(fov);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        track.addCameraPathClip(clip);
        return track;
    }

    @Test
    void t01_propertyScopeAndOverridePrecedence() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 70f);
        CustomPathClip clip = (CustomPathClip) camA.getCameraPathClips().getFirst();
        model.addTrack(camA);
        controller.init(model);

        // Keyframe FOV (70°) applies when clip FOV override is unset
        assertEquals(70f, controller.sampleSnapshot(5f).orElseThrow().fov(), 1e-3f);

        // Clip FOV override (45°) takes precedence over keyframe FOV
        clip.setFovOverride(45f);
        assertEquals(45f, controller.sampleSnapshot(5f).orElseThrow().fov(), 1e-3f);

        // Clearing clip FOV override restores keyframe FOV cleanly without losing keyframe data
        clip.setFovOverride(null);
        assertEquals(70f, controller.sampleSnapshot(5f).orElseThrow().fov(), 1e-3f);
    }

    @Test
    void t02_lockedTrackDisablesInspectorEditing() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 70f);
        model.addTrack(camA);
        controller.init(model);

        assertFalse(CameraInspectorSupport.isEditingDisabled(camA));
        camA.setLocked(true);
        assertTrue(CameraInspectorSupport.isEditingDisabled(camA));
        assertNotNull(CameraInspectorSupport.disabledReason(camA));
    }

    @Test
    void t03_inactiveUnlockedTrackAllowsInspectorEditing() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 70f);
        TimelineTrack camB = makeCameraTrack("CamB", 0f, 10f, new Vector3f(50, 10, 0), new Vector3f(50, 10, 10), 55f);
        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);

        assertSame(camA, controller.getActiveCameraTrack());
        // CamB is inactive and unlocked -> inspector editing MUST be allowed
        assertFalse(CameraInspectorSupport.isEditingDisabled(camB));
        assertSame(camB, CameraInspectorSupport.findOwnerTrack(camB.getCameraPathClips().getFirst()));
    }

    @Test
    void t04_inspectorStateChangeUndoRedoAndNoOpZeroDirty() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        DollyPathClip dolly = new DollyPathClip("Dolly1", 0f, 5f);
        dolly.setDistance(5f);
        camA.addCameraPathClip(dolly);
        model.addTrack(camA);
        controller.init(model);

        AtomicInteger modelChanges = new AtomicInteger();
        model.addModelChangeListener(r -> modelChanges.incrementAndGet());

        // Inspecting / reading snapshot without changing values produces zero dirty/model changes
        var before = CameraInspectorSupport.PathClipSnapshot.capture(dolly);
        assertEquals(0, modelChanges.get());

        // Single undoable edit transaction
        TimelineCommandHistory history = new TimelineCommandHistory();
        dolly.setDistance(18f);
        var after = CameraInspectorSupport.PathClipSnapshot.capture(dolly);
        history.executeCommand(new StateChangeCommand(model, "Edit dolly",
                () -> before.restoreTo(dolly), () -> after.restoreTo(dolly)));
        assertEquals(18f, dolly.getDistance(), 1e-4f);
        assertTrue(history.canUndo());

        history.undo();
        assertEquals(5f, dolly.getDistance(), 1e-4f);

        history.redo();
        assertEquals(18f, dolly.getDistance(), 1e-4f);
    }

    @Test
    void t05_temporaryPreviewOfInactiveTrackDoesNotSwitchActiveOutput() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 70f);
        TimelineTrack camB = makeCameraTrack("CamB", 0f, 10f, new Vector3f(120, 25, 0), new Vector3f(120, 25, 10), 42f);
        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);

        assertSame(camA, controller.getActiveCameraTrack());
        long revBefore = model.getEditRevision();

        // Previewing inactive CamB updates CameraRuntime temporarily without switching active output track
        controller.previewTrackAt(camB, 5f);
        assertSame(camA, controller.getActiveCameraTrack(), "Temporary preview must NOT change active output track");
        assertEquals(camA.getId(), model.getActiveCameraTrackId());
        assertEquals(revBefore, model.getEditRevision(), "Temporary preview must NOT mark project dirty");

        CameraSample preview = CameraRuntime.getInstance().getCurrentSample();
        assertNotNull(preview);
        assertEquals(120.0, preview.position().x, 1e-3);
        assertEquals(42f, preview.fov(), 1e-3f);

        // Active track sampling remains completely unpolluted
        CameraSample activeSample = controller.sampleSnapshot(5f).orElseThrow();
        assertEquals(0.0, activeSample.position().x, 1e-3);
        assertEquals(70f, activeSample.fov(), 1e-3f);
    }

    @Test
    void t06_overlayTargetFollowsSelectedInactiveObjectAndRestoresOnDeselect() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 70f);
        TimelineTrack camB = makeCameraTrack("CamB", 0f, 10f, new Vector3f(80, 15, 0), new Vector3f(80, 15, 10), 50f);
        CustomPathClip clipB = (CustomPathClip) camB.getCameraPathClips().getFirst();
        CameraKeyframe kfB = clipB.getKeyframes().getFirst();
        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);

        // Unselected -> defaults to active camera track (CamA)
        assertSame(camA, pathRenderer.resolveOverlayTargetTrack(model, null));

        // Selecting inactive CamB clip / keyframe / track -> overlay target switches to CamB without changing active output
        assertSame(camB, pathRenderer.resolveOverlayTargetTrack(model, clipB));
        assertSame(camB, pathRenderer.resolveOverlayTargetTrack(model, kfB));
        assertSame(camB, pathRenderer.resolveOverlayTargetTrack(model, camB));
        assertSame(camA, controller.getActiveCameraTrack());

        // Deselecting -> restores CamA
        assertSame(camA, pathRenderer.resolveOverlayTargetTrack(model, null));
    }

    @Test
    void t07_programPreviewHidesEditingOverlay() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = makeCameraTrack("CamA", 0f, 10f, new Vector3f(0, 5, 0), new Vector3f(0, 5, 10), 70f);
        model.addTrack(camA);
        controller.init(model);

        pathRenderer.setEnabled(true);
        controller.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        assertTrue(pathRenderer.shouldRenderEditingOverlay());

        controller.setWorkMode(TimelineCameraController.CameraWorkMode.PROGRAM_PREVIEW);
        assertFalse(pathRenderer.shouldRenderEditingOverlay(), "Program Preview must hide editing path overlays");

        controller.setWorkMode(TimelineCameraController.CameraWorkMode.FREE_EDIT);
        assertTrue(pathRenderer.shouldRenderEditingOverlay());
    }

    @Test
    void t08_projectSwitchClearsOverlayTargetAndCache() {
        TimelineModel proj1 = newModel(10f);
        TimelineTrack cam1 = makeCameraTrack("P1_Cam", 0f, 10f, new Vector3f(10, 5, 0), new Vector3f(10, 5, 10), 70f);
        proj1.addTrack(cam1);
        controller.init(proj1);
        assertSame(cam1, pathRenderer.resolveOverlayTargetTrack(proj1, cam1));

        // Switching to empty project 2 clears overlay target cleanly
        TimelineModel proj2 = newModel(10f);
        controller.init(proj2);
        assertNull(pathRenderer.resolveOverlayTargetTrack(proj2, null));
        // Foreign track from proj1 passed against proj2 must NOT be resolved
        assertNull(pathRenderer.resolveOverlayTargetTrack(proj2, cam1));
    }

    @Test
    void t09_i18nKeysPresentInEnAndZh() throws Exception {
        JsonObject en = loadLang("/assets/director/lang/en_us.json");
        JsonObject zh = loadLang("/assets/director/lang/zh_cn.json");

        List<String> requiredKeys = List.of(
                "gui.director.camera.badge.active",
                "gui.director.camera.badge.inactive",
                "gui.director.camera.badge.editable",
                "gui.director.camera.badge.locked",
                "gui.director.camera.badge.muted",
                "gui.director.camera.dolly.towards_target_no_actor_hint",
                "gui.director.camera.dolly.zero_direction_warning",
                "gui.director.camera.recorded.dynamic_fov_overridden",
                "gui.director.camera.orbit.center_overridden_by_actor"
        );
        for (String key : requiredKeys) {
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing en_us key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing zh_cn key: " + key);
        }
    }

    @Test
    void t10_unifiedBasicCardStartDurationAndOverlapGuard() {
        TimelineTrack track = new TimelineTrack("CamUnified", TrackType.CAMERA);
        CustomPathClip custom = new CustomPathClip("C1", 0f, 4f);
        CameraKeyframe k0 = new CameraKeyframe("k0", 0f);
        CameraKeyframe k1 = new CameraKeyframe("k1", 4f);
        custom.addKeyframe(k0);
        custom.addKeyframe(k1);
        DollyPathClip dolly = new DollyPathClip("D1", 10f, 14f);
        track.addCameraPathClip(custom);
        track.addCameraPathClip(dolly);

        // 1. Move Custom start time: shifts clip and keyframes
        assertTrue(CameraInspectorSupport.applyStartTimeEdit(custom, track, 2f));
        assertEquals(2f, custom.getStartTime(), 1e-4f);
        assertEquals(6f, custom.getEndTime(), 1e-4f);
        assertEquals(2f, k0.getTime(), 1e-4f);
        assertEquals(6f, k1.getTime(), 1e-4f);

        // 2. Resize Custom duration: remaps keyframes proportionally
        assertTrue(CameraInspectorSupport.applyDurationEdit(custom, track, 6f));
        assertEquals(8f, custom.getEndTime(), 1e-4f);
        assertEquals(2f, k0.getTime(), 1e-4f);
        assertEquals(8f, k1.getTime(), 1e-4f);

        // 3. Overlap guard rejects extending Custom into Dolly [10, 14]
        assertFalse(CameraInspectorSupport.applyDurationEdit(custom, track, 10f));
        assertEquals(8f, custom.getEndTime(), 1e-4f);

        // 4. Non-Custom (Dolly) start time & duration edit works identically with overlap guard
        assertFalse(CameraInspectorSupport.applyStartTimeEdit(dolly, track, 6f));
        assertEquals(10f, dolly.getStartTime(), 1e-4f);
        assertTrue(CameraInspectorSupport.applyStartTimeEdit(dolly, track, 12f));
        assertEquals(12f, dolly.getStartTime(), 1e-4f);
        assertEquals(16f, dolly.getEndTime(), 1e-4f);
        assertTrue(CameraInspectorSupport.applyDurationEdit(dolly, track, 8f));
        assertEquals(20f, dolly.getEndTime(), 1e-4f);
    }

    private static JsonObject loadLang(String resourcePath) throws Exception {
        try (var stream = Phase29B3CameraInspectorInteractionTest.class.getResourceAsStream(resourcePath)) {
            assertNotNull(stream, "Missing resource: " + resourcePath);
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
