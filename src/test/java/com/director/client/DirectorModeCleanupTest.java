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
    void selectiveRetrySkipsAlreadySuccessfulSteps() {
        AtomicInteger selection = new AtomicInteger();
        AtomicInteger input = new AtomicInteger();
        AtomicInteger season = new AtomicInteger();

        DirectorModeCleanup.Pending onlyInput = new DirectorModeCleanup.Pending(false, true, false);
        DirectorModeCleanup.Result result = DirectorModeCleanup.run(
                onlyInput,
                selection::incrementAndGet,
                () -> {
                    throw new RuntimeException("input still failing");
                },
                season::incrementAndGet,
                null);

        assertEquals(0, selection.get());
        assertEquals(0, season.get());
        assertFalse(result.inputOk());
        assertTrue(result.selectionOk());
        assertTrue(result.seasonOk());

        DirectorModeCleanup.Pending next = result.nextPending(onlyInput);
        assertFalse(next.selection());
        assertTrue(next.input());
        assertFalse(next.season());
    }

    @Test
    void activateHandoffDoesNotDiscardPending() {
        DirectorModeCleanup.Pending pending = new DirectorModeCleanup.Pending(false, true, false);
        DirectorModeCleanup.Result retry = DirectorModeCleanup.run(
                pending,
                () -> {},
                () -> {
                    throw new IllegalStateException("input still broken");
                },
                () -> {},
                null);
        DirectorModeCleanup.Pending after = retry.nextPending(pending);
        assertTrue(after.any());
        assertTrue(after.input());
        // activate may proceed but must keep this pending — not clear to none()
        assertNotEquals(DirectorModeCleanup.Pending.none(), after);
    }

    @Test
    void disconnectAbandonsSeasonPending() {
        DirectorModeCleanup.Pending pending = DirectorModeCleanup.Pending.all();
        DirectorModeCleanup.Pending withoutSeason = pending.withoutSeason();
        assertTrue(withoutSeason.selection());
        assertTrue(withoutSeason.input());
        assertFalse(withoutSeason.season());
    }

    @Test
    void retryCanSucceedAfterTransientFailure() {
        AtomicInteger attempts = new AtomicInteger();
        DirectorModeCleanup.Step flaky = () -> {
            if (attempts.getAndIncrement() == 0) {
                throw new IllegalStateException("first fail");
            }
        };

        DirectorModeCleanup.Pending all = DirectorModeCleanup.Pending.all();
        DirectorModeCleanup.Result first = DirectorModeCleanup.run(all, flaky, () -> {}, () -> {}, null);
        assertFalse(first.allOk());
        DirectorModeCleanup.Pending next = first.nextPending(all);

        DirectorModeCleanup.Result second = DirectorModeCleanup.run(next, flaky, () -> {}, () -> {}, null);
        assertTrue(second.allOk());
        assertFalse(second.nextPending(next).any());
        assertEquals(2, attempts.get());
    }
}
