package com.director.core.animation;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.3-B deterministic async mesh scheduling, generation versioning,
 * upload-ack confirmation, fallback timeout, priority/anti-starvation, lifecycle cleanup,
 * and 10k/50k/100k scale benchmarks (DIR-062-02 through DIR-062-11).
 */
class SodiumAsyncMeshHandoffTest {

    @AfterEach
    void tearDown() {
        var sections = WholeContainerRenderSections.getInstance();
        sections.setSodiumModeOverrideForTest(null);
        sections.setUploadAckOverrideForTest(null);
        sections.setAckSafetyTimeoutNanosForTest(0L);
        sections.reset(null);
    }

    @Test
    void outOfOrderAndDuplicateUploadAcksNeverPrematurelyConfirmNewerGeneration() {
        var sections = WholeContainerRenderSections.getInstance();
        Object world = new Object();
        sections.reset(world);
        sections.setSodiumModeOverrideForTest(true);
        sections.setUploadAckOverrideForTest(true);

        BlockPos pos = new BlockPos(20, 68, 36); // section (1, 4, 2)
        long secKey = ChunkSectionPos.asLong(1, 4, 2);

        // Gen 1 requested, submitted, and task created at frame 100
        sections.request(world, pos, true);
        long gen1 = sections.requestedGeneration(world, secKey);
        assertTrue(sections.isSectionPending(world, secKey));
        assertEquals(1, sections.drainSodiumDirtySections(world, (sx, sy, sz) -> {}));
        sections.onSodiumMeshTaskCreated(world, secKey, 100);

        // Gen 2 requested & submitted before Gen 1 finishes, task created at frame 101
        sections.request(world, pos, true);
        long gen2 = sections.requestedGeneration(world, secKey);
        assertTrue(gen2 > gen1);
        assertEquals(1, sections.drainSodiumDirtySections(world, (sx, sy, sz) -> {}));
        sections.onSodiumMeshTaskCreated(world, secKey, 101);

        // Out-of-order: Gen 1 (frame 100) uploads first -> Gen 2 MUST stay pending!
        sections.onSodiumSectionUploaded(world, secKey, 100);
        assertTrue(sections.isSectionPending(world, secKey),
                "completing Gen 1 while Gen 2 is pending must NOT mark section ready");
        assertEquals(gen1, sections.uploadedGeneration(world, secKey));
        assertTrue(sections.diagnostics(world).staleResultsDiscarded() >= 1);

        // Duplicate callback for frame 100 is safely discarded
        sections.onSodiumSectionUploaded(world, secKey, 100);
        assertTrue(sections.isSectionPending(world, secKey));

        // Gen 2 (frame 101) uploads -> section becomes CONFIRMED ready!
        sections.onSodiumSectionUploaded(world, secKey, 101);
        assertFalse(sections.isSectionPending(world, secKey));
        assertEquals(gen2, sections.uploadedGeneration(world, secKey));
        assertEquals(0, sections.pendingCount(world));
        assertEquals(2, sections.diagnostics(world).uploadAcknowledgements());
    }

    @Test
    void boundedCountBudgetAndPriorityTieringWithSmartImportantFlag() {
        var sections = WholeContainerRenderSections.getInstance();
        Object world = new Object();
        sections.reset(world);
        sections.setSodiumModeOverrideForTest(true);
        sections.setUploadAckOverrideForTest(true);

        // Queue 10 distant background sections (sx=20..29), 2 camera-near sections (sx=0..1), 1 export section (sx=50)
        for (int sx = 20; sx < 30; sx++) {
            sections.request(world, new BlockPos((sx << 4) + 5, 68, 5), false);
        }
        sections.request(world, new BlockPos(5, 68, 5), false);       // sx=0 (near camera)
        sections.request(world, new BlockPos(21, 68, 5), false);      // sx=1 (near camera)
        sections.request(world, new BlockPos((50 << 4) + 5, 68, 5), true); // sx=50 (export priority)

        List<String> batch1 = new ArrayList<>();
        int submitted1 = sections.drainSodiumDirtySections(
                world, 4, 10_000_000L, 0, 4, 0, false,
                (sx, sy, sz, important) -> batch1.add(sx + ":" + important));

        assertEquals(4, submitted1);
        // Tier 0 (export sx=50, important=true) first, then Tier 1 (near sx=0,1, important=true), then Tier 2 (sx=20, important=false)
        assertEquals("50:true", batch1.get(0));
        assertEquals("0:true", batch1.get(1));
        assertEquals("1:true", batch1.get(2));
        assertEquals("20:false", batch1.get(3));

        var diag = sections.diagnostics(world);
        assertEquals(9, diag.sodiumDirtyPendingCount());
        assertEquals(1, diag.schedulingBudgetExhausted());
    }

