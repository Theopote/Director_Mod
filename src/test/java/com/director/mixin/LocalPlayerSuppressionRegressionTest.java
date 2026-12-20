package com.director.mixin;

import com.director.client.LocalPlayerSuppressionPolicy;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.3-B (DIR-062-10): Regression tests for local-player and shadow suppression
 * in Director mode and video export, verifying actor isolation, exit/cancel recovery, and
 * reused {@code EntityRenderState} cleanup.
 */
class LocalPlayerSuppressionRegressionTest {

    @Test
    void suppressesLocalPlayerOnlyDuringDirectorOrExportAndRecoversOnExit() {
        Set<Object> suppressedStates = Collections.newSetFromMap(new WeakHashMap<>());
        Object reusedState = new Object();
        Object actorState = new Object();

        // Normal gameplay: neither Director nor export active
        boolean active = LocalPlayerSuppressionPolicy.shouldSuppressLocalPlayer(false, false);
        assertFalse(active);
        assertFalse(LocalPlayerSuppressionPolicy.updateSuppressedRenderState(suppressedStates, reusedState, active, true));
        assertFalse(LocalPlayerSuppressionPolicy.shouldCancelEntityRender(suppressedStates, reusedState, active));

        // Director mode active: local player suppressed, Director actor NOT suppressed
        active = LocalPlayerSuppressionPolicy.shouldSuppressLocalPlayer(false, true);
        assertTrue(active);
        assertTrue(LocalPlayerSuppressionPolicy.updateSuppressedRenderState(suppressedStates, reusedState, active, true));
        assertFalse(LocalPlayerSuppressionPolicy.updateSuppressedRenderState(suppressedStates, actorState, active, false));
        assertTrue(LocalPlayerSuppressionPolicy.shouldCancelEntityRender(suppressedStates, reusedState, active));
        assertFalse(LocalPlayerSuppressionPolicy.shouldCancelEntityRender(suppressedStates, actorState, active));

        // Video export active (even if HUD flag toggled): local player still suppressed
        active = LocalPlayerSuppressionPolicy.shouldSuppressLocalPlayer(true, false);
        assertTrue(active);
        assertTrue(LocalPlayerSuppressionPolicy.shouldCancelEntityRender(suppressedStates, reusedState, active));

        // Reused EntityRenderState reassigned to another entity must immediately lose suppression tag
        assertFalse(LocalPlayerSuppressionPolicy.updateSuppressedRenderState(suppressedStates, reusedState, active, false));
        assertFalse(LocalPlayerSuppressionPolicy.shouldCancelEntityRender(suppressedStates, reusedState, active));

        // Exit Director / export canceled or finished: suppression off & state restored
        LocalPlayerSuppressionPolicy.updateSuppressedRenderState(suppressedStates, reusedState, true, true);
        active = LocalPlayerSuppressionPolicy.shouldSuppressLocalPlayer(false, false);
        assertFalse(active);
        assertFalse(LocalPlayerSuppressionPolicy.shouldCancelEntityRender(suppressedStates, reusedState, active));
        assertFalse(LocalPlayerSuppressionPolicy.updateSuppressedRenderState(suppressedStates, reusedState, active, true));
        assertTrue(suppressedStates.isEmpty());
    }
}
