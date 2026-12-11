package com.director.export.video;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Wait on the export worker only, with a fixed deadline and prompt cancellation polling. */
final class ExportCaptureWait {
    static <T> T await(CompletableFuture<T> result, long timeoutNanos, Runnable checkCanceled, Runnable notifyWaiting)
            throws ExecutionException, InterruptedException, TimeoutException {
        long started = System.nanoTime(), lastNotice = started;
        boolean first = true;
        while (true) {
            checkCanceled.run();
            long now = System.nanoTime();
            long remaining = timeoutNanos - (now - started);
            if (remaining <= 0) throw new TimeoutException();
            if (first || now - lastNotice >= TimeUnit.SECONDS.toNanos(1)) {
                notifyWaiting.run();
                lastNotice = now;
                first = false;
            }
            try { return result.get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(100)), TimeUnit.NANOSECONDS); }
            catch (TimeoutException polling) {
                if (System.nanoTime() - started >= timeoutNanos) throw polling;
            }
        }
    }
}
