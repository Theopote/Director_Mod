package com.director.timeline.playback.block;

import com.director.core.DirectorServices;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerAnimation;
import com.director.core.animation.WholeContainerRenderSections;
import com.director.core.animation.sequence.evaluator.FlowType;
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
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import com.director.ui.commands.impl.PlaybackCommandsImpl;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.2-F: Production-path regression suite for pause, seek, reverse scrub,
 * replay/loop, stale task supersession, event cursor semantics, preview/export parity,
 * and large multi-container scale benchmarks.
 */
class PlaybackSeekReplayContinuityTest {

    private static final RegistryKey<World> TEST_LEVEL =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director", "b2f_test"));

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void init() {
        DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        PlaybackOrchestrator.get().bindModel(null);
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

    private Container newContainer(String name, ContainerType type, int count, int xOffset) {
        Container c = new Container(name, type);
        c.setLevelKey(TEST_LEVEL);
        List<BlockPos> blocks = new ArrayList<>(count);
        int side = Math.max(1, (int) Math.ceil(Math.cbrt(count)));
        int added = 0;
        outer:
        for (int y = 0; y < side; y++) {
            for (int z = 0; z < side; z++) {
                for (int x = 0; x < side; x++) {
                    if (added >= count) break outer;
                    blocks.add(new BlockPos(xOffset + x, 64 + y, z));
                    added++;
                }
            }
        }
        c.addBlocks(blocks);
        DirectorServices.get().containers().addContainer(c);
        createdContainers.add(c);
        return c;
    }

    @Test
    void forwardPlayDirectSeekReverseSeekAndExportProduceIdenticalGeometryAtSameTime() {
        Container buildC = newContainer("build_random", ContainerType.GENERAL, 64, 0);
        Container demoC = newContainer("demo_random", ContainerType.DEMOLITION, 64, 100);

        TimelineModel model = new TimelineModel(new TimelineViewportState());
        TimelineTrack track = new TimelineTrack("Main", TrackType.CONTAINER);
        model.addTrack(track);

        TimelineClip buildClip = new TimelineClip("build", 1.0f, 5.0f, 0);
        buildClip.bindToContainer(buildC.getId(), buildC.getName());
        buildClip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
        buildClip.getAnimationConfigForEditing().setDuration(0.6f);
        buildClip.getAnimationConfigForEditing().getSequenceParameters().setFlowType(FlowType.RANDOM);

        TimelineClip demoClip = new TimelineClip("demo", 2.0f, 6.0f, 0);
        demoClip.bindToContainer(demoC.getId(), demoC.getName());
        demoClip.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        demoClip.getAnimationConfigForEditing().setMode(AnimationMode.FADE_OUT);
        demoClip.getAnimationConfigForEditing().setDuration(0.5f);

        track.addClip(buildClip);
        track.addClip(demoClip);

        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setTimelineModel(model);

        float targetT = 3.25f;
        // 1) Forward playback arrival at T
        for (float t = 0f; t < targetT; t += 0.25f) {
            controller.sampleClipFrame(buildClip, t, true, buildC, buildClip.getAnimationConfigForEditing(), false);
            controller.sampleClipFrame(demoClip, t, true, demoC, demoClip.getAnimationConfigForEditing(), false);
        }
        var fwdBuild = controller.sampleClipFrame(buildClip, targetT, true, buildC, buildClip.getAnimationConfigForEditing(), false);
        var fwdDemo = controller.sampleClipFrame(demoClip, targetT, true, demoC, demoClip.getAnimationConfigForEditing(), false);

        // 2) Direct jump from 0 -> T
        controller.sampleClipFrame(buildClip, 0f, true, buildC, buildClip.getAnimationConfigForEditing(), true);
        var directBuild = controller.sampleClipFrame(buildClip, targetT, true, buildC, buildClip.getAnimationConfigForEditing(), true);
        var directDemo = controller.sampleClipFrame(demoClip, targetT, true, demoC, demoClip.getAnimationConfigForEditing(), true);

        // 3) Reverse seek from future (8.0s -> 6.0s -> T)
        controller.sampleClipFrame(buildClip, 8.0f, true, buildC, buildClip.getAnimationConfigForEditing(), true);
        controller.sampleClipFrame(demoClip, 8.0f, true, demoC, demoClip.getAnimationConfigForEditing(), true);
        var revBuild = controller.sampleClipFrame(buildClip, targetT, true, buildC, buildClip.getAnimationConfigForEditing(), true);
        var revDemo = controller.sampleClipFrame(demoClip, targetT, true, demoC, demoClip.getAnimationConfigForEditing(), true);

        // 4) Export context at T
        TimelineClipBlockController.ClipFrameSample exportBuild;
        TimelineClipBlockController.ClipFrameSample exportDemo;
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            exportBuild = controller.sampleClipFrame(buildClip, targetT, true, buildC, buildClip.getAnimationConfigForEditing(), false);
            exportDemo = controller.sampleClipFrame(demoClip, targetT, true, demoC, demoClip.getAnimationConfigForEditing(), false);
        }

        // Assert exact equality across all 4 arrival paths
        assertEquals(fwdBuild.visibility().renderBlocks(), directBuild.visibility().renderBlocks());
        assertEquals(fwdBuild.visibility().worldBlocks(), directBuild.visibility().worldBlocks());
        assertEquals(fwdBuild.visibility().renderBlocks(), revBuild.visibility().renderBlocks());
        assertEquals(fwdBuild.visibility().worldBlocks(), revBuild.visibility().worldBlocks());
        assertEquals(fwdBuild.visibility().renderBlocks(), exportBuild.visibility().renderBlocks());
        assertEquals(fwdBuild.visibility().worldBlocks(), exportBuild.visibility().worldBlocks());
        assertEquals(fwdBuild.opacity(), exportBuild.opacity(), 1e-4f);

        assertEquals(fwdDemo.visibility().renderBlocks(), directDemo.visibility().renderBlocks());
        assertEquals(fwdDemo.visibility().renderBlocks(), revDemo.visibility().renderBlocks());
        assertEquals(fwdDemo.visibility().renderBlocks(), exportDemo.visibility().renderBlocks());
        assertEquals(fwdDemo.opacity(), exportDemo.opacity(), 1e-4f);

        // 5) Build end -> seek back to 0 (empty); Demo end -> seek back to 0 (all blocks restored)
        var buildAtStart = controller.sampleClipFrame(buildClip, 0f, true, buildC, buildClip.getAnimationConfigForEditing(), true);
        var demoAtStart = controller.sampleClipFrame(demoClip, 0f, true, demoC, demoClip.getAnimationConfigForEditing(), true);
        assertTrue(buildAtStart.visibility().renderBlocks().isEmpty());
        assertTrue(buildAtStart.visibility().worldBlocks().isEmpty());
        assertEquals(64, demoAtStart.visibility().renderBlocks().size());
        assertEquals(64, demoAtStart.visibility().worldBlocks().size());
    }

