package com.director.core.animation.effect;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared live-particle budget per 50 ms window, shared by block effects and actor event particles.
 * <p>
 * Phase 2.10-F.1 (F0-P1-04):
 * <ul>
 *   <li>Real-time editing &amp; preview uses a 50 ms wall-clock window ({@code System.nanoTime() / 50_000_000L}).</li>
 *   <li>Offline video export uses an isolated 50 ms simulation-time window ({@code floor(simTimeSeconds * 20.0)})
 *       so exported particle budgets are independent of host rendering speed and never unconditionally reset per frame.</li>
 *   <li>Auxiliary render passes (e.g., depth/matte passes) never consume or reset the export budget.</li>
 * </ul>
 * Client thread only.
 */
public final class BlockParticleBudget {
    public static final int LIMIT = 2048;
    public static final double WINDOW_SECONDS = 0.05d;

    /** Non-consuming availability status for fast-path effect skipping (Phase 2.10-G.1). */
    public enum Availability {
        AVAILABLE,
        EMITTER_EXHAUSTED,
        GLOBAL_EXHAUSTED,
        AUXILIARY_PASS,
        UNAVAILABLE
    }

    private static final class BudgetState {
        WeakReference<Object> world = new WeakReference<>(null);
        long window = Long.MIN_VALUE;
        boolean initialized;
        int used;
        boolean wave;
        int waveShare;
        int emitterUsed;
        int waveEmitters = 1;

        void reset() {
            world = new WeakReference<>(null);
            window = Long.MIN_VALUE;
            initialized = false;
            used = 0;
            wave = false;
            waveShare = 0;
            emitterUsed = 0;
            waveEmitters = 1;
        }

        Availability checkAvailability(Object current, long currentWindow) {
            if (current == null) {
                return Availability.UNAVAILABLE;
            }
            // A new world or rolled-over window will reset used/emitterUsed on the next acquire().
            if (!initialized || current != world.get() || window != currentWindow) {
                return Availability.AVAILABLE;
            }
            if (used >= LIMIT) {
                return Availability.GLOBAL_EXHAUSTED;
            }
            if (wave && emitterUsed >= waveShare) {
                return Availability.EMITTER_EXHAUSTED;
            }
            return Availability.AVAILABLE;
        }

        boolean acquire(Object current, long currentWindow) {
            if (!initialized || current != world.get() || window != currentWindow) {
                world = new WeakReference<>(current);
                window = currentWindow;
                initialized = true;
                used = 0;
                if (wave) {
                    waveShare = Math.max(1, LIMIT / waveEmitters);
                }
                emitterUsed = 0;
            }
            if (used >= LIMIT) {
                if (used == LIMIT) {
                    org.slf4j.LoggerFactory.getLogger(BlockParticleBudget.class).debug("Live particle budget exhausted");
                    used++;
                }
                return false;
            }
            if (wave && emitterUsed >= waveShare) {
                return false;
            }
            used++;
            if (wave) {
                emitterUsed++;
            }
            return true;
        }

        void nextEmitter(int emittersLeftIncludingThis) {
            int left = Math.max(1, emittersLeftIncludingThis);
            waveEmitters = left;
            int remaining = Math.max(0, LIMIT - Math.min(used, LIMIT));
            waveShare = Math.max(1, remaining / left);
            emitterUsed = 0;
            wave = true;
        }

        void endWave() {
            wave = false;
            emitterUsed = 0;
        }
    }

    private static final BudgetState LIVE = new BudgetState();
    private static final BudgetState EXPORT = new BudgetState();
    private static final AtomicLong EXPORT_SESSION_SEQ = new AtomicLong(0L);

    private static volatile long activeExportSessionId = 0L;
    private static volatile long exportWindowIndex = Long.MIN_VALUE;
    private static volatile boolean exportWindowValid = false;
    private static volatile boolean exportAuxiliaryPass = false;

    private BlockParticleBudget() {}

    /** Converts authoritative simulation time (seconds) to a deterministic 50 ms budget window index. */
    public static long simulationWindow(float simulationTimeSeconds) {
        if (!Float.isFinite(simulationTimeSeconds)) return 0L;
        return (long) Math.floor((double) simulationTimeSeconds / WINDOW_SECONDS);
    }

    /** Begins an isolated offline-export budget session; never leaks state from live preview or prior exports. */
    public static long beginExportSession() {
        long id = EXPORT_SESSION_SEQ.incrementAndGet();
        EXPORT.reset();
        exportWindowIndex = Long.MIN_VALUE;
        exportWindowValid = false;
        exportAuxiliaryPass = false;
        activeExportSessionId = id;
        return id;
    }

