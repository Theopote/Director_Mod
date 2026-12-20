package com.director.timeline.playback.block;

import com.director.core.DirectorServices;
import com.director.core.animation.WholeContainerRenderSections;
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
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.6.5.3-B.2-I: Long-running stability, COW multi-container transaction correctness,
 * owner-indexed animationBase scaling, bounded section generation history, multi-active
 * over-budget anti-thrashing, and 10k-tick / 100-cycle lifecycle assertions.
 */
class LongRunningResourceLifecycleTest {

    private static final RegistryKey<World> TEST_WORLD =
            RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director", "b2i_lifecycle_world"));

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
        WholeContainerRenderSections.getInstance().reset(null);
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
        WholeContainerRenderSections.getInstance().reset(null);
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

    @Test
    void cowTransactionSharedCoordinatesOwnerTransferAndRollback() {
        BlockVisualStateManager mgr = BlockVisualStateManager.getInstance();
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        BlockPos sharedPos = new BlockPos(10, 64, 10);
        BlockPos freshPos = new BlockPos(11, 64, 10);
        var keyShared = new BlockVisualStateManager.PositionKey(TEST_WORLD, sharedPos);
        var keyFresh = new BlockVisualStateManager.PositionKey(TEST_WORLD, freshPos);

        // 1. Write to absent position then rollback -> removed cleanly
        mgr.beginContainerUpdate(ownerA);
        mgr.setBlockState(keyFresh, BlockVisualStateManager.BlockVisualState.hidden(), ownerA);
        assertTrue(mgr.getBlockState(TEST_WORLD, freshPos).isHidden());
        mgr.rollbackContainerUpdate(ownerA);
        assertTrue(mgr.getBlockState(TEST_WORLD, freshPos).isNormal());
        assertEquals(0, mgr.totalVisualStateCount());

        // 2. Establish A's committed state on sharedPos
        var stateA = BlockVisualStateManager.BlockVisualState.ghost(0.6f, false, true);
        mgr.beginContainerUpdate(ownerA);
        mgr.setBlockState(keyShared, stateA, ownerA);
        mgr.commitContainerUpdate(ownerA);
        mgr.finishFrame();

        // 3. B overwrites sharedPos, mutates twice, adds animationBase, then FAILS and rolls back ->
        //    A's exact state AND ownership must be restored!
        mgr.beginContainerUpdate(ownerB);
        mgr.setBlockState(keyShared, BlockVisualStateManager.BlockVisualState.hidden(), ownerB);
        mgr.setAnimatedBlockState(sharedPos, BlockVisualStateManager.BlockVisualState.ghost(0.2f, false, true), ownerB, TEST_WORLD);
        mgr.rollbackContainerUpdate(ownerB);
        assertEquals(0.6f, mgr.getBlockState(TEST_WORLD, sharedPos).getAlphaMultiplier(), 1e-4f,
                "rolling back B must restore A's previous state on shared coordinate");
        assertEquals(0, mgr.openCheckpointCount());

        // 4. Repeated owner transfers leave no stale references when owners are cleared
        for (int i = 0; i < 50; i++) {
            UUID target = (i % 2 == 0) ? ownerA : ownerB;
            mgr.setBlockState(keyShared, BlockVisualStateManager.BlockVisualState.ghost(0.5f, false, true), target);
        }
        mgr.clearOverridesFor(ownerA);
        mgr.clearOverridesFor(ownerB);
        assertEquals(0, mgr.totalVisualStateCount());
        assertEquals(0, mgr.totalRenderEntryCount());

        // 5. Unclosed transaction on clearAll() is rolled back cleanly
        mgr.beginContainerUpdate(ownerA);
        mgr.setBlockState(keyFresh, BlockVisualStateManager.BlockVisualState.hidden(), ownerA);
        assertEquals(1, mgr.openCheckpointCount());
        mgr.clearAll();
        assertEquals(0, mgr.openCheckpointCount());
        assertEquals(0, mgr.totalVisualStateCount());
    }

    @Test
    void ownerIndexedAnimationBaseCheckpointsScaleAcross10ConcurrentContainers() {
        BlockVisualStateManager mgr = BlockVisualStateManager.getInstance();
        int containerCount = 10;
        int blocksPerContainer = 200;
        List<UUID> owners = new ArrayList<>();
        for (int c = 0; c < containerCount; c++) {
            UUID owner = UUID.randomUUID();
            owners.add(owner);
            for (int b = 0; b < blocksPerContainer; b++) {
                BlockPos pos = new BlockPos(c * 500 + b, 70, 0);
                mgr.setAnimatedBlockState(pos, BlockVisualStateManager.BlockVisualState.normal().withSuppressWorldRendering(true),
                        owner, TEST_WORLD);
            }
        }
        mgr.finishFrame();

        // Create checkpoints for all 10 containers when 2,000 animationBases exist globally
        long t0 = System.nanoTime();
        for (UUID owner : owners) {
            mgr.beginContainerUpdate(owner);
        }
        double elapsedMs = (System.nanoTime() - t0) / 1e6;
        assertEquals(containerCount, mgr.openCheckpointCount());

        // Rollback container #0 only, commit others
        mgr.rollbackContainerUpdate(owners.getFirst());
        for (int i = 1; i < containerCount; i++) {
            mgr.commitContainerUpdate(owners.get(i));
        }
        assertEquals(0, mgr.openCheckpointCount());
        assertTrue(elapsedMs < 50.0, "owner-indexed checkpoint creation across 10 containers must stay fast, was " + elapsedMs + "ms");
    }

