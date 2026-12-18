package com.director.client;

/**
 * Production state machine for director mode activate / deactivate / disconnect.
 * Kept free of Minecraft types so lifecycle transitions are unit-testable.
 * <p>
 * World-scoped pending (selection/season) is abandoned on disconnect.
 * Client-scoped input recovery is tracked separately via {@link ClientInputRecovery}.
 */
final class DirectorModeSession {
    private boolean active;
    private boolean cleanupPending;
    private DirectorModeCleanup.Pending pendingSteps = DirectorModeCleanup.Pending.none();

    record CleanupAttempt(boolean shouldRun, DirectorModeCleanup.Pending steps) {
        static CleanupAttempt noop() {
            return new CleanupAttempt(false, DirectorModeCleanup.Pending.none());
        }
    }

    /**
     * @param worldScopedSteps selection+season for one-shot world leave clear
     * @param runClientInputRestore whether to attempt input restore now
     */
    record DisconnectPlan(
            DirectorModeCleanup.Pending worldScopedSteps,
            boolean runClientInputRestore) {}

    boolean isActive() {
        return active;
    }

    boolean isCleanupPending() {
        return cleanupPending;
    }

    DirectorModeCleanup.Pending pendingSteps() {
        return pendingSteps;
    }

    static boolean shouldIgnoreSoftDeactivate(boolean directorScreenOpen) {
        return directorScreenOpen;
    }

    CleanupAttempt beginForceDeactivate() {
        if (!active && !cleanupPending) {
            return CleanupAttempt.noop();
        }
        boolean wasActive = active;
        active = false;
        DirectorModeCleanup.Pending attempt = wasActive
                ? DirectorModeCleanup.Pending.all()
                : pendingSteps;
        return new CleanupAttempt(true, attempt);
    }

    void applyCleanupResult(DirectorModeCleanup.Result result, DirectorModeCleanup.Pending attempted) {
        pendingSteps = result.nextPending(attempted);
        cleanupPending = pendingSteps.any();
    }

    void markActive() {
        active = true;
    }

    boolean needsPendingRetryBeforeActivate() {
        return cleanupPending && pendingSteps.any();
    }

    CleanupAttempt beginPendingRetry() {
        if (!cleanupPending || !pendingSteps.any()) {
            cleanupPending = false;
            pendingSteps = DirectorModeCleanup.Pending.none();
            return CleanupAttempt.noop();
        }
        return new CleanupAttempt(true, pendingSteps);
    }

    DisconnectPlan beginDisconnect() {
        active = false;
        // Selection + season are world-scoped; input is handled by ClientInputRecovery.
        return new DisconnectPlan(
                new DirectorModeCleanup.Pending(true, false, true),
                true);
    }

    /** Drop world-scoped steps after disconnect; do not fake client input success. */
    void abandonWorldScopedPending() {
        pendingSteps = new DirectorModeCleanup.Pending(false, pendingSteps.input(), false);
        cleanupPending = pendingSteps.any();
    }

    void clearAllPending() {
        cleanupPending = false;
        pendingSteps = DirectorModeCleanup.Pending.none();
    }

    /** After disconnect: clear world steps; clear input from session pending (owned by ClientInputRecovery). */
    void finishDisconnectSessionPending() {
        cleanupPending = false;
        pendingSteps = DirectorModeCleanup.Pending.none();
    }
}
