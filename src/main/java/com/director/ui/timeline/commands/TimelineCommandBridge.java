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

    /** Whether there is a command available to undo. */
    public static boolean canUndo() {
        TimelineCommandHistory current = history;
        return current != null && current.canUndo();
    }

    /** Whether there is a command available to redo. */
    public static boolean canRedo() {
        TimelineCommandHistory current = history;
        return current != null && current.canRedo();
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
