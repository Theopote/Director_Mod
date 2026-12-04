package com.director.timeline.playback.block;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PerBlockEffectPlaybackTest {
    @Test void openingFramePrimesUnarmedStartsAndDoesNotSweepTheMiddle() {
        assertTrue(TimelineClipBlockController.shouldPrimePerBlockEffects(0, 0.05f, 0, false));
        assertFalse(TimelineClipBlockController.shouldPrimePerBlockEffects(5, 5.05f, 0, false));
        assertFalse(TimelineClipBlockController.shouldPrimePerBlockEffects(0, 0.05f, 0, true));
        assertTrue(TimelineClipBlockController.shouldPrimePerBlockEffects(0.9f, 1.1f, 1, true));
        assertFalse(TimelineClipBlockController.shouldPrimePerBlockEffects(Float.NaN, 0.05f, 0, false));
    }

    @Test void instantOpeningSamplesTheCollapsedWindowAndALiveWindowDoesNot() {
        assertTrue(TimelineClipBlockController.shouldSampleEffectEdge(0, 0.05f, 0, true, true));
        assertFalse(TimelineClipBlockController.shouldSampleEffectEdge(0, 0.05f, 2, false, true));
        assertFalse(TimelineClipBlockController.shouldSampleEffectEdge(5, 5.05f, 0, true, false));
        assertFalse(TimelineClipBlockController.shouldSampleEffectEdge(Float.NaN, 0.05f, 0, true, true));
    }

    @Test void primeRunsOnlyOnTheVisitThatAlsoSamples() {
        var skipped = TimelineClipBlockController.effectSamplePlan(0, 0, 0, 0, false, false, false);
        assertFalse(skipped.prime());
        assertFalse(skipped.edge());

        var hiddenInstant = TimelineClipBlockController.effectSamplePlan(0, 0.05f, 0, 0, true, false, false);
        assertTrue(hiddenInstant.prime());
        assertTrue(hiddenInstant.edge());

        var visibleInstant = TimelineClipBlockController.effectSamplePlan(0, 0, 0, 0, true, false, true);
        assertTrue(visibleInstant.prime());
        assertFalse(visibleInstant.edge());

        var inWindow = TimelineClipBlockController.effectSamplePlan(0, 0.05f, 0, 2, false, false, true);
        assertTrue(inWindow.prime());
        assertFalse(inWindow.edge());
    }
}
