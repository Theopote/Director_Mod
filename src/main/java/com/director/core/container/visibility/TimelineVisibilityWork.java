package com.director.core.container.visibility;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;

/**
 * Resumable, server-thread-only reconciliation.
 *
 * <p>Prioritizes actual world diffs (hides not in {@code latestTarget}, shows not yet in {@code shown})
 * so in-memory set skips never starve real placements/deletions on 100k-block containers, while still
 * bounded by {@code deadlineNanos}. Pre-existing visible blocks are deferred to Phase 2 verification
 * and skipped immediately if superseded by a newer target during playback.</p>
 */
final class TimelineVisibilityWork {
    enum ApplyResult {
        SUCCESS,
        /** The chunk is not loaded yet; retry with bounded exponential backoff. */
        WAITING,
        /** A world write failed or did not materialize; retry on the next tick. */
        RETRY,
        /** Missing/corrupt snapshot data; never retry the same target. */
        FAILED
    }

    interface Apply {
        ApplyResult at(long position, boolean visible);
    }

    static final int MAX_TRANSIENT_ATTEMPTS = 12;
    private static final int SKIP_DEADLINE_CHECK_MASK = 255;

    private final LongSet shown;
    private final LongSet target;
    private LongSet latestTarget;
    private final LongIterator hides;
    private LongIterator shows;
    private final LongArrayFIFOQueue verifyQueue = new LongArrayFIFOQueue();
    private final LongArrayFIFOQueue retry = new LongArrayFIFOQueue();
    private final Long2ObjectMap<RetryState> retryStates = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Boolean> terminalFailures = new Long2ObjectOpenHashMap<>();
    private long tick;
    private long transientWaits;
    private long permanentFailures;
    private long retriesExhausted;

    private static final class RetryState {
        boolean visible;
        int attempts;
        long nextAttemptTick;

        RetryState(boolean visible) {
            this.visible = visible;
        }
    }

    TimelineVisibilityWork(LongSet shown, LongSet target) {
        this.shown = shown;
        this.target = target;
        this.latestTarget = target;
        this.hides = shown.iterator();
    }