    @Test
    void sectionGenerationHistoryStaysBoundedAcross20kSectionsInSameWorld() {
        WholeContainerRenderSections sections = new WholeContainerRenderSections();
        Object sameWorld = new Object();

        // Simulate 20,000 distinct section requests + drains in the same world without reset()
        for (int i = 0; i < 20_000; i++) {
            sections.request(sameWorld, new BlockPos(i * 16 + 4, 64, 4));
            if ((i & 31) == 31) {
                sections.drainAndUpload(sameWorld, 64, Long.MAX_VALUE, s -> true, () -> {});
            }
        }
        sections.drainAndUpload(sameWorld, 1024, Long.MAX_VALUE, s -> true, () -> {});

        assertEquals(0, sections.pendingCount(sameWorld), "all drained sections must clear pending");
        assertTrue(sections.trackedGenerationCount() <= 8192,
                "tracked generation history must stay bounded <= 8192, was " + sections.trackedGenerationCount());
    }

    @Test
    void twoSimultaneouslyActiveOverBudgetClipsDoNotThrashWhileInactiveClipsEvict() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        controller.setCacheBudgetForTesting(250, 200);

        Container cA = newContainer("active_A", ContainerType.GENERAL, 150, 0);
        Container cB = newContainer("active_B", ContainerType.GENERAL, 150, 300);
        Container cH = newContainer("hist_H", ContainerType.GENERAL, 100, 600);

        TimelineClip clipA = new TimelineClip("clipA", 0f, 5f, 0);
        clipA.bindToContainer(cA.getId(), cA.getName());
        TimelineClip clipB = new TimelineClip("clipB", 0f, 5f, 0);
        clipB.bindToContainer(cB.getId(), cB.getName());
        TimelineClip clipH = new TimelineClip("clipH", 10f, 15f, 0);
        clipH.bindToContainer(cH.getId(), cH.getName());

        TimelineModel model = modelWith(clipA, clipB, clipH);
        controller.setTimelineModel(model);

        // Prime historical clip H at t=12s first
        model.setCurrentTime(12.0f);
        controller.sampleClipFrame(clipH, 12.0f, true, cH, clipH.getAnimationConfigForEditing(), false);

        // Now move playhead into [0..5s] where BOTH A (150) and B (150) are simultaneously active (300 > 250)
        model.setPlaying(true);
        model.setCurrentTime(1.5f);
        controller.sampleClipFrame(clipA, 1.5f, true, cA, clipA.getAnimationConfigForEditing(), false);
        controller.sampleClipFrame(clipB, 1.5f, true, cB, clipB.getAnimationConfigForEditing(), false);

        // Historical inactive clip H MUST have been evicted, while BOTH active clips A & B remain cached
        var afterWarm = controller.getCacheDiagnostics();
        assertTrue(afterWarm.sequenceEvictions() >= 1, "inactive clip H must be evicted under budget");
        assertEquals(2, afterWarm.sequenceCacheSize(), "both simultaneously active clips A and B must be retained");

        // Play 20 advancing frames: ZERO sequence misses / ZERO thrashing between active A and B!
        long missesBefore = afterWarm.sequenceMisses();
        long evictionsBefore = afterWarm.sequenceEvictions();
        for (int f = 0; f < 20; f++) {
            float t = 1.6f + f * 0.1f;
            model.setCurrentTime(t);
            controller.sampleClipFrame(clipA, t, true, cA, clipA.getAnimationConfigForEditing(), false);
            controller.sampleClipFrame(clipB, t, true, cB, clipB.getAnimationConfigForEditing(), false);
        }
        var afterLoop = controller.getCacheDiagnostics();
        assertEquals(missesBefore, afterLoop.sequenceMisses(),
                "two simultaneously active over-budget clips must NOT thrash each other");
        assertEquals(evictionsBefore, afterLoop.sequenceEvictions());

