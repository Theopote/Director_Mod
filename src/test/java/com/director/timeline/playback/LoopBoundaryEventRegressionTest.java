package com.director.timeline.playback;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-027-05: loop boundary splits into Out-tail + In-head event windows. */
class LoopBoundaryEventRegressionTest {

    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(30f);
        orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(model);
    }

    @AfterEach
    void tearDown() {
        model.setPlaying(false);
        orchestrator.bindModel(null);
    }

    @SuppressWarnings("unchecked")
    private List<PlaybackWindow> advance(float delta) throws Exception {
        var method = PlaybackOrchestrator.class.getDeclaredMethod("advanceTime", float.class, boolean.class);
        method.setAccessible(true);
        return (List<PlaybackWindow>) method.invoke(orchestrator, delta, true);
    }

    @Test
    void singleLoopEmitsOutTailThenInHeadWindows() throws Exception {
        model.setInPoint(2f);
        model.setOutPoint(10f);
        model.setLoopEnabled(true);
        model.setCurrentTimePrecise(9.8);
        model.setPlaying(true);

        var windows = advance(0.5f);
        assertEquals(2.3, model.getCurrentTimePrecise(), 1e-5);
        assertEquals(2, windows.size());

        var outTail = windows.get(0);
        assertEquals(9.8f, outTail.from(), 1e-4f);
        assertEquals(10f, outTail.to(), 1e-4f);
        assertFalse(outTail.loopStart());

        var inHead = windows.get(1);
        assertEquals(2f, inHead.from(), 1e-4f);
        assertEquals(2.3f, inHead.to(), 1e-4f);
        assertTrue(inHead.loopStart());
    }

    @Test
    void exactOutLandingWrapsWithZeroLengthInWindow() throws Exception {
        model.setInPoint(2f);
        model.setOutPoint(10f);
        model.setLoopEnabled(true);
        model.setCurrentTimePrecise(9.9);
        model.setPlaying(true);

        var windows = advance(0.1f);
        assertEquals(2.0, model.getCurrentTimePrecise(), 1e-5);
        assertFalse(windows.isEmpty());
        var last = windows.getLast();
        assertEquals(2f, last.from(), 1e-4f);
        assertEquals(2f, last.to(), 1e-4f);
        assertTrue(last.loopStart());
    }

    @Test
    void floatNeighborhoodAroundOutStillWrapsOnce() throws Exception {
        model.setInPoint(0f);
        model.setOutPoint(5f);
        model.setLoopEnabled(true);
        model.setCurrentTimePrecise(Math.nextDown(5.0));
        model.setPlaying(true);

        var windows = advance(0.05f);
        assertTrue(model.getCurrentTimePrecise() < 5.0);
        assertTrue(model.isPlaying());
        assertFalse(windows.isEmpty());
        assertTrue(windows.stream().anyMatch(PlaybackWindow::loopStart));
    }

    @Test
    void takeModeDoesNotLoopAcrossOut() {
        model.setInPoint(0f);
        model.setOutPoint(1f);
        model.setLoopEnabled(true);
        model.setCurrentTime(0.95f);
        model.setPlaying(true);
        orchestrator.tickTake(0.1f);
        assertFalse(model.isPlaying());
        assertEquals(1f, model.getCurrentTime(), 1e-4f);
        assertTrue(model.isLoopEnabled());
    }
}
