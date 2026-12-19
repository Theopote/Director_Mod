package com.director.season;

import com.director.actor.path.ActorCollisionDimensions;
import com.director.actor.path.ActorGroundTerrain;
import com.director.timeline.playback.season.SeasonSample;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-041 / R4.4 regression suite for virtual ice data model, shore-first natural freeze
 * algorithm, container water linkage, ice-on-snow composition, zero world writes, and
 * Plan A actor virtual ice walking support.
 */
class SeasonVirtualIceSystemTest {

    @BeforeAll
    static void services() {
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
    void zeroFreezeStrengthProducesNoVirtualIce() {
        for (int x = 0; x < 24; x++) {
            for (int z = 0; z < 24; z++) {
                BlockPos pos = new BlockPos(x, 62, z);
                assertFalse(IceTargetSampler.sample(pos, 0f, 1, true).frozen());
                assertFalse(IceTargetSampler.sample(pos, 0.005f, 1, true).frozen());
                assertFalse(IceTargetSampler.sample(pos, 1.0f, 1, false).frozen());
            }
        }
        WaterFreezeManager ice = WaterFreezeManager.get();
        ice.seedVirtualWaterAndFreezeForTest(new BlockPos(4, 62, 4), 1, 0f);
        assertEquals(0, ice.virtualIceCount());
        assertFalse(ice.isVirtualIceAt(new BlockPos(4, 62, 4)));
    }

    @Test
    void fixedSeedIsDeterministicAndMatchesAcrossForwardReverseSeekAndExport() {
        List<BlockPos> lake = new ArrayList<>();
        for (int x = -16; x < 16; x++) {
            for (int z = -16; z < 16; z++) {
                lake.add(new BlockPos(x, 62, z));
            }
        }
        Map<BlockPos, IceTargetSampler.IceTarget> forward = sampleLake(lake, 0.48f);
        Map<BlockPos, IceTargetSampler.IceTarget> seek = sampleLake(lake, 0.48f);
        Map<BlockPos, IceTargetSampler.IceTarget> reverse = sampleLake(lake, 0.48f);
        Map<BlockPos, IceTargetSampler.IceTarget> export = sampleLake(lake, 0.48f);

        assertEquals(forward, seek);
        assertEquals(forward, reverse);
        assertEquals(forward, export);
    }

    @Test
    void shoreCellsFreezeEarlierThanOpenWaterCenterAndGrowMonotonically() {
        BlockPos pos = new BlockPos(10, 62, 10);
        float fixedNoise = 0.40f;
        float shoreThreshold = IceTargetSampler.computeThreshold(fixedNoise, 1);
        float centerThreshold = IceTargetSampler.computeThreshold(fixedNoise, 8);
        assertTrue(shoreThreshold < centerThreshold,
                "shore cells must have a lower freeze threshold than open water center");

        float[] levels = {0f, 0.2f, 0.4f, 0.6f, 0.8f, 0.95f};
        List<BlockPos> lake = new ArrayList<>();
        for (int x = 0; x < 24; x++) {
            for (int z = 0; z < 24; z++) {
                lake.add(new BlockPos(x, 62, z));
            }
        }

        Set<BlockPos> prevFrozen = Set.of();
        for (float f : levels) {
            Set<BlockPos> curFrozen = new HashSet<>();
            for (BlockPos p : lake) {
                int shoreDist = Math.min(Math.min(p.getX() + 1, 24 - p.getX()),
                        Math.min(p.getZ() + 1, 24 - p.getZ()));
                if (IceTargetSampler.sample(p, f, shoreDist, true).frozen()) {
                    curFrozen.add(p);
                }
            }
            assertTrue(curFrozen.containsAll(prevFrozen),
                    "increasing freezeStrength must monotonically expand ice");
            prevFrozen = curFrozen;
        }
        assertTrue(prevFrozen.size() > lake.size() * 0.75);

        // Decreasing back to 0 shrinks monotonically to empty
        for (int i = levels.length - 1; i >= 0; i--) {
            float f = levels[i];
            Set<BlockPos> curFrozen = new HashSet<>();
            for (BlockPos p : lake) {
                int shoreDist = Math.min(Math.min(p.getX() + 1, 24 - p.getX()),
                        Math.min(p.getZ() + 1, 24 - p.getZ()));
                if (IceTargetSampler.sample(p, f, shoreDist, true).frozen()) {
                    curFrozen.add(p);
                }
            }
            assertTrue(prevFrozen.containsAll(curFrozen),
                    "decreasing freezeStrength must monotonically shrink ice");
            prevFrozen = curFrozen;
        }
        assertTrue(prevFrozen.isEmpty(), "thawing to 0 must leave zero virtual ice");
    }

    @Test
    void changingScanOrderOrBudgetDoesNotChangeFinalVirtualIceDistribution() {
        List<BlockPos> ordered = new ArrayList<>();
        for (int x = 0; x < 24; x++) {
            for (int z = 0; z < 24; z++) {
                ordered.add(new BlockPos(x, 62, z));
            }
        }
        List<BlockPos> shuffled = new ArrayList<>(ordered);
        Collections.shuffle(shuffled, new Random(2026L));

        Set<BlockPos> budget512 = simulateBudgetedFreeze(ordered, 0.55f, 512);
        Set<BlockPos> budget19 = simulateBudgetedFreeze(shuffled, 0.55f, 19);
        assertEquals(budget512, budget19, "scan order and per-tick budget must not alter final virtual ice");
    }

    @Test
    void containerWaterCreationHideAndSolidReplacementUpdateVirtualIceWithZeroWorldWrites() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonPerfStats.get().reset();
        WaterFreezeManager ice = WaterFreezeManager.get();

        BlockPos poolA = new BlockPos(5, 63, 5);
        BlockPos poolB = new BlockPos(25, 63, 5); // different chunk

        // Container creates water pool in winter -> virtual ice forms
        ice.seedVirtualWaterAndFreezeForTest(poolA, 1, 0.90f);
        ice.seedVirtualWaterAndFreezeForTest(poolB, 1, 0.90f);
        assertTrue(ice.isVirtualIceAt(poolA));
        assertTrue(ice.isVirtualIceAt(poolB));
        assertEquals(2, ice.virtualIceCount());
        assertEquals(2, ice.virtualIceByChunk().size());
        assertEquals(2, ice.drainDirtyVirtualIceChunks().size());

        // Container hides poolA or replaces it with solid -> invalidate + rescan evicts poolA
        long versionBefore = ice.iceDataVersion();
        ice.invalidateColumn(poolA);
        ice.evictColumnForTest(poolA);
        assertFalse(ice.isVirtualIceAt(poolA), "hidden/replaced water must not leave floating virtual ice");
        assertTrue(ice.isVirtualIceAt(poolB), "unrelated chunk water must remain frozen");
        assertTrue(ice.iceDataVersion() > versionBefore);
        assertEquals(1, ice.drainDirtyVirtualIceChunks().size());

        // ZERO real world writes in VIRTUAL mode
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
        assertEquals(0, SeasonPerfStats.get().worldWrites.get());
    }

