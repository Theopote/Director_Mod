package com.director.client.camera;

/** Monotonic active time, including a pausable countdown. */
final class TakeClock {
    private long start;
    private long suspended;
    private boolean paused;

    void start(long now) {
        start = now + 3_000_000_000L;
        paused = false;
    }

    void alignFirstSample(long now) {
        if (!paused && now >= start) start = now;
    }

    boolean paused() { return paused; }

    void pause(long now) {
        if (paused) return;
        suspended = now;
        paused = true;
    }

    void toggle(long now) {
        if (!paused) pause(now);
        else {
            start += now - suspended;
            paused = false;
        }
    }

    long elapsed(long now) { return (paused ? suspended : now) - start; }
}
