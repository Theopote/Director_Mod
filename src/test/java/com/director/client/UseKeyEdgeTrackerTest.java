package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UseKeyEdgeTrackerTest {

    @Test
    void singlePressTriggersOnce() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.consumeRisingEdge(true));
        assertFalse(edge.consumeRisingEdge(true));
        assertFalse(edge.consumeRisingEdge(true));
    }

    @Test
    void holdDoesNotRetrigger() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.consumeRisingEdge(true));
        for (int i = 0; i < 20; i++) {
            assertFalse(edge.consumeRisingEdge(true));
        }
    }

    @Test
    void releaseThenPressTriggersAgain() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.consumeRisingEdge(true));
        assertFalse(edge.consumeRisingEdge(false));
        assertTrue(edge.consumeRisingEdge(true));
    }

    @Test
    void screenClosedWhileHeldSuppressesUntilRelease() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.consumeRisingEdge(true));
        edge.markScreenClosed();
        assertTrue(edge.isSuppressed());

        assertFalse(edge.consumeRisingEdge(true));
        assertFalse(edge.consumeRisingEdge(true));

        assertFalse(edge.consumeRisingEdge(false));
        assertFalse(edge.isSuppressed());
        assertTrue(edge.consumeRisingEdge(true));
    }

    @Test
    void noteHeldWhileBlockedPreservesSuppress() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        edge.noteHeldWhileBlocked(true);
        assertTrue(edge.isSuppressed());
        assertFalse(edge.consumeRisingEdge(true));

        edge.noteHeldWhileBlocked(false);
        assertTrue(edge.isSuppressed());
        assertFalse(edge.consumeRisingEdge(false));
        assertFalse(edge.isSuppressed());
    }

    @Test
    void resetClearsAllState() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        edge.reset();
        assertFalse(edge.isSuppressed());
        assertTrue(edge.consumeRisingEdge(true));
    }
}
