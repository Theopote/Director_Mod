package com.director.actor.model.texture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResourceReloadReadinessTest {
    @Test void waitsThroughDebounceDispatchAndEveryInFlightReload() {
        var state = new ResourceReloadReadiness();
        assertFalse(state.awaiting());
        long first = state.requested();
        assertTrue(state.awaiting());
        long newer = state.requested();
        state.completed(newer, null);
        assertTrue(state.awaiting());
        state.completed(first, null);
        assertFalse(state.awaiting());
    }

    @Test void failuresAreReportedAndRetryCannotBeOverwrittenByAnOlderCompletion() {
        var state = new ResourceReloadReadiness();
        long failed = state.requested();
        state.completed(failed, new IllegalStateException("failed"));
        assertThrows(IllegalStateException.class, state::awaiting);
        long retry = state.requested();
        state.completed(failed, new IllegalStateException("late duplicate"));
        assertTrue(state.awaiting());
        state.completed(retry, null);
        assertFalse(state.awaiting());
    }
}
