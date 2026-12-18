package com.director.client;

import org.slf4j.Logger;

/**
 * Client-scoped input restore that must outlive world disconnect.
 * Limited retries at safe lifecycle nodes — never every tick, never infinite.
 */
final class ClientInputRecovery {
    static final int MAX_ATTEMPTS = 3;

    private boolean pending;
    private int attempts;

    boolean isPending() {
        return pending;
    }

    int attempts() {
        return attempts;
    }

    void markFailed() {
        pending = true;
    }

    void clear() {
        pending = false;
        attempts = 0;
    }

    /**
     * @param sessionActive if true, skip — do not steal input ownership from a live edit session
     * @return true if recovered or nothing pending; false if still pending or abandoned
     */
    boolean tryRecover(boolean sessionActive, boolean directorScreenOpen, Runnable restore, Logger logger) {
        if (!pending) {
            return true;
        }
        if (sessionActive || directorScreenOpen) {
            return false;
        }
        if (attempts >= MAX_ATTEMPTS) {
            if (logger != null) {
                logger.warn("[Director] Client input recovery abandoned after {} attempts", MAX_ATTEMPTS);
            }
            clear();
            return false;
        }
        attempts++;
        int attemptNo = attempts;
        try {
            restore.run();
            clear();
            if (logger != null) {
                logger.info("[Director] Client input recovery succeeded on attempt {}", attemptNo);
            }
            return true;
        } catch (Exception e) {
            if (logger != null) {
                logger.warn("[Director] Client input recovery attempt {}/{} failed", attemptNo, MAX_ATTEMPTS, e);
            }
            if (attempts >= MAX_ATTEMPTS) {
                if (logger != null) {
                    logger.warn("[Director] Client input recovery abandoned after {} attempts", MAX_ATTEMPTS);
                }
                clear();
            }
            return false;
        }
    }
}
