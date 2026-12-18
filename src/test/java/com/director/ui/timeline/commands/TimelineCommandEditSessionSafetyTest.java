package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.ui.camera.path.CameraPathEditController;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.4.1 / 1.5 DIR-014-00: real continuous-edit discard before undo. */
class TimelineCommandEditSessionSafetyTest {
    private TimelineCommandHistory history;
    private TimelineModel model;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history.setModel(model);
        TimelineCommandBridge.bind(history);
    }

    @AfterEach
    void tearDown() {
        CameraPathEditController.getInstance().discardUncommittedGizmoEdit();
        TimelineCommandBridge.bind(null);
    }

    @Test
    void cameraKeyframeSnapshotIsIsolatedFromExternalMutation() {
        CameraKeyframe keyframe = new CameraKeyframe("k", 1.0f);
        keyframe.setPosition(new Vector3f(1, 2, 3));

        Vector3f capturedAfter = new Vector3f(keyframe.getPosition());
        keyframe.getPosition().set(9, 9, 9);
        assertEquals(new Vector3f(1, 2, 3), capturedAfter);

        TimelineCommandBridge.execute(new StateChangeCommand(model, "kf",
                () -> keyframe.setPosition(new Vector3f(1, 2, 3)),
                () -> keyframe.setPosition(new Vector3f(4, 5, 6))));
        assertEquals(new Vector3f(4, 5, 6), keyframe.getPosition());
        assertTrue(history.undo());
        assertEquals(new Vector3f(1, 2, 3), keyframe.getPosition());
    }

    @Test
    void pendingGizmoDiscardRestoresPreDragSnapshot() {
        CameraKeyframe keyframe = new CameraKeyframe("k", 0.5f);
        keyframe.setPosition(new Vector3f(1, 0, 0));
        CameraPathEditController controller = CameraPathEditController.getInstance();
        controller.armPendingKeyframeGizmoForTests(keyframe);
        assertTrue(controller.hasPendingGizmoUndoForTests());
        keyframe.setPosition(new Vector3f(99, 99, 99));

        controller.discardUncommittedGizmoEdit();
        assertEquals(new Vector3f(1, 0, 0), keyframe.getPosition());
        assertFalse(controller.hasPendingGizmoUndoForTests());
    }

    @Test
    void discardUncommittedCameraEditBeforeUndoDoesNotOverwriteHistory() {
        CameraKeyframe keyframe = new CameraKeyframe("k", 0.5f);
        keyframe.setPosition(new Vector3f(0, 0, 0));
        TimelineCommandBridge.execute(new StateChangeCommand(model, "set",
                () -> keyframe.setPosition(new Vector3f(0, 0, 0)),
                () -> keyframe.setPosition(new Vector3f(1, 0, 0))));
        assertEquals(new Vector3f(1, 0, 0), keyframe.getPosition());

        // Arm the real production pending gizmo undo transaction, then mutate mid-drag.
        CameraPathEditController controller = CameraPathEditController.getInstance();
        controller.armPendingKeyframeGizmoForTests(keyframe);
        assertTrue(controller.hasPendingGizmoUndoForTests());
        keyframe.setPosition(new Vector3f(99, 99, 99));

        assertTrue(history.undo());
        // Correct order: discard restores 1,0,0 then undo restores 0,0,0.
        // Old order (undo then discard) would leave 1,0,0 and fail this assertion.
        assertEquals(new Vector3f(0, 0, 0), keyframe.getPosition());
        assertFalse(controller.hasPendingGizmoUndoForTests());
    }

    @Test
    void continuousDragGestureCommitsSingleHistoryEntry() {
        CameraKeyframe keyframe = new CameraKeyframe("k", 0.5f);
        keyframe.setPosition(new Vector3f(0, 0, 0));
        assertEquals(0, history.getUndoSize());

        CameraPathEditController controller = CameraPathEditController.getInstance();
        controller.armPendingKeyframeGizmoForTests(keyframe);
        keyframe.setPosition(new Vector3f(2, 3, 4));
        // Simulate release commit path used by production controller.
        controller.commitGizmoUndoTransaction(model);

        assertEquals(1, history.getUndoSize());
        assertEquals(new Vector3f(2, 3, 4), keyframe.getPosition());
        assertTrue(history.undo());
        assertEquals(new Vector3f(0, 0, 0), keyframe.getPosition());
        assertEquals(0, history.getUndoSize());
        assertEquals(1, history.getRedoSize());
    }
}
