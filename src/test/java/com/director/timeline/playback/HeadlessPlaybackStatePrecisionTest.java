package com.director.timeline.playback;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-027-03: Headless clock capture/restore must keep double authority. */
class HeadlessPlaybackStatePrecisionTest {

    @Test
    void captureAndRestorePreservesExactDoublePlayhead() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(100f);
        double precise = 1.0 / 3.0;
        model.setCurrentTimePrecise(precise);
        model.setPlaying(true);
        model.setScrubbing(false);

        var state = TimelinePlaybackSampler.HeadlessPlaybackState.captureAndSuspend(model);
        assertFalse(model.isPlaying());
        assertFalse(model.isScrubbing());

        model.setCurrentTimePrecise(20.125);
        model.setScrubbing(true);
        state.restore(model);

        assertEquals(precise, model.getCurrentTimePrecise(), 0.0);
        assertTrue(model.isPlaying());
        assertFalse(model.isScrubbing());
    }

    @Test
    void floatCaptureWouldHaveLostPrecisionForThird() {
        double precise = 1.0 / 3.0;
        float narrowed = (float) precise;
        assertNotEquals(precise, (double) narrowed, 0.0);
    }
}
