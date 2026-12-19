package com.director.ui.input;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.1-R: DIR-025 mouse ownership / poll-edge / open-isolation regressions.
 * Exercises production routing helpers (not a copied algorithm).
 */
class Phase261RMouseRoutingRegressionTest {

    @Test
    void closedDirectorDoesNotAssignSceneOwner_viaExportAndUiGates() {
        // When Director is closed, MouseMixin never calls resolvePressOwner.
        // When open + exporting + not over UI → EXPORT_BLOCK (no scene tool).
        assertEquals(
                DirectorMouseRouting.Owner.EXPORT_BLOCK,
                DirectorMouseRouting.resolvePressOwner(true, false, true, false, false, false));
    }

    @Test
    void uiOwnsPressOverSceneTools() {
        assertEquals(
                DirectorMouseRouting.Owner.UI,
                DirectorMouseRouting.resolvePressOwner(false, true, false, false, true, true));
    }

    @Test
    void exportBlocksSceneButUiStillReceivesClicks() {
        assertEquals(
                DirectorMouseRouting.Owner.UI,
                DirectorMouseRouting.resolvePressOwner(true, true, true, false, false, false));
        assertEquals(
                DirectorMouseRouting.Owner.EXPORT_BLOCK,
                DirectorMouseRouting.resolvePressOwner(true, false, true, false, false, false));
    }

    @Test
    void gizmoOnlyClaimsLeftButton() {
        assertEquals(
                DirectorMouseRouting.Owner.GIZMO,
                DirectorMouseRouting.resolvePressOwner(false, false, true, true, false, false));
        assertEquals(
                DirectorMouseRouting.Owner.SELECTION,
                DirectorMouseRouting.resolvePressOwner(false, false, false, true, false, false));
    }

    @Test
    void pointLightBeatsNonSelectionAndSelection() {
        assertEquals(
                DirectorMouseRouting.Owner.POINT_LIGHT,
                DirectorMouseRouting.resolvePressOwner(false, false, false, false, true, true));
    }

    @Test
    void nonSelectionBeatsSelection() {
        assertEquals(
                DirectorMouseRouting.Owner.NON_SELECTION_TOOL,
                DirectorMouseRouting.resolvePressOwner(false, false, false, false, false, true));
    }

    @Test
    void selectionIsDefaultSceneOwner() {
        assertEquals(
                DirectorMouseRouting.Owner.SELECTION,
                DirectorMouseRouting.resolvePressOwner(false, false, false, false, false, false));
    }

    @Test
    void pressReleaseOwnershipSurvivesMidDragUiCrossing() {
        DirectorMouseRouting routing = new DirectorMouseRouting();
        routing.begin(1, DirectorMouseRouting.Owner.SELECTION); // GLFW right = 1
        // Mid-drag: pointer over UI must not reassign.
        assertEquals(DirectorMouseRouting.Owner.SELECTION, routing.ownerOf(1));
        assertEquals(DirectorMouseRouting.Owner.SELECTION, routing.end(1));
        assertEquals(DirectorMouseRouting.Owner.NONE, routing.ownerOf(1));
    }

    @Test
    void leftAndRightOwnersAreIndependent() {
        DirectorMouseRouting routing = new DirectorMouseRouting();
        routing.begin(0, DirectorMouseRouting.Owner.SELECTION);
        routing.begin(1, DirectorMouseRouting.Owner.POINT_LIGHT);
        assertEquals(DirectorMouseRouting.Owner.SELECTION, routing.ownerOf(0));
        assertEquals(DirectorMouseRouting.Owner.POINT_LIGHT, routing.ownerOf(1));
        routing.end(0);
        assertEquals(DirectorMouseRouting.Owner.NONE, routing.ownerOf(0));
        assertEquals(DirectorMouseRouting.Owner.POINT_LIGHT, routing.ownerOf(1));
    }

    @Test
    void clearAllDropsStaleOwnersOnDirectorClose() {
        DirectorMouseRouting routing = new DirectorMouseRouting();
        routing.begin(0, DirectorMouseRouting.Owner.UI);
        routing.begin(1, DirectorMouseRouting.Owner.SELECTION);
        routing.clearAll();
        assertEquals(DirectorMouseRouting.Owner.NONE, routing.ownerOf(0));
        assertEquals(DirectorMouseRouting.Owner.NONE, routing.ownerOf(1));
    }

    @Test
    void pollEdge_syncWhileBlockedDoesNotLoseNextScenePress() {
        // Frame 1: press while blocked → no action, wasDown synced to true
        PollMouseEdge.Result r1 = PollMouseEdge.evaluate(true, false, true);
        assertFalse(r1.pressed());
        assertTrue(r1.nextWasDown());

        // Frame 2: still held, still blocked
        PollMouseEdge.Result r2 = PollMouseEdge.evaluate(true, r1.nextWasDown(), true);
        assertFalse(r2.pressed());

        // Frame 3: release while blocked
        PollMouseEdge.Result r3 = PollMouseEdge.evaluate(false, r2.nextWasDown(), true);
        assertFalse(r3.pressed());
        assertFalse(r3.nextWasDown());

        // Frame 4: real scene press
        PollMouseEdge.Result r4 = PollMouseEdge.evaluate(true, r3.nextWasDown(), false);
        assertTrue(r4.pressed());
    }

    @Test
    void pollEdge_stickyCaptureWithoutSyncWouldLosePress_documentedAntiPattern() {
        // Anti-pattern: update wasDown before checking block, then skip action.
        boolean down = true;
        boolean wasDown = false;
        boolean block = true;
        boolean pressed = down && !wasDown;
        wasDown = down; // updated even when blocked+skipped
        boolean acted = pressed && !block;
        assertFalse(acted);
        // Next frame: block clears but button still held → edge already gone
        block = false;
        pressed = down && !wasDown;
        assertFalse(pressed, "sticky capture without sync permanently eats the edge");
    }

    @Test
    void pollEdge_longPressFiresOnce() {
        PollMouseEdge.Result press = PollMouseEdge.evaluate(true, false, false);
        assertTrue(press.pressed());
        PollMouseEdge.Result hold1 = PollMouseEdge.evaluate(true, press.nextWasDown(), false);
        assertFalse(hold1.pressed());
        PollMouseEdge.Result hold2 = PollMouseEdge.evaluate(true, hold1.nextWasDown(), false);
        assertFalse(hold2.pressed());
        PollMouseEdge.Result release = PollMouseEdge.evaluate(false, hold2.nextWasDown(), false);
        assertFalse(release.pressed());
        PollMouseEdge.Result again = PollMouseEdge.evaluate(true, release.nextWasDown(), false);
        assertTrue(again.pressed());
    }

    @Test
    void pollEdge_quickClickNotLostWhenUnblocked() {
        PollMouseEdge.Result press = PollMouseEdge.evaluate(true, false, false);
        assertTrue(press.pressed());
        PollMouseEdge.Result release = PollMouseEdge.evaluate(false, press.nextWasDown(), false);
        assertFalse(release.pressed());
        assertFalse(release.nextWasDown());
    }

    @Test
    void onePhysicalClickHasSingleSceneOwner() {
        // Priority ladder guarantees mutual exclusion among scene owners.
        DirectorMouseRouting.Owner owner = DirectorMouseRouting.resolvePressOwner(
                false, false, false, false, true, true);
        assertEquals(DirectorMouseRouting.Owner.POINT_LIGHT, owner);
        assertNotEquals(DirectorMouseRouting.Owner.NON_SELECTION_TOOL, owner);
        assertNotEquals(DirectorMouseRouting.Owner.SELECTION, owner);
    }
}
