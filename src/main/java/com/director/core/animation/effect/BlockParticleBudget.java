package com.director.core.animation.effect;

/** Shared live-particle budget per 50 ms, including paused preview rendering. Client thread only. */
public final class BlockParticleBudget {
    public static final int LIMIT = 2048;
    private static java.lang.ref.WeakReference<Object> world = new java.lang.ref.WeakReference<>(null);
    private static long tick;
    private static int used;
    private static boolean wave;
    private static int waveShare;
    private static int emitterUsed;
    private static int waveEmitters = 1;
    private BlockParticleBudget() {}
    public static boolean acquire(net.minecraft.client.world.ClientWorld current) {
        return current != null && acquire(current, System.nanoTime() / 50_000_000L);
    }
    static boolean acquire(Object current, long now) {
        if (current != world.get() || tick != now) {
            world = new java.lang.ref.WeakReference<>(current);
            tick = now;
            used = 0;
            if (wave) waveShare = Math.max(1, LIMIT / waveEmitters);
            emitterUsed = 0;
        }
        if (used >= LIMIT) {
            if (used == LIMIT) {
                org.slf4j.LoggerFactory.getLogger(BlockParticleBudget.class).debug("Live particle budget exhausted");
                used++;
            }
            return false;
        }
        if (wave && emitterUsed >= waveShare) return false;
        used++;
        if (wave) emitterUsed++;
        return true;
    }

    /** Share the particles still left in this window across emitters that have not run yet. */
    public static void nextEmitter(int emittersLeftIncludingThis) {
        int left = Math.max(1, emittersLeftIncludingThis);
        waveEmitters = left;
        int remaining = Math.max(0, LIMIT - Math.min(used, LIMIT));
        waveShare = Math.max(1, remaining / left);
        emitterUsed = 0;
        wave = true;
    }

    /** Per-block waves are opt-in. Other callers keep the global cap only. */
    public static void endWave() {
        wave = false;
        emitterUsed = 0;
    }
}
