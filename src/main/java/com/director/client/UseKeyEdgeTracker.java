package com.director.client;

/**
 * Rising-edge detector for the Minecraft use key.
 * <p>
 * {@link UseKeyPhysicalState.PressState#UNKNOWN} never clears suppress and never opens the editor.
 * After UNKNOWN, a reliable {@code UP} must be observed before the next {@code DOWN} can trigger.
 * Binding identity changes reset history so old binding state is not inherited.
 */
final class UseKeyEdgeTracker {
    private boolean wasPressed;
    private boolean suppressUntilRelease;
    /** After UNKNOWN (or rebind), ignore DOWN until a reliable UP. */
    private boolean requireReliableUp;
    /** null until first sample — first assignment is not treated as a rebind. */
    private String bindingToken;

    /**
     * @param bindingToken stable id of the current Use binding (empty if unknown)
     * @return true only on a reliable UP→DOWN while armed and not suppressed
     */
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
        requireReliableUp = false;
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
