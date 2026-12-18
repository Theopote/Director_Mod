package com.director.client;

/**
 * Rising-edge detector for the Minecraft use key (right-click).
 * Holding the key does not re-trigger; closing the editor while held suppresses
 * until the key is released and pressed again.
 */
final class UseKeyEdgeTracker {
    private boolean wasPressed;
    private boolean suppressUntilRelease;

    /**
     * @param pressed current use-key pressed state
     * @return true only on a fresh press that is not suppressed
     */
    boolean consumeRisingEdge(boolean pressed) {
        boolean rising = pressed && !wasPressed;
        wasPressed = pressed;
        if (!pressed) {
            suppressUntilRelease = false;
            return false;
        }
        if (suppressUntilRelease) {
            return false;
        }
        return rising;
    }

    /** Call when the Director screen closes while the use key may still be held. */
    void markScreenClosed() {
        suppressUntilRelease = true;
        wasPressed = true;
    }

    /**
     * While another screen is open, keep tracking pressed state without clearing
     * {@link #suppressUntilRelease} (set by {@link #markScreenClosed()}).
     */
    void noteHeldWhileBlocked(boolean pressed) {
        wasPressed = pressed;
    }

    void reset() {
        wasPressed = false;
        suppressUntilRelease = false;
    }

    boolean isSuppressed() {
        return suppressUntilRelease;
    }
}
