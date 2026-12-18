package com.director.client;

/**
 * Rising-edge detector for the Minecraft use key.
 * <p>
 * After construction, {@link #reset()}, UNKNOWN, or rebind: a reliable {@code UP} must be
 * observed before {@code DOWN} may open the editor. First sampled DOWN alone is never enough.
 */
final class UseKeyEdgeTracker {
    private boolean wasPressed;
    private boolean suppressUntilRelease;
    /** After init/reset/UNKNOWN/rebind, ignore DOWN until a reliable UP. */
    private boolean requireReliableUp = true;
    /** null until first sample — first assignment is not treated as a rebind. */
    private String bindingToken;

    boolean observe(UseKeyPhysicalState.PressState state, boolean armAllowed, String bindingToken) {
        applyBindingChange(bindingToken);
        if (state == UseKeyPhysicalState.PressState.UNKNOWN) {
            requireReliableUp = true;
            return false;
        }
        if (state == UseKeyPhysicalState.PressState.UP) {
            wasPressed = false;
            suppressUntilRelease = false;
            requireReliableUp = false;
            return false;
        }
        // DOWN
        boolean rising = !wasPressed;
        wasPressed = true;
        if (requireReliableUp || suppressUntilRelease || !armAllowed) {
            return false;
        }
        return rising;
    }

    boolean observe(UseKeyPhysicalState.PressState state, boolean armAllowed) {
        return observe(state, armAllowed, bindingToken);
    }

    void markScreenClosed() {
        suppressUntilRelease = true;
        wasPressed = true;
    }

    void noteHeldWhileBlocked(UseKeyPhysicalState.PressState state, String bindingToken) {
        applyBindingChange(bindingToken);
        if (state == UseKeyPhysicalState.PressState.UNKNOWN) {
            requireReliableUp = true;
            return;
        }
        if (state == UseKeyPhysicalState.PressState.UP) {
            wasPressed = false;
            suppressUntilRelease = false;
            requireReliableUp = false;
            return;
        }
        wasPressed = true;
    }

    void noteHeldWhileBlocked(UseKeyPhysicalState.PressState state) {
        noteHeldWhileBlocked(state, bindingToken);
    }

    void reset() {
        wasPressed = false;
        suppressUntilRelease = false;
        requireReliableUp = true;
        // Keep bindingToken so the next sample is not treated as a rebind.
    }

    private void applyBindingChange(String token) {
        String next = token == null ? "" : token;
        if (bindingToken == null) {
            bindingToken = next;
            return;
        }
        if (!next.equals(bindingToken)) {
            bindingToken = next;
            wasPressed = false;
            suppressUntilRelease = false;
            requireReliableUp = true;
        }
    }

    boolean isSuppressed() {
        return suppressUntilRelease;
    }

    boolean requiresReliableUp() {
        return requireReliableUp;
    }

    boolean wasPressed() {
        return wasPressed;
    }
}
