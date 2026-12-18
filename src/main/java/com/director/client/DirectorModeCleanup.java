package com.director.client;

import org.slf4j.Logger;

/**
 * Independent, idempotent cleanup steps for leaving director mode.
 * One step failing must not skip the others; callers retry only pending steps.
 */
final class DirectorModeCleanup {
    @FunctionalInterface
    interface Step {
        void run() throws Exception;
    }

    /** Which cleanup steps still need to succeed. */
    record Pending(boolean selection, boolean input, boolean season) {
        static Pending all() {
            return new Pending(true, true, true);
        }

        static Pending none() {
            return new Pending(false, false, false);
        }

        boolean any() {
            return selection || input || season;
        }

        Pending withoutSeason() {
            return new Pending(selection, input, false);
        }
    }

    record Result(boolean selectionOk, boolean inputOk, boolean seasonOk) {
        boolean allOk() {
            return selectionOk && inputOk && seasonOk;
        }

        /** Merge with previous pending: keep steps that were skipped-as-already-ok or just succeeded. */
        Pending nextPending(Pending attempted) {
            return new Pending(
                    attempted.selection && !selectionOk,
                    attempted.input && !inputOk,
                    attempted.season && !seasonOk);
        }
    }

    private DirectorModeCleanup() {}

    static Result run(Step selection, Step input, Step season, Logger logger) {
        return run(Pending.all(), selection, input, season, logger);
    }

    /**
     * Run only steps marked pending. Already-cleared steps are reported as ok without re-running.
     */
    static Result run(Pending pending, Step selection, Step input, Step season, Logger logger) {
        boolean selectionOk = !pending.selection || runStep("selection tool cleanup", selection, logger);
        boolean inputOk = !pending.input || runStep("input restore", input, logger);
        boolean seasonOk = !pending.season || runStep("season effects clear", season, logger);
        return new Result(selectionOk, inputOk, seasonOk);
    }

    private static boolean runStep(String name, Step step, Logger logger) {
        try {
            step.run();
            return true;
        } catch (Exception e) {
            if (logger != null) {
                logger.error("[Director] Failed during {}: will retry on next safe lifecycle point", name, e);
            }
            return false;
        }
    }
}
