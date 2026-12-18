package com.director.ui.timeline.commands;

/** Shared entry point for editor actions that participate in the timeline undo stack. */
public final class TimelineCommandBridge {
    private static volatile TimelineCommandHistory history;

    private TimelineCommandBridge() {}

    public static void bind(TimelineCommandHistory commandHistory) {
        history = commandHistory;
    }

    /** Whether an undo history is currently bound for editor commands. */
    public static boolean isBound() {
        return history != null;
    }

    public static TimelineCommand.Result execute(TimelineCommand command) {
        if (command == null) return TimelineCommand.Result.NO_CHANGE;
        TimelineCommandHistory current = history;
        if (current == null) {
            throw new IllegalStateException(
                    "Timeline command history is not bound: " + command.getDescription());
        }
        return current.executeCommand(command);
    }
}