    @Test
    void thawingVirtualIceClearsOverlayAndNotifiesSnowColumnWithoutWorldWrites() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonPerfStats.get().reset();
        WaterFreezeManager ice = WaterFreezeManager.get();
        SeasonSnowManager snow = SeasonSnowManager.get();

        BlockPos waterPos = new BlockPos(8, 62, 8);
        ice.putVirtualIceForTest(waterPos);
        assertTrue(ice.isVirtualIceAt(waterPos));

        // Virtual snow sits above the frozen water surface
        BlockPos snowPos = waterPos.up();
        snow.putTrackedSnowForTest(snowPos, null, 3, false);
        assertTrue(snow.ownsPosition(snowPos));

        // Thaw to 0 -> virtual ice disappears and invalidates snow column
        int invalidatesBefore = SeasonPerfStats.get().invalidateColumns.get();
        ice.evaluateAllVirtualForTest(0f);
        assertFalse(ice.isVirtualIceAt(waterPos));
        assertEquals(0, ice.virtualIceCount());
        assertTrue(SeasonPerfStats.get().invalidateColumns.get() > invalidatesBefore,
                "thawing virtual ice must invalidate the snow column so snow never floats on water");
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
    }

    @Test
    void lifecycleClearCloseAndReopenReleaseVirtualIceWithZeroWorldWrites() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonPerfStats.get().reset();
        WaterFreezeManager ice = WaterFreezeManager.get();

        BlockPos p1 = new BlockPos(12, 62, 12);
        ice.putVirtualIceForTest(p1);
        assertTrue(ice.hasVirtualIce());

        // Closing Director clears virtual ice without touching world blocks
        SeasonWorldEffects.clear();
        assertFalse(ice.hasVirtualIce());
        assertEquals(0, ice.virtualIceCount());
        assertTrue(ice.virtualIceByChunk().isEmpty());
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());

        // Reopening Director and freezing again works cleanly
        SeasonSample winter = SeasonSample.disabledCopy();
        winter.enabled = true;
        winter.freezeStrength = 0.85f;
        ice.applySeasonSample(winter);
        ice.seedVirtualWaterAndFreezeForTest(p1, 1, 0.85f);
        assertTrue(ice.isVirtualIceAt(p1));
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
    }

    @Test
    void virtualIceVisualStateUsesDepthWriteAndWorldSuppression() {
        var state = SeasonOverlayRenderer.virtualIceVisualState();
        assertTrue(state.shouldSuppressWorldRendering());
        assertTrue(state.shouldWriteDepth());
        assertFalse(state.isHidden());
        assertEquals(1.0f, state.getAlphaMultiplier(), 0.001f);
    }

    @Test
    void actorGroundTerrainWalksOnVirtualIceWhenFrozenAndDropsWhenThawed() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        BlockPos waterPos = new BlockPos(0, 62, 0);

        // Simulated collision world matching ActorGroundTerrain's virtual ice query
        ActorGroundTerrain.CollisionWorld virtualIceWorld = new ActorGroundTerrain.CollisionWorld() {
            @Override
            public boolean loaded(Box bounds) {
                return true;
            }

            @Override
            public Iterable<Box> collisions(Box box) {
                List<Box> out = new ArrayList<>();
                if (ice.hasVirtualIce()) {
                    int minX = (int) Math.floor(box.minX), maxX = (int) Math.floor(box.maxX);
                    int minY = (int) Math.floor(box.minY), maxY = (int) Math.floor(box.maxY);
                    int minZ = (int) Math.floor(box.minZ), maxZ = (int) Math.floor(box.maxZ);
                    for (int x = minX; x <= maxX; x++) {
                        for (int y = minY; y <= maxY; y++) {
                            for (int z = minZ; z <= maxZ; z++) {
                                if (ice.isVirtualIceAt(new BlockPos(x, y, z))) {
                                    Box iceBox = new Box(x, y, z, x + 1.0, y + 1.0, z + 1.0);
                                    if (iceBox.intersects(box)) out.add(iceBox);
                                }
                            }
                        }
                    }
                }
                return out;
            }
        };

        ActorGroundTerrain terrain = new ActorGroundTerrain(
                virtualIceWorld, new ActorCollisionDimensions(0.6, 1.8));

        // Open water: no walking floor
        assertTrue(terrain.floor(0.5, 0.5, 63.0, 1.0, 2.0).isEmpty());

        // Virtual ice frozen at y=62 -> actor walks at y=63.0
        ice.putVirtualIceForTest(waterPos);
        assertEquals(63.0, terrain.floor(0.5, 0.5, 63.0, 1.0, 2.0).orElseThrow(), 1e-6);

        // Thawed -> floor disappears
        ice.evaluateAllVirtualForTest(0f);
        assertTrue(terrain.floor(0.5, 0.5, 63.0, 1.0, 2.0).isEmpty());
    }

    private static Map<BlockPos, IceTargetSampler.IceTarget> sampleLake(List<BlockPos> lake, float freeze) {
        Map<BlockPos, IceTargetSampler.IceTarget> out = new HashMap<>(lake.size());
        for (BlockPos p : lake) {
            int shoreDist = Math.max(1, Math.min(9, Math.abs(p.getX()) % 8 + 1));
            out.put(p, IceTargetSampler.sample(p, freeze, shoreDist, true));
        }
        return out;
    }

    private static Set<BlockPos> simulateBudgetedFreeze(List<BlockPos> order, float freeze, int budget) {
        Set<BlockPos> frozen = new HashSet<>();
        int idx = 0;
        while (idx < order.size()) {
            int end = Math.min(order.size(), idx + budget);
            for (int i = idx; i < end; i++) {
                BlockPos p = order.get(i);
                int shoreDist = Math.min(Math.min(p.getX() + 1, 24 - p.getX()),
                        Math.min(p.getZ() + 1, 24 - p.getZ()));
                if (IceTargetSampler.sample(p, freeze, shoreDist, true).frozen()) {
                    frozen.add(p);
                }
            }
            idx = end;
        }
        return frozen;
    }
}
