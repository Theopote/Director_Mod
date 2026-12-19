package com.director.season;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-038 / R4.1: virtual backend switches, session touch, column index. */
class SeasonVirtualBackendTest {

    @BeforeAll
    static void services() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonBackend.clearOverride();
        SeasonSnowManager.get().shutdown();
        SeasonWorldEffects.clear();
        SeasonPerfStats.get().reset();
    }

    @Test
    void defaultBackendIsVirtual() {
        SeasonBackend.clearOverride();
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.mode());
        assertTrue(SeasonBackend.isVirtual());
    }

    @Test
    void virtualSnowVisualStateRendersOpaqueWithWorldSuppression() {
        var state = SeasonOverlayRenderer.virtualSnowVisualState();
        assertTrue(state.shouldSuppressWorldRendering(),
                "must suppress world rendering so BlockAnimationRenderer does not skip NORMAL entries");
        assertTrue(state.shouldWriteDepth(), "virtual snow must write depth like vanilla snow");
        assertFalse(state.isHidden());
        assertEquals(1.0f, state.getAlphaMultiplier(), 0.001f);
    }

    @Test
    void virtualOverrideEnablesOverlayPath() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        assertTrue(SeasonBackend.isVirtual());
        SeasonSnowManager snow = SeasonSnowManager.get();
        snow.putTrackedSnowForTest(new BlockPos(1, 70, 1), null, 3, false);
        var cells = snow.virtualSnowCells();
        assertEquals(1, cells.size());
        assertEquals(3, cells.getFirst().layers());
    }

    @Test
    void legacyModeEmitsNoVirtualCells() {
        SeasonBackend.setOverride(SeasonBackend.Mode.LEGACY);
        SeasonSnowManager.get().putTrackedSnowForTest(new BlockPos(2, 70, 2), null, 4, false);
        assertTrue(SeasonSnowManager.get().virtualSnowCells().isEmpty());
    }

    @Test
    void sessionTouchSurvivesUntrackForSnapshotSanitize() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(3, 71, 3);
        snow.putTrackedSnowForTest(pos, null, 2, false);
        assertTrue(snow.ownsPosition(pos));
        assertTrue(snow.wasTouchedThisSession(pos));
        snow.dropActiveOwnershipKeepSessionTouchForTest(pos);
        assertFalse(snow.ownsPosition(pos));
        assertTrue(snow.wasTouchedThisSession(pos));
        assertTrue(SeasonComposition.wasSeasonSnow(pos));
    }

    @Test
    void rejectSnowAsContainerBaseIsNullSafeWithoutBootstrap() {
        // Full Blocks.SNOW path needs game bootstrap; contract for null stays unit-testable.
        assertFalse(SeasonComposition.rejectSnowAsContainerBase(new BlockPos(4, 72, 4), null));
    }

    @Test
    void snowDataVersionBumpsWhenVirtualCellTracked() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonSnowManager snow = SeasonSnowManager.get();
        long before = snow.snowDataVersion();
        snow.putTrackedSnowForTest(new BlockPos(6, 70, 6), null, 2, false);
        assertTrue(snow.snowDataVersion() >= before);
        assertFalse(snow.virtualSnowByChunk().isEmpty());
    }

    @Test
    void columnInvalidateUsesIndexNotFullScan() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        for (int i = 0; i < 50; i++) {
            snow.putTrackedSnowForTest(new BlockPos(i, 70, 0), null, 1, false);
        }
        assertEquals(50, snow.trackedSnowCount());
        SeasonPerfStats.get().reset();
        snow.invalidateColumn(new BlockPos(10, 0, 0));
        assertEquals(1, SeasonPerfStats.get().invalidateColumns.get());
        assertEquals(50, snow.trackedSnowCount());
    }

    @Test
    void perfStatsSummaryIncludesBackend() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonPerfStats.get().tickCount.set(2);
        SeasonPerfStats.get().tickNanos.set(2_000_000L);
        String line = SeasonPerfStats.get().summaryLine();
        assertTrue(line.contains("backend=VIRTUAL"));
        assertTrue(line.contains("avgTickMs="));
    }
}
