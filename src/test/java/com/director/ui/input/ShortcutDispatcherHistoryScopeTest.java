package com.director.ui.input;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies global Undo/Redo shortcut scoping in {@link ShortcutDispatcher}.
 */
class ShortcutDispatcherHistoryScopeTest {

    @Test
    void undoAndRedoAllowedGloballyOutsideContainerTreeAndActiveWidget() {
        assertTrue(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_UNDO, false, false));
        assertTrue(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_REDO, false, false));
    }

    @Test
    void undoAndRedoBlockedWhenContainerTreeFocusedOrWidgetActive() {
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_UNDO, true, false));
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_REDO, true, false));
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_UNDO, false, true));
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_REDO, false, true));
    }

    @Test
    void otherTimelineShortcutsAreNotMadeGlobalByHistoryRule() {
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_DELETE, false, false));
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.TIMELINE_COPY, false, false));
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(ShortcutAction.PLAY_PAUSE, false, false));
        assertFalse(ShortcutDispatcher.allowGlobalHistoryShortcut(null, false, false));
    }
}
