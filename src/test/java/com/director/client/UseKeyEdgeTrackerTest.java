package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UseKeyEdgeTrackerTest {

    /** Construct / reset require a reliable UP before any DOWN may open. */
    private static void armWithReliableUp(UseKeyEdgeTracker edge, String token) {
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, token));
        assertFalse(edge.requiresReliableUp());
    }

    @Test
    void firstDownAfterConstructDoesNotOpen() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.requiresReliableUp());
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }

    @Test
    void resetThenDownDoesNotOpenUntilUpThenDown() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        armWithReliableUp(edge, "mouse:1");
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        edge.reset();
        assertTrue(edge.requiresReliableUp());
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }

    @Test
    void upUnknownDownDoesNotOpenUntilReliableUpThenDown() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UNKNOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UNKNOWN, true, "mouse:1"));
        // UNKNOWN → DOWN must not open
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertTrue(edge.requiresReliableUp() || edge.wasPressed());
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }

    @Test
    void unknownDoesNotClearSuppress() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        armWithReliableUp(edge, "mouse:1");
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        edge.markScreenClosed();
        assertTrue(edge.isSuppressed());
        edge.noteHeldWhileBlocked(UseKeyPhysicalState.PressState.UNKNOWN, "mouse:1");
        assertTrue(edge.isSuppressed());
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        // Real UP while GUI-blocked clears suppress
        edge.noteHeldWhileBlocked(UseKeyPhysicalState.PressState.UP, "mouse:1");
        assertFalse(edge.isSuppressed());
        assertFalse(edge.requiresReliableUp());
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }

    @Test
    void holdThenArmDoesNotTrigger() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, false, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }

    @Test
    void rebindDoesNotInheritOldHistory() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        armWithReliableUp(edge, "mouse:1");
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        // Rebind while still conceptually held on new key sampling as DOWN
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "key:82"));
        assertTrue(edge.requiresReliableUp());
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "key:82"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "key:82"));
    }

    @Test
    void screenClosedWhileHeldSuppressesUntilRelease() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        armWithReliableUp(edge, "mouse:1");
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        edge.markScreenClosed();
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }

    @Test
    void unfocusedRecoveryRequiresReliableUp() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        armWithReliableUp(edge, "mouse:1");
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UNKNOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }
}
