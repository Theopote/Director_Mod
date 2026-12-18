package com.director.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 1.6: queue coalesces by path; flush writes the newest snapshot. */
class ActorLibrarySaveQueueOrderTest {

    @TempDir
    Path tempDir;

    @Test
    void newerFlushReplacesQueuedSnapshotForSamePath() {
        Path target = tempDir.resolve("actors.json");
        List<String> written = new ArrayList<>();
        AtomicInteger writes = new AtomicInteger();

        ActorLibrarySaveQueue queue = new ActorLibrarySaveQueue("test-actor-save", (path, snapshot) -> {
            writes.incrementAndGet();
            written.add(snapshot);
            return true;
        }, PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);

        queue.submit(target, "S1");
        assertEquals("S1", queue.pendingSnapshot(target));
        queue.submit(target, "S1b"); // coalesce: replace pending payload for same path
        assertEquals("S1b", queue.pendingSnapshot(target));

        assertTrue(queue.flush(target, "S2"));
        assertNull(queue.pendingSnapshot(target));
        assertFalse(written.isEmpty());
        assertEquals("S2", written.getLast());
    }
}
