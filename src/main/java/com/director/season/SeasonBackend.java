package com.director.season;

import com.director.config.DirectorConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Season presentation backend (DIR-038 / DIR-044).
 *
 * <ul>
 *   <li>{@link Mode#VIRTUAL} — non-destructive overlays; default for new installs.</li>
 *   <li>{@link Mode#LEGACY} — client world snow/ice writes; debug / compatibility fallback only.</li>
 * </ul>
 *
 * <p>R4.6: effective mode is session-locked while Director is active so config reloads and
 * mid-session edits cannot flip backends without cleanup. Test {@link #setOverride} wins over
 * the session lock; leftover overrides are cleared when a production session begins.</p>
 */
public final class SeasonBackend {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonBackend.class);

    public enum Mode {
        LEGACY,
        VIRTUAL
    }

    /** Test-only force; cleared on production {@link #beginSession()}. */
    private static volatile Mode override;
    /** Locked for the current Director / export season session. */
    private static volatile Mode sessionMode;
    /** Sticky: LEGACY ownership may still need restore even if config later says VIRTUAL. */
    private static volatile boolean sessionUsedLegacy;
    /** Export hold: backend must stay stable for the capture lifetime. */
    private static volatile boolean exportHold;

    private SeasonBackend() {}

    /**
     * Effective backend: test override → session lock → live config (outside a session).
     */
    public static Mode mode() {
        if (override != null) {
            return override;
        }
        Mode locked = sessionMode;
        if (locked != null) {
            return locked;
        }
        return resolveConfiguredMode();
    }

    public static boolean isVirtual() {
        return mode() == Mode.VIRTUAL;
    }

    public static boolean isLegacy() {
        return mode() == Mode.LEGACY;
    }

    public static boolean isSessionActive() {
        return sessionMode != null;
    }

    public static Mode sessionModeOrNull() {
        return sessionMode;
    }

    public static boolean sessionUsedLegacy() {
        return sessionUsedLegacy;
    }

    public static boolean isExportHold() {
        return exportHold;
    }

    /** Parse config / migration input; illegal or blank → VIRTUAL with optional warn. */
    public static Mode parseConfiguredMode(String raw) {
        return parseConfiguredMode(raw, true);
    }

    public static Mode parseConfiguredMode(String raw, boolean logIllegal) {
        if (raw == null || raw.isBlank()) {
            return Mode.VIRTUAL;
        }
        if (raw.equalsIgnoreCase("LEGACY")) {
            return Mode.LEGACY;
        }
        if (raw.equalsIgnoreCase("VIRTUAL")) {
            return Mode.VIRTUAL;
        }
        if (logIllegal) {
            LOGGER.warn("[SeasonBackend] illegal seasonBackend '{}' — falling back to VIRTUAL", raw);
        }
        return Mode.VIRTUAL;
    }

    /** Canonical config string for persistence. */
    public static String canonicalConfigValue(Mode mode) {
        return mode == Mode.LEGACY ? "LEGACY" : "VIRTUAL";
    }

    public static Mode resolveConfiguredMode() {
        try {
            return parseConfiguredMode(DirectorConfig.getConfig().debug.seasonBackend);
        } catch (Exception ignored) {
            // config may be uninitialized in unit tests
            return Mode.VIRTUAL;
        }
    }

    /**
     * Lock the effective backend for this Director session. Idempotent while already locked.
     * Clears leftover test overrides so they cannot pollute production (DIR-044-01).
     */
    public static synchronized void beginSession() {
        if (sessionMode != null) {
            return;
        }
        if (override != null) {
            LOGGER.warn("[SeasonBackend] clearing leftover test override {} before production session", override);
            override = null;
        }
        sessionMode = resolveConfiguredMode();
        if (sessionMode == Mode.LEGACY) {
            sessionUsedLegacy = true;
        }
        LOGGER.info("[SeasonBackend] session locked to {}", sessionMode);
    }

    /** Pin backend for video export (begins a session if Director had not already). */
    public static synchronized void holdForExport() {
        beginSession();
        exportHold = true;
    }

    public static synchronized void releaseExportHold() {
        exportHold = false;
    }

    /**
     * Record that LEGACY world ownership was taken this session so cleanup restores those
     * blocks even if the on-disk config later says VIRTUAL (DIR-044-01).
     */
    public static void noteLegacyWorldOwnership() {
        sessionUsedLegacy = true;
    }

    /**
     * End the session after season caches / LEGACY ownership have been cleared.
     * Does not clear test overrides (tests manage {@link #clearOverride} themselves).
     */
    public static synchronized void endSession() {
        Mode was = sessionMode;
        sessionMode = null;
        exportHold = false;
        sessionUsedLegacy = false;
        if (was != null) {
            LOGGER.info("[SeasonBackend] session ended (was {})", was);
        }
    }

    /** Debug/tests: force mode; null restores config / session mode. Forbidden to flip during export. */
    public static void setOverride(Mode mode) {
        if (exportHold && mode != null && mode != mode()) {
            throw new IllegalStateException("导出期间禁止切换季节后端");
        }
        Mode prev = mode();
        override = mode;
        if (mode != null && mode != prev) {
            LOGGER.info("[SeasonBackend] override {} -> {}", prev, mode);
        }
        if (mode == Mode.LEGACY) {
            sessionUsedLegacy = true;
        }
    }

    public static void clearOverride() {
        override = null;
    }

    /** Test helper: reset all session lock state. */
    static void resetSessionStateForTest() {
        override = null;
        sessionMode = null;
        sessionUsedLegacy = false;
        exportHold = false;
    }
}
