package com.director.season;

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
        SeasonBackend.clearOverride();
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
}
