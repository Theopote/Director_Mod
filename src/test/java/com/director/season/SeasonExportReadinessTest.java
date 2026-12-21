package com.director.season;

import com.director.compat.SodiumRenderCompatState;
import com.director.core.animation.IrisTerrainCompat;
import com.director.timeline.playback.TimelineSamplingContext;
import com.director.timeline.playback.season.SeasonSample;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-043 / R4.5.1–R4.5.6 production-path tests for export readiness, actor sync strictness,
 * multi-budget ice convergence, and VIRTUAL zero world writes.
 */
class SeasonExportReadinessTest {

    private static final class SimulatedWaterWorld implements WaterFreezeManager.VirtualWorldAccess {
        final Object id = new Object();
        final Map<Long, Integer> waterYByColumn = new HashMap<>();
        final Set<BlockPos> solids = new HashSet<>();
        final Set<Long> unloadedChunks = new HashSet<>();
        int rebuildCalls;

        void setWater(int x, int y, int z) {
            solids.remove(new BlockPos(x, y, z));
            waterYByColumn.put(colKey(x, z), y);
        }

        void setSolid(int x, int y, int z) {
            waterYByColumn.remove(colKey(x, z));
            solids.add(new BlockPos(x, y, z));
        }

        @Override
        public Object worldIdentity() {
            return id;
        }

        @Override
        public boolean isChunkLoaded(int chunkX, int chunkZ) {
            return !unloadedChunks.contains(colKey(chunkX, chunkZ));
        }

        @Override
        public int loadedChunkStamp(BlockPos center, int radiusChunks) {
            int h = 1;
            int cx = center.getX() >> 4, cz = center.getZ() >> 4;
            for (int x = cx - radiusChunks; x <= cx + radiusChunks; x++) {
                for (int z = cz - radiusChunks; z <= cz + radiusChunks; z++) {
                    h = 31 * h + (isChunkLoaded(x, z) ? 1 : 0);
                }
            }
            return h;
        }

        @Override
        public BlockPos findExposedWaterSurface(int x, int z) {
            Integer y = waterYByColumn.get(colKey(x, z));
            if (y == null) return null;
            BlockPos pos = new BlockPos(x, y, z);
            return solids.contains(pos) ? null : pos;
        }

        @Override
        public boolean isStillWater(BlockPos pos) {
            Integer y = waterYByColumn.get(colKey(pos.getX(), pos.getZ()));
            return y != null && y == pos.getY() && !solids.contains(pos);
        }

        @Override
        public net.minecraft.block.BlockState blockStateOrNull(BlockPos pos) {
            return null;
        }

        @Override
        public boolean isShoreBlock(BlockPos pos) {
            return solids.contains(pos);
        }

        @Override
        public void scheduleSectionRebuild(int sectionX, int sectionY, int sectionZ) {
            rebuildCalls++;
            ChunkSectionPos.asLong(sectionX, sectionY, sectionZ);
        }

        private static long colKey(int x, int z) {
            return ((long) x << 32) | (z & 0xffffffffL);
        }
    }

    private static SeasonSample winter(float freeze) {
        SeasonSample s = SeasonSample.disabledCopy();
        s.enabled = true;
        s.freezeStrength = freeze;
        return s;
    }

    private static SeasonSample summer() {
        SeasonSample s = SeasonSample.disabledCopy();
        s.enabled = true;
        s.freezeStrength = 0f;
        return s;
    }