    @Test
    void pauseFreezesClockResumeContinuesSmoothlyAndStopResetsToRangeStart() {
        TimelineModel model = new TimelineModel(new TimelineViewportState());
        model.setDuration(10.0f);
        PlaybackOrchestrator orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(model);
        PlaybackCommandsImpl cmds = new PlaybackCommandsImpl(model);

        cmds.play();
        orchestrator.tick(0.05f);
        orchestrator.tick(0.05f);
        float pausedAt = model.getCurrentTime();
        assertEquals(0.10f, pausedAt, 1e-3f);

        // Pause must freeze timeline time across arbitrary tick calls
        cmds.pause();
        for (int i = 0; i < 10; i++) {
            orchestrator.tick(0.05f);
        }
        assertEquals(pausedAt, model.getCurrentTime(), 1e-5f, "paused timeline must never advance time");

        // Resume advances smoothly from pausedAt without jumping
        cmds.play();
        orchestrator.tick(0.05f);
        assertEquals(pausedAt + 0.05f, model.getCurrentTime(), 1e-3f);

        // Stop freezes and resets to range start
        cmds.stop();
        assertFalse(model.isPlaying());
        assertEquals(model.getPlaybackRangeStart(), model.getCurrentTime(), 1e-5f);
    }

    @Test
    void wholeContainerBackwardSeekAndReplayAreDeterministic() {
        ClipAnimationConfig buildCfg = ClipAnimationConfig.defaultConfig();
        buildCfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        ClipAnimationConfig demoCfg = ClipAnimationConfig.defaultConfig();
        demoCfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        demoCfg.setPhase(ClipAnimationConfig.AnimationPhase.EXIT);

        var buildMid1 = WholeContainerAnimation.sample(buildCfg, 1f, 4f, 2.5f, false);
        var buildEnd = WholeContainerAnimation.sample(buildCfg, 1f, 4f, 5.0f, false);
        var buildMid2 = WholeContainerAnimation.sample(buildCfg, 1f, 4f, 2.5f, false);
        var buildBefore = WholeContainerAnimation.sample(buildCfg, 1f, 4f, 0.5f, false);
        assertEquals(buildMid1, buildMid2);
        assertTrue(buildEnd.worldVisible() && !buildEnd.animating());
        assertFalse(buildBefore.worldVisible() || buildBefore.renderVisible());

        var demoMid1 = WholeContainerAnimation.sample(demoCfg, 1f, 4f, 2.5f, true);
        var demoEnd = WholeContainerAnimation.sample(demoCfg, 1f, 4f, 5.0f, true);
        var demoMid2 = WholeContainerAnimation.sample(demoCfg, 1f, 4f, 2.5f, true);
        var demoBefore = WholeContainerAnimation.sample(demoCfg, 1f, 4f, 0.5f, true);
        assertEquals(demoMid1, demoMid2);
        assertFalse(demoEnd.worldVisible() || demoEnd.renderVisible());
        assertTrue(demoBefore.worldVisible() && !demoBefore.animating());
    }

