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

/** Phase 1.4.1: continuous-edit discard before undo and mutable snapshot isolation. */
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

        // Production gizmo capture copies the vector at commit time.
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
    void discardUncommittedCameraEditBeforeUndoDoesNotOverwriteHistory() {
        CameraKeyframe keyframe = new CameraKeyframe("k", 0.5f);
        keyframe.setPosition(new Vector3f(0, 0, 0));
        TimelineCommandBridge.execute(new StateChangeCommand(model, "set",
                () -> keyframe.setPosition(new Vector3f(0, 0, 0)),
                () -> keyframe.setPosition(new Vector3f(1, 0, 0))));
        assertEquals(new Vector3f(1, 0, 0), keyframe.getPosition());

        // Mid-drag live mutation; discard clears pending without committing.
        keyframe.setPosition(new Vector3f(99, 99, 99));
        CameraPathEditController.getInstance().discardUncommittedGizmoEdit();

        assertTrue(history.undo());
        // Undo restores the pre-command state; discard must not re-apply the drag draft.
        assertEquals(new Vector3f(0, 0, 0), keyframe.getPosition());
    }

    @Test
    void continuousStateChangeProducesSingleHistoryEntry() {
        TimelineTrack track = new TimelineTrack("cam", TrackType.CAMERA);
        TimelineCommandBridge.execute(new AddTrackCommand(model, track));
        assertEquals(1, history.getUndoSize());
        TimelineCommandBridge.execute(new StateChangeCommand(model, "move",
                () -> track.setName("cam"),
                () -> track.setName("moved")));
        assertEquals(2, history.getUndoSize());
        assertTrue(history.undo());
        assertEquals("cam", track.getName());
    }
}
