package com.director.timeline.playback.block;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.sequence.evaluator.FlowType;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.playback.TimelineSamplingContext;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.2-H: Real LRU eviction, fault-injected frame rollback,
 * Copy-on-Write ContainerCheckpoint verification, and continuous-playback
 * P50/P95/P99/Max benchmarks across 100..2x100k blocks.
 */
class PlaybackRenderPerformanceTest {

    private static final RegistryKey<World> TEST_WORLD =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director", "b2h_perf_test_world"));

    private final List<Container> created = new ArrayList<>();

    @BeforeEach
    void setUp() {
        DirectorServices.initialize();
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setPostApplyFaultInjectorForTesting(null);
        controller.resetCacheBudgetForTesting();
        controller.clearAllCachesForSessionReset();
        controller.resetCacheDiagnostics();
        BlockVisualStateManager.getInstance().clearAll();
    }

    @AfterEach
    void tearDown() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setPostApplyFaultInjectorForTesting(null);
        controller.resetCacheBudgetForTesting();
        var containers = DirectorServices.get().containers();
        for (Container c : created) {
            containers.removeContainer(c);
        }
        created.clear();
        controller.clearAllCachesForSessionReset();
        BlockVisualStateManager.getInstance().clearAll();
    }

    private Container newContainer(String name, ContainerType type, int count, int xOffset) {
        Container c = new Container(name, type);
        c.setLevelKey(TEST_WORLD);
        List<BlockPos> blocks = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            blocks.add(new BlockPos(xOffset + (i % 100), (i / 100) % 100, i / 10000));
        }
        c.addBlocks(blocks);
        DirectorServices.get().containers().addContainer(c);
        created.add(c);
        return c;
    }

    private TimelineModel modelWith(TimelineClip... clips) {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track = new TimelineTrack("Main", TrackType.CONTAINER);
        for (TimelineClip clip : clips) track.addClip(clip);
        model.addTrack(track);
        return model;
    }

    /** Nearest-rank quantile (p in [0, 1]) on a sorted array. */
    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) return 0.0;
        int rank = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, rank))];
    }

    @Test
    void realLruEvictionReleasesAssociatedCachesAndRebuildsIdentically() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        // Lower budget strictly for this test (production default 1,000,000 unchanged)
        controller.setCacheBudgetForTesting(250, 200);

        Container cA = newContainer("lru_A", ContainerType.GENERAL, 100, 0);
        Container cB = newContainer("lru_B", ContainerType.GENERAL, 100, 200);
        Container cC = newContainer("lru_C", ContainerType.GENERAL, 100, 400);

        TimelineClip clipA = new TimelineClip("clipA", 0f, 5f, 0);
        clipA.bindToContainer(cA.getId(), cA.getName());
        clipA.getAnimationConfigForEditing().getSequenceParameters().setFlowType(FlowType.RANDOM);

        TimelineClip clipB = new TimelineClip("clipB", 0f, 5f, 0);
        clipB.bindToContainer(cB.getId(), cB.getName());
        clipB.getAnimationConfigForEditing().getSequenceParameters().setFlowType(FlowType.RANDOM);

        TimelineClip clipC = new TimelineClip("clipC", 0f, 5f, 0);
        clipC.bindToContainer(cC.getId(), cC.getName());
        clipC.getAnimationConfigForEditing().getSequenceParameters().setFlowType(FlowType.RANDOM);

        controller.setTimelineModel(modelWith(clipA, clipB, clipC));
        controller.resetCacheDiagnostics();

        // Populate A (100), then B (200)
        controller.sampleClipFrame(clipA, 2.5f, true, cA, clipA.getAnimationConfigForEditing(), false);
        var bBeforeEvict = controller.sampleClipFrame(clipB, 2.5f, true, cB, clipB.getAnimationConfigForEditing(), false);
        controller.setSettledPrefixForTesting(cB.getId(), clipB, 42);
        assertEquals(42, controller.settledPrefixForTesting(cB.getId()));

        // Touch A again at a different cutoff so B becomes the least-recently-used entry
        controller.sampleClipFrame(clipA, 3.0f, true, cA, clipA.getAnimationConfigForEditing(), false);

        // Populate C (total would be 300 > 250) -> MUST evict LRU entry B (not A!)
        controller.sampleClipFrame(clipC, 2.5f, true, cC, clipC.getAnimationConfigForEditing(), false);

        var diag = controller.getCacheDiagnostics();
        assertTrue(diag.sequenceEvictions() >= 1, "exceeding 250-entry budget must trigger real LRU eviction");
        assertEquals(2, diag.sequenceCacheSize(), "cache must retain A and C (200 <= 250)");
        assertEquals(-1, controller.settledPrefixForTesting(cB.getId()),
                "evicting B's sequence must release B's SettledScanWatermark strong reference");

        // Re-sampling B rebuilds identically (positions and exact RANDOM sequence order)
        var bAfterRebuild = controller.sampleClipFrame(clipB, 2.5f, true, cB, clipB.getAnimationConfigForEditing(), false);
        assertEquals(new HashSet<>(bBeforeEvict.visibility().renderBlocks()),
                new HashSet<>(bAfterRebuild.visibility().renderBlocks()));
        assertEquals(bBeforeEvict.visibility().sequenceEntries().size(),
                bAfterRebuild.visibility().sequenceEntries().size());
        for (int i = 0; i < bBeforeEvict.visibility().sequenceEntries().size(); i++) {
            assertEquals(bBeforeEvict.visibility().sequenceEntries().get(i).getPos(),
                    bAfterRebuild.visibility().sequenceEntries().get(i).getPos(),
                    "rebuilt RANDOM order after real LRU eviction must match at index " + i);
        }

        // Single over-budget active container (300 > 250) must be retained without thrashing and reported
        Container giant = newContainer("giant_over_budget", ContainerType.GENERAL, 300, 800);
        TimelineClip giantClip = new TimelineClip("giant", 0f, 5f, 0);
        giantClip.bindToContainer(giant.getId(), giant.getName());
        controller.setTimelineModel(modelWith(giantClip));
        controller.resetCacheDiagnostics();
        controller.sampleClipFrame(giantClip, 2.5f, true, giant, giantClip.getAnimationConfigForEditing(), false);
        long missesAfterFirst = controller.getCacheDiagnostics().sequenceMisses();
        controller.sampleClipFrame(giantClip, 3.0f, true, giant, giantClip.getAnimationConfigForEditing(), false);
        var giantDiag = controller.getCacheDiagnostics();
        assertEquals(1, giantDiag.sequenceCacheSize(), "single over-budget active clip must be retained");
        assertEquals(missesAfterFirst, giantDiag.sequenceMisses(), "retained over-budget clip must not thrash");
        assertEquals(1, giantDiag.overBudgetActiveClips(), "over-budget active clip must be reported in diagnostics");
    }

    @Test
    void faultAfterWatermarkAndVisualWriteRollsBackCleanlyWithoutAffectingSiblings() {
        Container cA = newContainer("fault_A", ContainerType.GENERAL, 64, 1000);
        Container cB = newContainer("healthy_B", ContainerType.GENERAL, 64, 1200);
        TimelineClip clipA = new TimelineClip("clipA", 0f, 5f, 0);
        clipA.bindToContainer(cA.getId(), cA.getName());
        TimelineClip clipB = new TimelineClip("clipB", 0f, 5f, 0);
        clipB.bindToContainer(cB.getId(), cB.getName());

        TimelineModel model = modelWith(clipA, clipB);
        model.setCurrentTime(2.0f);
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);

        // Establish initial stable frame and watermark for A
        controller.update();
        controller.setSettledPrefixForTesting(cA.getId(), clipA, 17);
        assertEquals(17, controller.settledPrefixForTesting(cA.getId()));

        // Inject fault right after A's apply step (mutating watermark + visual state before throwing)
        BlockVisualStateManager visualManager = BlockVisualStateManager.getInstance();
        BlockPos probeA = cA.getBlocksView().iterator().next();
        var baselineVisualA = visualManager.getBlockState(TEST_WORLD, probeA);

        model.setCurrentTime(2.5f);
        controller.setPostApplyFaultInjectorForTesting(id -> {
            if (id.equals(cA.getId())) {
                controller.setSettledPrefixForTesting(cA.getId(), clipA, 55);
                visualManager.setBlockState(new BlockVisualStateManager.PositionKey(TEST_WORLD, probeA),
                        BlockVisualStateManager.BlockVisualState.ghost(0.25f, false, true), cA.getId());
                throw new IllegalStateException("DIR-058-05 injected post-apply failure");
            }
        });

        controller.update();

        // A's watermark and visual state must be rolled back to exact pre-frame values
        assertEquals(17, controller.settledPrefixForTesting(cA.getId()),
                "watermark must roll back to pre-frame prefix 17 on post-apply exception");
        assertEquals(baselineVisualA.getMode(), visualManager.getBlockState(TEST_WORLD, probeA).getMode(),
                "visual state must roll back cleanly via COW ContainerCheckpoint");
        assertTrue(controller.getContainerFailureCount(cA.getId()) >= 1);
        assertEquals(0, controller.getContainerFailureCount(cB.getId()),
                "healthy sibling container B must not be affected by A's failure");

        // Clear fault -> next frame retries and succeeds cleanly
        controller.setPostApplyFaultInjectorForTesting(null);
        model.setCurrentTime(3.0f);
        controller.update();

        // EXPORT context failure must throw in strict mode and NEVER pollute preview watermark
        controller.setSettledPrefixForTesting(cA.getId(), clipA, 29);
        controller.setPostApplyFaultInjectorForTesting(id -> {
            if (id.equals(cA.getId())) {
                controller.setSettledPrefixForTesting(cA.getId(), clipA, 60);
                throw new IllegalStateException("export fault");
            }
        });
        assertThrows(IllegalStateException.class, () -> {
            try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
                controller.update();
            }
        });
        assertEquals(29, controller.settledPrefixForTesting(cA.getId()),
                "EXPORT failure must restore preview watermark via PreviewFrameState");
    }

    @Test
    void copyOnWriteCheckpointEliminates100kPerFrameSteadyStateOverhead() {
        BlockVisualStateManager manager = BlockVisualStateManager.getInstance();
        UUID owner = UUID.randomUUID();
        List<BlockPos> positions = new ArrayList<>(100_000);
        for (int i = 0; i < 100_000; i++) {
            positions.add(new BlockPos(i % 100, (i / 100) % 100, i / 10_000));
        }
        var normal = BlockVisualStateManager.BlockVisualState.normal();
        manager.setBlocksState(positions, normal, owner, TEST_WORLD);
        manager.finishFrame();

        // Warmup 10 frames
        for (int f = 0; f < 10; f++) {
            manager.beginContainerUpdate(owner);
            manager.beginTimelineFrame();
            manager.setAnimatedBlockState(positions.get(f), normal.withSuppressWorldRendering(true), owner, TEST_WORLD);
            manager.commitContainerUpdate(owner);
            manager.finishFrame();
        }

        // Measure 50 steady-state frames (2 mutated blocks out of 100,000 owned)
        double[] frameMs = new double[50];
        for (int f = 0; f < frameMs.length; f++) {
            long t0 = System.nanoTime();
            manager.beginContainerUpdate(owner);
            manager.beginTimelineFrame();
            manager.setAnimatedBlockState(positions.get(f), normal.withSuppressWorldRendering(true), owner, TEST_WORLD);
            manager.setAnimatedBlockState(positions.get(f + 1), normal.withSuppressWorldRendering(true), owner, TEST_WORLD);
            manager.commitContainerUpdate(owner);
            manager.finishFrame();
            frameMs[f] = (System.nanoTime() - t0) / 1e6;
        }
        Arrays.sort(frameMs);
        double p50 = percentile(frameMs, 0.50);
        double p95 = percentile(frameMs, 0.95);
        double p99 = percentile(frameMs, 0.99);
        double max = frameMs[frameMs.length - 1];

        // Verify rollback correctness on 100k owned container
        manager.beginContainerUpdate(owner);
        manager.beginTimelineFrame();
        var ghost = BlockVisualStateManager.BlockVisualState.ghost(0.3f, false, true);
        for (int i = 0; i < 5; i++) {
            manager.setBlockState(new BlockVisualStateManager.PositionKey(TEST_WORLD, positions.get(i)), ghost, owner);
        }
        manager.rollbackContainerUpdate(owner);
        for (int i = 0; i < 5; i++) {
            assertTrue(manager.getBlockState(TEST_WORLD, positions.get(i)).isNormal(),
                    "COW rollback must restore mutated positions to normal");
        }
        manager.finishFrame();

        System.out.printf(Locale.ROOT,
                "[B.2-H COW Checkpoint 100k Benchmark] steady2Mutated: P50=%.3fms | P95=%.3fms | P99=%.3fms | Max=%.3fms%n",
                p50, p95, p99, max);
        assertTrue(p95 < 2.0, "COW checkpoint steady-state P95 on 100k container must stay under 2ms, was " + p95);
    }

    @Test
    void continuousPlaybackAndMultiScaleBenchmarkSuite() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        int[] scales = {100, 1_000, 10_000, 50_000, 100_000};
        StringBuilder sb = new StringBuilder("[B.2-H Continuous Playback Benchmark (Sampling Layer, Nearest-Rank Quantiles)]\n");

        for (int n : scales) {
            controller.clearAllCachesForSessionReset();
            controller.resetCacheDiagnostics();
            Container c = newContainer("cont_" + n, ContainerType.GENERAL, n, n * 3);
            TimelineClip clip = new TimelineClip("cont_clip_" + n, 0f, 6f, 0);
            clip.bindToContainer(c.getId(), c.getName());
            clip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
            clip.getAnimationConfigForEditing().setDuration(0.5f);
            controller.setTimelineModel(modelWith(clip));

            // Cold start
            long c0 = System.nanoTime();
            controller.sampleClipFrame(clip, 0.1f, true, c, clip.getAnimationConfigForEditing(), false);
            double coldMs = (System.nanoTime() - c0) / 1e6;

            // Warmup 10 advancing frames
            for (int w = 0; w < 10; w++) {
                controller.sampleClipFrame(clip, 0.2f + w * 0.05f, true, c, clip.getAnimationConfigForEditing(), false);
            }

            // Formal 60-frame continuous forward playback across [0.0s .. 6.5s]
            double[] playMs = new double[60];
            for (int f = 0; f < playMs.length; f++) {
                float t = (f / (float) playMs.length) * 6.5f;
                long s = System.nanoTime();
                controller.sampleClipFrame(clip, t, true, c, clip.getAnimationConfigForEditing(), false);
                playMs[f] = (System.nanoTime() - s) / 1e6;
            }
            Arrays.sort(playMs);

            // Random seeks + reverse scrub + loop wrap (30 ops)
            Random rnd = new Random(12345L + n);
            double[] seekMs = new double[30];
            for (int i = 0; i < seekMs.length; i++) {
                float t = (i % 3 == 0) ? (6.5f - (i * 0.2f)) : (rnd.nextFloat() * 6.5f);
                long s = System.nanoTime();
                controller.sampleClipFrame(clip, Math.max(0f, t), true, c, clip.getAnimationConfigForEditing(), true);
                seekMs[i] = (System.nanoTime() - s) / 1e6;
            }
            Arrays.sort(seekMs);

            sb.append(String.format(Locale.ROOT,
                    "  n=%7d | cold=%6.2fms | play(P50=%.3f P95=%.3f P99=%.3f Max=%.3f)ms | seek/rev(P50=%.3f P95=%.3f Max=%.3f)ms%n",
                    n, coldMs,
                    percentile(playMs, 0.50), percentile(playMs, 0.95), percentile(playMs, 0.99), playMs[playMs.length - 1],
                    percentile(seekMs, 0.50), percentile(seekMs, 0.95), seekMs[seekMs.length - 1]));
        }

        // Dual 100,000-block containers (200k total): build + demolition continuous playback
        controller.clearAllCachesForSessionReset();
        Container d1 = newContainer("dual_b2h_build", ContainerType.GENERAL, 100_000, 900_000);
        Container d2 = newContainer("dual_b2h_demo", ContainerType.DEMOLITION, 100_000, 1_100_000);
        TimelineClip dc1 = new TimelineClip("dc1", 0f, 6f, 0);
        dc1.bindToContainer(d1.getId(), d1.getName());
        TimelineClip dc2 = new TimelineClip("dc2", 1f, 7f, 0);
        dc2.bindToContainer(d2.getId(), d2.getName());
        dc2.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        controller.setTimelineModel(modelWith(dc1, dc2));

        long dc0 = System.nanoTime();
        controller.sampleClipFrame(dc1, 2.0f, true, d1, dc1.getAnimationConfigForEditing(), false);
        controller.sampleClipFrame(dc2, 2.0f, true, d2, dc2.getAnimationConfigForEditing(), false);
        double dualColdMs = (System.nanoTime() - dc0) / 1e6;

        double[] dualPlayMs = new double[40];
        for (int f = 0; f < dualPlayMs.length; f++) {
            float t = 0.5f + (f / (float) dualPlayMs.length) * 6.5f;
            long s = System.nanoTime();
            controller.sampleClipFrame(dc1, t, true, d1, dc1.getAnimationConfigForEditing(), false);
            controller.sampleClipFrame(dc2, t, true, d2, dc2.getAnimationConfigForEditing(), false);
            dualPlayMs[f] = (System.nanoTime() - s) / 1e6;
        }
        Arrays.sort(dualPlayMs);
        sb.append(String.format(Locale.ROOT,
                "  dual 200k | cold=%6.2fms | play(P50=%.3f P95=%.3f P99=%.3f Max=%.3f)ms%n",
                dualColdMs,
                percentile(dualPlayMs, 0.50), percentile(dualPlayMs, 0.95),
                percentile(dualPlayMs, 0.99), dualPlayMs[dualPlayMs.length - 1]));
        System.out.print(sb);
    }
}
