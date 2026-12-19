package com.director.client;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-036-02 / DIR-036-03: close cleanup isolation and session reopen. */
class DirectorSessionReopenHotfixTest {

    @Test
    void cleanupOrderIsSelectionInputSeason() {
        List<String> order = new ArrayList<>();
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                () -> order.add("selection"),
                () -> order.add("input"),
                () -> order.add("season"),
                LoggerFactory.getLogger(DirectorSessionReopenHotfixTest.class));
        assertTrue(result.allOk());
        assertEquals(List.of("selection", "input", "season"), order);
    }

    @Test
    void seasonStillRunsWhenEarlierStepsFail() {
        AtomicInteger season = new AtomicInteger();
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                () -> {
                    throw new IllegalStateException("selection boom");
                },
                () -> {
                    throw new IllegalStateException("input boom");
                },
                season::incrementAndGet,
                LoggerFactory.getLogger(DirectorSessionReopenHotfixTest.class));
        assertFalse(result.selectionOk());
        assertFalse(result.inputOk());
        assertTrue(result.seasonOk());
        assertEquals(1, season.get());
        assertFalse(result.allOk());
    }

    @Test
    void openCloseOpenSessionCycle() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();
        assertTrue(session.isActive());

        DirectorModeSession.CleanupAttempt close1 = session.beginForceDeactivate();
        assertTrue(close1.shouldRun());
        session.applyCleanupResult(new DirectorModeCleanup.Result(true, true, true), close1.steps());
        assertFalse(session.isActive());
        assertFalse(session.isCleanupPending());

        session.markActive();
        assertTrue(session.isActive(), "must reopen after successful close");

        DirectorModeSession.CleanupAttempt close2 = session.beginForceDeactivate();
        assertTrue(close2.shouldRun());
        session.applyCleanupResult(new DirectorModeCleanup.Result(true, true, true), close2.steps());
        assertFalse(session.isActive());

        // Repeat close while idle is a no-op
        DirectorModeSession.CleanupAttempt noop = session.beginForceDeactivate();
        assertFalse(noop.shouldRun());

        session.markActive();
        assertTrue(session.isActive());
    }

    @Test
    void seasonCleanupFailureLeavesPendingButAllowsRetryThenActivate() {
        DirectorModeSession session = new DirectorModeSession();
        session.markActive();
        DirectorModeSession.CleanupAttempt attempt = session.beginForceDeactivate();
        session.applyCleanupResult(new DirectorModeCleanup.Result(true, true, false), attempt.steps());
        assertTrue(session.isCleanupPending());
        assertTrue(session.needsPendingRetryBeforeActivate());

        DirectorModeSession.CleanupAttempt retry = session.beginPendingRetry();
        assertTrue(retry.shouldRun());
        assertTrue(retry.steps().season());
        session.applyCleanupResult(new DirectorModeCleanup.Result(true, true, true), retry.steps());
        assertFalse(session.isCleanupPending());

        session.markActive();
        assertTrue(session.isActive());
    }

    @Test
    void tenCloseOpenCyclesLeaveSessionActive() {
        DirectorModeSession session = new DirectorModeSession();
        for (int i = 0; i < 10; i++) {
            session.markActive();
            assertTrue(session.isActive());
            DirectorModeSession.CleanupAttempt attempt = session.beginForceDeactivate();
            assertTrue(attempt.shouldRun());
            session.applyCleanupResult(new DirectorModeCleanup.Result(true, true, true), attempt.steps());
            assertFalse(session.isActive());
            assertFalse(session.isCleanupPending());
        }
        session.markActive();
        assertTrue(session.isActive());
        assertFalse(session.isCleanupPending());
    }
}
