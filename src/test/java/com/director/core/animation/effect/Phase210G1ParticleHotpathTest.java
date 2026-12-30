package com.director.core.animation.effect;

import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.core.animation.BlockAnimationSnapshot;
import com.director.core.animation.effect.impl.EffectPositionResolver;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.1 tests for {@link BlockParticleBudget} non-consuming availability checks,
 * wave fairness, {@link EffectPositionResolver#reusableDeterministicRandom} bit-for-bit parity,
 * and repeatable A/B CPU micro-benchmarks (1k / 5k / 20k blocks × 0 / 1 / 3 continuous effects).
 */
class Phase210G1ParticleHotpathTest {

    @AfterEach
    void tearDown() {
        BlockParticleBudget.endWave();
        DirectorPerformanceDiagnostics.get().setEnabled(false);
        DirectorPerformanceDiagnostics.get().reset();
    }

    @Test
    void nonConsumingAvailabilityHandlesGlobalExhaustionEmitterShareRolloverWorldSwitchAndAuxPass() {
        Object worldA = new Object();
        Object worldB = new Object();
        long win1 = 50_000L;
        long win2 = 50_001L;

        // 1. Fresh world/window is AVAILABLE and checkAvailability does NOT consume budget
        for (int i = 0; i < 10; i++) {
            assertEquals(BlockParticleBudget.Availability.AVAILABLE,
                    BlockParticleBudget.checkAvailability(worldA, win1));
        }

        // 2. Wave fairness: 2 emitters share 2048 -> 1024 each
        BlockParticleBudget.nextEmitter(2);
        for (int i = 0; i < 1024; i++) {
            assertTrue(BlockParticleBudget.acquire(worldA, win1));
        }
        // Emitter 1 exhausted, but NOT global
        assertEquals(BlockParticleBudget.Availability.EMITTER_EXHAUSTED,
                BlockParticleBudget.checkAvailability(worldA, win1));
        assertFalse(BlockParticleBudget.acquire(worldA, win1));

        // Emitter 2 gets remaining 1024 -> immediately AVAILABLE again!
        BlockParticleBudget.nextEmitter(1);
        assertEquals(BlockParticleBudget.Availability.AVAILABLE,
                BlockParticleBudget.checkAvailability(worldA, win1));
        for (int i = 0; i < 1024; i++) {
            assertTrue(BlockParticleBudget.acquire(worldA, win1));
        }

        // Global budget now exhausted (2048/2048)
        assertEquals(BlockParticleBudget.Availability.GLOBAL_EXHAUSTED,
                BlockParticleBudget.checkAvailability(worldA, win1));
        assertFalse(BlockParticleBudget.acquire(worldA, win1));
        BlockParticleBudget.endWave();

        // 3. New 50ms window -> AVAILABLE without reading stale used >= LIMIT
        assertEquals(BlockParticleBudget.Availability.AVAILABLE,
                BlockParticleBudget.checkAvailability(worldA, win2));

        // 4. World switch in same exhausted window -> AVAILABLE
        assertEquals(BlockParticleBudget.Availability.AVAILABLE,
                BlockParticleBudget.checkAvailability(worldB, win1));

        // 5. Export mode: auxiliary pass -> AUXILIARY_PASS, never consumes or resets export budget
        long session = BlockParticleBudget.beginExportSession();
        try {
            BlockParticleBudget.setExportFrame(2.00f, true);
            assertEquals(BlockParticleBudget.Availability.AUXILIARY_PASS,
                    BlockParticleBudget.checkAvailabilityObject(worldA));
            assertFalse(BlockParticleBudget.acquireObject(worldA));

            BlockParticleBudget.setExportFrame(2.00f, false);
            assertEquals(BlockParticleBudget.Availability.AVAILABLE,
                    BlockParticleBudget.checkAvailabilityObject(worldA));
            for (int i = 0; i < BlockParticleBudget.LIMIT; i++) {
                assertTrue(BlockParticleBudget.acquireObject(worldA));
            }
            assertEquals(BlockParticleBudget.Availability.GLOBAL_EXHAUSTED,
                    BlockParticleBudget.checkAvailabilityObject(worldA));

            // Advance simulation window -> AVAILABLE again
            BlockParticleBudget.setExportFrame(2.06f, false);
            assertEquals(BlockParticleBudget.Availability.AVAILABLE,
                    BlockParticleBudget.checkAvailabilityObject(worldA));
        } finally {
            BlockParticleBudget.endExportSession(session);
        }
    }

    @Test
    void reusableDeterministicRandomIsBitForBitIdenticalToFreshRandom() {
        EffectInstance inst = new EffectInstance(EffectType.DUST_BURST);
        BlockPos pos = new BlockPos(123, 64, -456);
        float t = 0.37f;

        Random fresh = EffectPositionResolver.deterministicRandom(pos, t, inst);
        Random reused = EffectPositionResolver.reusableDeterministicRandom(pos, t, inst);
        for (int i = 0; i < 64; i++) {
            assertEquals(fresh.nextDouble(), reused.nextDouble(), 0.0,
                    "reusableDeterministicRandom must match fresh Random bit-for-bit at step " + i);
        }
    }

    /**
     * G1-H repeatable headless CPU A/B comparison across 1,000 / 5,000 / 20,000 blocks
     * (legacy post-loop acquire vs G.1 pre-check fast-skip + break + reusable RNG).
     * Note: Headless CPU micro-benchmark only — NOT real Minecraft GPU FPS.
     */
    @Test
    void repeatableHeadlessCpuBenchmarkLegacyVsOptimizedAcross1k5k20kBlocks() {
        int[] blockCounts = { 1_000, 5_000, 20_000 };
        int[] effectCounts = { 0, 1, 3 };
        EffectInstance[] effects = {
                new EffectInstance(EffectType.DUST_BURST),
                new EffectInstance(EffectType.GLOW_PULSE),
                new EffectInstance(EffectType.MAGIC_FLARE)
        };
        Object fakeWorld = new Object();

        // Warmup JVM
        runLegacyPass(fakeWorld, 1_000, 3, effects);
        runOptimizedPass(fakeWorld, 1_000, 3, effects);

        StringBuilder report = new StringBuilder("\n[G1-H Headless CPU A/B Benchmark]\n");
        for (int blocks : blockCounts) {
            for (int effCount : effectCounts) {
                BenchResult legacy = runLegacyPass(fakeWorld, blocks, effCount, effects);
                BenchResult opt = runOptimizedPass(fakeWorld, blocks, effCount, effects);

                // Exact same number of accepted particles!
                assertEquals(legacy.accepted, opt.accepted,
                        "Optimized pass must emit exact same accepted particle count");
                if (effCount > 0 && blocks * effCount * 6 > BlockParticleBudget.LIMIT) {
                    assertTrue(opt.fastSkips > 0, "Exhausted scenario must record fast skips");
                    assertTrue(opt.expensiveEntries < legacy.expensiveEntries,
                            "Optimized pass must avoid expensive setup once budget is exhausted");
                }
                report.append(String.format(Locale.ROOT,
                        "  blocks=%5d eff=%d | legacy: %6.2f ms (entries=%6d accepted=%4d) | opt: %6.2f ms (entries=%6d accepted=%4d fastSkip=%6d)\n",
                        blocks, effCount,
                        legacy.elapsedNanos / 1e6, legacy.expensiveEntries, legacy.accepted,
                        opt.elapsedNanos / 1e6, opt.expensiveEntries, opt.accepted, opt.fastSkips));
            }
        }
        System.out.println(report);
    }

    private record BenchResult(long elapsedNanos, int expensiveEntries, int accepted, int fastSkips, double sink) {}

    private static BenchResult runLegacyPass(Object world, int blocks, int effCount, EffectInstance[] effects) {
        long session = BlockParticleBudget.beginExportSession();
        BlockParticleBudget.setExportFrame(1.0f, false);
        int entries = 0;
        int accepted = 0;
        double sink = 0.0;
        long start = System.nanoTime();
        try {
            for (int b = 0; b < blocks; b++) {
                BlockPos pos = new BlockPos(b & 63, 64, b >> 6);
                BlockAnimationSnapshot snap = new BlockAnimationSnapshot(pos, null);
                for (int e = 0; e < effCount; e++) {
                    entries++;
                    Random rng = EffectPositionResolver.deterministicRandom(pos, 0.25f, effects[e]);
                    var center = EffectPositionResolver.resolveBlockCenter(snap);
                    for (int p = 0; p < 6; p++) {
                        double a = rng.nextDouble() * Math.PI * 2.0;
                        double r = 0.6 * rng.nextDouble();
                        sink += center.x + Math.cos(a) * r + Math.sin(a) * r;
                        if (BlockParticleBudget.acquireObject(world)) {
                            accepted++;
                        }
                    }
                }
            }
        } finally {
            BlockParticleBudget.endExportSession(session);
        }
        return new BenchResult(System.nanoTime() - start, entries, accepted, 0, sink);
    }

    private static BenchResult runOptimizedPass(Object world, int blocks, int effCount, EffectInstance[] effects) {
        long session = BlockParticleBudget.beginExportSession();
        BlockParticleBudget.setExportFrame(1.0f, false);
        int entries = 0;
        int accepted = 0;
        int fastSkips = 0;
        double sink = 0.0;
        long start = System.nanoTime();
        try {
            for (int b = 0; b < blocks; b++) {
                BlockPos pos = new BlockPos(b & 63, 64, b >> 6);
                BlockAnimationSnapshot snap = new BlockAnimationSnapshot(pos, null);
                for (int e = 0; e < effCount; e++) {
                    if (BlockParticleBudget.checkAvailabilityObject(world) != BlockParticleBudget.Availability.AVAILABLE) {
                        fastSkips++;
                        continue;
                    }
                    entries++;
                    Random rng = EffectPositionResolver.reusableDeterministicRandom(pos, 0.25f, effects[e]);
                    var center = EffectPositionResolver.resolveBlockCenter(snap);
                    for (int p = 0; p < 6; p++) {
                        double a = rng.nextDouble() * Math.PI * 2.0;
                        double r = 0.6 * rng.nextDouble();
                        sink += center.x + Math.cos(a) * r + Math.sin(a) * r;
                        if (!BlockParticleBudget.acquireObject(world)) {
                            break;
                        }
                        accepted++;
                    }
                }
            }
        } finally {
            BlockParticleBudget.endExportSession(session);
        }
        return new BenchResult(System.nanoTime() - start, entries, accepted, fastSkips, sink);
    }
}
