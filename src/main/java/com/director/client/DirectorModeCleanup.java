package com.director.client;

import org.slf4j.Logger;

/**
 * Independent, idempotent cleanup steps for leaving director mode.
 * One step failing must not skip the others; callers retry while pending remains true.
 */
final class DirectorModeCleanup {
    @FunctionalInterface
    interface Step {
        void run() throws Exception;
    }

    record Result(boolean selectionOk, boolean inputOk, boolean seasonOk) {
        boolean allOk() {
            return selectionOk && inputOk && seasonOk;
        }
    }

    private DirectorModeCleanup() {}

    static Result run(Step selection, Step input, Step season, Logger logger) {
        boolean selectionOk = runStep("selection tool cleanup", selection, logger);
        boolean inputOk = runStep("input restore", input, logger);
        boolean seasonOk = runStep("season effects clear", season, logger);
        return new Result(selectionOk, inputOk, seasonOk);
    }

    private static boolean runStep(String name, Step step, Logger logger) {
        try {
            step.run();
            return true;
        } catch (Exception e) {
            if (logger != null) {
                logger.error("[Director] Failed during {}: will retry on next force deactivate", name, e);
            }
            return false;
        }
    }
}
