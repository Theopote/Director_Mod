package com.director.season;

import com.director.config.DirectorConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DIR-038: experimental season presentation backend.
 * LEGACY writes client world snow/ice blocks; VIRTUAL renders overlays without BlockState writes.
 */
public final class SeasonBackend {
    private static final Logger LOGGER = LoggerFactory.getLogger(SeasonBackend.class);

    public enum Mode {
        LEGACY,
        VIRTUAL
    }

    private static volatile Mode override;

    private SeasonBackend() {}

    public static Mode mode() {
        if (override != null) {
            return override;
        }
        try {
            String raw = DirectorConfig.getConfig().debug.seasonBackend;
            if (raw != null && raw.equalsIgnoreCase("VIRTUAL")) {
                return Mode.VIRTUAL;
            }
        } catch (Exception ignored) {
            // config may be uninitialized in unit tests
        }
        return Mode.LEGACY;
    }

    public static boolean isVirtual() {
        return mode() == Mode.VIRTUAL;
    }

    public static boolean isLegacy() {
        return mode() == Mode.LEGACY;
    }

    /** Debug/tests: force mode; null restores config-driven mode. */
    public static void setOverride(Mode mode) {
        Mode prev = mode();
        override = mode;
        if (mode != null && mode != prev) {
            LOGGER.info("[SeasonBackend] override {} -> {}", prev, mode);
        }
    }

    public static void clearOverride() {
        override = null;
    }
}
