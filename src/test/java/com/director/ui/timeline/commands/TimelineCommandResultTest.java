package com.director.ui.timeline.commands;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimelineCommandResultTest {
    @Test void unsuccessfulCommandPreservesRedoAndReturnsItsResult() {
        var history = new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        try {
            assertEquals(TimelineCommand.Result.APPLIED, TimelineCommandBridge.execute(command(TimelineCommand.Result.APPLIED)));
            assertTrue(history.undo());
            for (var result : new TimelineCommand.Result[]{TimelineCommand.Result.REJECTED, TimelineCommand.Result.NO_CHANGE}) {
                assertEquals(result, TimelineCommandBridge.execute(command(result)));
                assertEquals(0, history.getUndoSize());
                assertEquals(1, history.getRedoSize());
            }
            assertTrue(history.redo());
            assertEquals(1, history.getUndoSize());
        } finally {
            TimelineCommandBridge.bind(null);
        }
    }

    private static TimelineCommand command(TimelineCommand.Result result) {
        return new TimelineCommand() {
            public void execute() {}
            public Result executeResult() { return result; }
            public void undo() {}
            public String getDescription() { return "result regression"; }
        };
    }
}
