package com.director.timeline.playback;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.2: play/pause/stop/seek/loop and finite time-input guards. */
class TimelinePlaybackControlTest {

    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(model);
    }

    @AfterEach
    void tearDown() {
        model.setPlaying(false);
        model.setScrubbing(false);
        orchestrator.bindModel(null);
    }

    @Test
    void nonFiniteSpeedDurationFrameRateAndTimeAreRejected() {
        model.setPlaybackSpeed(2f);
        model.setDuration(12f);
        model.setFrameRate(60f);
        model.setCurrentTime(3f);

        model.setPlaybackSpeed(Float.NaN);
        model.setPlaybackSpeed(Float.POSITIVE_INFINITY);
        model.setDuration(Float.NaN);
        model.setFrameRate(Float.NEGATIVE_INFINITY);
        model.setCurrentTime(Float.NaN);
        model.setInPoint(Float.NaN);
        model.setOutPoint(Float.POSITIVE_INFINITY);

        assertEquals(2f, model.getPlaybackSpeed(), 1e-5f);
        assertEquals(12f, model.getDuration(), 1e-5f);
        assertEquals(60f, model.getFrameRate(), 1e-5f);
        assertEquals(3f, model.getCurrentTime(), 1e-5f);
        assertFalse(model.hasInPoint());
        assertFalse(model.hasOutPoint());
    }

    @Test
    void nanDeltaDoesNotAdvanceOrPolluteTime() {
        model.setCurrentTime(1f);
        model.setPlaying(true);
        orchestrator.tick(Float.NaN);
        orchestrator.tick(Float.POSITIVE_INFINITY);
        assertEquals(1f, model.getCurrentTime(), 1e-5f);
        assertTrue(Float.isFinite(model.getCurrentTime()));
    }

    @Test
    void playingClearsScrubbingAndScrubbingStopsPlaying() {
        model.setScrubbing(true);
        assertFalse(model.isPlaying());
        model.setPlaying(true);
        assertTrue(model.isPlaying());
        assertFalse(model.isScrubbing());

        model.setScrubbing(true);
        assertFalse(model.isPlaying());
        assertTrue(model.isScrubbing());
    }

    @Test
    void pauseDoesNotAdvanceAndResumeIgnoresPausedGap() {
        model.setCurrentTime(2f);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertEquals(2.1f, model.getCurrentTime(), 1e-4f);
        model.setPlaying(false);
        orchestrator.tick(5f);
        assertEquals(2.1f, model.getCurrentTime(), 1e-4f);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertEquals(2.2f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void naturalEndStopsAtOutPointWithFinalTimeCommitted() {
        model.setInPoint(0f);
        model.setOutPoint(1f);
        model.setCurrentTime(0.95f);
        model.setLoopEnabled(false);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertFalse(model.isPlaying());
        assertEquals(1f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void seekDoesNotAdvanceLikePlaybackWindow() {
        model.setCurrentTime(1f);
        long seekBefore = model.getAudioSeekRevision();
        model.setPlaying(false);
        model.setCurrentTime(5f);
        assertTrue(model.getAudioSeekRevision() > seekBefore);
        float time = model.getCurrentTime();
        orchestrator.tick(0.2f);
        assertEquals(time, model.getCurrentTime(), 1e-5f);
    }

    @Test
    void equalInOutDisablesLoopAndStopsAtBoundary() {
        model.setInPoint(2f);
        model.setOutPoint(2f);
        assertEquals(0f, model.getPlaybackRangeEnd() - model.getPlaybackRangeStart(), 1e-6f);
        model.setCurrentTime(2f);
        model.setLoopEnabled(true);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertFalse(model.isPlaying());
        assertEquals(2f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void singleLoopWrapsToRangeStart() {
        model.setInPoint(0f);
        model.setOutPoint(1f);
        model.setLoopEnabled(true);
        model.setCurrentTime(0.95f);
        model.setPlaying(true);
        // Orchestrator clamps delta to 0.1s; 0.95+0.1 lands on/past Out and must wrap same frame.
        orchestrator.tick(0.1f);
        assertTrue(model.isPlaying());
        assertEquals(0.05f, model.getCurrentTime(), 1e-3f);
    }

    @Test
    void tinyLoopIntervalDoesNotHangOnWrapStorm() {
        model.setDuration(20f);
        model.setInPoint(0f);
        model.setOutPoint(0.0005f); // below MIN_LOOP_LENGTH → stop instead of wrap storm
        model.setLoopEnabled(true);
        model.setCurrentTime(0f);
        model.setPlaybackSpeed(8f);
        model.setPlaying(true);
        long start = System.nanoTime();
        orchestrator.tick(0.1f);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertTrue(elapsedMs < 1000, "loop wrap must finish quickly");
        assertTrue(Float.isFinite(model.getCurrentTime()));
    }

    @Test
    void tickTakeStopsAtOutWithoutRequiringSavedLoopOff() {
        model.setInPoint(0f);
        model.setOutPoint(0.5f);
        model.setLoopEnabled(true); // saved preference stays true
        model.setCurrentTime(0.45f);
        model.setPlaying(true);
        orchestrator.tickTake(0.1f); // lands on Out; allowLoop=false must stop
        assertTrue(model.isLoopEnabled());
        assertEquals(0.5f, model.getCurrentTime(), 1e-4f);
        assertFalse(model.isPlaying());
    }

    @Test
    void rebindingModelClearsPlayingClock() {
        model.setPlaying(true);
        model.setCurrentTime(4f);
        var other = new TimelineModel(new TimelineViewportState(), false);
        other.setSuppressPersistenceWrites(true);
        other.setCurrentTime(8f);
        orchestrator.bindModel(other);
        assertFalse(other.isPlaying());
        float frozen = model.getCurrentTime();
        orchestrator.tick(0.25f);
        assertEquals(frozen, model.getCurrentTime(), 1e-5f);
    }

    @Test
    void exactIntegerLoopCyclesLandOnInNotOut() {
        model.setInPoint(1f);
        model.setOutPoint(2f);
        model.setLoopEnabled(true);
        model.setCurrentTime(1.9f);
        model.setPlaying(true);
        // 1.9 + 0.1 = 2.0 → remaining exactly one cycle after crossing Out → must snap to In.
        orchestrator.tick(0.1f);
        assertTrue(model.isPlaying());
        assertEquals(1f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void rangeSeekDoesNotEmitGapAsPlaybackWindow() throws Exception {
        model.setInPoint(5f);
        model.setOutPoint(10f);
        model.setCurrentTime(2f); // outside; setInPoint would seek, but simulate orphaned playhead
        model.setPlaying(true);
        long seekBefore = model.getAudioSeekRevision();
        var advance = PlaybackOrchestrator.class.getDeclaredMethod("advanceTime", float.class, boolean.class);
        advance.setAccessible(true);
        @SuppressWarnings("unchecked")
        var windows = (java.util.List<?>) advance.invoke(orchestrator, 0.05f, true);
        assertEquals(5f, model.getCurrentTime(), 1e-4f);
        assertTrue(windows.isEmpty(), "seek-only frame must not emit a playback window");
        assertTrue(model.getAudioSeekRevision() > seekBefore, "outside-range correction must seek");

        // Next frame resumes normal advancement from the corrected playhead.
        @SuppressWarnings("unchecked")
        var next = (java.util.List<?>) advance.invoke(orchestrator, 0.1f, true);
        assertEquals(5.1f, model.getCurrentTime(), 1e-4f);
        assertEquals(1, next.size(), "normal advance after seek must emit its own window");
    }

    @Test
    void exactLoopLandingEmitsIncludeStartWindowAtIn() throws Exception {
        model.setInPoint(1f);
        model.setOutPoint(2f);
        model.setLoopEnabled(true);
        model.setCurrentTime(1.9f);
        model.setPlaying(true);
        var advance = PlaybackOrchestrator.class.getDeclaredMethod("advanceTime", float.class, boolean.class);
        advance.setAccessible(true);
        @SuppressWarnings("unchecked")
        var windows = (java.util.List<com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow>)
                advance.invoke(orchestrator, 0.1f, true);
        assertEquals(1f, model.getCurrentTime(), 1e-4f);
        assertFalse(windows.isEmpty());
        var last = windows.getLast();
        assertEquals(1f, last.from(), 1e-4f);
        assertEquals(1f, last.to(), 1e-4f);
        assertTrue(last.loopStart(), "exact cycle must land with includeStart at In");
    }

    @Test
    void wrapBudgetExceededStopsInsteadOfSilentEventFold() {
        model.setInPoint(0f);
        model.setOutPoint(0.002f); // above MIN_LOOP_LENGTH, many wraps at 8x / 0.1s
        model.setLoopEnabled(true);
        model.setPlaybackSpeed(8f);
        model.setCurrentTime(0f);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertFalse(model.isPlaying(), "budget exceed must degrade by stopping");
        assertTrue(model.getCurrentTime() >= 0f && model.getCurrentTime() < 0.002f + 1e-4f);
    }
}
