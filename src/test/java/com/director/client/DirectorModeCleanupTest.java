package com.director.client;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DirectorModeCleanupTest {

    @Test
    void allStepsRunWhenNoneFail() {
        List<String> order = new ArrayList<>();
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                () -> order.add("selection"),
                () -> order.add("input"),
                () -> order.add("season"),
                LoggerFactory.getLogger(DirectorModeCleanupTest.class));

        assertTrue(result.allOk());
        assertEquals(List.of("selection", "input", "season"), order);
    }

    @Test
    void selectionFailureDoesNotSkipLaterSteps() {
        AtomicInteger input = new AtomicInteger();
        AtomicInteger season = new AtomicInteger();
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                () -> {
                    throw new IllegalStateException("selection boom");
                },
                input::incrementAndGet,
                season::incrementAndGet,
                LoggerFactory.getLogger(DirectorModeCleanupTest.class));

        assertFalse(result.selectionOk());
        assertTrue(result.inputOk());
        assertTrue(result.seasonOk());
        assertFalse(result.allOk());
        assertEquals(1, input.get());
        assertEquals(1, season.get());
    }

    @Test
    void inputFailureStillRunsSeason() {
        AtomicInteger season = new AtomicInteger();
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                () -> {},
                () -> {
                    throw new RuntimeException("input boom");
                },
                season::incrementAndGet,
                null);

        assertTrue(result.selectionOk());
        assertFalse(result.inputOk());
        assertTrue(result.seasonOk());
        assertEquals(1, season.get());
    }

    @Test
    void retryCanSucceedAfterTransientFailure() {
        AtomicInteger attempts = new AtomicInteger();
        DirectorModeCleanup.Step flaky = () -> {
            if (attempts.getAndIncrement() == 0) {
                throw new IllegalStateException("first fail");
            }
        };

        DirectorModeCleanup.Result first = DirectorModeCleanup.run(
                flaky, () -> {}, () -> {}, null);
        assertFalse(first.allOk());

        DirectorModeCleanup.Result second = DirectorModeCleanup.run(
                flaky, () -> {}, () -> {}, null);
        assertTrue(second.allOk());
        assertEquals(2, attempts.get());
    }
}