    /** Ends the specified export session and restores real-time wall-clock budget mode cleanly. */
    public static void endExportSession(long sessionId) {
        if (sessionId != 0L && activeExportSessionId == sessionId) {
            activeExportSessionId = 0L;
            exportWindowValid = false;
            exportWindowIndex = Long.MIN_VALUE;
            exportAuxiliaryPass = false;
            EXPORT.reset();
        }
    }

    /** Updates the active export frame's simulation time and auxiliary-pass flag. */
    public static void setExportFrame(float simulationTimeSeconds, boolean auxiliaryPass) {
        if (activeExportSessionId == 0L) return;
        exportAuxiliaryPass = auxiliaryPass;
        if (Float.isFinite(simulationTimeSeconds)) {
            long nextWindow = simulationWindow(simulationTimeSeconds);
            if (!exportWindowValid || nextWindow != exportWindowIndex) {
                exportWindowIndex = nextWindow;
                exportWindowValid = true;
                // Advance export window eagerly so nextEmitter() called before acquire() sees fresh remaining budget
                if (EXPORT.initialized && EXPORT.window != nextWindow) {
                    EXPORT.window = nextWindow;
                    EXPORT.used = 0;
                    EXPORT.emitterUsed = 0;
                    if (EXPORT.wave) {
                        EXPORT.waveShare = Math.max(1, LIMIT / EXPORT.waveEmitters);
                    }
                }
            }
        }
    }

    public static boolean isExportSessionActive() {
        return activeExportSessionId != 0L;
    }

    /**
     * Non-consuming budget availability check matching {@link #acquire(net.minecraft.client.world.ClientWorld)}
     * window, world, wave-share, and auxiliary-pass semantics. Never mutates budget counters.
     */
    public static Availability checkAvailability(net.minecraft.client.world.ClientWorld current) {
        return checkAvailabilityObject(current);
    }

    /** Convenience non-consuming check: {@code true} iff at least one particle can currently be acquired. */
    public static boolean canAcquire(net.minecraft.client.world.ClientWorld current) {
        return checkAvailabilityObject(current) == Availability.AVAILABLE;
    }

    /** Package-private testable non-consuming check matching {@link #acquireObject(Object)}. */
    static Availability checkAvailabilityObject(Object current) {
        if (current == null) return Availability.UNAVAILABLE;
        if (activeExportSessionId != 0L) {
            if (exportAuxiliaryPass) return Availability.AUXILIARY_PASS;
            if (!exportWindowValid) return Availability.UNAVAILABLE;
            return EXPORT.checkAvailability(current, exportWindowIndex);
        }
        return LIVE.checkAvailability(current, System.nanoTime() / 50_000_000L);
    }

    /** Package-private deterministic wall-clock non-consuming check for unit tests. */
    static Availability checkAvailability(Object current, long now) {
        if (current == null) return Availability.UNAVAILABLE;
        return LIVE.checkAvailability(current, now);
    }

    public static boolean acquire(net.minecraft.client.world.ClientWorld current) {
        return acquireObject(current);
    }

    /** Package-private testable entry point matching {@link #acquire(net.minecraft.client.world.ClientWorld)}. */
    static boolean acquireObject(Object current) {
        if (current == null) return false;
        boolean accepted;
        if (activeExportSessionId != 0L) {
            if (exportAuxiliaryPass || !exportWindowValid) return false;
            accepted = EXPORT.acquire(current, exportWindowIndex);
        } else {
            accepted = LIVE.acquire(current, System.nanoTime() / 50_000_000L);
        }
        var diag = com.director.client.debug.DirectorPerformanceDiagnostics.get();
        if (diag.isEnabled()) {
            diag.recordParticleDecision(accepted);
        }
        return accepted;
    }

    /** Package-private deterministic wall-clock test hook for real-time mode. */
    static boolean acquire(Object current, long now) {
        if (current == null) return false;
        return LIVE.acquire(current, now);
    }

    /** Share the particles still left in this window across emitters that have not run yet. */
    public static void nextEmitter(int emittersLeftIncludingThis) {
        activeState().nextEmitter(emittersLeftIncludingThis);
    }

    /** Per-block waves are opt-in. Other callers keep the global cap only. */
    public static void endWave() {
        LIVE.endWave();
        EXPORT.endWave();
    }

    private static BudgetState activeState() {
        return activeExportSessionId != 0L ? EXPORT : LIVE;
    }
}
