package com.director.client;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Lightweight connection/play session generation.
 * Distinct from {@link com.director.util.WorldIdentifier} (save identity) and dimension id.
 * Bumped on disconnect so delayed tasks from a prior join cannot run after re-entry.
 */
public final class WorldPlaySession {
    private static final AtomicLong GENERATOR = new AtomicLong(1L);
    private static volatile long current = 1L;

    private WorldPlaySession() {}

    public static long currentGeneration() {
        return current;
    }

    /** Call from DISCONNECT / CLIENT_STOPPING before world teardown completes. */
    public static void bump() {
        current = GENERATOR.incrementAndGet();
        com.director.persistence.ProjectWorldBinding.rotateSessionToken();
    }
}
