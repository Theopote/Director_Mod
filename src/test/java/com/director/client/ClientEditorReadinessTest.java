package com.director.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientEditorReadinessTest {

    @Test
    void editorRequiresImguiServiceAndBackend() {
        ClientEditorReadiness readiness = new ClientEditorReadiness();
        assertFalse(readiness.canOpenEditor());

        readiness.markImguiServiceCreated(true);
        assertFalse(readiness.canOpenEditor());

        readiness.markImguiBackendReady(true);
        assertTrue(readiness.canOpenEditor());
        assertFalse(readiness.isFullyReady());

        readiness.markShortcutsReady(true);
        assertTrue(readiness.isFullyReady());
    }

    @Test
    void shortcutFailureDoesNotBlockEditorWhenImguiReady() {
        ClientEditorReadiness readiness = new ClientEditorReadiness();
        readiness.markImguiServiceCreated(true);
        readiness.markImguiBackendReady(true);
        readiness.markShortcutsReady(false);

        assertTrue(readiness.canOpenEditor());
        assertFalse(readiness.isFullyReady());
    }

    @Test
    void openBlockedLogIsThrottled() {
        ClientEditorReadiness readiness = new ClientEditorReadiness();
        assertTrue(readiness.tryLogOpenBlockedOnce());
        assertFalse(readiness.tryLogOpenBlockedOnce());
        readiness.resetOpenBlockedLog();
        assertTrue(readiness.tryLogOpenBlockedOnce());
    }

    @Test
    void losingImguiServiceClearsBackend() {
        ClientEditorReadiness readiness = new ClientEditorReadiness();
        readiness.markImguiServiceCreated(true);
        readiness.markImguiBackendReady(true);
        readiness.markImguiServiceCreated(false);
        assertFalse(readiness.isImguiBackendReady());
        assertFalse(readiness.canOpenEditor());
    }
}
