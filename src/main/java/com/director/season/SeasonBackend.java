package com.director.season;

import com.director.config.DirectorConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Season presentation backend (DIR-038 / DIR-044 / DIR-045).
 *
 * <ul>
 *   <li>{@link Mode#VIRTUAL} — non-destructive overlays; default for new installs.</li>
 *   <li>{@link Mode#LEGACY} — client world snow/ice writes; debug / compatibility fallback only.</li>
 * </ul>
 *
 * <p>Effective mode is session-locked while Director owns a season session. Test
 * {@link #setOverride}/{@link #clearOverride} share one synchronized gate that compares
 * effective mode before/after so export hold cannot be bypassed with {@code null} (DIR-045-01).</p>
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
    /** Export hold: backend must stay stable through capture and restore (DIR-045-04). */
    private static volatile boolean exportHold;

    private SeasonBackend() {}

    /**
     * Effective backend: test override → session lock → live config (outside a session).
     * Reads volatiles; mutations go through synchronized methods (DIR-045-01).
     */
    public static Mode mode() {
        return effectiveMode(override, sessionMode);
    }

    static Mode effectiveMode(Mode overrideValue, Mode sessionValue) {
        if (overrideValue != null) {
            return overrideValue;
        }
        if (sessionValue != null) {
            return sessionValue;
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
            Mode before = effectiveMode(override, null);
            Mode after = effectiveMode(null, null);
            if (exportHold && before != after) {
                throw new IllegalStateException("导出期间禁止切换季节后端");
            }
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

    /** Idempotent; safe from all export failure paths (DIR-045-04). */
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
     * End the session after season ownership restore succeeded.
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

    /** Debug/tests: force mode; null clears override. Unified with {@link #clearOverride()}. */
    public static synchronized void setOverride(Mode mode) {
        applyOverride(mode);
    }

    /** Clears test override; blocked during export when it would change effective mode. */
    public static synchronized void clearOverride() {
        applyOverride(null);
    }

    /**
     * DIR-045-01: single gate for override mutations. Compares effective backend before/after;
     * export hold rejects any change including {@code setOverride(null)} / {@code clearOverride()}.
     */
    private static void applyOverride(Mode nextOverride) {
        Mode before = effectiveMode(override, sessionMode);
        Mode after = effectiveMode(nextOverride, sessionMode);
        if (exportHold && before != after) {
            throw new IllegalStateException("导出期间禁止切换季节后端");
        }
        if (nextOverride != null && nextOverride != before) {
            LOGGER.info("[SeasonBackend] override {} -> {}", before, nextOverride);
        } else if (override != null && nextOverride == null && before != after) {
            LOGGER.info("[SeasonBackend] override cleared ({} -> {})", before, after);
        }
        override = nextOverride;
        if (nextOverride == Mode.LEGACY) {
            sessionUsedLegacy = true;
        }
    }

    /** Test helper: reset all session lock state. */
    static void resetSessionStateForTest() {
        override = null;
        sessionMode = null;
        sessionUsedLegacy = false;
        exportHold = false;
    }
}