    @BeforeAll
    static void init() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonWorldEffects.setActorRefreshHookForTest(null);
        SeasonBackend.releaseExportHold();
        SeasonBackend.clearOverride();
        SodiumRenderCompatState.resetForTest();
        WaterFreezeManager.get().clearAll();
        SeasonSnowManager.get().shutdown();
        SeasonWorldEffects.clear();
        SeasonPerfStats.get().reset();
    }

    @Test
    void dir043_01_singleBudgetTickDoesNotEqualFullConvergence() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        // Large enough that VIRTUAL_SCAN_BUDGET=1024 cannot finish scanning in one tick.
        for (int x = 0; x < 64; x++) {
            for (int z = 0; z < 64; z++) {
                world.setWater(x, 62, z);
            }
        }
        world.setSolid(-1, 62, 0); // shoreline seed outside the lake

        ice.applySeasonSample(winter(0.95f));
        Vec3d cam = new Vec3d(32, 64, 32);
        ice.tickVirtualWithAccess(world, cam, 1024, 8192);

        assertTrue(ice.hasPendingWork(), "one budgeted tick must leave pending scan/eval work");
        int afterOne = ice.virtualIceCount();
        assertTrue(afterOne > 0, "partial ice may form within the first budget");

        for (int i = 0; i < 200 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        }
        assertFalse(ice.hasPendingWork(), "bounded budgets must eventually converge without canceling budgets");
        assertTrue(ice.virtualIceCount() >= afterOne, "final ice must cover at least the first partial result");
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get(), "VIRTUAL mode must not write ice blocks");
    }

    @Test
    void dir043_01_summerToWinterAndWinterToSummerConvergeToSameEmptyOrFrozenShape() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 8; z++) {
                world.setWater(x, 62, z);
            }
        }
        world.setSolid(-1, 62, 0);

        Vec3d cam = new Vec3d(4, 64, 4);
        ice.applySeasonSample(winter(0.9f));
        for (int i = 0; i < 80 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        }
        Set<BlockPos> winterIce = new HashSet<>(ice.virtualIcePositionsView());
        assertFalse(winterIce.isEmpty());

        ice.applySeasonSample(summer());
        ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        assertEquals(0, ice.virtualIceCount(), "winter→summer must clear virtual ice");

        ice.applySeasonSample(winter(0.9f));
        for (int i = 0; i < 80 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        }
        assertEquals(winterIce, new HashSet<>(ice.virtualIcePositionsView()),
                "identical winter sample must converge to the same ice set");
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
    }

    @Test
    void dir043_01_repeatSampleAtSameTimeIsIdempotent() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        world.setWater(2, 62, 2);
        world.setSolid(1, 62, 2);
        Vec3d cam = new Vec3d(2, 64, 2);

        ice.applySeasonSample(winter(0.92f));
        for (int i = 0; i < 40 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        }
        long version = ice.iceDataVersion();
        int count = ice.virtualIceCount();

        int flipsBefore = SeasonPerfStats.get().iceStateChanges.get();
        ice.applySeasonSample(winter(0.92f)); // identical → no restart
        ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        assertEquals(version, ice.iceDataVersion());
        assertEquals(count, ice.virtualIceCount());
        assertEquals(flipsBefore, SeasonPerfStats.get().iceStateChanges.get(),
                "identical re-sample must not flip ice membership");
    }

    @Test
    void dir043_01_actorSyncTracksIceVersionAcrossBudgetedTicks() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        ice.applySeasonSample(winter(0.9f));
        // Simulate ice membership change without MinecraftClient.
        ice.putVirtualIceForTest(new BlockPos(1, 62, 1));
        long version = ice.iceDataVersion();
        assertNotEquals(version, SeasonWorldEffects.actorsSyncedIceVersionForTest());

        AtomicInteger refreshes = new AtomicInteger();
        SeasonWorldEffects.setActorRefreshHookForTest(strict -> refreshes.incrementAndGet());
        assertFalse(SeasonWorldEffects.syncActorsToIceVersion(false));
        assertEquals(1, refreshes.get());
        assertEquals(version, SeasonWorldEffects.actorsSyncedIceVersionForTest());

        // Second sync at same version is a no-op.
        assertFalse(SeasonWorldEffects.syncActorsToIceVersion(false));
        assertEquals(1, refreshes.get());
    }

    @Test
    void dir043_02_strictExportPropagatesActorRefreshFailure() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager.get().putVirtualIceForTest(new BlockPos(3, 62, 3));
        SeasonWorldEffects.markActorsSyncedIceVersionForTest(Long.MIN_VALUE);
        SeasonWorldEffects.setActorRefreshHookForTest(strict -> {
            assertTrue(strict);
            throw new IllegalStateException("actor runtime unavailable");
        });

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> SeasonWorldEffects.syncActorsToIceVersion(true));
        assertTrue(thrown.getMessage().contains("导出场景采样失败"));
        assertEquals(Long.MIN_VALUE, SeasonWorldEffects.actorsSyncedIceVersionForTest(),
                "failed strict sync must not mark actors as synced");
    }

    @Test
    void dir043_02_previewLogsAndAllowsRetryWithoutMarkingSynced() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager.get().putVirtualIceForTest(new BlockPos(5, 62, 5));
        SeasonWorldEffects.markActorsSyncedIceVersionForTest(Long.MIN_VALUE);
        AtomicInteger attempts = new AtomicInteger();
        SeasonWorldEffects.setActorRefreshHookForTest(strict -> {
            assertFalse(strict);
            attempts.incrementAndGet();
            throw new IllegalStateException("preview actor inactive");
        });

        assertTrue(SeasonWorldEffects.syncActorsToIceVersion(false),
                "preview failure keeps actors pending for retry");
        assertEquals(Long.MIN_VALUE, SeasonWorldEffects.actorsSyncedIceVersionForTest());

        // Recovery path
        SeasonWorldEffects.setActorRefreshHookForTest(strict -> attempts.incrementAndGet());
        assertFalse(SeasonWorldEffects.syncActorsToIceVersion(false));
        assertEquals(2, attempts.get());
        assertEquals(WaterFreezeManager.get().iceDataVersion(),
                SeasonWorldEffects.actorsSyncedIceVersionForTest());
    }

    @Test
    void dir043_02_exportContextRequiresStrictActorSample() {
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            assertTrue(SeasonWorldEffects.requiresStrictActorSample());
        }
        try (var ignored = TimelineSamplingContext.open(TimelineSamplingContext.PREVIEW)) {
            // Without VideoExportManager exporting, preview is non-strict.
            assertFalse(SeasonWorldEffects.requiresStrictActorSample());
        }
    }

    @Test
    void dir043_03_containerInvalidateKeepsPendingUntilRescan() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        BlockPos water = new BlockPos(10, 62, 10);
        world.setWater(10, 62, 10);
        world.setSolid(9, 62, 10);
        Vec3d cam = new Vec3d(10, 64, 10);

        ice.applySeasonSample(winter(0.92f));
        for (int i = 0; i < 40 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        }
        assertTrue(ice.isVirtualIceAt(water));

        world.setSolid(10, 62, 10); // container replaces water
        ice.invalidateColumn(water);
        assertTrue(ice.hasPendingWork(), "invalidate must reopen scan work for the barrier");
        ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        assertFalse(ice.isVirtualIceAt(water));
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
    }

    @Test
    void dir043_cameraMoveRecentersScanWindow() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        world.setWater(0, 62, 0);
        world.setSolid(-1, 62, 0);
        world.setWater(200, 62, 0);
        world.setSolid(199, 62, 0);

        ice.applySeasonSample(winter(0.92f));
        for (int i = 0; i < 40 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, new Vec3d(0, 64, 0), 1024, 8192);
        }
        assertTrue(ice.isVirtualIceAt(new BlockPos(0, 62, 0)));

        // Far camera move retires old window ice and begins scanning the new center.
        ice.tickVirtualWithAccess(world, new Vec3d(200, 64, 0), 1024, 8192);
        assertFalse(ice.isVirtualIceAt(new BlockPos(0, 62, 0)),
                "leaving the scan window must retire old ice while chunk stays loaded");
        assertTrue(ice.hasPendingWork() || ice.isVirtualIceAt(new BlockPos(200, 62, 0)));
    }

    @Test
    void seasonRenderCompatSummaryIsStable() {
        String line = SeasonRenderCompat.summaryLine();
        assertTrue(line.contains("sodium="));
        assertTrue(line.contains("iris="));
        assertTrue(line.contains("waterSuppress="));
        assertTrue(line.contains("sodiumAdapter=none"));
        SeasonRenderCompat.resetLoggedForTest();
        SeasonRenderCompat.logOnce();
        SeasonRenderCompat.logOnce(); // second call must be a no-op
    }

    @Test
    void virtualModeRecordsZeroSeasonWorldWritesAcrossSeekCycle() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        List<BlockPos> waters = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            waters.add(new BlockPos(i, 62, 0));
            world.setWater(i, 62, 0);
        }
        world.setSolid(-1, 62, 0);
        Vec3d cam = new Vec3d(8, 64, 0);

        ice.applySeasonSample(winter(0.95f));
        for (int i = 0; i < 60 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        }
        ice.applySeasonSample(summer());
        ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        ice.applySeasonSample(winter(0.95f));
        for (int i = 0; i < 60 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 1024, 8192);
        }

        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
        assertEquals(0, SeasonPerfStats.get().worldWrites.get());
        assertFalse(waters.isEmpty());
    }

    @Test
    void dir065_02_seasonRenderCompatReusesIrisDiagnosticsWithoutReflection() {
        var notPresent = new IrisTerrainCompat.Diagnostics(
                false, "absent", false, false, false, false,
                IrisTerrainCompat.PipelineMappingStatus.NOT_ATTEMPTED,
                IrisTerrainCompat.CompatState.NOT_PRESENT, 0, 0, 0, 0);
        String lineNotPresent = SeasonRenderCompat.formatSummaryLine(notPresent);
        assertTrue(lineNotPresent.contains("iris=false(absent)"));
        assertTrue(lineNotPresent.contains("irisTerrainBridge=n/a"));
        assertTrue(lineNotPresent.contains("irisState=NOT_PRESENT"));
        assertTrue(lineNotPresent.contains("irisPipelineMapping=NOT_ATTEMPTED"));

        var active = new IrisTerrainCompat.Diagnostics(
                true, "1.9.7", true, false, true, true,
                IrisTerrainCompat.PipelineMappingStatus.ALL_MAPPED,
                IrisTerrainCompat.CompatState.SHADER_ACTIVE, 2, 0, 0, 0);
        String lineActive = SeasonRenderCompat.formatSummaryLine(active);
        assertTrue(lineActive.contains("iris=true(1.9.7)"));
        assertTrue(lineActive.contains("irisTerrainBridge=active"));
        assertTrue(lineActive.contains("irisState=SHADER_ACTIVE"));
        assertTrue(lineActive.contains("irisRecoveryPending=false"));
        assertTrue(lineActive.contains("irisPipelineMapping=ALL_MAPPED"));

        var recovering = new IrisTerrainCompat.Diagnostics(
                true, "1.9.7", false, true, false, false,
                IrisTerrainCompat.PipelineMappingStatus.PARTIAL_MAPPED,
                IrisTerrainCompat.CompatState.TRANSIENT_QUERY_FAILURE, 1, 1, 1, 0);
        String lineRecovering = SeasonRenderCompat.formatSummaryLine(recovering);
        assertTrue(lineRecovering.contains("irisTerrainBridge=recovering"));
        assertTrue(lineRecovering.contains("irisState=TRANSIENT_QUERY_FAILURE"));
        assertTrue(lineRecovering.contains("irisRecoveryPending=true"));
        assertTrue(lineRecovering.contains("irisPipelineMapping=PARTIAL_MAPPED"));

        var incompatible = new IrisTerrainCompat.Diagnostics(
                true, "1.9.7", false, false, false, false,
                IrisTerrainCompat.PipelineMappingStatus.ALL_FAILED,
                IrisTerrainCompat.CompatState.INCOMPATIBLE, 0, 2, 4, 3);
        String lineIncompat = SeasonRenderCompat.formatSummaryLine(incompatible);
        assertTrue(lineIncompat.contains("irisTerrainBridge=incompatible"));
        assertTrue(lineIncompat.contains("irisState=INCOMPATIBLE"));
        assertTrue(lineIncompat.contains("irisPipelineMapping=ALL_FAILED"));

        var unobserved = new IrisTerrainCompat.Diagnostics(
                true, "1.9.7", false, false, false, false,
                IrisTerrainCompat.PipelineMappingStatus.NOT_ATTEMPTED,
                IrisTerrainCompat.CompatState.UNOBSERVED, 0, 0, 0, 0);
        String lineUnobserved = SeasonRenderCompat.formatSummaryLine(unobserved);
        assertTrue(lineUnobserved.contains("irisTerrainBridge=unobserved"));
        assertTrue(lineUnobserved.contains("irisState=UNOBSERVED"));
    }

    @Test
    void dir066_02_sodiumDiagnosticLoggingIsExactOnceAcrossConcurrentWorkersAndBothOrders() throws Exception {
        // Order A: fluid confirms BEFORE terrain hooks -> single combined summary log, 0 extra fluid log
        SodiumRenderCompatState.resetForTest();
        SodiumRenderCompatState.setSodiumEnvironmentForTest(true, "0.7.3+mc1.21.10");
        SodiumRenderCompatState.confirmFluidRendererExecuted();
        SodiumRenderCompatState.confirmBlockRendererExecuted();
        SodiumRenderCompatState.confirmOcclusionCacheExecuted();
        SodiumRenderCompatState.confirmLightDataAccessExecuted();
        SodiumRenderCompatState.confirmLevelSliceExecuted();
        assertEquals(1, SodiumRenderCompatState.summaryLogCountForTest());
        assertEquals(0, SodiumRenderCompatState.fluidLogCountForTest());

        // Order B: terrain hooks confirm BEFORE fluid -> 1 summary log + 1 late fluid confirmation log
        SodiumRenderCompatState.resetForTest();
        SodiumRenderCompatState.setSodiumEnvironmentForTest(true, "0.7.3+mc1.21.10");
        SodiumRenderCompatState.confirmBlockRendererExecuted();
        SodiumRenderCompatState.confirmOcclusionCacheExecuted();
        SodiumRenderCompatState.confirmLightDataAccessExecuted();
        SodiumRenderCompatState.confirmLevelSliceExecuted();
        assertEquals(1, SodiumRenderCompatState.summaryLogCountForTest());
        assertEquals(0, SodiumRenderCompatState.fluidLogCountForTest());
        SodiumRenderCompatState.confirmFluidRendererExecuted();
        SodiumRenderCompatState.confirmFluidRendererExecuted(); // idempotent repeat
        assertEquals(1, SodiumRenderCompatState.summaryLogCountForTest());
        assertEquals(1, SodiumRenderCompatState.fluidLogCountForTest());

        // Concurrent worker race: 8 threads firing all 5 hooks simultaneously across 40 rounds
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 40; round++) {
                SodiumRenderCompatState.resetForTest();
                SodiumRenderCompatState.setSodiumEnvironmentForTest(true, "0.7.3+mc1.21.10");
                var start = new java.util.concurrent.CountDownLatch(1);
                var done = new java.util.concurrent.CountDownLatch(8);
                Runnable[] tasks = {
                        SodiumRenderCompatState::confirmBlockRendererExecuted,
                        SodiumRenderCompatState::confirmOcclusionCacheExecuted,
                        SodiumRenderCompatState::confirmFluidRendererExecuted,
                        SodiumRenderCompatState::confirmLightDataAccessExecuted,
                        SodiumRenderCompatState::confirmLevelSliceExecuted,
                        SodiumRenderCompatState::confirmFluidRendererExecuted,
                        SodiumRenderCompatState::confirmBlockRendererExecuted,
                        SodiumRenderCompatState::confirmLevelSliceExecuted
                };
                for (Runnable r : tasks) {
                    pool.submit(() -> {
                        try {
                            start.await();
                            r.run();
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        } finally {
                            done.countDown();
                        }
                    });
                }
                start.countDown();
                assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(1, SodiumRenderCompatState.summaryLogCountForTest(),
                        "summary log must fire exactly once under concurrency (round " + round + ")");
                assertTrue(SodiumRenderCompatState.fluidLogCountForTest() <= 1,
                        "fluid confirmation log must never duplicate under concurrency (round " + round + ")");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void dir066_03_worldIdentityIsolationPreventsCrossWorldFluidSuppression() {
        var mgr = com.director.core.container.visibility.BlockVisualStateManager.getInstance();
        var levelKey = net.minecraft.registry.RegistryKey.of(
                net.minecraft.registry.RegistryKeys.WORLD,
                net.minecraft.util.Identifier.of("director", "test_dir066_03"));
        Object worldA = new Object();
        Object worldB = new Object();
        BlockPos sharedPos = new BlockPos(12, 64, 12);
        try {
            mgr.onClientWorldChanged(worldA, levelKey);
            mgr.setBlockState(new com.director.core.container.visibility.BlockVisualStateManager.PositionKey(levelKey, sharedPos),
                    com.director.core.container.visibility.BlockVisualStateManager.BlockVisualState
                            .normal().withSuppressWorldRendering(true));
            assertTrue(com.director.core.container.visibility.BlockVisualStateManager
                    .isWorldRenderingSuppressedThreadSafe(worldA, levelKey, sharedPos));
            assertFalse(com.director.core.container.visibility.BlockVisualStateManager
                    .isWorldRenderingSuppressedThreadSafe(worldB, levelKey, sharedPos),
                    "stale task from another World instance must not match active world suppression");
        } finally {
            mgr.clearAll();
            mgr.onClientWorldChanged(null, null);
        }
    }

    @Test
    void effectiveVisualBlockOverlayStateReconcilesSuppressedAndVirtualExportBlocks() {
        var mgr = com.director.core.container.visibility.BlockVisualStateManager.getInstance();
        var levelKey = net.minecraft.registry.RegistryKey.of(
                net.minecraft.registry.RegistryKeys.WORLD,
                net.minecraft.util.Identifier.of("director", "test_export_visual_snow"));
        Object world = new Object();
        BlockPos demolishedPos = new BlockPos(20, 70, 30);
        BlockPos virtualBuiltPos = new BlockPos(20, 95, 30);
        try {
            mgr.onClientWorldChanged(world, levelKey);
            // 1. Pre-export real block suppressed during non-destructive export -> visually AIR (no floating snow)
            mgr.setBlockState(
                    new com.director.core.container.visibility.BlockVisualStateManager.PositionKey(levelKey, demolishedPos),
                    com.director.core.container.visibility.BlockVisualStateManager.BlockVisualState
                            .normal().withSuppressWorldRendering(true));
            assertTrue(mgr.isEffectivelyAirForVisualOverlay(world, levelKey, demolishedPos),
                    "suppressed pre-export block with no RenderEntry must resolve as visually AIR");
            assertEquals(Integer.MIN_VALUE, mgr.maxRenderEntryYInColumn(levelKey, 20, 30));

            // 2. Virtual RenderEntry added above real terrain -> visible & updates column max Y
            var entry = new com.director.core.container.visibility.BlockVisualStateManager.RenderEntry(
                    virtualBuiltPos,
                    null,
                    com.director.core.container.visibility.BlockVisualStateManager.BlockVisualState.normal(),
                    null,
                    null,
                    null);
            mgr.addRenderEntry(entry, java.util.UUID.randomUUID(), levelKey);
            assertEquals(95, mgr.maxRenderEntryYInColumn(levelKey, 20, 30));

            // 3. beginTimelineFrame clears per-frame render entries and column max Y cleanly
            mgr.beginTimelineFrame();
            assertEquals(Integer.MIN_VALUE, mgr.maxRenderEntryYInColumn(levelKey, 20, 30));
        } finally {
            mgr.clearAll();
            mgr.onClientWorldChanged(null, null);
        }
    }

    @Test
    void dir065_03_sodiumFluidSuppressionTransitionsPendingAppliedConfirmedAndGap() {
        SodiumRenderCompatState.resetForTest();
        SodiumRenderCompatState.setSodiumEnvironmentForTest(false, "absent");
        assertEquals(SeasonRenderCompat.WaterSuppressStatus.VANILLA_MIXIN_ASSUMED,
                SeasonRenderCompat.waterSuppressStatus());

        // Supported Sodium loaded, target classes not loaded yet -> SODIUM_PENDING
        SodiumRenderCompatState.setSodiumEnvironmentForTest(true, "0.7.3+mc1.21.10");
        assertEquals(SeasonRenderCompat.WaterSuppressStatus.SODIUM_PENDING,
                SeasonRenderCompat.waterSuppressStatus());

        // Mixins applied -> SODIUM_MIXIN_APPLIED
        SodiumRenderCompatState.markBlockRendererApplied();
        SodiumRenderCompatState.markOcclusionCacheApplied();
        SodiumRenderCompatState.markFluidRendererApplied();
        SodiumRenderCompatState.markLightDataAccessApplied();
        SodiumRenderCompatState.markLevelSliceApplied();
        assertEquals(SeasonRenderCompat.WaterSuppressStatus.SODIUM_MIXIN_APPLIED,
                SeasonRenderCompat.waterSuppressStatus());

        // Terrain hooks confirm first, then late fluid chunk confirms -> SODIUM_MIXIN_CONFIRMED & HOOK_CONFIRMED
        SodiumRenderCompatState.confirmBlockRendererExecuted();
        SodiumRenderCompatState.confirmOcclusionCacheExecuted();
        SodiumRenderCompatState.confirmLightDataAccessExecuted();
        SodiumRenderCompatState.confirmLevelSliceExecuted();
        assertEquals(SeasonRenderCompat.WaterSuppressStatus.SODIUM_MIXIN_APPLIED,
                SeasonRenderCompat.waterSuppressStatus());
        SodiumRenderCompatState.confirmFluidRendererExecuted();
        assertEquals(SeasonRenderCompat.WaterSuppressStatus.SODIUM_MIXIN_CONFIRMED,
                SeasonRenderCompat.waterSuppressStatus());
        assertEquals(SodiumRenderCompatState.CompatStatus.HOOK_CONFIRMED,
                SodiumRenderCompatState.status());

        // Injection failure without fluid hook -> SODIUM_UNVERIFIED_GAP
        SodiumRenderCompatState.resetForTest();
        SodiumRenderCompatState.setSodiumEnvironmentForTest(true, "0.7.3+mc1.21.10");
        SodiumRenderCompatState.markHookInjectionFailed();
        assertEquals(SeasonRenderCompat.WaterSuppressStatus.SODIUM_UNVERIFIED_GAP,
                SeasonRenderCompat.waterSuppressStatus());

        // Unsupported Sodium version -> SODIUM_UNVERIFIED_GAP
        SodiumRenderCompatState.resetForTest();
        SodiumRenderCompatState.setSodiumEnvironmentForTest(true, "0.8.0+mc1.21.10");
        assertEquals(SeasonRenderCompat.WaterSuppressStatus.SODIUM_UNVERIFIED_GAP,
                SeasonRenderCompat.waterSuppressStatus());
    }

    @Test
    void dir065_05_seasonBackendExportHoldPinsSessionOwnerUntilRelease() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        assertFalse(SeasonBackend.isExportHold());
        SeasonBackend.holdForExport();
        assertTrue(SeasonBackend.isExportHold());
        assertTrue(SeasonWorldEffects.hasLegitimateSessionOwner(),
                "exportHold must keep season session owned until export restore finishes");
        assertTrue(SeasonBackend.isVirtual());

        SeasonBackend.releaseExportHold();
        assertFalse(SeasonBackend.isExportHold());
    }

    @Test
    void dir067_03_settleFramesDecrementAtMostOncePerRenderFrame() {
        SeasonWorldEffects.terrainChanged();
        assertEquals(2, SeasonWorldEffects.settleFramesForTest());

        // Frame 1: tick() + awaitTerrain() both run in the same render frame -> only 1 decrement
        SeasonWorldEffects.advanceRenderFrameForTest();
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        assertEquals(1, SeasonWorldEffects.settleFramesForTest(),
                "tick() and awaitTerrain() in the same render frame must not double-consume settleFrames");

        // Frame 2: unsettled pass does not decrement; settled pass consumes final frame once
        SeasonWorldEffects.advanceRenderFrameForTest();
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(false);
        assertEquals(1, SeasonWorldEffects.settleFramesForTest());
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        assertEquals(0, SeasonWorldEffects.settleFramesForTest());
    }

    @Test
    void dir068_04_midFrameTerrainChangedDoesNotConsumeInProgressRenderFrame() {
        // Start frame F with an existing settle window
        SeasonWorldEffects.terrainChanged();
        SeasonWorldEffects.advanceRenderFrameForTest();
        // tick() decrements 2 -> 1 on frame F
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        assertEquals(1, SeasonWorldEffects.settleFramesForTest());

        // Mid-frame F: a new terrainChanged() arrives BEFORE awaitTerrain() on the same frame F
        SeasonWorldEffects.terrainChanged();
        assertEquals(2, SeasonWorldEffects.settleFramesForTest());

        // awaitTerrain() on the SAME unfinished frame F must NOT consume the new settle window
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        assertEquals(2, SeasonWorldEffects.settleFramesForTest(),
                "mid-frame terrainChanged() must not consume the unfinished current render frame");

        // Next 2 distinct render frames cleanly consume 2 -> 1 -> 0
        SeasonWorldEffects.advanceRenderFrameForTest();
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        assertEquals(1, SeasonWorldEffects.settleFramesForTest());

        SeasonWorldEffects.advanceRenderFrameForTest();
        SeasonWorldEffects.decrementSettleFramesOncePerRenderFrame(true);
        assertEquals(0, SeasonWorldEffects.settleFramesForTest());
    }

    @Test
    void dir067_05_safeTimeoutDiagnosticsIsWorkerThreadSafe() throws Exception {
        SeasonWorldEffects.terrainChanged();
        SeasonWorldEffects.noteExternalBlockWrite(new BlockPos(4, 64, 4));
        var future = java.util.concurrent.CompletableFuture.supplyAsync(SeasonWorldEffects::safeTimeoutDiagnostics);
        String diag = future.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(diag.contains("dirtyCols="));
        assertTrue(diag.contains("settleFrames=2"));
        assertTrue(diag.contains("actorsSynced="));
    }
}
