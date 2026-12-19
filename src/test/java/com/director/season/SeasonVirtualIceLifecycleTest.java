package com.director.season;

import com.director.timeline.playback.season.SeasonSample;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkSectionPos;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-042-06: Production-path regression suite exercising the real
 * {@link WaterFreezeManager#tickVirtualWithAccess}, {@link WaterFreezeManager#invalidateColumn},
 * {@link WaterFreezeManager#applySeasonSample}, and {@link WaterFreezeManager#clearAll}
 * state machine via {@link WaterFreezeManager.VirtualWorldAccess}.
 */
class SeasonVirtualIceLifecycleTest {

    enum CellKind { AIR, WATER, SOLID }

    private static final class SimulatedWaterWorld implements WaterFreezeManager.VirtualWorldAccess {
        final Object id = new Object();
        final Map<Long, Integer> waterYByColumn = new HashMap<>();
        final Set<BlockPos> solids = new HashSet<>();
        final Set<Long> unloadedChunks = new HashSet<>();
        final Set<Long> rebuiltSections = new HashSet<>();
        int rebuildCalls;

        void setWater(int x, int y, int z) {
            solids.remove(new BlockPos(x, y, z));
            waterYByColumn.put(colKey(x, z), y);
        }

        void removeWater(int x, int z) {
            waterYByColumn.remove(colKey(x, z));
        }

        void setSolid(int x, int y, int z) {
            waterYByColumn.remove(colKey(x, z));
            solids.add(new BlockPos(x, y, z));
        }

        void unloadChunk(int cx, int cz) {
            unloadedChunks.add(colKey(cx, cz));
        }

        void loadChunk(int cx, int cz) {
            unloadedChunks.remove(colKey(cx, cz));
        }

        void clearRebuildLog() {
            rebuiltSections.clear();
            rebuildCalls = 0;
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
        public BlockState blockStateOrNull(BlockPos pos) {
            return null;
        }

        @Override
        public boolean isShoreBlock(BlockPos pos) {
            return solids.contains(pos);
        }

        @Override
        public void scheduleSectionRebuild(int sectionX, int sectionY, int sectionZ) {
            rebuiltSections.add(ChunkSectionPos.asLong(sectionX, sectionY, sectionZ));
            rebuildCalls++;
        }

        private static long colKey(int x, int z) {
            return ((long) x << 32) | (z & 0xffffffffL);
        }
    }

    private static SeasonSample winterSample(float freezeStrength) {
        SeasonSample s = SeasonSample.disabledCopy();
        s.enabled = true;
        s.freezeStrength = freezeStrength;
        return s;
    }

    private static void settleAll(WaterFreezeManager ice, SimulatedWaterWorld world, Vec3d cam) {
        for (int i = 0; i < 120 && ice.hasPendingWork(); i++) {
            ice.tickVirtualWithAccess(world, cam, 4096, 8192);
        }
        // One extra tick to flush any queued work
        ice.tickVirtualWithAccess(world, cam, 4096, 8192);
    }

    @BeforeAll
    static void init() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonBackend.clearOverride();
        WaterFreezeManager.get().clearAll();
        SeasonSnowManager.get().shutdown();
        SeasonWorldEffects.clear();
        SeasonPerfStats.get().reset();
    }

    @Test
    void dir042_01_invalidateAndRescanEvictsOrphanedIceWhenWaterReplacedBySolid() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        BlockPos waterPos = new BlockPos(4, 62, 4);
        world.setWater(4, 62, 4);
        world.setSolid(3, 62, 4); // shore next to water

        ice.applySeasonSample(winterSample(0.92f));
        settleAll(ice, world, new Vec3d(4, 64, 4));
        assertTrue(ice.isVirtualIceAt(waterPos), "water must freeze initially");

        // Container replaces water with solid, calls invalidateColumn, then next tick rescans
        world.clearRebuildLog();
        int snowInvalidatesBefore = SeasonPerfStats.get().invalidateColumns.get();
        world.setSolid(4, 62, 4);
        ice.invalidateColumn(waterPos);
        // Retained until rescan confirms removal (no premature flash)
        assertTrue(ice.isVirtualIceAt(waterPos));

        // Production rescan sees no water -> MUST evict orphaned virtual ice!
        ice.tickVirtualWithAccess(world, new Vec3d(4, 64, 4), 1024, 8192);
        assertFalse(ice.isVirtualIceAt(waterPos), "orphaned virtual ice must be evicted after rescan");
        assertEquals(0, ice.virtualIceCount());
        assertTrue(ice.virtualIceByChunk().isEmpty());
        assertTrue(world.rebuildCalls >= 1, "section rebuild must be requested when evicting virtual ice");
        assertTrue(SeasonPerfStats.get().invalidateColumns.get() > snowInvalidatesBefore,
                "snow column must be invalidated when virtual ice is evicted");
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
    }

    @Test
    void dir042_01_waterHeightChangeInSameColumnEvictsOldHeightAndFreezesNewHeight() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        BlockPos oldPos = new BlockPos(6, 62, 6);
        BlockPos newPos = new BlockPos(6, 65, 6);
        world.setWater(6, 62, 6);
        world.setSolid(5, 62, 6);
        world.setSolid(5, 65, 6);

        ice.applySeasonSample(winterSample(0.92f));
        settleAll(ice, world, new Vec3d(6, 66, 6));
        assertTrue(ice.isVirtualIceAt(oldPos));

        // Water height changes from y=62 to y=65
        world.setWater(6, 65, 6);
        ice.invalidateColumn(oldPos);
        ice.tickVirtualWithAccess(world, new Vec3d(6, 66, 6), 1024, 8192);

        assertFalse(ice.isVirtualIceAt(oldPos), "old height ice must not remain");
        assertTrue(ice.isVirtualIceAt(newPos), "new water height must freeze");
        assertEquals(1, ice.virtualIceCount());
    }

    @Test
    void dir042_01_invalidateWhenWaterStillExistsDoesNotFlickerOrRebuildUnnecessarily() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        BlockPos waterPos = new BlockPos(8, 62, 8);
        world.setWater(8, 62, 8);
        world.setSolid(7, 62, 8);

        ice.applySeasonSample(winterSample(0.92f));
        settleAll(ice, world, new Vec3d(8, 64, 8));
        assertTrue(ice.isVirtualIceAt(waterPos));

        world.clearRebuildLog();
        long versionBefore = ice.iceDataVersion();

        // Column invalidated (e.g. block above changed), but water at (8,62,8) is unchanged
        ice.invalidateColumn(waterPos);
        ice.tickVirtualWithAccess(world, new Vec3d(8, 64, 8), 1024, 8192);

        assertTrue(ice.isVirtualIceAt(waterPos));
        assertEquals(versionBefore, ice.iceDataVersion(), "unchanged water must not bump iceDataVersion");
        assertEquals(0, world.rebuildCalls, "unchanged water must not trigger spurious section rebuilds");
    }

    @Test
    void dir042_02_retiringOutsideScanWindowWhileChunkLoadedRestoresVanillaWaterMesh() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        BlockPos waterPos = new BlockPos(0, 62, 0);
        world.setWater(0, 62, 0);
        world.setSolid(-1, 62, 0);

        ice.applySeasonSample(winterSample(0.92f));
        settleAll(ice, world, new Vec3d(0, 64, 0));
        assertTrue(ice.isVirtualIceAt(waterPos));

        // Move camera far away (> 128 blocks) while chunk (0, 0) stays LOADED
        world.clearRebuildLog();
        ice.tickVirtualWithAccess(world, new Vec3d(300, 64, 0), 1024, 8192);

        assertFalse(ice.isVirtualIceAt(waterPos), "ice outside scan window must retire");
        long expectedSection = ChunkSectionPos.asLong(0, 62 >> 4, 0);
        assertTrue(world.rebuiltSections.contains(expectedSection),
                "loaded chunk retiring from scan window MUST schedule section rebuild to restore water mesh");
    }

    @Test
    void dir042_02_unloadedChunkRetiresWithoutSchedulingSectionRebuild() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();
        BlockPos waterPos = new BlockPos(0, 62, 0);
        world.setWater(0, 62, 0);
        world.setSolid(-1, 62, 0);

        ice.applySeasonSample(winterSample(0.92f));
        settleAll(ice, world, new Vec3d(0, 64, 0));
        assertTrue(ice.isVirtualIceAt(waterPos));

        // Unload chunk (0, 0) and tick
        world.clearRebuildLog();
        world.unloadChunk(0, 0);
        ice.tickVirtualWithAccess(world, new Vec3d(0, 64, 0), 1024, 8192);

        assertFalse(ice.isVirtualIceAt(waterPos));
        assertEquals(0, world.rebuildCalls,
                "unloaded chunk must release cache without scheduling pointless rebuilds");
    }

    @Test
    void dir042_03_shorelineChangeUpdatesNeighboringWaterThresholdWithinBoundedRadius() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();

        // Open lake: water at (20, 62, 20) has NO shore within radius 8 -> shoreDistance == 9
        BlockPos centerWater = new BlockPos(20, 62, 20);
        BlockPos distantWater = new BlockPos(40, 62, 40);
        world.setWater(20, 62, 20);
        world.setWater(40, 62, 40);

        ice.applySeasonSample(winterSample(0.92f));
        settleAll(ice, world, new Vec3d(20, 64, 20));

        var beforeCell = ice.cachedWaterCellForTest(centerWater);
        assertNotNull(beforeCell);
        assertEquals(IceTargetSampler.MAX_SHORE_SEARCH_RADIUS + 1, beforeCell.shoreDistance());
        float oldThreshold = beforeCell.threshold();

        // Container builds an island block at (22, 62, 20) — 2 blocks from centerWater!
        world.setSolid(22, 62, 20);
        ice.invalidateColumn(new BlockPos(22, 62, 20));
        // Distant water (> 8 blocks away) must stay cached (not invalidated)
        assertNotNull(ice.cachedWaterCellForTest(distantWater),
                "distant water outside radius 8 must not be invalidated");

        ice.tickVirtualWithAccess(world, new Vec3d(20, 64, 20), 1024, 8192);

        var afterCell = ice.cachedWaterCellForTest(centerWater);
        assertNotNull(afterCell);
        assertEquals(2, afterCell.shoreDistance(),
                "neighboring water must recompute shoreDistance=2 after island creation");
        assertTrue(afterCell.threshold() < oldThreshold,
                "closer shore must lower freeze threshold");
    }

    @Test
    void dir042_04_deltaEvalQueueOnlyProcessesThresholdCrossingCells() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonPerfStats.get().reset();
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld world = new SimulatedWaterWorld();

        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                world.setWater(x, 62, z);
            }
        }
        world.setSolid(-1, 62, 0);

        ice.applySeasonSample(winterSample(0.50f));
        settleAll(ice, world, new Vec3d(8, 64, 8));
        int frozenAt50 = ice.virtualIceCount();

        // Small step 0.50 -> 0.52 -> delta queue drains cleanly with 0 remaining
        ice.applySeasonSample(winterSample(0.52f));
        ice.tickVirtualWithAccess(world, new Vec3d(8, 64, 8), 1024, 8192);
        assertEquals(0, SeasonPerfStats.get().iceEvalQueueRemaining.get());
        assertTrue(ice.virtualIceCount() >= frozenAt50);
        assertTrue(SeasonPerfStats.get().iceEvalQueueRebuilds.get() >= 1);
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
    }

    @Test
    void dir042_02_worldSwitchDoesNotLeakOldWorldSectionRebuilds() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        SimulatedWaterWorld worldA = new SimulatedWaterWorld();
        SimulatedWaterWorld worldB = new SimulatedWaterWorld();

        worldA.setWater(4, 62, 4);
        worldA.setSolid(3, 62, 4);
        ice.applySeasonSample(winterSample(0.92f));
        settleAll(ice, worldA, new Vec3d(4, 64, 4));
        assertTrue(ice.isVirtualIceAt(new BlockPos(4, 62, 4)));

        // Switch to worldB (empty) -> worldB must NOT receive worldA's rebuild requests
        ice.tickVirtualWithAccess(worldB, new Vec3d(4, 64, 4), 1024, 8192);
        assertEquals(0, ice.virtualIceCount());
        assertEquals(0, worldB.rebuildCalls,
                "old world section rebuilds must never apply to a new world");
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
    }
}
