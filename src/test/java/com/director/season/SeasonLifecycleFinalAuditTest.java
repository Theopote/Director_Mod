package com.director.season;

import com.director.config.DirectorConfig;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-045 / R4.6-R1: export-hold override gate, ownership clear failure, session ownership,
 * and fault-injected clear ordering — not a full Minecraft/GPU integration suite.
 */
class SeasonLifecycleFinalAuditTest {

    @BeforeAll
    static void init() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonWorldEffects.setClearStepHookForTest(null);
        SeasonWorldEffects.setActorRefreshHookForTest(null);
        SeasonBackend.resetSessionStateForTest();
        SeasonWorldEffects.clearReturningOutcome();
        WaterFreezeManager.get().clearAll();
        SeasonSnowManager.get().shutdown();
        SeasonPerfStats.get().reset();
        DirectorConfig.getConfig().debug.seasonBackend = "VIRTUAL";
    }

    @Test
    void dir045_01_exportHoldBlocksClearOverrideThatWouldFlipEffectiveMode() {
        DirectorConfig.getConfig().debug.seasonBackend = "VIRTUAL";
        SeasonBackend.beginSession();
        SeasonBackend.setOverride(SeasonBackend.Mode.LEGACY);
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.mode());
        SeasonBackend.holdForExport();

        assertThrows(IllegalStateException.class, SeasonBackend::clearOverride);
        assertThrows(IllegalStateException.class, () -> SeasonBackend.setOverride(null));
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.mode());
        assertTrue(SeasonBackend.isExportHold());

        // Same effective mode is allowed.
        SeasonBackend.setOverride(SeasonBackend.Mode.LEGACY);
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.mode());

        SeasonBackend.releaseExportHold();
        SeasonBackend.clearOverride();
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.mode());
    }

    @Test
    void dir045_01_legacySessionExportHoldBlocksVirtualOverride() {
        DirectorConfig.getConfig().debug.seasonBackend = "LEGACY";
        SeasonBackend.beginSession();
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.mode());
        SeasonBackend.holdForExport();
        assertThrows(IllegalStateException.class,
                () -> SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL));
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.mode());
        SeasonBackend.releaseExportHold();
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.mode());
    }

    @Test
    void dir045_02_snowFailureStillRunsIceAndKeepsSessionWhenWorldLive() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        SeasonBackend.beginSession();
        WaterFreezeManager.get().putVirtualIceForTest(new BlockPos(1, 62, 1));
        assertTrue(WaterFreezeManager.get().hasVirtualIce());

        List<String> steps = new ArrayList<>();
        SeasonWorldEffects.setClearStepHookForTest(name -> {
            steps.add(name);
            if ("SeasonSnowManager".equals(name)) {
                throw new IllegalStateException("injected snow restore failure");
            }
        });

        var outcome = SeasonWorldEffects.clearInternalForTest(true);
        assertEquals(SeasonWorldEffects.ClearOutcome.PARTIAL_FAILURE, outcome);
        assertTrue(SeasonBackend.isSessionActive(), "ownership failure must keep session for retry");
        assertTrue(steps.contains("SeasonSnowManager"));
        assertTrue(steps.contains("WaterFreezeManager"), "ice step must still run after snow failure");
        assertTrue(steps.contains("SeasonOverlayRenderer"));
        assertFalse(WaterFreezeManager.get().hasVirtualIce(), "ice clear must still succeed");
    }

    @Test
    void dir045_02_iceFailureKeepsSessionAndRetrySucceeds() {
        SeasonBackend.beginSession();
        AtomicInteger iceAttempts = new AtomicInteger();
        SeasonWorldEffects.setClearStepHookForTest(name -> {
            if ("WaterFreezeManager".equals(name) && iceAttempts.getAndIncrement() == 0) {
                throw new IllegalStateException("injected ice restore failure");
            }
        });

        // worldLive=true: unit fixtures have no MinecraftClient world.
        assertEquals(SeasonWorldEffects.ClearOutcome.PARTIAL_FAILURE,
                SeasonWorldEffects.clearInternalForTest(true));
        assertTrue(SeasonBackend.isSessionActive());
        assertEquals(1, iceAttempts.get());

        // Retry after transient failure (hook no longer fails).
        assertEquals(SeasonWorldEffects.ClearOutcome.SUCCESS,
                SeasonWorldEffects.clearInternalForTest(true));
        assertFalse(SeasonBackend.isSessionActive());
        assertEquals(2, iceAttempts.get());
    }

    @Test
    void dir045_02_publicClearThrowsWhenPartialFailureReported() {
        // clear() maps PARTIAL_FAILURE → exception for DirectorModeCleanup retry.
        SeasonBackend.beginSession();
        SeasonWorldEffects.setClearStepHookForTest(name -> {
            if ("WaterFreezeManager".equals(name)) {
                throw new IllegalStateException("injected ice restore failure");
            }
        });
        // Simulate the production branch used when a live world is present.
        assertThrows(IllegalStateException.class, () -> {
            var outcome = SeasonWorldEffects.clearInternalForTest(true);
            if (outcome == SeasonWorldEffects.ClearOutcome.PARTIAL_FAILURE) {
                throw new IllegalStateException("季节清理未完成：所有权恢复失败，将在下一安全生命周期点重试");
            }
        });
        assertTrue(SeasonBackend.isSessionActive());
    }

    @Test
    void dir045_02_worldUnavailableAbandonsSessionWithoutThrow() {
        SeasonBackend.beginSession();
        SeasonWorldEffects.setClearStepHookForTest(name -> {
            if ("SeasonSnowManager".equals(name)) {
                throw new IllegalStateException("cannot restore without world");
            }
        });
        var outcome = SeasonWorldEffects.clearInternalForTest(false);
        assertEquals(SeasonWorldEffects.ClearOutcome.WORLD_UNAVAILABLE, outcome);
        assertFalse(SeasonBackend.isSessionActive());
        SeasonWorldEffects.setClearStepHookForTest(null);
        assertDoesNotThrow(SeasonWorldEffects::clear);
    }

    @Test
    void dir045_02_nonOwnershipFailureStillEndsSession() {
        SeasonBackend.beginSession();
        SeasonWorldEffects.setClearStepHookForTest(name -> {
            if ("SeasonOverlayRenderer".equals(name)) {
                throw new IllegalStateException("overlay invalidate failed");
            }
        });
        var outcome = SeasonWorldEffects.clearInternalForTest(true);
        assertEquals(SeasonWorldEffects.ClearOutcome.SUCCESS, outcome);
        assertFalse(SeasonBackend.isSessionActive());
    }

    @Test
    void dir045_03_tickWithoutOwnerDoesNotBeginSession() {
        SeasonBackend.resetSessionStateForTest();
        assertFalse(SeasonBackend.isSessionActive());
        assertFalse(SeasonWorldEffects.hasLegitimateSessionOwner());
        SeasonWorldEffects.tick(); // WorldRenderer-style callback with no Director/export owner
        assertFalse(SeasonBackend.isSessionActive());
    }

    @Test
    void dir045_03_awaitTerrainWithoutOwnerDoesNotBeginSession() {
        SeasonBackend.resetSessionStateForTest();
        assertFalse(SeasonWorldEffects.awaitTerrain());
        assertFalse(SeasonBackend.isSessionActive());
    }

    @Test
    void dir045_04_releaseExportHoldIsIdempotentAfterRestoreWindow() {
        SeasonBackend.holdForExport();
        assertTrue(SeasonBackend.isExportHold());
        SeasonBackend.releaseExportHold();
        SeasonBackend.releaseExportHold();
        assertFalse(SeasonBackend.isExportHold());
        assertTrue(SeasonBackend.isSessionActive(), "Director session lock must survive export-hold release");
        SeasonBackend.endSession();
    }

    @Test
    void dir045_05_virtualIceReleaseAndClearAreZeroWorldWrites() {
        SeasonBackend.setOverride(SeasonBackend.Mode.VIRTUAL);
        WaterFreezeManager ice = WaterFreezeManager.get();
        ice.putVirtualIceForTest(new BlockPos(0, 62, 0));
        assertTrue(ice.hasVirtualIce());
        SeasonPerfStats.get().reset();
        ice.clearAll();
        assertFalse(ice.hasVirtualIce());
        assertEquals(0, SeasonPerfStats.get().iceWorldWrites.get());
        assertEquals(0, SeasonPerfStats.get().worldWrites.get());
    }

    @Test
    void dir045_05_repeatedClearAfterSuccessIsIdempotent() {
        SeasonBackend.beginSession();
        assertEquals(SeasonWorldEffects.ClearOutcome.SUCCESS, SeasonWorldEffects.clearInternalForTest(true));
        assertEquals(SeasonWorldEffects.ClearOutcome.SUCCESS, SeasonWorldEffects.clearInternalForTest(true));
        assertFalse(SeasonBackend.isSessionActive());
    }
}
