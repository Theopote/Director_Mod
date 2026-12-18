package com.director.client;

/**
 * Production state machine for director mode activate / deactivate / disconnect.
 * Kept free of Minecraft types so lifecycle transitions are unit-testable.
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

    record DisconnectPlan(
            DirectorModeCleanup.Pending clientLevelSteps,
            boolean attemptSeasonIfWorldPresent,
            boolean abandonAllPendingAfter) {}

    boolean isActive() {
        return active;
    }

    boolean isCleanupPending() {
        return cleanupPending;
    }

    DirectorModeCleanup.Pending pendingSteps() {
        return pendingSteps;
    }

    /**
     * Soft-deactivate while Director UI is open must be ignored by callers.
     */
    static boolean shouldIgnoreSoftDeactivate(boolean directorScreenOpen) {
        return directorScreenOpen;
    }

    /**
     * Plan a force-deactivate.
     * <ul>
     *   <li>Active → Inactive: full cleanup ({@link DirectorModeCleanup.Pending#all()})</li>
     *   <li>Inactive + pending: retry only failed steps</li>
     *   <li>Inactive + no pending: noop</li>
     * </ul>
     */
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

    /**
     * Activate without discarding unfinished cleanup. Caller should retry pending once first.
     */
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

    /**
     * Disconnect: client-level selection+input must run; season is world-scoped and abandoned after
     * an optional one-shot clear while the old world is still available.
     */
    DisconnectPlan beginDisconnect() {
        active = false;
        return new DisconnectPlan(
                new DirectorModeCleanup.Pending(true, true, false),
                true,
                true);
    }

    /** After disconnect cleanup finished (success or abandoned). */
    void clearAllPending() {
        cleanupPending = false;
        pendingSteps = DirectorModeCleanup.Pending.none();
    }

    void abandonWorldScopedPending() {
        pendingSteps = pendingSteps.withoutSeason();
        cleanupPending = pendingSteps.any();
    }
}
