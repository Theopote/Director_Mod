package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.4: history stack failure safety for execute / undo / redo. */
class TimelineCommandHistorySafetyTest {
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
    void executeUndoRedoRoundTrip() {
        TimelineTrack track = new TimelineTrack("cam", TrackType.CAMERA);
        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddTrackCommand(model, track)));
        assertEquals(1, history.getUndoSize());
        assertTrue(history.undo());
        assertEquals(0, model.getTracks().size());
        assertTrue(history.redo());
        assertEquals(1, model.getTracks().size());
        assertEquals(track, model.getTracks().getFirst());
    }

    @Test
    void newCommandAfterUndoClearsRedo() {
        TimelineTrack a = new TimelineTrack("a", TrackType.CAMERA);
        TimelineTrack b = new TimelineTrack("b", TrackType.CAMERA);
        TimelineCommandBridge.execute(new AddTrackCommand(model, a));
        assertTrue(history.undo());
        assertEquals(1, history.getRedoSize());
        TimelineCommandBridge.execute(new AddTrackCommand(model, b));
        assertEquals(0, history.getRedoSize());
        assertEquals(1, history.getUndoSize());
        assertFalse(history.redo());
    }

    @Test
    void failedExecutePreservesRedoStack() {
        TimelineTrack track = new TimelineTrack("cam", TrackType.CAMERA);
        TimelineCommandBridge.execute(new AddTrackCommand(model, track));
        assertTrue(history.undo());
        assertEquals(1, history.getRedoSize());

        assertThrows(IllegalStateException.class,
                () -> TimelineCommandBridge.execute(new BoomExecuteCommand(model)));
        assertEquals(0, history.getUndoSize());
        assertEquals(1, history.getRedoSize());
        assertTrue(history.redo());
        assertEquals(1, model.getTracks().size());
    }

    @Test
    void failedUndoKeepsCommandOnUndoStack() {
        assertEquals(TimelineCommand.Result.APPLIED, TimelineCommandBridge.execute(new BoomUndoCommand(model)));
        assertEquals(1, history.getUndoSize());
        assertThrows(IllegalStateException.class, history::undo);
        assertEquals(1, history.getUndoSize());
        assertEquals(0, history.getRedoSize());
    }

    @Test
    void failedRedoKeepsCommandOnRedoStack() {
        assertEquals(TimelineCommand.Result.APPLIED, TimelineCommandBridge.execute(new BoomRedoCommand(model)));
        assertTrue(history.undo());
        assertEquals(1, history.getRedoSize());
        assertThrows(IllegalStateException.class, history::redo);
        assertEquals(0, history.getUndoSize());
        assertEquals(1, history.getRedoSize());
    }

    @Test
    void rejectedUndoKeepsCommandOnUndoStack() {
        assertEquals(TimelineCommand.Result.APPLIED, TimelineCommandBridge.execute(new RejectUndoCommand(model)));
        assertFalse(history.undo());
        assertEquals(1, history.getUndoSize());
        assertEquals(0, history.getRedoSize());
    }

    @Test
    void noChangeCommandDoesNotEnterHistory() {
        TimelineCommandBridge.execute(new TimelineCommand() {
            public void execute() {}
            public Result executeResult() { return Result.NO_CHANGE; }
            public void undo() {}
            public String getDescription() { return "noop"; }
        });
        assertEquals(0, history.getUndoSize());
        assertEquals(0, history.getRedoSize());
    }

    @Test
    void timelineResetClearsHistory() {
        TimelineTrack track = new TimelineTrack("cam", TrackType.CAMERA);
        TimelineCommandBridge.execute(new AddTrackCommand(model, track));
        assertEquals(1, history.getUndoSize());
        model.notifyModelChanged("timeline_reset");
        assertEquals(0, history.getUndoSize());
        assertEquals(0, history.getRedoSize());
    }

    private static final class BoomExecuteCommand extends BaseTimelineCommand {
        BoomExecuteCommand(TimelineModel model) { super(model, "boom_execute"); }
        @Override protected void doExecute() { throw new IllegalStateException("execute boom"); }
        @Override protected void doUndo() {}
        @Override public String getDescription() { return "boom execute"; }
    }

    private static final class BoomUndoCommand extends BaseTimelineCommand {
        private boolean applied;
        BoomUndoCommand(TimelineModel model) { super(model, "boom_undo"); }
        @Override protected void doExecute() { applied = true; }
        @Override protected void doUndo() { throw new IllegalStateException("undo boom"); }
        @Override public boolean canUndo() { return applied; }
        @Override public String getDescription() { return "boom undo"; }
    }

    private static final class BoomRedoCommand extends BaseTimelineCommand {
        private int executes;
        BoomRedoCommand(TimelineModel model) { super(model, "boom_redo"); }
        @Override protected void doExecute() {
            executes++;
            if (executes > 1) throw new IllegalStateException("redo boom");
        }
        @Override protected void doUndo() {}
        @Override public boolean canUndo() { return true; }
        @Override public String getDescription() { return "boom redo"; }
    }

    private static final class RejectUndoCommand extends BaseTimelineCommand {
        private boolean applied;
        RejectUndoCommand(TimelineModel model) { super(model, "reject_undo"); }
        @Override protected void doExecute() { applied = true; }
        @Override protected void doUndo() { setResult(TimelineCommand.Result.REJECTED); }
        @Override public boolean canUndo() { return applied; }
        @Override public String getDescription() { return "reject undo"; }
    }
}
