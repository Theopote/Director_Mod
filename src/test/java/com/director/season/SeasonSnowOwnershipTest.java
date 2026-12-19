package com.director.season;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-039-01: provenance-based snow ownership without Block bootstrap. */
class SeasonSnowOwnershipTest {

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
    void overlayProvenanceIgnoresNaturalSnowBaseline() {
        assertFalse(SeasonSnowManager.overlayProvenanceDecision(true, true, false, true));
        assertTrue(SeasonSnowManager.overlayProvenanceDecision(true, false, true, false));
        assertTrue(SeasonSnowManager.overlayProvenanceDecision(true, true, false, false));
        assertFalse(SeasonSnowManager.overlayProvenanceDecision(false, false, true, false));
    }

    @Test
    void rejectDecisionRequiresOwnershipOrOverlayProvenance() {
        assertTrue(SeasonComposition.rejectSnowRestoreDecision(true, false));
        assertTrue(SeasonComposition.rejectSnowRestoreDecision(false, true));
        assertFalse(SeasonComposition.rejectSnowRestoreDecision(false, false));
    }

    @Test
    void airOverlayProvenanceRejectsContainerSnowRestore() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(9, 70, 9);
        snow.putTrackedSnowForTest(pos, null, 2, false);
        assertTrue(snow.isSeasonOverlayProvenance(pos));
        assertTrue(snow.shouldRejectSnowRestore(pos));
        snow.dropActiveOwnershipKeepSessionTouchForTest(pos);
        assertFalse(snow.ownsPosition(pos));
        assertTrue(snow.isSeasonOverlayProvenance(pos));
        assertTrue(snow.shouldRejectSnowRestore(pos));
    }

    @Test
    void sessionTouchedOverlayProvenanceMayClearLeftoverButPlacedIsStronger() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(10, 71, 10);
        snow.putTrackedSnowForTest(pos, null, 1, false);
        snow.dropActiveOwnershipKeepSessionTouchForTest(pos);
        assertTrue(snow.sessionTouchedForTest(pos));
        // Air-overlay provenance alone may clear server leftovers after melt (container region fix).
        assertTrue(snow.mayClearWorldSnowForTest(pos));
        assertFalse(snow.seasonPlacedWorldSnow(pos));
        snow.markSeasonPlacedForTest(pos);
        assertTrue(snow.mayClearWorldSnowForTest(pos));
    }

    @Test
    void meltKeepsSeasonPlacedClaimForServerSweep() {
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(13, 70, 13);
        snow.putTrackedSnowForTest(pos, null, 2, false);
        snow.markSeasonPlacedForTest(pos);
        snow.dropActiveOwnershipKeepSessionTouchForTest(pos);
        assertTrue(snow.seasonPlacedWorldSnow(pos),
                "melt/untrack must not drop LEGACY placed claim before restoreAll");
        assertTrue(snow.mayClearWorldSnowForTest(pos));
    }

    @Test
    void virtualModeDoesNotMarkSeasonPlaced() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(11, 72, 11);
        snow.putTrackedSnowForTest(pos, null, 3, false);
        assertTrue(snow.ownsPosition(pos));
        assertFalse(snow.seasonPlacedWorldSnow(pos),
                "VIRTUAL must not claim LEGACY world-write provenance");
    }

    @Test
    void displayLayersUsesCurrentNotTarget() {
        SeasonSnowManager.SnowRecord rec = new SeasonSnowManager.SnowRecord();
        rec.currentLayers = 2;
        rec.targetLayers = 8;
        rec.displaced = false;
        assertEquals(2, SeasonSnowManager.displayLayers(rec));
        rec.currentLayers = 0;
        assertEquals(0, SeasonSnowManager.displayLayers(rec));
        rec.currentLayers = 5;
        rec.displaced = true;
        assertEquals(0, SeasonSnowManager.displayLayers(rec));
    }

    @Test
    void virtualCellsUseDisplayLayersNotMaxTarget() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonSnowManager snow = SeasonSnowManager.get();
        BlockPos pos = new BlockPos(12, 70, 12);
        snow.putTrackedSnowForTest(pos, null, 1, false);
        snow.setTargetLayersForTest(pos, 8);
        assertEquals(1, snow.virtualSnowCells().getFirst().layers(),
                "must not paint target thickness before currentLayers advances");
    }
}
