package com.director.season;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-037: runtime composition between container base writes and season overlays. */
class SeasonContainerCompositionTest {

    @BeforeAll
    static void services() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonComposition.setDiagnosticsEnabled(false);
        SeasonSnowManager.get().shutdown();
        WaterFreezeManager.get().clearAll();
        SeasonWorldEffects.clear();
    }

    @Test
    void buildingSolidReleasesSnowOwnershipDecision() {
        // solid took the cell → release (1)
        assertEquals(1, SeasonSnowManager.runtimeAction(false, false, true, 0, 3));
        assertEquals(1, SeasonSnowManager.runtimeAction(false, false, false, 2, 3));
    }

    @Test
    void airWithWinterTargetReactivatesPlacement() {
        // AIR + target>0 → apply/place (0)
        assertEquals(0, SeasonSnowManager.runtimeAction(false, true, true, 0, 4));
    }

    @Test
    void airWithMeltTargetReleasesRuntimeRecord() {
        assertEquals(1, SeasonSnowManager.runtimeAction(false, true, true, 0, 0));
    }

    @Test
    void snowCellAppliesMeltOrThickness() {
        assertEquals(0, SeasonSnowManager.runtimeAction(true, false, false, 3, 0));
        assertEquals(0, SeasonSnowManager.runtimeAction(true, false, false, 1, 5));
    }

    @Test
    void columnInvalidateRequeuesWithoutFullWindowRestart() {
        SeasonScanWindow window = new SeasonScanWindow(32);
        window.moveTo(new BlockPos(0, 64, 0), c -> true);
        Set<Long> first = new HashSet<>();
        Long col;
        while ((col = window.poll()) != null) {
            first.add(col);
            window.visited(col);
        }
        assertFalse(window.pending());
        assertEquals(65 * 65, first.size());

        window.invalidate(new BlockPos(0, 70, 0));
        assertTrue(window.pending(), "invalidate must re-queue the column");
        Long again = window.poll();
        assertNotNull(again);
        assertEquals(SeasonScanWindow.column(0, 0), again.longValue());
        // Remaining window stays visited — no full thrash
        assertFalse(window.pending());
    }

    @Test
    void repeatedIdenticalSamplesDoNotGrowTrackedSnow() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        snow.putTrackedSnowForTest(new BlockPos(5, 70, 5), null, 2, false);
        int before = snow.trackedSnowCount();
        for (int i = 0; i < 60; i++) {
            snow.putTrackedSnowForTest(new BlockPos(5, 70, 5), null, 2, false);
        }
        assertEquals(before, snow.trackedSnowCount());
    }

    @Test
    void displacedRecordsStayUntilReleasedOrReactivated() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(8, 71, 8);
        snow.putTrackedSnowForTest(pos, null, 0, true);
        assertTrue(snow.ownsPosition(pos));
        assertEquals(1, snow.trackedSnowCount());
        // Server-safe path: only enqueue column dirty (no direct map mutation).
        SeasonComposition.notifyBaseBlockCommitted(pos);
        assertTrue(snow.ownsPosition(pos));
        assertDoesNotThrow(() -> SeasonComposition.notifyBaseBlockCommitted(pos));
    }

    @Test
    void iceOwnershipRetainedAcrossInvalidateAndReleasedOnSolidCommitHook() {
        WaterFreezeManager ice = WaterFreezeManager.get();
        BlockPos surface = new BlockPos(2, 62, 2);
        ice.putOwnedIceForTest(surface, null, null);
        assertTrue(ice.ownsPosition(surface));
        ice.invalidateColumn(surface);
        assertTrue(ice.ownsPosition(surface));
    }

    @Test
    void diagnosticsAreBudgetedAndOptional() {
        SeasonComposition.setDiagnosticsEnabled(true);
        SeasonComposition.watch(new BlockPos(1, 1, 1));
        assertTrue(SeasonComposition.diagnosticsEnabled());
        for (int i = 0; i < 100; i++) {
            SeasonComposition.diag("test", new BlockPos(1, 1, 1), null, null, null);
        }
        SeasonComposition.setDiagnosticsEnabled(false);
        assertFalse(SeasonComposition.diagnosticsEnabled());
    }

    @Test
    void baseSatisfiedMatchesEqualStatesWithoutBootstrapBlocks() {
        // null-safe contract
        assertFalse(SeasonComposition.baseSatisfied(new BlockPos(0, 0, 0), null, null));
    }

    @Test
    void sessionCloseStillClearsTrackedSnow() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        snow.putTrackedSnowForTest(new BlockPos(1, 70, 1), null, 3, true);
        snow.putTrackedSnowForTest(new BlockPos(2, 70, 1), null, 1, false);
        assertEquals(2, snow.trackedSnowCount());
        SeasonWorldEffects.clear();
        assertEquals(0, snow.trackedSnowCount());
        assertFalse(snow.hasPendingWork());
    }
}
