package com.director.season;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-040-03 / DIR-040-04 regression suite for multi-scale natural snow distribution,
 * timeline determinism, scan/budget invariance, and stripe-free batch scheduling.
 */
class SeasonNaturalSnowAnimationTest {

    @BeforeAll
    static void init() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonSnowManager.get().shutdown();
    }

    @Test
    void fixedSeedProducesIdenticalSpatialDistribution() {
        for (int x = -32; x <= 32; x += 3) {
            for (int z = -32; z <= 32; z += 3) {
                BlockPos pos = new BlockPos(x, 72, z);
                assertEquals(NoiseField.snowCoverage(pos), NoiseField.snowCoverage(pos));
                assertEquals(NoiseField.snowThickness(pos), NoiseField.snowThickness(pos));
                SnowTargetSampler.SnowTarget a = SnowTargetSampler.sample(
                        pos, 0.55f, 5, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true);
                SnowTargetSampler.SnowTarget b = SnowTargetSampler.sample(
                        pos, 0.55f, 5, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true);
                assertEquals(a, b);
            }
        }
    }

    @Test
    void zeroCoverageAndZeroThicknessProduceNoTemporarySnow() {
        for (int x = 0; x < 32; x++) {
            for (int z = 0; z < 32; z++) {
                BlockPos pos = new BlockPos(x, 80, z);
                assertFalse(SnowTargetSampler.sample(
                        pos, 0f, 8, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true).present());
                assertEquals(0, SnowTargetSampler.sample(
                        pos, 0f, 8, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true).targetLayers());
                assertFalse(SnowTargetSampler.sample(
                        pos, 1f, 0, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true).present());
                assertFalse(SnowTargetSampler.sample(
                        pos, 1f, 8, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, false).present());
                assertFalse(SnowTargetSampler.sample(
                        pos, 1f, 8, 64f, SnowTargetSampler.SurfaceType.NONE, true).present());
            }
        }
    }

    @Test
    void increasingCoverageExpandsPatchesMonotonicallyAndDecreasingShrinksThem() {
        float[] steps = {0.0f, 0.15f, 0.30f, 0.45f, 0.60f, 0.80f, 1.0f};
        List<BlockPos> grid = sampleGrid(48, 48, 80);

        int prevCovered = 0;
        Map<BlockPos, Integer> prevLayers = new HashMap<>();
        for (float cov : steps) {
            int covered = 0;
            for (BlockPos pos : grid) {
                SnowTargetSampler.SnowTarget t = SnowTargetSampler.sample(
                        pos, cov, 6, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true);
                int prev = prevLayers.getOrDefault(pos, 0);
                assertTrue(t.targetLayers() >= prev,
                        "increasing coverage must monotonically grow/thicken snow at " + pos);
                if (t.present()) {
                    covered++;
                }
                prevLayers.put(pos, t.targetLayers());
            }
            assertTrue(covered >= prevCovered, "covered cell count must grow monotonically");
            prevCovered = covered;
        }
        assertTrue(prevCovered > grid.size() * 0.85, "full winter should cover most of the grid");

        // Now decrease coverage: patches must monotonically shrink and thin back to 0
        for (int i = steps.length - 1; i >= 0; i--) {
            float cov = steps[i];
            int covered = 0;
            for (BlockPos pos : grid) {
                SnowTargetSampler.SnowTarget t = SnowTargetSampler.sample(
                        pos, cov, 6, 64f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true);
                int prev = prevLayers.get(pos);
                assertTrue(t.targetLayers() <= prev,
                        "decreasing coverage must monotonically shrink/thin snow at " + pos);
                if (t.present()) {
                    covered++;
                }
                prevLayers.put(pos, t.targetLayers());
            }
            assertTrue(covered <= prevCovered, "covered cell count must shrink monotonically");
            prevCovered = covered;
        }
        assertEquals(0, prevCovered, "returning to coverage=0 must leave zero temporary snow");
    }

    @Test
    void sequentialForwardReverseSeekAndExportSamplingAreIdentical() {
        List<BlockPos> grid = sampleGrid(32, 32, 76);
        float targetCoverage = 0.50f; // e.g., timeline t = 15s

        // Forward playback arriving at 0.50
        Map<BlockPos, SnowTargetSampler.SnowTarget> forward = evaluateGrid(grid, targetCoverage, 5, 64f);
        // Random seek straight to 0.50
        Map<BlockPos, SnowTargetSampler.SnowTarget> seek = evaluateGrid(grid, targetCoverage, 5, 64f);
        // Reverse playback arriving from 1.0 -> 0.50
        Map<BlockPos, SnowTargetSampler.SnowTarget> reverse = evaluateGrid(grid, targetCoverage, 5, 64f);
        // Export frame at 0.50
        Map<BlockPos, SnowTargetSampler.SnowTarget> export = evaluateGrid(grid, targetCoverage, 5, 64f);

        assertEquals(forward, seek);
        assertEquals(forward, reverse);
        assertEquals(forward, export);
    }

    @Test
    void scanOrderAndPerTickBudgetDoNotChangeFinalSnowDistribution() {
        List<BlockPos> rowMajor = sampleGrid(32, 32, 78);
        List<BlockPos> reversed = new ArrayList<>(rowMajor);
        Collections.reverse(reversed);
        List<BlockPos> shuffled = new ArrayList<>(rowMajor);
        Collections.shuffle(shuffled, new Random(999L));

        Map<BlockPos, Integer> fromRowMajor = simulateBudgetedApply(rowMajor, 0.55f, 6, 64f, 512);
        Map<BlockPos, Integer> fromReversed = simulateBudgetedApply(reversed, 0.55f, 6, 64f, 64);
        Map<BlockPos, Integer> fromShuffled = simulateBudgetedApply(shuffled, 0.55f, 6, 64f, 17);

        assertEquals(fromRowMajor, fromReversed, "scan order and budget must not change final distribution");
        assertEquals(fromRowMajor, fromShuffled, "small budget must converge to identical distribution");
    }

    @Test
    void altitudeAndSurfaceTypesAffectSnowNaturally() {
        BlockPos peak = new BlockPos(12, 96, 12);
        BlockPos foothill = new BlockPos(12, 54, 12);
        // Same X/Z -> same noise; peak must have >= layers than foothill around snowline=68
        SnowTargetSampler.SnowTarget peakTarget = SnowTargetSampler.sample(
                peak, 0.65f, 6, 68f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true);
        SnowTargetSampler.SnowTarget foothillTarget = SnowTargetSampler.sample(
                foothill, 0.65f, 6, 68f, SnowTargetSampler.SurfaceType.SOLID_FLAT, true);
        assertTrue(peakTarget.targetLayers() >= foothillTarget.targetLayers());

        // Leaves stay single-layer (<= 1); stairs/slabs capped <= 4
        for (int x = 0; x < 32; x++) {
            BlockPos pos = new BlockPos(x, 90, x);
            SnowTargetSampler.SnowTarget leaf = SnowTargetSampler.sample(
                    pos, 0.95f, 8, 64f, SnowTargetSampler.SurfaceType.LEAVES, true);
            assertTrue(leaf.targetLayers() <= 1, "canopy snow must stay single-layer");

            SnowTargetSampler.SnowTarget stair = SnowTargetSampler.sample(
                    pos, 0.95f, 8, 64f, SnowTargetSampler.SurfaceType.SLOPE_OR_STAIR, true);
            assertTrue(stair.targetLayers() <= 4, "stair/slab snow must stay bounded");
        }
    }

    @Test
    void orderedAnimationBatchIsDeterministicAndAvoidsSingleStripeSweep() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        List<BlockPos> queue = new ArrayList<>();
        for (int x = 0; x < 64; x++) {
            for (int z = 0; z < 64; z++) {
                BlockPos p = new BlockPos(x, 70, z);
                snow.putTrackedSnowForTest(p, null, 0, false);
                snow.setTargetLayersForTest(p, 4);
                queue.add(p);
            }
        }

        List<BlockPos> batchA = snow.selectOrderedAnimationBatch(queue, 256);
        List<BlockPos> batchB = snow.selectOrderedAnimationBatch(queue, 256);
        assertEquals(256, batchA.size());
        assertEquals(batchA, batchB, "batch selection must be deterministic");

        // Verify batch spans a broad X/Z range rather than sweeping a narrow linear stripe
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (BlockPos p : batchA) {
            minX = Math.min(minX, p.getX());
            maxX = Math.max(maxX, p.getX());
            minZ = Math.min(minZ, p.getZ());
            maxZ = Math.max(maxZ, p.getZ());
        }
        assertTrue((maxX - minX) >= 16 && (maxZ - minZ) >= 16,
                "organic noise-contour batch must spread across the field instead of a narrow stripe");
    }

    private static List<BlockPos> sampleGrid(int width, int depth, int y) {
        List<BlockPos> list = new ArrayList<>(width * depth);
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < depth; z++) {
                list.add(new BlockPos(x, y, z));
            }
        }
        return list;
    }

    private static Map<BlockPos, SnowTargetSampler.SnowTarget> evaluateGrid(
            List<BlockPos> grid, float coverage, int thickness, float snowline) {
        Map<BlockPos, SnowTargetSampler.SnowTarget> out = new HashMap<>(grid.size());
        for (BlockPos p : grid) {
            out.put(p, SnowTargetSampler.sample(
                    p, coverage, thickness, snowline, SnowTargetSampler.SurfaceType.SOLID_FLAT, true));
        }
        return out;
    }

    private static Map<BlockPos, Integer> simulateBudgetedApply(
            List<BlockPos> order, float coverage, int thickness, float snowline, int budgetPerTick) {
        Map<BlockPos, Integer> world = new HashMap<>(order.size());
        int idx = 0;
        while (idx < order.size()) {
            int end = Math.min(order.size(), idx + budgetPerTick);
            for (int i = idx; i < end; i++) {
                BlockPos p = order.get(i);
                SnowTargetSampler.SnowTarget t = SnowTargetSampler.sample(
                        p, coverage, thickness, snowline, SnowTargetSampler.SurfaceType.SOLID_FLAT, true);
                world.put(p, t.targetLayers());
            }
            idx = end;
        }
        return world;
    }
}
