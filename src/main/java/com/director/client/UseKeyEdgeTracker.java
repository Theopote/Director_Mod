package com.director.client;

/**
 * Rising-edge detector for the Minecraft use key (right-click).
 * <p>
 * Key history ({@code wasPressed}) is always updated from the real pressed state.
 * Whether opening the editor is allowed ({@code armAllowed}) only gates consumption —
 * it must never wipe key history (e.g. while holding RMB and switching tools).
 */
final class UseKeyEdgeTracker {
    private boolean wasPressed;
    private boolean suppressUntilRelease;

    /**
     * Observe the current use-key state.
     *
     * @param pressed    current use-key pressed state
     * @param armAllowed whether a rising edge may open the editor this tick
     * @return true only on a fresh press while armed and not suppressed
     */
    boolean observe(boolean pressed, boolean armAllowed) {
        boolean rising = pressed && !wasPressed;
        wasPressed = pressed;
        if (!pressed) {
            suppressUntilRelease = false;
            return false;
        }
        if (!armAllowed || suppressUntilRelease) {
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
     * While another screen is open: keep tracking pressed state.
     * A real release while blocked clears {@link #suppressUntilRelease}.
     */
    void noteHeldWhileBlocked(boolean pressed) {
        if (!pressed) {
            suppressUntilRelease = false;
        }
        wasPressed = pressed;
    }

    /** Full reset — only when the player leaves / client stops. */
    void reset() {
        wasPressed = false;
        suppressUntilRelease = false;
    }

    boolean isSuppressed() {
        return suppressUntilRelease;
    }

    boolean wasPressed() {
        return wasPressed;
    }
}
