package com.director.export.video;

import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ExportCaptureWaitTest {
    @Test void missingChunksOrStoppedRenderingReachAFixedDeadline() {
        var pending = new CompletableFuture<String>();
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () ->
                assertThrows(TimeoutException.class, () -> ExportCaptureWait.await(pending,
                        TimeUnit.MILLISECONDS.toNanos(20), () -> {}, () -> {})));
    }

    @Test void cancellationIsPolledWhileNoWorldFramesArrive() {
        var polls = new AtomicInteger();
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () ->
                assertThrows(CancellationException.class, () -> ExportCaptureWait.await(new CompletableFuture<>(),
                        TimeUnit.MINUTES.toNanos(5), () -> {
                            if (polls.incrementAndGet() == 2) throw new CancellationException();
                        }, () -> {})));
    }

    @Test void renderFailureIsPropagatedWithoutWaitingForTimeout() {
        var failure = new IllegalStateException("world unloaded");
        var pending = CompletableFuture.failedFuture(failure);
        var thrown = assertThrows(ExecutionException.class, () -> ExportCaptureWait.await(pending,
                TimeUnit.SECONDS.toNanos(60), () -> {}, () -> {}));
        assertSame(failure, thrown.getCause());
    }
}
