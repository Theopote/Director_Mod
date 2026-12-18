package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UseKeyEdgeTrackerTest {

    @Test
    void singlePressTriggersOnceWhenArmed() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(true, true));
        assertFalse(edge.observe(true, true));
        assertFalse(edge.observe(true, true));
    }

    @Test
    void holdDoesNotRetrigger() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(true, true));
        for (int i = 0; i < 20; i++) {
            assertFalse(edge.observe(true, true));
        }
    }

    @Test
    void releaseThenPressTriggersAgain() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(true, true));
        assertFalse(edge.observe(false, true));
        assertTrue(edge.observe(true, true));
    }

    @Test
    void holdThenArmDoesNotTriggerWithoutNewPress() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        // Holding RMB without Director tool / while recording
        assertFalse(edge.observe(true, false));
        assertFalse(edge.observe(true, false));
        // Switch to Director tool / recording ends while still held
        assertFalse(edge.observe(true, true));
        assertFalse(edge.observe(true, true));
        // Only a real release + press opens
        assertFalse(edge.observe(false, true));
        assertTrue(edge.observe(true, true));
    }

    @Test
    void recordingEndWhileHeldDoesNotOpen() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertFalse(edge.observe(true, false)); // recording
        assertFalse(edge.observe(true, true));  // recording ended, still held
    }

    @Test
    void screenClosedWhileHeldSuppressesUntilRelease() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(true, true));
        edge.markScreenClosed();
        assertTrue(edge.isSuppressed());

        assertFalse(edge.observe(true, true));
        assertFalse(edge.observe(false, true));
        assertFalse(edge.isSuppressed());
        assertTrue(edge.observe(true, true));
    }

    @Test
    void releaseWhileBlockedClearsSuppress() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        assertTrue(edge.isSuppressed());

        edge.noteHeldWhileBlocked(true);
        assertTrue(edge.isSuppressed());

        edge.noteHeldWhileBlocked(false);
        assertFalse(edge.isSuppressed());
        assertFalse(edge.wasPressed());

        // Release while blocked cleared suppress — a new press may open
        assertTrue(edge.observe(true, true));
    }

    @Test
    void unblockWhileStillHeldDoesNotCreateRisingEdge() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        edge.noteHeldWhileBlocked(true);
        // Leave UI while still holding — arm becomes true but wasPressed already true
        assertFalse(edge.observe(true, true));
        assertFalse(edge.observe(false, true));
        assertTrue(edge.observe(true, true));
    }

    @Test
    void resetClearsAllState() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        edge.reset();
        assertFalse(edge.isSuppressed());
        assertTrue(edge.observe(true, true));
    }
}