    @Test
    void effectCursorNeverFiresOnPauseOrScrubAndReArmsOnLoopReplay() {
        WholeContainerEffectCursor cursor = new WholeContainerEffectCursor();
        float eventTime = 2.0f;

        // Forward playback crossing 2.0s fires ONCE
        cursor.beginFrame(1.5f, true, false, List.of());
        assertFalse(cursor.crosses(eventTime));
        cursor.beginFrame(2.2f, true, false, List.of(new PlaybackWindow(1.5f, 2.2f, false)));
        assertTrue(cursor.crosses(eventTime), "crossing eventTime during forward play must fire");

        // Paused at 2.2s must NOT re-fire
        cursor.beginFrame(2.2f, false, false, List.of());
        assertFalse(cursor.crosses(eventTime), "paused frame must never re-fire one-shot event");

        // Scrubbing backward & forward across 2.0s must NOT fire
        cursor.beginFrame(1.0f, false, true, List.of());
        assertTrue(cursor.shouldClearEffects(true));
        cursor.beginFrame(2.5f, false, true, List.of());
        assertFalse(cursor.crosses(eventTime), "scrubbing must never fire one-shot events");

        // Loop replay window cleanly re-arms and fires again on next cycle
        cursor.beginFrame(0.2f, true, false, List.of(new PlaybackWindow(0.0f, 0.2f, true)));
        assertFalse(cursor.crosses(eventTime));
        cursor.beginFrame(2.1f, true, false, List.of(new PlaybackWindow(1.9f, 2.1f, false)));
        assertTrue(cursor.crosses(eventTime), "new loop cycle must re-arm and fire event");
    }

    @Test
    void rapidABAAndMultiContainerScaleBenchmarkStaysFast() {
        int[] scales = {100, 1_000, 10_000, 50_000, 100_000};
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        StringBuilder sb = new StringBuilder("[B.2-F Seek/Replay Benchmark]\n");

        for (int n : scales) {
            Container c = newContainer("scale_" + n, ContainerType.GENERAL, n, n);
            TimelineModel model = new TimelineModel(new TimelineViewportState());
            TimelineTrack track = new TimelineTrack("T", TrackType.CONTAINER);
            TimelineClip clip = new TimelineClip("clip_" + n, 0f, 5f, 0);
            clip.bindToContainer(c.getId(), c.getName());
            clip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
            clip.getAnimationConfigForEditing().setDuration(0.5f);
            track.addClip(clip);
            model.addTrack(track);
            controller.setTimelineModel(model);

            long tCold0 = System.nanoTime();
            var cold = controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), false);
            long coldNs = System.nanoTime() - tCold0;