        // Once playhead moves to t=12s, A and B become inactive and can be reclaimed when H is sampled
        model.setCurrentTime(12.0f);
        controller.sampleClipFrame(clipH, 12.0f, true, cH, clipH.getAnimationConfigForEditing(), false);
        assertTrue(controller.getCacheDiagnostics().sequenceEvictions() > evictionsBefore,
                "formerly active clips must be reclaimed once inactive");
    }

    @Test
    void longRunningStability10kTicks100Projects100Sessions100Containers() {
        TimelineClipBlockController controller = TimelineClipBlockController.getInstance();
        BlockVisualStateManager visualMgr = BlockVisualStateManager.getInstance();

        // 1) 100 container create -> sample -> delete cycles
        for (int i = 0; i < 100; i++) {
            Container c = newContainer("cycle_c_" + i, ContainerType.GENERAL, 32, i * 100);
            TimelineClip clip = new TimelineClip("clip_" + i, 0f, 4f, 0);
            clip.bindToContainer(c.getId(), c.getName());
            controller.setTimelineModel(modelWith(clip));
            controller.sampleClipFrame(clip, 2.0f, true, c, clip.getAnimationConfigForEditing(), false);
            DirectorServices.get().containers().removeContainer(c);
            created.remove(c);
        }
        var afterContainers = controller.getCacheDiagnostics();
        assertEquals(0, afterContainers.containerCacheSize());
        assertEquals(0, afterContainers.sequenceCacheSize());
        assertEquals(0, afterContainers.visibleCacheSize());
        assertEquals(0, afterContainers.watermarkCount());
        assertEquals(0, visualMgr.totalVisualStateCount());
        assertEquals(0, visualMgr.totalRenderEntryCount());
        assertEquals(0, visualMgr.openCheckpointCount());

        // 2) 100 project switches + playhead persistence round-trip check
        Container persistent = newContainer("persist_c", ContainerType.GENERAL, 64, 50_000);
        for (int p = 0; p < 100; p++) {
            TimelineClip clip = new TimelineClip("proj_clip_" + p, 0f, 10f, 0);
            clip.bindToContainer(persistent.getId(), persistent.getName());
            TimelineModel m = modelWith(clip);
            m.setCurrentTime(3.25f);
            controller.setTimelineModel(m);
            controller.sampleClipFrame(clip, 3.25f, true, persistent, clip.getAnimationConfigForEditing(), false);
            assertEquals(1, controller.getCacheDiagnostics().sequenceCacheSize(),
                    "project switch must prune previous project's sequence cache");
            if (p == 99) {
                var dto = TimelineModelPersistence.toDTO(m, m.getViewportState());
                TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
                restored.setSuppressPersistenceWrites(true);
                TimelineModelPersistence.fromDTO(dto, restored, restored.getViewportState());
                assertEquals(3.25f, restored.getCurrentTime(), 1e-4f);
                assertFalse(restored.isPlaying(), "reopened project must stay paused");
            }
        }

        // 3) 100 logical Director session open/close resets
        for (int s = 0; s < 100; s++) {
            TimelineClip clip = new TimelineClip("sess_" + s, 0f, 5f, 0);
            clip.bindToContainer(persistent.getId(), persistent.getName());
            controller.setTimelineModel(modelWith(clip));
            controller.sampleClipFrame(clip, 1.5f, true, persistent, clip.getAnimationConfigForEditing(), false);
            controller.clearAllCachesForSessionReset();
            visualMgr.clearAll();
        }
        assertEquals(0, controller.getCacheDiagnostics().sequenceCacheSize());
        assertEquals(0, visualMgr.openCheckpointCount());

        // 4) 10,000 continuous playback updates + repeated EXPORT normal/error cycles
        TimelineClip longClip = new TimelineClip("long_10k", 0f, 5f, 0);
        longClip.bindToContainer(persistent.getId(), persistent.getName());
        longClip.getAnimationConfigForEditing().setMode(AnimationMode.FALL_DOWN);
        longClip.getAnimationConfigForEditing().getSequenceParameters().setFlowType(FlowType.RANDOM);
        TimelineModel longModel = modelWith(longClip);
        longModel.setPlaying(true);
        controller.setTimelineModel(longModel);

        for (int tick = 0; tick < 10_000; tick++) {
            float t = (tick % 150) * (5.5f / 150f);
            longModel.setCurrentTime(t);
            controller.sampleClipFrame(longClip, t, true, persistent, longClip.getAnimationConfigForEditing(), false);
            if (tick % 2000 == 1999) {
                try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
                    controller.sampleClipFrame(longClip, t, true, persistent, longClip.getAnimationConfigForEditing(), false);
                }
            }
        }
        var finalDiag = controller.getCacheDiagnostics();
        assertEquals(1, finalDiag.containerCacheSize());
        assertEquals(1, finalDiag.sequenceCacheSize());
        assertEquals(1, finalDiag.visibleCacheSize());
        assertEquals(0, visualMgr.openCheckpointCount());
    }
}
