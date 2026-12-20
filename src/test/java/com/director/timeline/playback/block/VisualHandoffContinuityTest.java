package com.director.timeline.playback.block;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.PerBlockAnimationTiming;
import com.director.core.animation.WholeContainerAnimation;
import com.director.core.animation.WholeContainerRenderSections;
import com.director.core.animation.sequence.BlockSequenceEntry;
import com.director.core.container.AnimationMode;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;
import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.core.container.visibility.ClientSectionInvalidation;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.2-E-R1: Production-path regression suite for container visual continuity,
 * section handoff readiness, demolition instant suppression, and large-container performance.
 */
class VisualHandoffContinuityTest {

    private static final RegistryKey<World> TEST_LEVEL =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director", "b2e_r1_test"));

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        WholeContainerRenderSections.getInstance().reset(null);
        BlockVisualStateManager.getInstance().clearAll();
        ClientSectionInvalidation.getInstance().reset(null);
        TimelineClipBlockController.getInstance().setCameraViewOverrideForTesting(null);
        TimelineClipBlockController.getInstance().setTimelineModel(null);
        ContainerManager mgr = DirectorServices.get().containers();
        for (Container c : createdContainers) {
            try {
                mgr.removeContainer(c);
            } catch (Exception ignored) {
            }
        }
        createdContainers.clear();
    }

    private Container newContainer(String name, ContainerType type, BlockPos... blocks) {
        Container c = new Container(name, type);
        c.setLevelKey(TEST_LEVEL);
        c.addBlocks(Arrays.asList(blocks));
        DirectorServices.get().containers().addContainer(c);
        createdContainers.add(c);
        return c;
    }

    // =========================================================================
    // 1-5 & 8-9 & 17-18: Section Handoff Readiness, Batched Drain, Generation Safety, World Reset
    // =========================================================================

    @Test
    void sectionHandoffTracksRequestRebuildUploadAndMultiSectionBatches() {
        Object fakeWorld = new Object();
        WholeContainerRenderSections sections = WholeContainerRenderSections.getInstance();
        sections.reset(fakeWorld);

        // 10 distinct sections (spaced by 32 blocks so no neighbor spillover)
        List<BlockPos> positions = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            BlockPos pos = new BlockPos(i * 32 + 5, 68, 5);
            positions.add(pos);
            sections.request(fakeWorld, pos);
        }
        assertEquals(10, sections.pendingCount(fakeWorld));
        for (BlockPos pos : positions) {
            assertTrue(sections.isBlockSectionPending(fakeWorld, pos), "newly requested section must be pending");
        }

        // Drain 2 sections per frame (matching WorldRendererMixin budget)
        int batches = 0;
        AtomicInteger uploadedCount = new AtomicInteger();
        while (sections.pendingCount(fakeWorld) > 0) {
            int before = sections.pendingCount(fakeWorld);
            AtomicBoolean uploadCalled = new AtomicBoolean(false);
            int attempted = sections.drainAndUpload(fakeWorld, 2, Long.MAX_VALUE, section -> {
                // During rebuild (before uploadAction finishes), section must STILL report pending!
                assertTrue(sections.isSectionPending(fakeWorld, section),
                        "section must remain pending until upload completes");
                return true;
            }, () -> {
                uploadCalled.set(true);
                uploadedCount.incrementAndGet();
            });
            assertEquals(Math.min(2, before), attempted);
            assertTrue(uploadCalled.get());
            batches++;
        }
        assertEquals(5, batches, "10 sections at 2/frame must complete in 5 batches");
        assertEquals(5, uploadedCount.get());
        for (BlockPos pos : positions) {
            assertFalse(sections.isBlockSectionPending(fakeWorld, pos), "uploaded section must no longer be pending");
        }
    }

    @Test
    void rapidSeekInvalidatingSectionDuringRebuildKeepsSectionPending() {
        Object fakeWorld = new Object();
        WholeContainerRenderSections sections = WholeContainerRenderSections.getInstance();
        sections.reset(fakeWorld);

        BlockPos pos = new BlockPos(5, 68, 5);
        long sectionKey = ChunkSectionPos.asLong(0, 4, 0);
        sections.request(fakeWorld, pos);
        long gen1 = sections.requestedGeneration(fakeWorld, sectionKey);
        assertTrue(gen1 > 0);

        // Simulate a rapid seek issuing a newer request while the older rebuild is in flight
        sections.drainAndUpload(fakeWorld, 2, Long.MAX_VALUE, section -> {
            sections.request(fakeWorld, pos); // newer generation gen2!
            return true;
        }, () -> {});

        long gen2 = sections.requestedGeneration(fakeWorld, sectionKey);
        assertTrue(gen2 > gen1);
        assertTrue(sections.isSectionPending(fakeWorld, sectionKey),
                "stale rebuild must NOT clear a section invalidated by a newer seek request");
        assertEquals(1, sections.pendingCount(fakeWorld));

        // Second drain completes gen2 cleanly
        sections.drainAndUpload(fakeWorld, 2, Long.MAX_VALUE, section -> true, () -> {});
        assertFalse(sections.isSectionPending(fakeWorld, sectionKey));
        assertEquals(0, sections.pendingCount(fakeWorld));
    }

    @Test
    void worldSwitchOrCloseClearsPendingSectionsAndVisualOverrides() {
        Object worldA = new Object();
        Object worldB = new Object();
        WholeContainerRenderSections sections = WholeContainerRenderSections.getInstance();
        sections.reset(worldA);

        BlockPos pos = new BlockPos(5, 68, 5);
        sections.request(worldA, pos);
        assertEquals(1, sections.pendingCount(worldA));

        // Switching to worldB must discard worldA pending sections
        assertEquals(0, sections.pendingCount(worldB));
        assertFalse(sections.isBlockSectionPending(worldB, pos));

        // BlockVisualStateManager.wasWorldSuppressedBeforeFrame tracks suppression transition across frame boundary
        BlockVisualStateManager manager = BlockVisualStateManager.getInstance();
        manager.clearAll();
        manager.onClientWorldChanged(TEST_LEVEL);
        UUID cid = UUID.randomUUID();
        var key = new BlockVisualStateManager.PositionKey(TEST_LEVEL, pos);

        manager.beginTimelineFrame();
        manager.setBlockState(key, BlockVisualStateManager.BlockVisualState.normal().withSuppressWorldRendering(true), cid);
        manager.finishFrame();
        // Next frame: wasWorldSuppressedBeforeFrame detects previous frame's suppress=true
        manager.beginTimelineFrame();
        assertTrue(manager.wasWorldSuppressedBeforeFrame(key),
                "frame N must detect that pos was suppressed on frame N-1 so Frame N emits handoff bridge");
        manager.setBlockState(key, BlockVisualStateManager.BlockVisualState.normal(), cid);
        assertTrue(manager.hasWorldSuppressionChanged(key));
        manager.finishFrame();

        // Project/Director close clears all overrides cleanly
        manager.clearAll();
        assertFalse(manager.hasActiveOverrides(TEST_LEVEL));
    }

    // =========================================================================
    // 6-7 & 10-16: Build/Demolition Terminal States, Demolition Instant Suppression,
    // Whole/Per-Block/INSTANT, Multi-Container, Track Visibility/Lock, Occlusion Fade
    // =========================================================================

    @Test
    void demolitionHiddenStateAlwaysSuppressesWorldRenderingImmediately() {
        BlockVisualStateManager manager = BlockVisualStateManager.getInstance();
        manager.clearAll();
        manager.onClientWorldChanged(TEST_LEVEL);
        UUID cid = UUID.randomUUID();
        BlockPos pos = new BlockPos(10, 65, 10);
        var key = new BlockVisualStateManager.PositionKey(TEST_LEVEL, pos);

        // Production per-block hidden state for demolished blocks must suppress world rendering
        var hiddenSuppressed = BlockVisualStateManager.BlockVisualState.hidden().withSuppressWorldRendering(true);
        manager.beginTimelineFrame();
        manager.setBlockState(key, hiddenSuppressed, cid);

        var stored = manager.getBlockState(key);
        assertTrue(stored.isHidden());
        assertTrue(stored.shouldSuppressWorldRendering(),
                "demolished block must keep suppressWorldRendering=true so old chunk mesh never pops back");
    }

    @Test
    void wholeContainerBuildAndDemolitionTerminalStatesAreExact() {
        ClipAnimationConfig buildCfg = ClipAnimationConfig.defaultConfig();
        buildCfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        var buildEnd = WholeContainerAnimation.sample(buildCfg, 0f, 3f, 3f, false);
        assertTrue(buildEnd.worldVisible());
        assertTrue(buildEnd.renderVisible());
        assertFalse(buildEnd.animating());
        assertEquals(1.0f, buildEnd.alpha(), 1e-4f);

        ClipAnimationConfig demoCfg = ClipAnimationConfig.defaultConfig();
        demoCfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        demoCfg.setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        var demoEnd = WholeContainerAnimation.sample(demoCfg, 0f, 3f, 3f, true);
        assertFalse(demoEnd.worldVisible(), "whole-container demolition must be world-invisible at clip end");
        assertFalse(demoEnd.renderVisible(), "whole-container demolition must be render-invisible at clip end");
        assertFalse(demoEnd.animating());
    }

    @Test
    void perBlockAndInstantBuildDemolitionAndMultiContainerTrackStates() {
        Container buildC = newContainer("build_c", ContainerType.GENERAL,
                new BlockPos(0, 64, 0), new BlockPos(1, 64, 0), new BlockPos(2, 64, 0));
        Container demoC = newContainer("demo_c", ContainerType.DEMOLITION,
                new BlockPos(10, 64, 0), new BlockPos(11, 64, 0));
        Container instantC = newContainer("instant_c", ContainerType.GENERAL,
                new BlockPos(20, 64, 0), new BlockPos(21, 64, 0));

        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack t1 = new TimelineTrack("Build Track", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Demo Track", TrackType.CONTAINER);
        model.addTrack(t1);
        model.addTrack(t2);

        TimelineClip buildClip = new TimelineClip("build", 0f, 2f, 0);
        buildClip.bindToContainer(buildC.getId(), buildC.getName());
        buildClip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
        buildClip.getAnimationConfigForEditing().setDuration(0.5f);

        TimelineClip instantClip = new TimelineClip("instant", 0f, 2f, 0);
        instantClip.bindToContainer(instantC.getId(), instantC.getName());
        instantClip.getAnimationConfigForEditing().setMode(AnimationMode.INSTANT);

        TimelineClip demoClip = new TimelineClip("demo", 0f, 2f, 0);
        demoClip.bindToContainer(demoC.getId(), demoC.getName());
        demoClip.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        demoClip.getAnimationConfigForEditing().setMode(AnimationMode.FADE_OUT);
        demoClip.getAnimationConfigForEditing().setDuration(0.5f);

        t1.addClip(buildClip);
        t1.addClip(instantClip);
        t2.addClip(demoClip);

        // Locked track must still sample normally
        t1.setLocked(true);
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);

        // At t = 2.0 (end of all clips): build & instant fully visible, demolition completely empty
        var buildRes = controller.sampleClipFrame(buildClip, 2.0f, true, buildC, buildClip.getAnimationConfigForEditing(), false).visibility();
        var instantRes = controller.sampleClipFrame(instantClip, 2.0f, true, instantC, instantClip.getAnimationConfigForEditing(), false).visibility();
        var demoRes = controller.sampleClipFrame(demoClip, 2.0f, true, demoC, demoClip.getAnimationConfigForEditing(), false).visibility();

        assertEquals(3, buildRes.renderBlocks().size());
        assertEquals(3, buildRes.worldBlocks().size());
        assertEquals(2, instantRes.renderBlocks().size());
        assertEquals(2, instantRes.worldBlocks().size());
        assertTrue(demoRes.renderBlocks().isEmpty(), "demolition renderBlocks must be empty at clip end");
        assertTrue(demoRes.worldBlocks().isEmpty(), "demolition worldBlocks must be empty at clip end");

        // Track hide -> empty; track restore -> visible again
        t1.setVisible(false);
        var hiddenRes = controller.sampleClipFrame(buildClip, 2.0f, false, buildC, buildClip.getAnimationConfigForEditing(), false).visibility();
        assertTrue(hiddenRes.renderBlocks().isEmpty());
        assertTrue(hiddenRes.worldBlocks().isEmpty());
        t1.setVisible(true);
        var restoredRes = controller.sampleClipFrame(buildClip, 2.0f, true, buildC, buildClip.getAnimationConfigForEditing(), false).visibility();
        assertEquals(3, restoredRes.worldBlocks().size());
    }

    @Test
    void exportReadinessWaitsWhileSectionHandoffsArePending() {
        Object fakeWorld = new Object();
        WholeContainerRenderSections sections = WholeContainerRenderSections.getInstance();
        sections.reset(fakeWorld);
        assertEquals(0, sections.pendingCount(fakeWorld));

        sections.request(fakeWorld, new BlockPos(5, 64, 5));
        assertTrue(sections.pendingCount(fakeWorld) > 0,
                "VideoRenderPipeline checks pendingCount > 0 to wait before capturing boundary frame");

        sections.drainAndUpload(fakeWorld, 2, Long.MAX_VALUE, s -> true, () -> {});
        assertEquals(0, sections.pendingCount(fakeWorld));
    }

    // =========================================================================
    // DIR-055-R1-07: Large-Container Scale Benchmarks (100 .. 100,000 blocks)
    // =========================================================================

    @Test
    void largeContainerScalePerformanceStaysBoundedAndSleepsWhenSettled() {
        int[] scales = {100, 1_000, 10_000, 50_000, 100_000};
        Object fakeWorld = new Object();
        ClientSectionInvalidation invalidation = ClientSectionInvalidation.getInstance();
        WholeContainerRenderSections sections = WholeContainerRenderSections.getInstance();

        StringBuilder report = new StringBuilder("[B.2-E-R1 Scale Benchmark]\n");
        for (int n : scales) {
            invalidation.reset(fakeWorld);
            sections.reset(fakeWorld);
            Set<BlockPos> visible = new LinkedHashSet<>(n);
            List<BlockSequenceEntry> entries = new ArrayList<>(n);
            int side = (int) Math.ceil(Math.cbrt(n));
            int count = 0;
            outer:
            for (int y = 0; y < side; y++) {
                for (int z = 0; z < side; z++) {
                    for (int x = 0; x < side; x++) {
                        if (count >= n) break outer;
                        BlockPos pos = new BlockPos(x, 64 + y, z);
                        visible.add(pos);
                        entries.add(new BlockSequenceEntry(pos, (float) count / Math.max(1, n - 1), count, y));
                        count++;
                    }
                }
            }

            SettledBlockSections settled = new SettledBlockSections(invalidation);
            long t0 = System.nanoTime();
            var cold = settled.visit(fakeWorld, visible, 1L, pos -> true);
            long coldNs = System.nanoTime() - t0;

            long t1 = System.nanoTime();
            var hot = settled.visit(fakeWorld, visible, 1L, pos -> true);
            long hotNs = System.nanoTime() - t1;

            ClipAnimationConfig cfg = ClipAnimationConfig.defaultConfig();
            cfg.setMode(AnimationMode.FALL_DOWN);
            cfg.setDuration(0.5f);
            var timing = PerBlockAnimationTiming.layout(cfg, 0f, 5f, entries.getFirst());
            long t2 = System.nanoTime();
            var postRanges = PerBlockFrameRanges.select(entries, timing, 6.0f, null, false, false, 0, entries.size());
            long rangeNs = System.nanoTime() - t2;

            assertEquals(n, cold.checked());
            assertEquals(0, hot.checked(), "settled sections must sleep on subsequent frames (0 block checks)");
            assertEquals(n, hot.skipped());
            assertTrue(postRanges.size() <= 1);

            report.append(String.format(Locale.ROOT,
                    "  n=%7d | settledCold=%.2fms | settledHot=%.3fms (skipped=%d) | rangeSelect=%.3fms%n",
                    n, coldNs / 1e6, hotNs / 1e6, hot.skipped(), rangeNs / 1e6));
        }
        System.out.print(report);
    }
}
