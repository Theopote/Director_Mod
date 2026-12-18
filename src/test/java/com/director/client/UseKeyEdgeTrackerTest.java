package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UseKeyEdgeTrackerTest {

    @Test
    void singlePressTriggersOnceWhenArmed() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
    }

    @Test
    void holdThenArmDoesNotTriggerWithoutNewPress() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, false));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
    }

    @Test
    void unknownDoesNotClearSuppressOrFire() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
        edge.markScreenClosed();
        assertTrue(edge.isSuppressed());

        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UNKNOWN, true));
        assertTrue(edge.isSuppressed());
        edge.noteHeldWhileBlocked(UseKeyPhysicalState.PressState.UNKNOWN);
        assertTrue(edge.isSuppressed());

        edge.noteHeldWhileBlocked(UseKeyPhysicalState.PressState.UP);
        assertFalse(edge.isSuppressed());
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
    }

    @Test
    void focusLossUnknownThenStillHeldDoesNotRisingEdge() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
        // Window blur → UNKNOWN samples
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UNKNOWN, true));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UNKNOWN, true));
        // Focus back, still held — wasPressed stayed true
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
    }

    @Test
    void screenClosedWhileHeldSuppressesUntilRelease() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
        edge.markScreenClosed();
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
        assertFalse(edge.observe(UseKeyPhysicalState.PressState.UP, true));
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
    }

    @Test
    void resetClearsAllState() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        edge.reset();
        assertFalse(edge.isSuppressed());
        assertTrue(edge.observe(UseKeyPhysicalState.PressState.DOWN, true));
    }
}
