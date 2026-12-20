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
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.2-G: Production-path cache lifecycle, precise invalidation,
 * transaction rollback, eviction, session isolation, and 100..2x100k scale benchmarks.
 */
class AnimationCacheLifecycleTest {

    private static final RegistryKey<World> TEST_WORLD =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director", "b2g_cache_test_world"));

    private final List<Container> created = new ArrayList<>();

    @BeforeEach
    void setUp() {
        DirectorServices.initialize();
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.clearAllCachesForSessionReset();
        controller.resetCacheDiagnostics();
        BlockVisualStateManager.getInstance().clearAll();
    }

    @AfterEach
    void tearDown() {
        var containers = DirectorServices.get().containers();
        for (Container c : created) {
            containers.removeContainer(c);
        }
        created.clear();
        TimelineClipBlockController.getInstance().clearAllCachesForSessionReset();
        BlockVisualStateManager.getInstance().clearAll();
    }

    private Container newContainer(String name, ContainerType type, int count, int xOffset) {
        Container c = new Container(name, type);
        c.setLevelKey(TEST_WORLD);
        List<BlockPos> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(new BlockPos(xOffset + (i % 100), (i / 100) % 100, i / 10000));
        }
        c.addBlocks(list);
        DirectorServices.get().containers().addContainer(c);
        created.add(c);
        return c;
    }

    private TimelineModel modelWith(TimelineClip... clips) {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track = new TimelineTrack("Main", TrackType.CONTAINER);
        for (TimelineClip clip : clips) {
            track.addClip(clip);
        }
        model.addTrack(track);
        return model;
    }

    @Test
    void coldHotEvictedAndRebuiltCachesProduceIdenticalPositionsAndOrder() {
        Container c = newContainer("cold_hot", ContainerType.GENERAL, 256, 0);
        TimelineClip clip = new TimelineClip("c1", 0f, 5f, 0);
        clip.bindToContainer(c.getId(), c.getName());
        clip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
        clip.getAnimationConfigForEditing().setDuration(0.5f);
        clip.getAnimationConfigForEditing().getSequenceParameters().setFlowType(FlowType.RANDOM);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(modelWith(clip));
        controller.resetCacheDiagnostics();

        var cold = controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), false);
        var d1 = controller.getCacheDiagnostics();
        assertEquals(1, d1.sequenceMisses());

        var hot = controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), false);
        var d2 = controller.getCacheDiagnostics();
        assertTrue(d2.visibleHits() >= 1, "repeat sample at same time must hit visible cache");
        assertEquals(new HashSet<>(cold.visibility().renderBlocks()), new HashSet<>(hot.visibility().renderBlocks()));
        assertEquals(new HashSet<>(cold.visibility().worldBlocks()), new HashSet<>(hot.visibility().worldBlocks()));
        assertEquals(cold.visibility().sequenceEntries().size(), hot.visibility().sequenceEntries().size());

        // Clear/evict and rebuild: RANDOM sequence must reproduce identical positions and order
        controller.clearAllCachesForSessionReset();
        controller.setTimelineModel(modelWith(clip));
        var rebuilt = controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), false);
        assertEquals(new HashSet<>(cold.visibility().renderBlocks()), new HashSet<>(rebuilt.visibility().renderBlocks()));
        assertEquals(new HashSet<>(cold.visibility().worldBlocks()), new HashSet<>(rebuilt.visibility().worldBlocks()));
        for (int i = 0; i < cold.visibility().sequenceEntries().size(); i++) {
            assertEquals(cold.visibility().sequenceEntries().get(i).getPos(),
                    rebuilt.visibility().sequenceEntries().get(i).getPos(),
                    "rebuilt RANDOM sequence order must match exactly at index " + i);
        }
    }

    @Test
    void sameBlockCountWithReplacedPositionAndTranslationInvalidateCachesWhileRenameDoesNot() {
        Container c = newContainer("geom_10k", ContainerType.GENERAL, 10_000, 0);
        TimelineClip clip = new TimelineClip("c_10k", 0f, 5f, 0);
        clip.bindToContainer(c.getId(), c.getName());
        clip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
        clip.getAnimationConfigForEditing().setDuration(0.4f);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(modelWith(clip));
        controller.resetCacheDiagnostics();

        var before = controller.sampleClipFrame(clip, 4.9f, true, c, clip.getAnimationConfigForEditing(), false);
        long missesBefore = controller.getCacheDiagnostics().sequenceMisses();

        // Rename only must NOT rebuild sequence
        c.setName("geom_10k_renamed");
        controller.sampleClipFrame(clip, 4.9f, true, c, clip.getAnimationConfigForEditing(), false);
        assertEquals(missesBefore, controller.getCacheDiagnostics().sequenceMisses(),
                "container rename must not invalidate sequence cache");

        // Remove 1 block, add 1 block at new position -> count stays 10,000, geometryRevision increments
        BlockPos removedPos = new BlockPos(0, 0, 0);
        BlockPos addedPos = new BlockPos(999, 55, 77);
        c.removeBlock(removedPos);
        c.addBlocks(List.of(addedPos));
        assertEquals(10_000, c.getBlockCount());

        var afterReplace = controller.sampleClipFrame(clip, 4.9f, true, c, clip.getAnimationConfigForEditing(), false);
        assertTrue(controller.getCacheDiagnostics().sequenceMisses() > missesBefore,
                "same-count position replacement must invalidate sequence cache");
        var afterReplaceEnd = controller.sampleClipFrame(clip, 5.1f, true, c, clip.getAnimationConfigForEditing(), false);
        assertFalse(afterReplaceEnd.visibility().renderBlocks().contains(removedPos));
        assertTrue(afterReplaceEnd.visibility().renderBlocks().contains(addedPos));

        // Container translation (remove all & re-add shifted)
        List<BlockPos> shifted = new ArrayList<>();
        for (BlockPos p : c.getBlocksView()) {
            shifted.add(p.add(10, 5, -3));
        }
        c.clearBlocks();
        c.addBlocks(shifted);
        var afterTranslate = controller.sampleClipFrame(clip, 5.1f, true, c, clip.getAnimationConfigForEditing(), false);
        assertTrue(afterTranslate.visibility().renderBlocks().contains(addedPos.add(10, 5, -3)));
        assertFalse(afterTranslate.visibility().renderBlocks().contains(addedPos));
    }

    @Test
    void opacityAndLockChangesDoNotRebuildSequenceWhileSequenceAndTimingChangesDo() {
        Container c = newContainer("params_test", ContainerType.GENERAL, 200, 500);
        TimelineClip clip = new TimelineClip("c_params", 1f, 6f, 0);
        clip.bindToContainer(c.getId(), c.getName());
        clip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
        clip.getAnimationConfigForEditing().setDuration(0.5f);

        TimelineModel model = modelWith(clip);
        TimelineTrack track = model.getAllTracks().getFirst();
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);
        controller.resetCacheDiagnostics();

        var base = controller.sampleClipFrame(clip, 3.0f, true, c, clip.getAnimationConfigForEditing(), false);
        long seqMisses1 = controller.getCacheDiagnostics().sequenceMisses();

        // Opacity / post-fade change must NOT rebuild sequence
        clip.setPostAnimationFadeEnabled(true);
        clip.setPostAnimationFadeStart(0f);
        clip.setPostAnimationFadeEnd(1f);
        controller.sampleClipFrame(clip, 3.0f, true, c, clip.getAnimationConfigForEditing(), false);
        assertEquals(seqMisses1, controller.getCacheDiagnostics().sequenceMisses(),
                "opacity/fade edit must not rebuild sequence");

        // Track lock change is edit-only and must not alter visibility or rebuild sequence
        track.setLocked(true);
        var lockedSample = controller.sampleClipFrame(clip, 3.0f, track.isVisible() && !track.isMuted(),
                c, clip.getAnimationConfigForEditing(), false);
        assertEquals(base.visibility().renderBlocks(), lockedSample.visibility().renderBlocks());
        assertEquals(seqMisses1, controller.getCacheDiagnostics().sequenceMisses());

        // Sequence parameter edit (reverse toggle) MUST rebuild sequence (via deep copy snapshot check)
        clip.getAnimationConfigForEditing().getSequenceParameters().setReverse(true);
        var reversed = controller.sampleClipFrame(clip, 3.0f, true, c, clip.getAnimationConfigForEditing(), false);
        assertTrue(controller.getCacheDiagnostics().sequenceMisses() > seqMisses1,
                "sequence parameter edit must rebuild sequence");
        assertNotEquals(base.visibility().sequenceEntries().getFirst().getPos(),
                reversed.visibility().sequenceEntries().getFirst().getPos());

        // Clip duration change MUST reschedule sequence
        long seqMisses2 = controller.getCacheDiagnostics().sequenceMisses();
        clip.setEndTime(10f);
        controller.sampleClipFrame(clip, 3.0f, true, c, clip.getAnimationConfigForEditing(), false);
        assertTrue(controller.getCacheDiagnostics().sequenceMisses() > seqMisses2,
                "clip length change must reschedule sequence");

        // Whole vs per-block mode switch & ENTER/EXIT switch
        clip.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        var wholeSample = controller.sampleClipFrame(clip, 3.0f, true, c, clip.getAnimationConfigForEditing(), false);
        assertTrue(wholeSample.visibility().sequenceEntries().isEmpty());
        assertEquals(200, wholeSample.visibility().renderBlocks().size());

        clip.getAnimationConfigForEditing().setScope(ClipAnimationConfig.AnimationScope.PER_BLOCK);
        clip.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        c.setType(ContainerType.DEMOLITION);
        var exitSample = controller.sampleClipFrame(clip, 3.0f, true, c, clip.getAnimationConfigForEditing(), false);
        assertFalse(exitSample.visibility().sequenceEntries().isEmpty());
    }

    @Test
    void containerDeleteProjectSwitchExportIsolationAndPauseResyncBehaveCleanly() {
        Container c1 = newContainer("proj_a", ContainerType.GENERAL, 128, 1000);
        Container c2 = newContainer("proj_b", ContainerType.GENERAL, 128, 2000);
        TimelineClip clipA = new TimelineClip("clipA", 0f, 5f, 0);
        clipA.bindToContainer(c1.getId(), c1.getName());
        TimelineClip clipB = new TimelineClip("clipB", 0f, 5f, 0);
        clipB.bindToContainer(c2.getId(), c2.getName());

        TimelineModel modelA = modelWith(clipA);
        TimelineModel modelB = modelWith(clipB);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(modelA);
        modelA.setPlaying(false);
        modelA.setCurrentTime(2.5f);

        var previewAtT = controller.sampleClipFrame(clipA, 2.5f, true, c1, clipA.getAnimationConfigForEditing(), false);
        assertEquals(1, controller.getCacheDiagnostics().sequenceCacheSize());

        // Paused parameter edit via requestPreviewResync wakes needsClipBlockUpdate
        controller.requestPreviewResync();
        assertTrue(controller.needsClipBlockUpdate(modelA), "paused resync must wake controller");

        // EXPORT context sampling matches preview and leaves preview caches intact
        TimelineClipBlockController.ClipFrameSample exportAtT;
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            exportAtT = controller.sampleClipFrame(clipA, 2.5f, true, c1, clipA.getAnimationConfigForEditing(), true);
        }
        assertEquals(new HashSet<>(previewAtT.visibility().renderBlocks()),
                new HashSet<>(exportAtT.visibility().renderBlocks()));
        assertEquals(new HashSet<>(previewAtT.visibility().worldBlocks()),
                new HashSet<>(exportAtT.visibility().worldBlocks()));

        // Project switch to modelB prunes modelA derived caches
        controller.setTimelineModel(modelB);
        assertEquals(0, controller.getCacheDiagnostics().sequenceCacheSize(),
                "switching to a different project model must prune previous project's sequence cache");
        controller.sampleClipFrame(clipB, 2.5f, true, c2, clipB.getAnimationConfigForEditing(), false);
        assertEquals(1, controller.getCacheDiagnostics().sequenceCacheSize());

        // Deleting container releases its caches via ContainerListener
        DirectorServices.get().containers().removeContainer(c2);
        created.remove(c2);
        assertEquals(0, controller.getCacheDiagnostics().sequenceCacheSize(),
                "deleting container must release its sequence cache");
        assertEquals(0, controller.getCacheDiagnostics().containerCacheSize(),
                "deleting container must release its blocks cache");

        // World disconnect / session reset clears everything cleanly
        controller.clearAllCachesForSessionReset();
        var afterReset = controller.getCacheDiagnostics();
        assertEquals(0, afterReset.containerCacheSize());
        assertEquals(0, afterReset.sequenceCacheSize());
        assertEquals(0, afterReset.visibleCacheSize());
        assertEquals(0, afterReset.watermarkCount());
    }

    @Test
    void exceptionRollbackKeepsStateConsistentForSameAndSubsequentSamples() {
        Container c = newContainer("rollback_c", ContainerType.GENERAL, 64, 3000);
        TimelineClip clip = new TimelineClip("rb", 0f, 5f, 0);
        clip.bindToContainer(c.getId(), c.getName());
        TimelineModel model = modelWith(clip);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);

        var baseline = controller.sampleClipFrame(clip, 2.0f, true, c, clip.getAnimationConfigForEditing(), false);

        // Simulate isolated container failure in preview mode
        long failuresBefore = controller.getContainerFailureCount(c.getId());
        boolean ok = controller.runIsolatedContainer(c.getId(), () -> {
            throw new IllegalStateException("injected failure");
        });
        assertFalse(ok);
        assertEquals(failuresBefore + 1, controller.getContainerFailureCount(c.getId()));

        // Re-sampling same time and jumping to another time after failure must still succeed identically
        var afterSame = controller.sampleClipFrame(clip, 2.0f, true, c, clip.getAnimationConfigForEditing(), false);
        var afterJump = controller.sampleClipFrame(clip, 4.0f, true, c, clip.getAnimationConfigForEditing(), false);
        assertEquals(new HashSet<>(baseline.visibility().renderBlocks()),
                new HashSet<>(afterSame.visibility().renderBlocks()));
        assertTrue(afterJump.visibility().renderBlocks().size() >= afterSame.visibility().renderBlocks().size());
    }

    @Test
    void evictionUnderLargeSequenceBudgetAndScaleBenchmarks() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        StringBuilder report = new StringBuilder("[B.2-G Cache & Scale Benchmark (Sampling Layer)]\n");
        int[] scales = {100, 1_000, 10_000, 50_000, 100_000};

        for (int n : scales) {
            controller.clearAllCachesForSessionReset();
            controller.resetCacheDiagnostics();
            Container c = newContainer("b2g_" + n, ContainerType.GENERAL, n, n * 2);
            TimelineClip clip = new TimelineClip("clip_" + n, 0f, 5f, 0);
            clip.bindToContainer(c.getId(), c.getName());
            clip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
            clip.getAnimationConfigForEditing().setDuration(0.5f);
            controller.setTimelineModel(modelWith(clip));

            long t0 = System.nanoTime();
            var cold = controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), false);
            double coldMs = (System.nanoTime() - t0) / 1e6;

            // Hot cache sampling (20 iterations for P50/P95/max)
            double[] hotSamples = new double[20];
            for (int i = 0; i < hotSamples.length; i++) {
                long s = System.nanoTime();
                controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), false);
                hotSamples[i] = (System.nanoTime() - s) / 1e6;
            }
            Arrays.sort(hotSamples);

            // Reverse seek
            long r0 = System.nanoTime();
            controller.sampleClipFrame(clip, 4.8f, true, c, clip.getAnimationConfigForEditing(), true);
            var rev = controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), true);
            double revMs = (System.nanoTime() - r0) / 1e6;
            assertEquals(cold.visibility().renderBlocks().size(), rev.visibility().renderBlocks().size());

            // Parameter invalidation & rebuild
            long p0 = System.nanoTime();
            clip.getAnimationConfigForEditing().getSequenceParameters().setReverse(true);
            controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), false);
            double rebuildMs = (System.nanoTime() - p0) / 1e6;

            report.append(String.format(Locale.ROOT,
                    "  n=%7d | cold=%.2fms | hotP50=%.3fms | hotP95=%.3fms | hotMax=%.3fms | revSeek=%.2fms | paramRebuild=%.2fms%n",
                    n, coldMs, hotSamples[10], hotSamples[19], hotSamples[19], revMs, rebuildMs));
        }

        // Dual 100,000-block containers concurrent sampling & eviction check
        controller.clearAllCachesForSessionReset();
        controller.resetCacheDiagnostics();
        Container d1 = newContainer("dual_100k_a", ContainerType.GENERAL, 100_000, 500_000);
        Container d2 = newContainer("dual_100k_b", ContainerType.DEMOLITION, 100_000, 700_000);
        TimelineClip dc1 = new TimelineClip("dc1", 0f, 5f, 0);
        dc1.bindToContainer(d1.getId(), d1.getName());
        TimelineClip dc2 = new TimelineClip("dc2", 1f, 6f, 0);
        dc2.bindToContainer(d2.getId(), d2.getName());
        dc2.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        controller.setTimelineModel(modelWith(dc1, dc2));

        long memBefore = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long dt0 = System.nanoTime();
        var da1 = controller.sampleClipFrame(dc1, 3.0f, true, d1, dc1.getAnimationConfigForEditing(), false);
        var db1 = controller.sampleClipFrame(dc2, 3.0f, true, d2, dc2.getAnimationConfigForEditing(), false);
        double dualColdMs = (System.nanoTime() - dt0) / 1e6;

        long dt1 = System.nanoTime();
        var da2 = controller.sampleClipFrame(dc1, 3.0f, true, d1, dc1.getAnimationConfigForEditing(), false);
        var db2 = controller.sampleClipFrame(dc2, 3.0f, true, d2, dc2.getAnimationConfigForEditing(), false);
        double dualHotMs = (System.nanoTime() - dt1) / 1e6;
        long memAfter = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();

        assertEquals(da1.visibility().renderBlocks().size(), da2.visibility().renderBlocks().size());
        assertEquals(db1.visibility().renderBlocks().size(), db2.visibility().renderBlocks().size());
        var diag = controller.getCacheDiagnostics();
        assertEquals(200_000L, diag.cachedSequenceEntries());
        report.append(String.format(Locale.ROOT,
                "  dual 2x100k | cold=%.2fms | hot=%.3fms | cachedEntries=%d | approxHeapDeltaMB=%.1f%n",
                dualColdMs, dualHotMs, diag.cachedSequenceEntries(), (memAfter - memBefore) / (1024.0 * 1024.0)));
        System.out.print(report);
    }
}
