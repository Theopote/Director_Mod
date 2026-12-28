package com.director.timeline.playback.camera;

import com.director.client.camera.CameraDepthOfField;
import com.director.client.renderer.CameraHudOverlayRenderer;
import com.director.client.renderer.CameraPathRenderer;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.ui.timeline.commands.AddPathClipCommand;
import com.director.ui.timeline.commands.MovePathClipCommand;
import com.director.ui.timeline.commands.ResizePathClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Stage 1 camera boundary hardening tests:
 * Iris DoF guard, export-safe renderer guards, and same-track non-overlap enforcement.
 */
class Phase29CameraStage1BoundaryTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private TimelineTrack cameraTrack;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        cameraTrack = new TimelineTrack("Camera 1", TrackType.CAMERA);
        model.addTrack(cameraTrack);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
    }

    @Test
    void irisDoFGuardAndHudRendererAreSafeHeadless() {
        assertFalse(CameraDepthOfField.isBlockedByIrisShader(),
                "In headless/vanilla environment without Iris, DoF should not report blocked");
        assertDoesNotThrow(() -> CameraHudOverlayRenderer.render(null));
        assertDoesNotThrow(() -> CameraPathRenderer.getInstance().render(null, null, 0f, 0f));
    }

    @Test
    void sameTrackCameraPathsEnforceNonOverlapOnAddMoveResizeAndAllowAdjacency() {
        CustomPathClip clipA = new CustomPathClip("Shot A", 0f, 5f);
        CustomPathClip clipB = new CustomPathClip("Shot B", 5f, 10f);

        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddPathClipCommand(model, cameraTrack, clipA)));
        // Exact boundary adjacency [0,5) + [5,10) is allowed
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddPathClipCommand(model, cameraTrack, clipB)));
        assertEquals(2, cameraTrack.getCameraPathClips().size());
        assertFalse(cameraTrack.hasCameraPathOverlap(0f, 5f, clipA));
        assertFalse(cameraTrack.hasCameraPathOverlap(5f, 10f, clipB));

        // Adding overlapping Shot C at [2,7) auto-resolves to non-overlapping slot
        CustomPathClip clipC = new CustomPathClip("Shot C", 2f, 7f);
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddPathClipCommand(model, cameraTrack, clipC)));
        assertFalse(cameraTrack.hasCameraPathOverlap(clipC.getStartTime(), clipC.getEndTime(), clipC),
                "Newly added path clip must resolve to a non-overlapping range");

        // Moving clipB into clipA is rejected
        assertNotEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new MovePathClipCommand(model, cameraTrack, clipB, 5f, 10f, 2f, 7f)));
        assertEquals(5f, clipB.getStartTime(), 1e-4f);

        // Resizing clipA past clipB's start is rejected
        assertNotEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new ResizePathClipCommand(model, cameraTrack, clipA, 0f, 5f, 0f, 7f)));
        assertEquals(5f, clipA.getEndTime(), 1e-4f);

        // Disabling clipB then moving clipA into [5,10) means re-enabling clipB detects overlap
        clipB.setEnabled(false);
        assertTrue(cameraTrack.hasCameraPathOverlap(5f, 10f, clipA) == false);
        clipA.setEndTime(7f);
        assertTrue(cameraTrack.hasCameraPathOverlap(clipB.getStartTime(), clipB.getEndTime(), clipB),
                "Re-enabling a disabled clip that now overlaps clipA must be detected");
    }
}