    int process(int budget, long deadlineNanos, Apply apply) {
        tick++;
        terminalFailures.long2ObjectEntrySet().removeIf(entry -> {
            boolean desired = latestTarget.contains(entry.getLongKey());
            return desired != entry.getValue() || shown.contains(entry.getLongKey()) == desired;
        });
        if (budget <= 0 || System.nanoTime() >= deadlineNanos
                || com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
            return 0;
        }

        int inspected = 0;
        int skips = 0;

        // Phase 1a: Actual hides (in shown, NOT in latestTarget). In-memory skips do not burn write budget.
        while (shows == null && hides.hasNext() && inspected < budget) {
            if (com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                return inspected;
            }
            if ((skips & SKIP_DEADLINE_CHECK_MASK) == 0 && System.nanoTime() >= deadlineNanos) {
                return inspected;
            }
            long pos = hides.nextLong();
            if (latestTarget.contains(pos)) {
                skips++;
                continue;
            }
            inspected++;
            ApplyResult result = apply.at(pos, false);
            if (result == ApplyResult.SUCCESS) hides.remove();
            else if (recordFailure(pos, false, result)) retry.enqueue(pos);
            if (System.nanoTime() >= deadlineNanos) {
                return inspected;
            }
        }

        if (shows == null && !hides.hasNext()) {
            shows = target.iterator();
        }

        // Phase 1b: Actual new shows (in target & latestTarget, NOT yet in shown).
        // Pre-existing shown blocks are queued for Phase 2 background verification only if not superseded.
        while (shows != null && shows.hasNext() && inspected < budget) {
            if (com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                return inspected;
            }
            if ((skips & SKIP_DEADLINE_CHECK_MASK) == 0 && System.nanoTime() >= deadlineNanos) {
                return inspected;
            }
            long pos = shows.nextLong();
            if (!latestTarget.contains(pos)) {
                skips++;
                continue;
            }
            if (shown.contains(pos)) {
                if (latestTarget == target) {
                    verifyQueue.enqueue(pos);
                }
                skips++;
                continue;
            }
            inspected++;
            ApplyResult result = apply.at(pos, true);
            if (result == ApplyResult.SUCCESS) shown.add(pos);
            else if (recordFailure(pos, true, result)) retry.enqueue(pos);
            if (System.nanoTime() >= deadlineNanos) {
                return inspected;
            }
        }

        // Phase 2: Background verification of pre-existing visible blocks (dropped immediately if superseded).
        if (latestTarget != target && !verifyQueue.isEmpty()) {
            verifyQueue.clear();
        }
        while (shows != null && !shows.hasNext() && !verifyQueue.isEmpty() && inspected < budget) {
            if (com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                return inspected;
            }
            if ((skips & SKIP_DEADLINE_CHECK_MASK) == 0 && System.nanoTime() >= deadlineNanos) {
                return inspected;
            }
            long pos = verifyQueue.dequeueLong();
            if (!latestTarget.contains(pos)) {
                skips++;
                continue;
            }
            inspected++;
            ApplyResult result = apply.at(pos, true);
            if (result == ApplyResult.SUCCESS) shown.add(pos);
            else if (recordFailure(pos, true, result)) retry.enqueue(pos);
            if (System.nanoTime() >= deadlineNanos) {
                return inspected;
            }
        }

        // Phase 3: Bounded retries once initial scans finish.
        if (shows != null && !shows.hasNext() && verifyQueue.isEmpty()) {
            int remainingRetries = retry.size();
            while (remainingRetries-- > 0 && inspected < budget && System.nanoTime() < deadlineNanos) {
                if (com.director.persistence.ProjectWorldHandoffCoordinator.isWorldMutationBlocked()) {
                    return inspected;
                }
                long pos = retry.dequeueLong();
                RetryState state = retryStates.get(pos);
                if (state == null) continue;
                boolean visible = latestTarget.contains(pos);
                if (state.visible != visible) {
                    if (shown.contains(pos) == visible) {
                        retryStates.remove(pos);
                    } else {
                        state.visible = visible;
                        state.attempts = 0;
                        state.nextAttemptTick = tick;
                    }
                    continue;
                }
                if (state.nextAttemptTick > tick) {
                    retry.enqueue(pos);
                    continue;
                }
                inspected++;
                ApplyResult result = apply.at(pos, visible);
                if (result == ApplyResult.SUCCESS) {
                    if (visible) shown.add(pos);
                    else shown.remove(pos);
                    retryStates.remove(pos);
                } else {
                    if (recordFailure(pos, visible, result)) retry.enqueue(pos);
                }
            }
        }
        return inspected;
    }

    private boolean recordFailure(long pos, boolean visible, ApplyResult result) {
        if (result == ApplyResult.FAILED) {
            permanentFailures++;
            recordTerminalFailure(pos, visible);
            retryStates.remove(pos);
            return false;
        }
        RetryState state = retryStates.computeIfAbsent(pos, ignored -> new RetryState(visible));
        if (result == ApplyResult.WAITING) {
            transientWaits++;
            state.attempts = 0;
            state.nextAttemptTick = tick + 20;
            return true;
        }
        state.attempts++;
        if (state.attempts >= MAX_TRANSIENT_ATTEMPTS) {
            retriesExhausted++;
            recordTerminalFailure(pos, visible);
            retryStates.remove(pos);
            return false;
        }
        long delayTicks = 1;
        state.nextAttemptTick = tick + delayTicks;
        return true;
    }

    private void recordTerminalFailure(long pos, boolean visible) {
        terminalFailures.put(pos, Boolean.valueOf(visible));
    }

    boolean isComplete() {
        boolean verifyDone = latestTarget != target || verifyQueue.isEmpty();
        return shows != null && !shows.hasNext() && verifyDone && retryStates.isEmpty();
    }

    boolean hasFailures() {
        return !terminalFailures.isEmpty();
    }

    long permanentFailures() { return permanentFailures; }
    long transientWaits() { return transientWaits; }
    long retriesExhausted() { return retriesExhausted; }
    int pendingRetries() { return retryStates.size(); }

    LongSet target() { return target; }

    void updateLatestTarget(LongSet latest) {
        latestTarget = latest;
        if (latest != target && !verifyQueue.isEmpty()) {
            verifyQueue.clear();
        }
    }
}