    @Test
    void unloadDestroySessionEpochAndForeignWorldRejectStaleCallbacks() {
        var sections = WholeContainerRenderSections.getInstance();
        Object worldA = new Object();
        Object worldB = new Object();
        sections.reset(worldA);
        sections.setSodiumModeOverrideForTest(true);
        sections.setUploadAckOverrideForTest(true);

        BlockPos pos = new BlockPos(5, 68, 5);
        long secKey = ChunkSectionPos.asLong(0, 4, 0);
        sections.request(worldA, pos);
        sections.drainSodiumDirtySections(worldA, (sx, sy, sz) -> {});
        sections.onSodiumMeshTaskCreated(worldA, secKey, 10);

        // Foreign world upload callback must be ignored
        sections.onSodiumSectionUploaded(worldB, secKey, 10);
        assertTrue(sections.isSectionPending(worldA, secKey));

        // Unloading section clears pending immediately
        sections.onSodiumSectionUnloaded(worldA, secKey);
        assertFalse(sections.isSectionPending(worldA, secKey));

        // Advance session epoch (Director close/reopen) clears pending and bumps epoch
        long prevEpoch = sections.diagnostics(worldA).sessionEpoch();
        sections.request(worldA, pos);
        sections.advanceSessionEpoch();
        assertEquals(prevEpoch + 1, sections.diagnostics(worldA).sessionEpoch());
        assertEquals(0, sections.pendingCount(worldA));

        // Renderer destroy clears pending cleanly
        sections.request(worldA, pos);
        sections.onSodiumRendererDestroyed(worldA);
        assertEquals(0, sections.pendingCount(worldA));
    }

    @Test
    void safetyTimeoutPreventsDeadlockWhenSectionIsCulledAndNeverMeshed() {
        var sections = WholeContainerRenderSections.getInstance();
        Object world = new Object();
        sections.reset(world);
        sections.setSodiumModeOverrideForTest(true);
        sections.setUploadAckOverrideForTest(true);
        sections.setAckSafetyTimeoutNanosForTest(1L); // immediate timeout for deterministic test

        BlockPos pos = new BlockPos(5, 68, 5);
        sections.request(world, pos);
        sections.drainSodiumDirtySections(world, (sx, sy, sz) -> {});
        sections.onRenderFrame(world);

        assertEquals(0, sections.pendingCount(world));
        var diag = sections.diagnostics(world);
        assertEquals(1, diag.handoffTimeouts());
        assertEquals(1, diag.estimatedReadyCount());
    }

    @Test
    void schedulingBudgetBenchmarksAt10k50k100kBlocks() {
        var sections = WholeContainerRenderSections.getInstance();
        Object world = new Object();
        sections.setSodiumModeOverrideForTest(true);
        sections.setUploadAckOverrideForTest(true);

        // Warm-up
        sections.reset(world);
        for (int i = 0; i < 2000; i++) {
            sections.request(world, new BlockPos(i, 64, 0));
        }
        sections.drainSodiumDirtySections(world, 16, 2_000_000L, 0, 4, 0, false, (sx, sy, sz, imp) -> {});

        for (int blocks : new int[]{10_000, 50_000, 100_000}) {
            for (int budgetCount : new int[]{8, 16, 32}) {
                sections.reset(world);
                long tReqStart = System.nanoTime();
                for (int i = 0; i < blocks; i++) {
                    sections.request(world, new BlockPos((i & 255), 64 + ((i >> 8) & 31), (i >> 13)));
                }
                double reqMs = (System.nanoTime() - tReqStart) / 1_000_000.0;

                int framesToDrain = 0;
                AtomicInteger totalSubmitted = new AtomicInteger();
                long tDrainStart = System.nanoTime();
                while (sections.diagnostics(world).sodiumDirtyPendingCount() > 0 && framesToDrain < 200) {
                    int n = sections.drainSodiumDirtySections(
                            world, budgetCount, 2_000_000L, 0, 4, 0, false,
                            (sx, sy, sz, imp) -> totalSubmitted.incrementAndGet());
                    if (n == 0) break;
                    framesToDrain++;
                }
                double drainMs = (System.nanoTime() - tDrainStart) / 1_000_000.0;
                var diag = sections.diagnostics(world);
                assertEquals(0, diag.sodiumDirtyPendingCount());
                assertTrue(totalSubmitted.get() > 0);
                System.out.printf("[B3B-Bench] blocks=%d budget=%d reqMs=%.2f coalesced=%d submitted=%d frames=%d drainTotalMs=%.3f%n",
                        blocks, budgetCount, reqMs, diag.sodiumDirtyCoalescedTotal(),
                        totalSubmitted.get(), framesToDrain, drainMs);
            }
        }
    }
}
