package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UseKeyEdgeTrackerTest {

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
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        edge.markScreenClosed();
        assertTrue(edge.isSuppressed());
        edge.noteHeldWhileBlocked(UseKeyPhysicalState.PressState.UNKNOWN, "mouse:1");
        assertTrue(edge.isSuppressed());
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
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
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        // Rebind while still conceptually held on new key sampling as DOWN
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "key:82"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "key:82"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "key:82"));
    }

    @Test
    void screenClosedWhileHeldSuppressesUntilRelease() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        edge.markScreenClosed();
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true, "mouse:1"));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true, "mouse:1"));
    }
}
