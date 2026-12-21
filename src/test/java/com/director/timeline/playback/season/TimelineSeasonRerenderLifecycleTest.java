package com.director.timeline.playback.season;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-068-01 / DIR-068-02 regression tests for {@link TimelineSeasonController#flushRerender}
 * lifecycle: world/renderer/session isolation, pending vs enqueued vs dispatched semantics,
 * coalescing, newer-request preservation, and failure retry.
 */
class TimelineSeasonRerenderLifecycleTest {

    private static final class FakeHost implements TimelineSeasonController.RerenderDispatchHost {
        Object world = new Object();
        Object renderer = new Object();
        long sessionGen = 1L;
        boolean onRenderThread = false;
        boolean throwOnRebuild = false;
        final Deque<Runnable> queue = new ArrayDeque<>();
        final List<Object> rebuiltWorlds = new ArrayList<>();

        @Override public Object currentWorld() { return world; }
        @Override public Object currentRenderer() { return renderer; }
        @Override public long currentSessionGeneration() { return sessionGen; }
        @Override public boolean isOnRenderThread() { return onRenderThread; }
        @Override public void executeOnRenderThread(Runnable task) { queue.add(task); }
        @Override public void performRebuild(Object w, Object r) {
            if (throwOnRebuild) throw new IllegalStateException("simulated rebuild failure");
            rebuiltWorlds.add(w);
        }

        void runNextQueued() {
            Runnable task = queue.poll();
            assertNotNull(task, "expected a queued rerender task");
            task.run();
        }
    }

    private TimelineSeasonController controller;

    @BeforeEach
    void setup() {
        controller = TimelineSeasonController.getInstance();
        controller.resetRerenderStateForTest();
    }

    @AfterEach
    void tearDown() {
        controller.resetRerenderStateForTest();
    }

    @Test
    void dir068_01_worldSwitchDiscardsStaleQueuedRebuildWithoutTouchingNewWorld() {
        var host = new FakeHost();
        Object worldA = host.world;
        Object worldB = new Object();

        controller.markRerenderRequested();
        controller.flushRerender(true, host, 1_000L);
        assertEquals(1, host.queue.size());
        assertTrue(controller.hasPendingRerender(), "queued task not yet executed must stay pending");

        // Switch to world B before queued task executes
        host.world = worldB;
        host.runNextQueued();

        assertTrue(host.rebuiltWorlds.isEmpty(), "stale world-A task must not rebuild world B");
        assertFalse(controller.hasPendingRerender(), "discarded stale request with no newer request converges");
        assertNotSame(worldA, host.world);
    }

    @Test
    void dir068_01_disconnectAndFastReentryDiscardsPriorSessionTaskAndPreservesNewSessionRequest() {
        var host = new FakeHost();
        controller.markRerenderRequested();
        controller.flushRerender(true, host, 1_000L);
        assertEquals(1, host.queue.size());

        // Disconnect + fast re-entry bumps session generation and starts a new request
        host.sessionGen++;
        host.world = new Object();
        Object newWorld = host.world;
        controller.markRerenderRequested();
        controller.flushRerender(true, host, 2_000L);
        assertEquals(2, host.queue.size());

        // Old session task runs first -> discarded, must NOT clear new session's pending state
        host.runNextQueued();
        assertTrue(host.rebuiltWorlds.isEmpty());
        assertTrue(controller.hasPendingRerender(), "stale task must not clear newer session's pending rerender");

        // New session task runs -> rebuilds newWorld and converges
        host.runNextQueued();
        assertEquals(List.of(newWorld), host.rebuiltWorlds);
        assertFalse(controller.hasPendingRerender());
    }

    @Test
    void dir068_02_enqueuedTaskStaysPendingCoalescesAndNeverClearsNewerRequest() {
        var host = new FakeHost();
        controller.markRerenderRequested();
        controller.flushRerender(true, host, 1_000L);
        // Repeated flush while same generation is already enqueued must coalesce
        controller.flushRerender(true, host, 1_050L);
        assertEquals(1, host.queue.size(), "duplicate flush for same generation must coalesce");
        assertTrue(controller.hasPendingRerender());

        // Newer request arrives BEFORE first queued task executes
        controller.markRerenderRequested();
        host.runNextQueued();
        assertEquals(1, host.rebuiltWorlds.size());
        assertTrue(controller.hasPendingRerender(), "finishing gen 1 must not clear newer gen 2 request");

        // Next flush dispatches gen 2
        controller.flushRerender(true, host, 2_000L);
        assertEquals(1, host.queue.size());
        host.runNextQueued();
        assertEquals(2, host.rebuiltWorlds.size());
        assertFalse(controller.hasPendingRerender());
    }

    @Test
    void dir068_02_failedRebuildKeepsPendingAndRetriesCleanly() {
        var host = new FakeHost();
        host.throwOnRebuild = true;
        controller.markRerenderRequested();
        controller.flushRerender(true, host, 1_000L);
        host.runNextQueued();

        assertTrue(host.rebuiltWorlds.isEmpty());
        assertTrue(controller.hasPendingRerender(), "failed rebuild must remain pending for retry");

        host.throwOnRebuild = false;
        controller.flushRerender(true, host, 2_000L);
        host.runNextQueued();
        assertEquals(1, host.rebuiltWorlds.size());
        assertFalse(controller.hasPendingRerender());
    }
}
