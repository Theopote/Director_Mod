package com.director.core.container.visibility;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import static com.director.core.container.visibility.TimelineVisibilityWork.ApplyResult.*;
import static org.junit.jupiter.api.Assertions.*;

class TimelineVisibilityWorkTest {
    @Test void failedVerificationOfRecordedVisibleBlockIsRetriedUntilItsChunkIsReady() {
        var shown = new LongOpenHashSet(new long[] {1});
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {1}));
        work.process(10, Long.MAX_VALUE, (pos, visible) -> WAITING);
        assertFalse(work.isComplete());
        var attempts = new AtomicInteger();
        for (int tick = 0; tick < 19; tick++) {
            work.process(10, Long.MAX_VALUE, (pos, visible) -> fail("retry is still backing off"));
        }
        work.process(10, Long.MAX_VALUE, (pos, visible) -> { attempts.incrementAndGet(); return SUCCESS; });
        assertEquals(1, attempts.get());
        assertTrue(work.isComplete());
    }
    @Test void submittedTargetKeepsAdvancingOnServerTicksWithoutAnotherClientFrame() {
        var shown = new LongOpenHashSet();
        var target = new LongOpenHashSet();
        for (int i = 0; i < 10_000; i++) target.add(i);
        // One frame submits the full target, then only server ticks run.
        var work = new TimelineVisibilityWork(shown, target);
        for (int tick = 0; tick < 4; tick++) work.process(3000, Long.MAX_VALUE, (pos, visible) -> SUCCESS);
        assertTrue(work.isComplete());
        assertEquals(10_000, shown.size());
    }
    @Test void largeTargetConvergesAcrossSmallBudgetsWithoutRestartingScans() {
        var shown = new LongOpenHashSet();
        var target = new LongOpenHashSet();
        for (int i = 0; i < 100_000; i++) target.add(i);
        var work = new TimelineVisibilityWork(shown, target);
        var writes = new AtomicInteger();
        int ticks = 0;
        while (!work.isComplete() && ticks++ < 2000) {
            assertTrue(work.process(128, Long.MAX_VALUE, (pos, visible) -> {
                assertTrue(visible); writes.incrementAndGet(); return SUCCESS;
            }) <= 128);
        }
        assertTrue(work.isComplete());
        assertEquals(target, shown);
        assertEquals(100_000, writes.get());
    }

    @Test void unavailablePositionsConsumeBudgetAndRetryAfterLoading() {
        var shown = new LongOpenHashSet();
        var target = new LongOpenHashSet(new long[] {1, 2, 3});
        var work = new TimelineVisibilityWork(shown, target);
        var attempts = new AtomicInteger();
        for (int i = 0; i < 10; i++) {
            int before = attempts.get();
            int used = work.process(2, Long.MAX_VALUE, (pos, visible) -> { attempts.incrementAndGet(); return WAITING; });
            assertTrue(used <= 2);
            assertTrue(attempts.get() - before <= 2);
            assertFalse(work.isComplete());
        }
        while (!work.isComplete()) work.process(2, Long.MAX_VALUE, (pos, visible) -> SUCCESS);
        assertEquals(target, shown);
    }

    @Test void alreadyCorrectWorldAcknowledgesBothHideAndShow() {
        var shown = new LongOpenHashSet(new long[] {1, 2, 3});
        var target = new LongOpenHashSet(new long[] {3, 4});
        var work = new TimelineVisibilityWork(shown, target);
        while (!work.isComplete()) work.process(1, Long.MAX_VALUE, (pos, visible) -> SUCCESS);
        assertEquals(target, shown);
    }

    @Test void recordedVisibleBlocksAreRecheckedSoExternalWorldEditsCanBeCorrected() {
        var shown = new LongOpenHashSet(new long[] {1});
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {1}));
        var checks = new AtomicInteger();
        while (!work.isComplete()) work.process(1, Long.MAX_VALUE, (pos, visible) -> {
            assertTrue(visible); checks.incrementAndGet(); return SUCCESS;
        });
        assertEquals(1, checks.get());
    }

    @Test void hideAndShowConvergeWithoutInvalidatingIterators() {
        var shown = new LongOpenHashSet(new long[] {1, 2, 3, 4});
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {5}));
        while (!work.isComplete()) work.process(1, Long.MAX_VALUE, (pos, visible) -> SUCCESS);
        assertTrue(work.isComplete());
        assertEquals(new LongOpenHashSet(new long[] {5}), shown);
    }

    @Test void expiredTimeBudgetDoesNoWorldWork() {
        var work = new TimelineVisibilityWork(new LongOpenHashSet(), new LongOpenHashSet(new long[] {1}));
        assertEquals(0, work.process(100, 0, (pos, visible) -> fail("deadline exceeded")));
        assertFalse(work.isComplete());
    }

    @Test void permanentFailureIsNotRequeued() {
        var shown = new LongOpenHashSet();
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {1}));
        var attempts = new AtomicInteger();
        work.process(10, Long.MAX_VALUE, (pos, visible) -> {
            attempts.incrementAndGet();
            return FAILED;
        });
        assertTrue(work.isComplete());
        assertTrue(work.hasFailures());
        assertEquals(1, work.permanentFailures());
        assertEquals(0, work.pendingRetries());
        work.process(10, Long.MAX_VALUE, (pos, visible) -> {
            attempts.incrementAndGet();
            return SUCCESS;
        });
        assertEquals(1, attempts.get());
    }

    @Test void newerTargetCanSupersedeAPermanentFailure() {
        var shown = new LongOpenHashSet();
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {1}));
        work.process(10, Long.MAX_VALUE, (pos, visible) -> FAILED);
        assertTrue(work.hasFailures());
        work.updateLatestTarget(new LongOpenHashSet());
        work.process(10, Long.MAX_VALUE, (pos, visible) -> fail("obsolete target must not be retried"));
        assertTrue(work.isComplete());
        assertFalse(work.hasFailures());
    }

    @Test void writeFailureRetriesOnTheNextTickAndCanConverge() {
        var shown = new LongOpenHashSet();
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {1}));
        var attempts = new AtomicInteger();
        work.process(10, Long.MAX_VALUE, (pos, visible) -> {
            attempts.incrementAndGet();
            return RETRY;
        });
        assertFalse(work.isComplete());
        assertEquals(1, work.pendingRetries());
        assertFalse(work.hasFailures());

        work.process(10, Long.MAX_VALUE, (pos, visible) -> {
            attempts.incrementAndGet();
            return SUCCESS;
        });
        assertTrue(work.isComplete());
        assertEquals(2, attempts.get());
        assertEquals(new LongOpenHashSet(new long[] {1}), shown);
    }

    @Test void repeatedWriteFailureStopsAtRetryLimit() {
        var work = new TimelineVisibilityWork(new LongOpenHashSet(), new LongOpenHashSet(new long[] {1}));
        var attempts = new AtomicInteger();
        for (int i = 0; i < TimelineVisibilityWork.MAX_TRANSIENT_ATTEMPTS; i++) {
            work.process(10, Long.MAX_VALUE, (pos, visible) -> {
                attempts.incrementAndGet();
                return RETRY;
            });
        }
        assertTrue(work.isComplete());
        assertTrue(work.hasFailures());
        assertEquals(TimelineVisibilityWork.MAX_TRANSIENT_ATTEMPTS, attempts.get());
        assertEquals(1, work.retriesExhausted());
        assertEquals(0, work.pendingRetries());
    }

    @Test void unloadedChunkWaitsWithoutExhaustingWriteRetries() {
        var shown = new LongOpenHashSet();
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {1}));
        var attempts = new AtomicInteger();
        work.process(10, Long.MAX_VALUE, (pos, visible) -> {
            attempts.incrementAndGet();
            return WAITING;
        });
        assertEquals(1, attempts.get());
        work.process(10, Long.MAX_VALUE, (pos, visible) -> {
            attempts.incrementAndGet();
            return WAITING;
        });
        assertEquals(1, attempts.get(), "retry must respect its backoff window");

        for (int tick = 0; tick < TimelineVisibilityWork.MAX_TRANSIENT_ATTEMPTS * 25; tick++) {
            work.process(10, Long.MAX_VALUE, (pos, visible) -> {
                attempts.incrementAndGet();
                return WAITING;
            });
        }
        assertFalse(work.isComplete());
        assertFalse(work.hasFailures());
        assertTrue(attempts.get() > TimelineVisibilityWork.MAX_TRANSIENT_ATTEMPTS);
        assertEquals(0, work.retriesExhausted());
        assertEquals(1, work.pendingRetries());

        while (!work.isComplete()) {
            work.process(10, Long.MAX_VALUE, (pos, visible) -> SUCCESS);
        }
        assertTrue(shown.contains(1));
    }

    @Test void seekingAwayDoesNotWaitForAnObsoleteUnloadedTarget() {
        var shown = new LongOpenHashSet();
        var work = new TimelineVisibilityWork(shown, new LongOpenHashSet(new long[] {1, 2, 3}));
        work.process(10, Long.MAX_VALUE, (pos, visible) -> WAITING);
        assertFalse(work.isComplete());
        work.updateLatestTarget(new LongOpenHashSet());
        work.process(10, Long.MAX_VALUE, (pos, visible) -> fail("obsolete target must not edit the world"));
        assertTrue(work.isComplete());
        assertTrue(shown.isEmpty());
    }

    @Test void incrementalBuildAndDemolitionPrioritizeRealDiffsWithoutStarvingBudget() {
        // 50,000 already-shown blocks + 500 newly revealed blocks: all 500 must land in 1 tick with budget=500.
        var shown = new LongOpenHashSet(50_500);
        var buildTarget = new LongOpenHashSet(50_500);
        for (int i = 0; i < 50_000; i++) {
            shown.add(i);
            buildTarget.add(i);
        }
        for (int i = 50_000; i < 50_500; i++) {
            buildTarget.add(i);
        }
        var buildWork = new TimelineVisibilityWork(shown, buildTarget);
        var buildWrites = new AtomicInteger();
        int buildUsed = buildWork.process(500, Long.MAX_VALUE, (pos, visible) -> {
            assertTrue(visible);
            assertTrue(pos >= 50_000, "Phase 1b must place new blocks before re-verifying already-shown blocks");
            buildWrites.incrementAndGet();
            return SUCCESS;
        });
        assertEquals(500, buildWrites.get());
        assertEquals(500, buildUsed);
        assertEquals(50_500, shown.size());

        // Demolition: remove 500 blocks from 50,500 shown: all 500 must delete in 1 tick with budget=500.
        var demoTarget = new LongOpenHashSet(50_000);
        for (int i = 0; i < 50_000; i++) {
            demoTarget.add(i);
        }
        var demoWork = new TimelineVisibilityWork(shown, demoTarget);
        var demoDeletes = new AtomicInteger();
        int demoUsed = demoWork.process(500, Long.MAX_VALUE, (pos, visible) -> {
            assertFalse(visible);
            assertTrue(pos >= 50_000);
            demoDeletes.incrementAndGet();
            return SUCCESS;
        });
        assertEquals(500, demoDeletes.get());
        assertEquals(500, demoUsed);
        assertEquals(50_000, shown.size());
    }
}
