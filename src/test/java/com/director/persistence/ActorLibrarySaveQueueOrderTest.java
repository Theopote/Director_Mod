package com.director.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.1 DIR-016-00: coalesce, delayed overwrite protection, path isolation, retry snapshot. */
class ActorLibrarySaveQueueOrderTest {

    @TempDir
    Path tempDir;

    @Test
    void newerFlushReplacesQueuedSnapshotForSamePath() {
        Path target = tempDir.resolve("actors.json");
        List<String> written = new ArrayList<>();

        ActorLibrarySaveQueue queue = new ActorLibrarySaveQueue("test-actor-save", (path, snapshot) -> {
            written.add(snapshot);
            return true;
        }, PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);

        queue.submit(target, "S1");
        assertEquals("S1", queue.pendingSnapshot(target));
        queue.submit(target, "S1b");
        assertEquals("S1b", queue.pendingSnapshot(target));

        assertTrue(queue.flush(target, "S2"));
        assertNull(queue.pendingSnapshot(target));
        assertFalse(written.isEmpty());
        assertEquals("S2", written.getLast());
    }

    @Test
    void immediateFlushCancelsPendingDelayedWriteForSamePath() throws Exception {
        Path target = tempDir.resolve("actors.json");
        List<String> written = new ArrayList<>();

        ActorLibrarySaveQueue queue = new ActorLibrarySaveQueue("test-actor-save-delay", (path, snapshot) -> {
            synchronized (written) {
                written.add(snapshot);
            }
            return true;
        }, PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);

        queue.submit(target, "S1-delayed");
        assertEquals("S1-delayed", queue.pendingSnapshot(target));

        // Flush before the 1s delayed task fires; schedule(cancel) must prevent S1 from landing after S2.
        assertTrue(queue.flush(target, "S2-immediate"));
        assertNull(queue.pendingSnapshot(target));

        Thread.sleep(1200);
        synchronized (written) {
            assertEquals(List.of("S2-immediate"), written);
        }
    }

    @Test
    void differentPathsRemainIsolated() {
        Path worldA = tempDir.resolve("world-a").resolve("actors.json");
        Path worldB = tempDir.resolve("world-b").resolve("actors.json");
        List<String> writtenA = new ArrayList<>();
        List<String> writtenB = new ArrayList<>();

        ActorLibrarySaveQueue queue = new ActorLibrarySaveQueue("test-actor-save-paths", (path, snapshot) -> {
            if (path.equals(worldA)) writtenA.add(snapshot);
            else if (path.equals(worldB)) writtenB.add(snapshot);
            return true;
        }, PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);

        queue.submit(worldA, "A1");
        queue.submit(worldB, "B1");
        queue.submit(worldA, "A2");
        assertEquals("A2", queue.pendingSnapshot(worldA));
        assertEquals("B1", queue.pendingSnapshot(worldB));

        assertTrue(queue.flush(worldA, "A3"));
        assertNull(queue.pendingSnapshot(worldA));
        assertEquals("B1", queue.pendingSnapshot(worldB));
        assertEquals("A3", writtenA.getLast());
        assertTrue(writtenB.isEmpty());

        assertTrue(queue.flush(worldB, "B2"));
        assertEquals("B2", writtenB.getLast());
        assertNull(queue.pendingSnapshot(worldB));
    }

    @Test
    void failedWriteRetriesNewestPendingSnapshot() throws Exception {
        Path target = tempDir.resolve("actors.json");
        AtomicBoolean failOnce = new AtomicBoolean(true);
        AtomicReference<String> lastWritten = new AtomicReference<>();
        CountDownLatch retried = new CountDownLatch(1);

        ActorLibrarySaveQueue queue = new ActorLibrarySaveQueue("test-actor-save-retry", (path, snapshot) -> {
            if (failOnce.compareAndSet(true, false)) {
                return false;
            }
            lastWritten.set(snapshot);
            retried.countDown();
            return true;
        }, PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);

        assertFalse(queue.flush(target, "S-fail"));
        assertEquals("S-fail", queue.pendingSnapshot(target));

        // Coalesce a newer snapshot while the 3s retry is pending.
        queue.submit(target, "S-newest");
        assertEquals("S-newest", queue.pendingSnapshot(target));

        assertTrue(retried.await(5, TimeUnit.SECONDS), "retry should write newest snapshot");
        assertEquals("S-newest", lastWritten.get());
        assertNull(queue.pendingSnapshot(target));
    }
}
