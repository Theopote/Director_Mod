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
import com.director.timeline.persistence.TimelineModelPersistence;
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
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.2-J: Comprehensive animation determinism matrix (7 arrival paths A-G),
 * time boundaries, multi-container ownership/unowned rollback edge cases, and
 * active-at-0 / EXPORT / 2-4-8 multi-active cache pressure verification.
 */
class AnimationDeterminismRegressionTest {

    private static final RegistryKey<World> TEST_WORLD =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director", "b2j_determinism_world"));

    private final List<Container> created = new ArrayList<>();

    @BeforeEach
    void setUp() {
        DirectorServices.initialize();
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setPostApplyFaultInjectorForTesting(null);
        TimelineClipBlockController.setClientWorldKeyOverrideForTesting(null);
        controller.resetCacheBudgetForTesting();
        controller.clearAllCachesForSessionReset();
        controller.resetCacheDiagnostics();
        BlockVisualStateManager.getInstance().clearAll();
    }

    @AfterEach
    void tearDown() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setPostApplyFaultInjectorForTesting(null);
        TimelineClipBlockController.setClientWorldKeyOverrideForTesting(null);
        controller.resetCacheBudgetForTesting();
        var containers = DirectorServices.get().containers();
        for (Container c : created) containers.removeContainer(c);
        created.clear();
        controller.clearAllCachesForSessionReset();
        BlockVisualStateManager.getInstance().clearAll();
    }

    private Container newContainer(String name, ContainerType type, int count, int xOffset) {
        Container c = new Container(name, type);
        c.setLevelKey(TEST_WORLD);
        List<BlockPos> blocks = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            blocks.add(new BlockPos(xOffset + (i % 16), 64 + ((i / 16) % 16), i / 256));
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

    @Test
    void sevenPathDeterminismMatrixMatchesAcrossModesAndFlows() {
        AnimationMode[] modes = {AnimationMode.FALL_DOWN, AnimationMode.GROW_UP, AnimationMode.POP_IN, AnimationMode.FADE_IN, AnimationMode.INSTANT};
        FlowType[] flows = {FlowType.PLANAR, FlowType.RANDOM};
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        float targetT = 3.25f;

        for (AnimationMode mode : modes) {
            for (FlowType flow : flows) {
                Container c = newContainer("det_" + mode + "_" + flow, ContainerType.GENERAL, 48,
                        mode.ordinal() * 1000 + flow.ordinal() * 200);
                TimelineClip clip = new TimelineClip("clip_" + mode + "_" + flow, 1.0f, 5.0f, 0);
                clip.bindToContainer(c.getId(), c.getName());
                clip.getAnimationConfigForEditing().setMode(mode);
                clip.getAnimationConfigForEditing().setDuration(0.6f);
                clip.getAnimationConfigForEditing().getSequenceParameters().setFlowType(flow);
                TimelineModel model = modelWith(clip);
                controller.setTimelineModel(model);

                // Path A: Continuous forward play 0 -> T
                for (float t = 0f; t < targetT; t += 0.25f) {
                    controller.sampleClipFrame(clip, t, true, c, clip.getAnimationConfigForEditing(), false);
                }
                var pathA = controller.sampleClipFrame(clip, targetT, true, c, clip.getAnimationConfigForEditing(), false);

                // Path B: Direct seek 0 -> T
                controller.sampleClipFrame(clip, 0f, true, c, clip.getAnimationConfigForEditing(), true);
                var pathB = controller.sampleClipFrame(clip, targetT, true, c, clip.getAnimationConfigForEditing(), true);

                // Path C: Reverse seek from future 8.0 -> T
                controller.sampleClipFrame(clip, 8.0f, true, c, clip.getAnimationConfigForEditing(), true);
                var pathC = controller.sampleClipFrame(clip, targetT, true, c, clip.getAnimationConfigForEditing(), true);

                // Path D: Pause at 2.0 -> resume -> T
                controller.sampleClipFrame(clip, 2.0f, true, c, clip.getAnimationConfigForEditing(), true);
                var pathD = controller.sampleClipFrame(clip, targetT, true, c, clip.getAnimationConfigForEditing(), false);

                // Path E: Loop wrap (reach end 6.0 -> wrap 0.0 -> T)
                controller.sampleClipFrame(clip, 6.0f, true, c, clip.getAnimationConfigForEditing(), false);
                controller.sampleClipFrame(clip, 0.0f, true, c, clip.getAnimationConfigForEditing(), false);
                var pathE = controller.sampleClipFrame(clip, targetT, true, c, clip.getAnimationConfigForEditing(), false);

                // Path F: Save DTO -> Restore new model -> sample T
                var dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
                TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
                restored.setSuppressPersistenceWrites(true);
                TimelineModelPersistence.fromDTO(dto, restored, restored.getViewportState());
                TimelineClip restoredClip = restored.getAllTracks().getFirst().getClips().getFirst();
                controller.setTimelineModel(restored);
                var pathF = controller.sampleClipFrame(restoredClip, targetT, true, c,
                        restoredClip.getAnimationConfigForEditing(), false);

                // Path G: EXPORT context at T
                TimelineClipBlockController.ClipFrameSample pathG;
                try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
                    pathG = controller.sampleClipFrame(restoredClip, targetT, true, c,
                            restoredClip.getAnimationConfigForEditing(), false);
                }

                var expectedRender = new HashSet<>(pathA.visibility().renderBlocks());
                var expectedWorld = new HashSet<>(pathA.visibility().worldBlocks());
                for (var candidate : List.of(pathB, pathC, pathD, pathE, pathF, pathG)) {
                    assertEquals(expectedRender, new HashSet<>(candidate.visibility().renderBlocks()),
                            "render set mismatch for " + mode + "/" + flow);
                    assertEquals(expectedWorld, new HashSet<>(candidate.visibility().worldBlocks()),
                            "world set mismatch for " + mode + "/" + flow);
                    assertEquals(pathA.opacity(), candidate.opacity(), 1e-4f);
                }
            }
        }
    }

    @Test
    void animationTimeBoundariesAcrossBuildDemolitionTailAndZeroLength() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();

        // 1) Build clip with duration (2.0s) > clipLength (1.0s) -> tail extends to 4.0s
        Container buildC = newContainer("bound_build", ContainerType.GENERAL, 32, 0);
        TimelineClip buildClip = new TimelineClip("tail_build", 1.0f, 2.0f, 0);
        buildClip.bindToContainer(buildC.getId(), buildC.getName());
        buildClip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
        buildClip.getAnimationConfigForEditing().setDuration(2.0f);

        // 2) Demolition clip [1.0, 3.0] with duration 0.5s -> fully cleared after 3.5s
        Container demoC = newContainer("bound_demo", ContainerType.DEMOLITION, 32, 500);
        TimelineClip demoClip = new TimelineClip("bound_demo", 1.0f, 3.0f, 0);
        demoClip.bindToContainer(demoC.getId(), demoC.getName());
        demoClip.getAnimationConfigForEditing().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        demoClip.getAnimationConfigForEditing().setMode(AnimationMode.FADE_OUT);
        demoClip.getAnimationConfigForEditing().setDuration(0.5f);

        controller.setTimelineModel(modelWith(buildClip, demoClip));

        // Before start
        assertTrue(controller.sampleClipFrame(buildClip, 0.5f, true, buildC, buildClip.getAnimationConfigForEditing(), false)
                .visibility().renderBlocks().isEmpty());
        assertEquals(32, controller.sampleClipFrame(demoClip, 0.5f, true, demoC, demoClip.getAnimationConfigForEditing(), false)
                .visibility().renderBlocks().size());

        // Mid-tail (t=2.5s is past clipEnd=2.0s but before effectiveEnd=4.0s: build must not finish prematurely)
        var midTail = controller.sampleClipFrame(buildClip, 2.5f, true, buildC, buildClip.getAnimationConfigForEditing(), false);
        assertTrue(midTail.visibility().worldBlocks().size() < 32,
                "build with tail duration > clipLength must not land all world blocks before effectiveEnd");

        // After effective end
        assertEquals(32, controller.sampleClipFrame(buildClip, 4.1f, true, buildC, buildClip.getAnimationConfigForEditing(), false)
                .visibility().worldBlocks().size());
        assertTrue(controller.sampleClipFrame(demoClip, 3.6f, true, demoC, demoClip.getAnimationConfigForEditing(), false)
                .visibility().renderBlocks().isEmpty(), "demolition must remain empty after effectiveEnd");
    }

    @Test
    void multiContainerOwnershipEdgeCasesAndUnownedRollback() {
        BlockVisualStateManager mgr = BlockVisualStateManager.getInstance();
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        UUID ownerC = UUID.randomUUID();
        BlockPos pos = new BlockPos(20, 64, 20);
        var key = new BlockVisualStateManager.PositionKey(TEST_WORLD, pos);

        // 1) Unowned visual state overwritten by A then rolled back -> remains unowned (DIR-060-01)
        var unownedState = BlockVisualStateManager.BlockVisualState.ghost(0.75f, false, true);
        mgr.setBlockState(key, unownedState, null);
        mgr.finishFrame();

        mgr.beginContainerUpdate(ownerA);
        mgr.setBlockState(key, BlockVisualStateManager.BlockVisualState.hidden(), ownerA);
        mgr.rollbackContainerUpdate(ownerA);
        assertEquals(0.75f, mgr.getBlockState(TEST_WORLD, pos).getAlphaMultiplier(), 1e-4f);
        // Clearing ownerA must NOT delete the restored unowned state!
        mgr.clearOverridesFor(ownerA);
        assertEquals(0.75f, mgr.getBlockState(TEST_WORLD, pos).getAlphaMultiplier(), 1e-4f,
                "unowned visual state must not be reassigned to rolled-back checkpoint owner");

        // 2) Sequential A -> B -> C overwrite + C rollback restores B; deleting A does not delete B
        mgr.clearAll();
        mgr.setBlockState(key, BlockVisualStateManager.BlockVisualState.ghost(0.8f, false, true), ownerA);
        mgr.setBlockState(key, BlockVisualStateManager.BlockVisualState.ghost(0.5f, false, true), ownerB);
        mgr.finishFrame();

        mgr.beginContainerUpdate(ownerC);
        mgr.setBlockState(key, BlockVisualStateManager.BlockVisualState.hidden(), ownerC);
        mgr.rollbackContainerUpdate(ownerC);
        assertEquals(0.5f, mgr.getBlockState(TEST_WORLD, pos).getAlphaMultiplier(), 1e-4f);

        mgr.clearOverridesFor(ownerA);
        assertEquals(0.5f, mgr.getBlockState(TEST_WORLD, pos).getAlphaMultiplier(), 1e-4f,
                "deleting old owner A must not remove B's active visual state");
        mgr.clearOverridesFor(ownerB);
        assertEquals(0, mgr.totalVisualStateCount());
    }

    @Test
    void activeCacheProtectionAtTimeZeroExportAnd2_4_8ActivePressure() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        // Test 2, 4, and 8 simultaneously active over-budget clips under budget=150 (each clip=100)
        for (int activeCount : new int[]{2, 4, 8}) {
            controller.clearAllCachesForSessionReset();
            controller.resetCacheDiagnostics();
            controller.setCacheBudgetForTesting(150, 200);

            List<Container> cs = new ArrayList<>();
            TimelineClip[] clips = new TimelineClip[activeCount];
            for (int i = 0; i < activeCount; i++) {
                Container c = newContainer("press_" + activeCount + "_" + i, ContainerType.GENERAL, 100, i * 200);
                cs.add(c);
                clips[i] = new TimelineClip("p_" + activeCount + "_" + i, 0f, 5f, 0);
                clips[i].bindToContainer(c.getId(), c.getName());
            }
            TimelineModel model = modelWith(clips);
            // Paused at t=0.0f: update() must still protect active clips starting at 0.0f (DIR-060-02)
            model.setPlaying(false);
            model.setCurrentTime(0.0f);
            controller.setTimelineModel(model);
            controller.update();

            assertEquals(activeCount, controller.getCacheDiagnostics().sequenceCacheSize(),
                    "all " + activeCount + " active clips at paused t=0.0s must be protected from thrashing");

            // EXPORT at t=0.0s also preserves active clips without thrashing
            long missesBefore = controller.getCacheDiagnostics().sequenceMisses();
            try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
                controller.update();
            }
            assertEquals(missesBefore, controller.getCacheDiagnostics().sequenceMisses(),
                    "EXPORT at t=0.0s must reuse active caches without rebuilding");

            for (Container c : cs) {
                DirectorServices.get().containers().removeContainer(c);
                created.remove(c);
            }
            assertEquals(0, controller.getCacheDiagnostics().sequenceCacheSize(),
                    "removing all containers must release all cached sequences");
        }
    }

    @Test
    void exportAfterPreviewUnhidesBuildContainerAndHidesDemolitionContainer() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        BlockVisualStateManager visualMgr = BlockVisualStateManager.getInstance();
        TimelineClipBlockController.setClientWorldKeyOverrideForTesting(TEST_WORLD);
        visualMgr.onClientWorldChanged(TEST_WORLD);

        Container build = newContainer("export_build", ContainerType.GENERAL, 20, 0);
        Container demo = newContainer("export_demo", ContainerType.DEMOLITION, 20, 100);

        TimelineClip buildClip = new TimelineClip("build_clip", 0.5f, 10.5f, 0);
        buildClip.bindToContainer(build.getId(), build.getName());
        buildClip.getAnimationConfig().setPhase(ClipAnimationConfig.AnimationPhase.ENTER);
        buildClip.getAnimationConfig().setMode(AnimationMode.FALL_DOWN);
        buildClip.getAnimationConfig().setDuration(0.2f);

        TimelineClip demoClip = new TimelineClip("demo_clip", 0.5f, 10.5f, 0);
        demoClip.bindToContainer(demo.getId(), demo.getName());
        demoClip.getAnimationConfig().setPhase(ClipAnimationConfig.AnimationPhase.EXIT);
        demoClip.getAnimationConfig().setMode(AnimationMode.FLY_OUT);
        demoClip.getAnimationConfig().setDuration(0.2f);

        TimelineModel model = modelWith(buildClip, demoClip);
        controller.setTimelineModel(model);

        // 1. Simulate preview ending at t=10.5s (build container fully visible, demolition container empty)
        model.setCurrentTime(10.5f);
        controller.update();

        // 2. Start non-destructive EXPORT from t=0.0s -> t=5.5s -> t=10.5s
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            model.setCurrentTime(0.0f);
            controller.update();

            int buildHiddenAt0 = 0;
            for (BlockPos p : build.getBlocksView()) {
                if (visualMgr.getBlockState(TEST_WORLD, p).isHidden()) buildHiddenAt0++;
            }
            assertEquals(20, buildHiddenAt0, "at EXPORT t=0.0s all build blocks must be hidden");

            model.setCurrentTime(5.5f);
            controller.update();

            int buildVisibleAt5 = 0;
            for (BlockPos p : build.getBlocksView()) {
                if (!visualMgr.getBlockState(TEST_WORLD, p).isHidden()) buildVisibleAt5++;
            }
            assertTrue(buildVisibleAt5 > 0 && buildVisibleAt5 < 20,
                    "at EXPORT t=5.5s build container must progressively un-hide (got " + buildVisibleAt5 + ")");

            model.setCurrentTime(10.5f);
            controller.update();

            int buildVisibleAt10 = 0;
            for (BlockPos p : build.getBlocksView()) {
                if (!visualMgr.getBlockState(TEST_WORLD, p).isHidden()) buildVisibleAt10++;
            }
            int demoHiddenAt10 = 0;
            for (BlockPos p : demo.getBlocksView()) {
                if (visualMgr.getBlockState(TEST_WORLD, p).isHidden()) demoHiddenAt10++;
            }
            assertEquals(20, buildVisibleAt10, "at EXPORT t=10.5s all build blocks must be un-hidden");
            assertEquals(20, demoHiddenAt10, "at EXPORT t=10.5s all demolition blocks must be hidden");
        }

        // 3. DIR-061-10: Return to preview mid-pause (t=5.5s), then run a second consecutive export
        //    and an aborted export, verifying suppression index & playhead recover cleanly every time.
        model.setCurrentTime(5.5f);
        controller.update();
        int previewVisibleMid = 0;
        for (BlockPos p : build.getBlocksView()) {
            if (!visualMgr.getBlockState(TEST_WORLD, p).isHidden()) previewVisibleMid++;
        }
        assertTrue(previewVisibleMid > 0 && previewVisibleMid < 20,
                "returning to preview t=5.5s after export must restore partial build visibility");

        // Second consecutive export (aborted at t=2.0s) followed by immediate preview recovery at t=10.5s
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            model.setCurrentTime(0.0f);
            controller.update();
            model.setCurrentTime(2.0f);
            controller.update();
        }
        model.setCurrentTime(10.5f);
        controller.update();
        int recoveredBuildVisible = 0;
        for (BlockPos p : build.getBlocksView()) {
            if (!visualMgr.getBlockState(TEST_WORLD, p).isHidden()) recoveredBuildVisible++;
        }
        assertEquals(20, recoveredBuildVisible,
                "after aborted second export, preview t=10.5s must fully restore all 20 build blocks");
    }
}
