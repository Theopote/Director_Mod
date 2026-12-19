package com.director.timeline.playback;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * DIR-027-04: HEADLESS restores clock + transport only.
 * <p>
 * Production call graph: {@code sampleWorldHeadless} / {@code PlaybackOrchestrator.sampleHeadless}
 * have no callers outside their definitions. Contract is documented here so a future caller
 * cannot assume world continuous-state rollback.
 */
class HeadlessSamplingRestoreTest {

    @Test
    void headlessStateDoesNotClaimWorldRollback() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(60f);
        model.setCurrentTimePrecise(5.0);
        model.setPlaying(false);

        var state = TimelinePlaybackSampler.HeadlessPlaybackState.captureAndSuspend(model);
        // Simulate temporary query time; subsystems would mutate world if a model were bound.
        model.setCurrentTimePrecise(20.0);
        state.restore(model);

        assertEquals(5.0, model.getCurrentTimePrecise(), 0.0);
        assertFalse(model.isPlaying());
        // World continuous state (actors/weather/season/lights/blocks) is intentionally
        // outside this record — callers must re-sample at the restored playhead if needed.
        assertEquals(3, TimelinePlaybackSampler.HeadlessPlaybackState.class.getRecordComponents().length);
    }

    @Test
    void headlessAndExportContextsRemainDistinct() {
        assertEquals(TimelineSamplingContext.Mode.HEADLESS, TimelineSamplingContext.HEADLESS.mode());
        assertEquals(TimelineSamplingContext.Mode.EXPORT, TimelineSamplingContext.EXPORT.mode());
        assertNotSame(TimelineSamplingContext.HEADLESS, TimelineSamplingContext.EXPORT);
    }
}
