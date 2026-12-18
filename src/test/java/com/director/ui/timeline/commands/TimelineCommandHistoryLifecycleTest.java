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
        history.setMaxHistorySize(50);
        for (int i = 0; i < 30; i++) {
            TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("t" + i, TrackType.CAMERA)));
        }
        assertEquals(30, history.getUndoSize());

        history.setMaxHistorySize(15);
        assertEquals(15, history.getMaxHistorySize());
        assertEquals(15, history.getUndoSize());
        // Oldest entries dropped; newest tracks remain.
        assertTrue(model.getTracks().stream().anyMatch(t -> "t29".equals(t.getName())));
        assertTrue(history.canUndo());
    }

    @Test
    void projectRestoredDuringUndoDefersClearWithoutCrashing() {
        TimelineCommandBridge.execute(new AddTrackCommand(model, new TimelineTrack("a", TrackType.CAMERA)));
        assertEquals(1, history.getUndoSize());

        // Command that fires project_restored mid-undo; history must defer clear until mutation ends.
        TimelineCommandBridge.execute(new BaseTimelineCommand(model, "restore_signal") {
            @Override protected void doExecute() {}
            @Override protected void doUndo() {
                TimelineModel staging = new TimelineModel(new TimelineViewportState(), false);
                staging.setSuppressPersistenceWrites(true);
                model.commitRestoredState(staging, model.getViewportState());
            }
            @Override public boolean canUndo() { return true; }
            @Override public String getDescription() { return "restore signal"; }
        });
        assertEquals(2, history.getUndoSize());
        assertFalse(history.undo()); // identity changed mid-undo
        assertEquals(0, history.getUndoSize()); // deferred clear applied in finally
        assertEquals(0, history.getRedoSize());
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
