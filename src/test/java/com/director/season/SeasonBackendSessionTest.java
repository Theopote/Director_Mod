package com.director.season;

import com.director.config.DirectorConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-044-01 / R4.6.1–R4.6.2: session-locked backend, config parse, export hold, cleanup idempotence.
 */
class SeasonBackendSessionTest {

    @BeforeAll
    static void init() {
        com.director.core.DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        SeasonBackend.resetSessionStateForTest();
        SeasonWorldEffects.clear();
        SeasonPerfStats.get().reset();
    }

    @Test
    void newConfigDefaultIsVirtual() {
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.parseConfiguredMode(null));
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.parseConfiguredMode(""));
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.parseConfiguredMode("  "));
        assertEquals("VIRTUAL", SeasonBackend.canonicalConfigValue(SeasonBackend.Mode.VIRTUAL));
    }

    @Test
    void illegalBackendFallsBackToVirtual() {
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.parseConfiguredMode("sodium"));
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.parseConfiguredMode("legacy-ish"));
    }

    @Test
    void legacyDebugConfigIsPreservedCaseInsensitive() {
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.parseConfiguredMode("LEGACY"));
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.parseConfiguredMode("legacy"));
        assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.parseConfiguredMode("virtual"));
        assertEquals("LEGACY", SeasonBackend.canonicalConfigValue(SeasonBackend.Mode.LEGACY));
    }

    @Test
    void sessionLockIgnoresMidSessionConfigChange() {
        String previous = DirectorConfig.getConfig().debug.seasonBackend;
        try {
            DirectorConfig.getConfig().debug.seasonBackend = "VIRTUAL";
            SeasonBackend.beginSession();
            assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.mode());
            assertTrue(SeasonBackend.isSessionActive());

            DirectorConfig.getConfig().debug.seasonBackend = "LEGACY";
            assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.mode(),
                    "live config must not flip an active session backend");
        } finally {
            DirectorConfig.getConfig().debug.seasonBackend = previous;
            SeasonBackend.endSession();
        }
    }

    @Test
    void beginSessionClearsLeftoverTestOverride() {
        String previous = DirectorConfig.getConfig().debug.seasonBackend;
        try {
            DirectorConfig.getConfig().debug.seasonBackend = "VIRTUAL";
            SeasonBackend.setOverride(SeasonBackend.Mode.LEGACY);
            assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.mode());
            SeasonBackend.beginSession();
            assertEquals(SeasonBackend.Mode.VIRTUAL, SeasonBackend.mode(),
                    "production session must not inherit leftover test override");
            assertTrue(SeasonBackend.isSessionActive());
        } finally {
            DirectorConfig.getConfig().debug.seasonBackend = previous;
        }
    }

    @Test
    void exportHoldRejectsOverrideFlip() {
        SeasonBackend.holdForExport();
        assertTrue(SeasonBackend.isExportHold());
        assertThrows(IllegalStateException.class,
                () -> SeasonBackend.setOverride(SeasonBackend.Mode.LEGACY));
        // No-op clear when override is already absent does not change effective mode.
        assertDoesNotThrow(SeasonBackend::clearOverride);
        SeasonBackend.releaseExportHold();
        SeasonBackend.setOverride(SeasonBackend.Mode.LEGACY);
        assertEquals(SeasonBackend.Mode.LEGACY, SeasonBackend.mode());
    }

    @Test
    void exportHoldKeepsBackendStable() {
        String previous = DirectorConfig.getConfig().debug.seasonBackend;
        try {
            DirectorConfig.getConfig().debug.seasonBackend = "VIRTUAL";
            SeasonBackend.holdForExport();
            SeasonBackend.Mode locked = SeasonBackend.mode();
            DirectorConfig.getConfig().debug.seasonBackend = "LEGACY";
            assertEquals(locked, SeasonBackend.mode());
            assertTrue(SeasonBackend.isExportHold());
        } finally {
            DirectorConfig.getConfig().debug.seasonBackend = previous;
            SeasonBackend.releaseExportHold();
            SeasonBackend.endSession();
        }
    }

    @Test
    void noteLegacyOwnershipStickyUntilSessionEnd() {
        String previous = DirectorConfig.getConfig().debug.seasonBackend;
        try {
            DirectorConfig.getConfig().debug.seasonBackend = "VIRTUAL";
            SeasonBackend.beginSession();
            assertFalse(SeasonBackend.sessionUsedLegacy());
            SeasonBackend.noteLegacyWorldOwnership();
            assertTrue(SeasonBackend.sessionUsedLegacy());
            SeasonBackend.endSession();
            assertFalse(SeasonBackend.sessionUsedLegacy());
        } finally {
            DirectorConfig.getConfig().debug.seasonBackend = previous;
        }
    }

    @Test
    void repeatedClearIsIdempotent() {
        SeasonBackend.beginSession();
        SeasonWorldEffects.clear();
        SeasonWorldEffects.clear();
        assertFalse(SeasonBackend.isSessionActive());
        assertEquals(Long.MIN_VALUE, SeasonWorldEffects.actorsSyncedIceVersionForTest());
    }

    @Test
    void clearEndsSessionEvenWhenAlreadyIdle() {
        assertFalse(SeasonBackend.isSessionActive());
        SeasonWorldEffects.clear();
        assertFalse(SeasonBackend.isSessionActive());
    }

    @Test
    void seasonRenderCompatSafeWithoutSodium() {
        assertDoesNotThrow(SeasonRenderCompat::summaryLine);
        assertDoesNotThrow(SeasonRenderCompat::logOnce);
        assertTrue(SeasonRenderCompat.safeWithoutSodiumClasses());
        assertNotNull(SeasonRenderCompat.waterSuppressStatus());
    }
}