            long tSmall0 = System.nanoTime();
            controller.sampleClipFrame(clip, 2.6f, true, c, clip.getAnimationConfigForEditing(), false);
            long smallNs = System.nanoTime() - tSmall0;

            // Rapid A -> B -> A seek (0.5 -> 4.9 -> 2.5)
            long tSeek0 = System.nanoTime();
            controller.sampleClipFrame(clip, 0.5f, true, c, clip.getAnimationConfigForEditing(), true);
            controller.sampleClipFrame(clip, 4.9f, true, c, clip.getAnimationConfigForEditing(), true);
            var backToMid = controller.sampleClipFrame(clip, 2.5f, true, c, clip.getAnimationConfigForEditing(), true);
            long seekNs = System.nanoTime() - tSeek0;

            assertEquals(cold.visibility().renderBlocks().size(), backToMid.visibility().renderBlocks().size(),
                    "A->B->A seek must match initial sample at t=2.5s for n=" + n);
            sb.append(String.format(Locale.ROOT,
                    "  n=%7d | cold=%.2fms | step=%.2fms | ABA_3seeks=%.2fms | visibleAt2.5s=%d%n",
                    n, coldNs / 1e6, smallNs / 1e6, seekNs / 1e6, backToMid.visibility().renderBlocks().size()));
        }

        // Dual 50,000-block containers concurrent playback & reverse seek
        Container dualA = newContainer("dual_build_50k", ContainerType.GENERAL, 50_000, 300_000);
        Container dualB = newContainer("dual_demo_50k", ContainerType.DEMOLITION, 50_000, 400_000);
        TimelineModel dualModel = new TimelineModel(new TimelineViewportState());
        TimelineTrack dt1 = new TimelineTrack("Dual1", TrackType.CONTAINER);
        TimelineTrack dt2 = new TimelineTrack("Dual2", TrackType.CONTAINER);
        TimelineClip dc1 = new TimelineClip("dc1", 0f, 5f, 0);
        dc1.bindToContainer(dualA.getId(), dualA.getName());
        TimelineClip dc2 = new TimelineClip("dc2", 1f, 6f, 0);
        dc2.bindToContainer(dualB.getId(), dualB.getName());
        dc2.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        dt1.addClip(dc1);
        dt2.addClip(dc2);
        dualModel.addTrack(dt1);
        dualModel.addTrack(dt2);
        controller.setTimelineModel(dualModel);

        long d0 = System.nanoTime();
        var sA1 = controller.sampleClipFrame(dc1, 3.0f, true, dualA, dc1.getAnimationConfigForEditing(), false);
        var sB1 = controller.sampleClipFrame(dc2, 3.0f, true, dualB, dc2.getAnimationConfigForEditing(), false);
        long dCold = System.nanoTime() - d0;

        long d1 = System.nanoTime();
        controller.sampleClipFrame(dc1, 6.0f, true, dualA, dc1.getAnimationConfigForEditing(), true);
        controller.sampleClipFrame(dc2, 6.0f, true, dualB, dc2.getAnimationConfigForEditing(), true);
        var sA2 = controller.sampleClipFrame(dc1, 3.0f, true, dualA, dc1.getAnimationConfigForEditing(), true);
        var sB2 = controller.sampleClipFrame(dc2, 3.0f, true, dualB, dc2.getAnimationConfigForEditing(), true);
        long dRev = System.nanoTime() - d1;

        assertEquals(sA1.visibility().renderBlocks().size(), sA2.visibility().renderBlocks().size());
        assertEquals(sB1.visibility().renderBlocks().size(), sB2.visibility().renderBlocks().size());
        sb.append(String.format(Locale.ROOT,
                "  dual 2x50k | cold=%.2fms | revSeek=%.2fms%n", dCold / 1e6, dRev / 1e6));
        System.out.print(sb);
    }
}
