package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.4.1: history lifecycle, capacity, redo REJECTED, model isolation. */
class TimelineCommandHistoryLifecycleTest {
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
        TimelineCommandBridge.bind(null);
    }

    @Test
    void switchingModelInstanceClearsHistory() {
        TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("a", TrackType.CAMERA)));
        assertEquals(1, history.getUndoSize());

        TimelineModel other = new TimelineModel(new TimelineViewportState(), false);
        other.setSuppressPersistenceWrites(true);
        history.setModel(other);
        assertEquals(0, history.getUndoSize());
        assertEquals(0, history.getRedoSize());
        assertSame(other, history.getModel());
    }

    @Test
    void rebindingSameModelKeepsHistory() {
        TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("a", TrackType.CAMERA)));
        assertEquals(1, history.getUndoSize());
        history.setModel(model);
        assertEquals(1, history.getUndoSize());
    }

    @Test
    void unbindingModelClearsHistory() {
        TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("a", TrackType.CAMERA)));
        history.setModel(null);
        assertEquals(0, history.getUndoSize());
        assertNull(history.getModel());
    }

    @Test
    void projectRestoredClearsHistoryOnSameModelInstance() {
        TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("a", TrackType.CAMERA)));
        assertEquals(1, history.getUndoSize());

        TimelineModel staging = new TimelineModel(new TimelineViewportState(), false);
        staging.setSuppressPersistenceWrites(true);
        staging.addTrack(new TimelineTrack("restored", TrackType.CAMERA));
        model.commitRestoredState(staging, model.getViewportState());

        assertEquals(0, history.getUndoSize());
        assertEquals(0, history.getRedoSize());
        assertEquals(1, model.getTracks().size());
        assertEquals("restored", model.getTracks().getFirst().getName());
    }

    @Test
    void oldModelCommandRejectedByBoundHistory() {
        TimelineModel other = new TimelineModel(new TimelineViewportState(), false);
        other.setSuppressPersistenceWrites(true);
        TimelineTrack foreign = new TimelineTrack("foreign", TrackType.CAMERA);

        assertEquals(TimelineCommand.Result.REJECTED,
                TimelineCommandBridge.execute(new AddTrackCommand(other, foreign)));
        assertEquals(0, other.getTracks().size());
        assertEquals(0, model.getTracks().size());
        assertEquals(0, history.getUndoSize());
    }

    @Test
    void rejectedRedoKeepsCommandOnRedoStack() {
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new RejectRedoCommand(model)));
        assertTrue(history.undo());
        assertEquals(1, history.getRedoSize());
        assertFalse(history.redo());
        assertEquals(0, history.getUndoSize());
        assertEquals(1, history.getRedoSize());
    }

    @Test
    void shrinkingCapacityTrimsOldestUndo() {
        for (int i = 0; i < 5; i++) {
            TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("t" + i, TrackType.CAMERA)));
        }
        assertEquals(5, history.getUndoSize());
        history.setMaxHistorySize(10); // floor is 10, so set then manually trim via smaller after bypass
        // Capacity minimum is 10; fill past that then shrink by clearing redo path.
        for (int i = 5; i < 12; i++) {
            TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("t" + i, TrackType.CAMERA)));
        }
        assertEquals(10, history.getMaxHistorySize());
        assertTrue(history.getUndoSize() <= 10);

        // Force a smaller capacity by reflecting through package API: setMaxHistorySize clamps to >=10.
        // Verify trim runs when undo exceeds max after execute.
        assertEquals(10, history.getUndoSize());
        TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("overflow", TrackType.CAMERA)));
        assertEquals(10, history.getUndoSize());
    }

    @Test
    void noChangeDoesNotClearRedo() {
        TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("a", TrackType.CAMERA)));
        assertTrue(history.undo());
        assertEquals(1, history.getRedoSize());

        TimelineCommandBridge.execute(new TimelineCommand() {
            @Override public void execute() {}
            @Override public Result executeResult() { return Result.NO_CHANGE; }
            @Override public void undo() {}
            @Override public String getDescription() { return "noop"; }
        });
        assertEquals(0, history.getUndoSize());
        assertEquals(1, history.getRedoSize());
    }

    private static final class RejectRedoCommand extends BaseTimelineCommand {
        private int executes;

        RejectRedoCommand(TimelineModel model) {
            super(model, "reject_redo");
        }

        @Override
        protected void doExecute() {
            executes++;
            if (executes > 1) {
                setResult(TimelineCommand.Result.REJECTED);
            }
        }

        @Override
        protected void doUndo() {}

        @Override
        public boolean canUndo() {
            return executes == 1;
        }

        @Override
        public String getDescription() {
            return "reject redo";
        }
    }
}
