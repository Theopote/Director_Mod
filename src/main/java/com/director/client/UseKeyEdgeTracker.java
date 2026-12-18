package com.director.client;

/**
 * Rising-edge detector for the Minecraft use key.
 * <p>
 * Key history is updated only from reliable {@link UseKeyPhysicalState.PressState#DOWN}/{@code UP}.
 * {@link UseKeyPhysicalState.PressState#UNKNOWN} must not clear suppress or invent a rising edge.
 */
final class UseKeyEdgeTracker {
    private boolean wasPressed;
    private boolean suppressUntilRelease;

    /**
     * @return true only on a reliable fresh press while armed and not suppressed
     */
    boolean observe(UseKeyPhysicalState.PressState state, boolean armAllowed) {
        if (state == UseKeyPhysicalState.PressState.UNKNOWN) {
            return false;
        }
        boolean pressed = state == UseKeyPhysicalState.PressState.DOWN;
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

    void markScreenClosed() {
        suppressUntilRelease = true;
        wasPressed = true;
    }

    void noteHeldWhileBlocked(UseKeyPhysicalState.PressState state) {
        if (state == UseKeyPhysicalState.PressState.UNKNOWN) {
            return;
        }
        boolean pressed = state == UseKeyPhysicalState.PressState.DOWN;
        if (!pressed) {
            suppressUntilRelease = false;
        }
        wasPressed = pressed;
    }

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
