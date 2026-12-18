package com.director.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Production lifecycle transitions via {@link DirectorModeSession} (no Minecraft).
 */
class DirectorModeSessionTest {

    @Test
    void firstExitRunsAllCleanupSteps() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();

        DirectorModeSession.CleanupAttempt attempt = session.beginForceDeactivate();
        assertTrue(attempt.shouldRun());
        assertEquals(DirectorModeCleanup.Pending.all(), attempt.steps());
        assertFalse(session.isActive());

        List<String> ran = new ArrayList<>();
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                attempt.steps(),
                () -> ran.add("selection"),
                () -> ran.add("input"),
                () -> ran.add("season"),
                null);
        session.applyCleanupResult(result, attempt.steps());

        assertEquals(List.of("selection", "input", "season"), ran);
        assertFalse(session.isCleanupPending());
    }

    @Test
    void stepFailureDoesNotBlockOthers() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();
        DirectorModeSession.CleanupAttempt attempt = session.beginForceDeactivate();

        AtomicInteger season = new AtomicInteger();
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                attempt.steps(),
                () -> {
                    throw new IllegalStateException("selection");
                },
                () -> {
                    throw new IllegalStateException("input");
                },
                season::incrementAndGet,
                null);
        session.applyCleanupResult(result, attempt.steps());

        assertEquals(1, season.get());
        assertTrue(session.isCleanupPending());
        assertTrue(session.pendingSteps().selection());
        assertTrue(session.pendingSteps().input());
        assertFalse(session.pendingSteps().season());
    }

    @Test
    void sameExitRetryOnlyRunsFailedSteps() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();
        DirectorModeSession.CleanupAttempt first = session.beginForceDeactivate();

        AtomicInteger selection = new AtomicInteger();
        AtomicInteger input = new AtomicInteger();
        AtomicInteger season = new AtomicInteger();

        DirectorModeCleanup.Result firstResult = DirectorModeCleanup.run(
                first.steps(),
                selection::incrementAndGet,
                () -> {
                    throw new IllegalStateException("input fail");
                },
                season::incrementAndGet,
                null);
        session.applyCleanupResult(firstResult, first.steps());
        assertEquals(1, selection.get());
        assertEquals(1, season.get());
        assertTrue(session.isCleanupPending());

        // Same exit retry (still inactive + pending)
        DirectorModeSession.CleanupAttempt retry = session.beginForceDeactivate();
        assertTrue(retry.shouldRun());
        assertFalse(retry.steps().selection());
        assertTrue(retry.steps().input());
        assertFalse(retry.steps().season());

        DirectorModeCleanup.Result retryResult = DirectorModeCleanup.run(
                retry.steps(),
                selection::incrementAndGet,
                input::incrementAndGet,
                season::incrementAndGet,
                null);
        session.applyCleanupResult(retryResult, retry.steps());

        assertEquals(1, selection.get(), "selection must not re-run");
        assertEquals(1, season.get(), "season must not re-run");
        assertEquals(1, input.get());
        assertFalse(session.isCleanupPending());
    }

    @Test
    void reactivateThenExitRunsFullCleanupAgain() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();

        // First exit: input fails
        DirectorModeSession.CleanupAttempt first = session.beginForceDeactivate();
        session.applyCleanupResult(DirectorModeCleanup.run(
                first.steps(),
                () -> {},
                () -> {
                    throw new IllegalStateException("input");
                },
                () -> {},
                null), first.steps());
        assertTrue(session.pendingSteps().input());
        assertFalse(session.pendingSteps().selection());
        assertFalse(session.pendingSteps().season());

        // Activate while pending still fails once
        assertTrue(session.needsPendingRetryBeforeActivate());
        DirectorModeSession.CleanupAttempt beforeActivate = session.beginPendingRetry();
        session.applyCleanupResult(DirectorModeCleanup.run(
                beforeActivate.steps(),
                () -> {},
                () -> {
                    throw new IllegalStateException("input still");
                },
                () -> {},
                null), beforeActivate.steps());
        assertTrue(session.isCleanupPending());
        session.markActive();

        // Second real exit must run ALL steps (new Active→Inactive), not reuse old pending
        AtomicInteger selection = new AtomicInteger();
        AtomicInteger input = new AtomicInteger();
        AtomicInteger season = new AtomicInteger();
        DirectorModeSession.CleanupAttempt second = session.beginForceDeactivate();
        assertEquals(DirectorModeCleanup.Pending.all(), second.steps());

        session.applyCleanupResult(DirectorModeCleanup.run(
                second.steps(),
                selection::incrementAndGet,
                input::incrementAndGet,
                season::incrementAndGet,
                null), second.steps());

        assertEquals(1, selection.get());
        assertEquals(1, input.get());
        assertEquals(1, season.get());
        assertFalse(session.isCleanupPending());
    }

    @Test
    void activateKeepsFailedPending() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();
        DirectorModeSession.CleanupAttempt exit = session.beginForceDeactivate();
        session.applyCleanupResult(DirectorModeCleanup.run(
                exit.steps(),
                () -> {},
                () -> {
                    throw new IllegalStateException("input");
                },
                () -> {},
                null), exit.steps());

        session.markActive();
        assertTrue(session.isActive());
        assertTrue(session.isCleanupPending());
        assertTrue(session.pendingSteps().input());
    }

    @Test
    void disconnectAbandonsWorldSeasonAndClearsSessionPending() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();
        DirectorModeSession.CleanupAttempt exit = session.beginForceDeactivate();
        session.applyCleanupResult(DirectorModeCleanup.run(
                exit.steps(),
                () -> {},
                () -> {
                    throw new IllegalStateException("input");
                },
                () -> {
                    throw new IllegalStateException("season");
                },
                null), exit.steps());
        assertTrue(session.pendingSteps().season());

        DirectorModeSession.DisconnectPlan plan = session.beginDisconnect();
        assertTrue(plan.worldScopedSteps().selection());
        assertFalse(plan.worldScopedSteps().input());
        assertTrue(plan.worldScopedSteps().season());
        assertTrue(plan.runClientInputRestore());

        session.abandonWorldScopedPending();
        session.finishDisconnectSessionPending();
        assertFalse(session.isCleanupPending());
        assertEquals(DirectorModeCleanup.Pending.none(), session.pendingSteps());
    }

    @Test
    void repeatExitWithNoPendingIsNoop() {
        DirectorModeSession session = new DirectorModeSession();
        assertFalse(session.beginForceDeactivate().shouldRun());

        session.markActive();
        DirectorModeSession.CleanupAttempt exit = session.beginForceDeactivate();
        session.applyCleanupResult(DirectorModeCleanup.run(
                exit.steps(), () -> {}, () -> {}, () -> {}, null), exit.steps());

        assertFalse(session.beginForceDeactivate().shouldRun());
    }

    @Test
    void softDeactivateIgnoredWhileUiOpen() {
        assertTrue(DirectorModeSession.shouldIgnoreSoftDeactivate(true));
        assertFalse(DirectorModeSession.shouldIgnoreSoftDeactivate(false));
    }
}
