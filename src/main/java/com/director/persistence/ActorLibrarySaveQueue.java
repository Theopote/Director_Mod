package com.director.persistence;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;

public final class ActorLibrarySaveQueue {
    private final ScheduledExecutorService executor;
    private final BiPredicate<Path, String> writer;
    private final String sourceId;
    private final Map<Path, String> pending = new LinkedHashMap<>();
    private ScheduledFuture<?> scheduled;

    public ActorLibrarySaveQueue(String name, BiPredicate<Path, String> writer, String sourceId) {
        this.writer = writer;
        this.sourceId = sourceId;
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            var thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Reopening a world before a retry must see the newest captured edits. */
    public synchronized String pendingSnapshot(Path target) {
        return pending.get(target);
    }

    public synchronized void submit(Path target, String snapshot) {
        pending.put(target, snapshot);
        schedule(1000);
    }

    public synchronized boolean flush(Path target, String snapshot) {
        pending.put(target, snapshot);
        boolean saved = write(target, snapshot);
        if (saved) pending.remove(target);
        else schedule(3000);
        return saved;
    }

    /** Drop a deferred write so a later project/world cannot be overwritten by a stale snapshot. */
    public synchronized void discard(Path target) {
        if (target == null) return;
        pending.remove(target.toAbsolutePath().normalize());
        // Also try exact key in case callers stored a non-normalized path.
        pending.remove(target);
    }

    public synchronized void discardAll() {
        pending.clear();
    }

    /** Test/diagnostics: whether a deferred snapshot is still queued for {@code target}. */
    public synchronized boolean hasPending(Path target) {
        if (target == null) return false;
        return pending.containsKey(target) || pending.containsKey(target.toAbsolutePath().normalize());
    }

    private void schedule(long delayMs) {
        if (scheduled != null) scheduled.cancel(false);
        scheduled = executor.schedule(this::flushPending, delayMs, TimeUnit.MILLISECONDS);
    }

    private synchronized void flushPending() {
        pending.entrySet().removeIf(entry -> write(entry.getKey(), entry.getValue()));
        if (!pending.isEmpty()) schedule(3000);
    }

    private boolean write(Path path, String snapshot) {
        boolean saved;
        String detail = null;
        try {
            saved = writer.test(path, snapshot);
        } catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(ActorLibrarySaveQueue.class).error("Unable to save actor library {}", path, failure);
            saved = false;
            detail = failure.getMessage();
        }
        if (saved) PersistenceSaveStatus.reportSuccess(PersistenceSaveStatus.Domain.ACTOR, sourceId);
        else if (detail != null) PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.ACTOR, sourceId, detail, path);
        return saved;
    }
}
