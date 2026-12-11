package com.director.actor.model.texture;

import java.util.HashSet;
import java.util.Set;

/** Tracks debounce, client dispatch and asynchronous reload completion as one operation. */
final class ResourceReloadReadiness {
    private long latest;
    private final Set<Long> pending = new HashSet<>();
    private Throwable failure;

    synchronized long requested() {
        failure = null;
        pending.add(++latest);
        return latest;
    }

    synchronized void completed(long request, Throwable error) {
        if (pending.remove(request) && request == latest) failure = error;
    }

    synchronized boolean awaiting() {
        if (failure != null) throw new IllegalStateException("Runtime resource reload failed", failure);
        return !pending.isEmpty();
    }
}
