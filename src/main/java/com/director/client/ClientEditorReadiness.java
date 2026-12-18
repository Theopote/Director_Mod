package com.director.client;

/**
 * Lightweight client editor readiness flags (no startup framework).
 * Opening the Director editor requires ImGui service creation and OpenGL backend init.
 * Shortcut init failure is tracked separately and must not be reported as full success.
 */
final class ClientEditorReadiness {
    private volatile boolean imguiServiceCreated;
    private volatile boolean imguiBackendReady;
    private volatile boolean shortcutsReady;
    private volatile boolean openBlockedLogged;

    void markImguiServiceCreated(boolean created) {
        imguiServiceCreated = created;
        if (!created) {
            imguiBackendReady = false;
        }
    }

    void markImguiBackendReady(boolean ready) {
        imguiBackendReady = ready;
    }

    void markShortcutsReady(boolean ready) {
        shortcutsReady = ready;
    }

    boolean isImguiServiceCreated() {
        return imguiServiceCreated;
    }

    boolean isImguiBackendReady() {
        return imguiBackendReady;
    }

    boolean isShortcutsReady() {
        return shortcutsReady;
    }

    /** Core gate: editor UI must not open without ImGui service + backend. */
    boolean canOpenEditor() {
        return imguiServiceCreated && imguiBackendReady;
    }

    boolean isFullyReady() {
        return canOpenEditor() && shortcutsReady;
    }

    /**
     * @return true the first time a blocked open is logged; subsequent calls return false until reset.
     */
    boolean tryLogOpenBlockedOnce() {
        if (openBlockedLogged) {
            return false;
        }
        openBlockedLogged = true;
        return true;
    }

    void resetOpenBlockedLog() {
        openBlockedLogged = false;
    }

    void reset() {
        imguiServiceCreated = false;
        imguiBackendReady = false;
        shortcutsReady = false;
        openBlockedLogged = false;
    }
}
