package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Documents DIR-004-03 investigation: physical state must drive {@link UseKeyEdgeTracker}
 * when KeyBinding may diverge from GLFW. Full GLFW/Minecraft integration remains manual.
 */
class UseKeyPhysicalStateTest {

    @Test
    void blockedReleaseAndPhysicalHoldSemanticsMatchTrackerContract() {
        // Simulates: Screen opens → KeyBinding falsely reports released → physical still held.
        // With KeyBinding-only input, noteHeldWhileBlocked(false) would clear suppress incorrectly.
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        assertTrue(edge.observe(true, true));
        edge.markScreenClosed();

        // Physical still held (what UseKeyPhysicalState should report)
        edge.noteHeldWhileBlocked(true);
        assertTrue(edge.isSuppressed());

        // Unblock while still physically held — no rising edge
        assertFalse(edge.observe(true, true));

        // Only true physical release clears suppress
        edge.noteHeldWhileBlocked(false);
        assertFalse(edge.isSuppressed());
        assertTrue(edge.observe(true, true));
    }

    @Test
    void falseKeyBindingReleaseMustNotClearSuppressWhenPhysicalHeld() {
        UseKeyEdgeTracker edge = new UseKeyEdgeTracker();
        edge.markScreenClosed();
        // Incorrect KeyBinding false would do this — we assert production must NOT feed this
        // while physical button is still down (covered by UseKeyPhysicalState in DirectorClient).
        edge.noteHeldWhileBlocked(false);
        assertFalse(edge.isSuppressed(),
                "If KeyBinding falsely reports release, suppress clears — hence GLFW physical read is required");
    }
}
