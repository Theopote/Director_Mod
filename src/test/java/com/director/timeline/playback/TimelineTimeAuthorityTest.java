package com.director.timeline.playback;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.1: production-path time authority, advancement, boundaries, and isolation. */
class TimelineTimeAuthorityTest {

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
        orchestrator.bindModel(null);
    }

    @Test
    void initialProjectTimeIsZeroAndFinite() {
        assertEquals(0f, model.getCurrentTime());
        assertFalse(model.isPlaying());
        assertEquals(1f, model.getPlaybackSpeed());
    }

    @Test
    void advancePlaybackTimeDoesNotBumpAudioSeekRevision() {
        model.setCurrentTime(1f);
        long seek = model.getAudioSeekRevision();
        model.advancePlaybackTime(1.5f);
        assertEquals(1.5f, model.getCurrentTime(), 1e-5f);
        assertEquals(seek, model.getAudioSeekRevision());
    }

    @Test
    void editorSeekBumpsAudioSeekRevision() {
        long before = model.getAudioSeekRevision();
        model.setCurrentTime(2f);
        assertTrue(model.getAudioSeekRevision() > before);
    }

    @Test
    void currentTimeClampsToDurationAndRejectsNegativeViaClamp() {
        model.setDuration(5f);
        model.setCurrentTime(100f);
        assertEquals(5f, model.getCurrentTime());
        model.setCurrentTime(-3f);
        assertEquals(0f, model.getCurrentTime());
    }

    @Test
    void pauseDoesNotAdvanceProjectTime() {
        model.setCurrentTime(1f);
        model.setPlaying(false);
        float before = model.getCurrentTime();
        orchestrator.tick(0.25f);
        assertEquals(before, model.getCurrentTime());
    }

    @Test
    void playingAdvancesByDeltaTimesSpeed() {
        model.setCurrentTime(1f);
        model.setPlaybackSpeed(2f);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertEquals(1.2f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void equalElapsedTimeAtDifferentStepSizesReachesSameTime() {
        model.setCurrentTime(0f);
        model.setPlaybackSpeed(1f);
        model.setPlaying(true);
        for (int i = 0; i < 10; i++) {
            orchestrator.tick(0.05f);
        }
        float coarse = model.getCurrentTime();

        model.setCurrentTime(0f);
        model.setPlaying(true);
        for (int i = 0; i < 50; i++) {
            orchestrator.tick(0.01f);
        }
        assertEquals(coarse, model.getCurrentTime(), 1e-4f);
        assertEquals(0.5f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void oversizedDeltaIsClampedByOrchestrator() {
        model.setCurrentTime(0f);
        model.setPlaying(true);
        orchestrator.tick(5f); // MAX_DELTA_SECONDS = 0.1
        assertEquals(0.1f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void resumeAfterPauseDoesNotApplyPausedGap() {
        model.setCurrentTime(1f);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertEquals(1.1f, model.getCurrentTime(), 1e-4f);
        model.setPlaying(false);
        orchestrator.tick(10f); // paused: subsystems only
        assertEquals(1.1f, model.getCurrentTime(), 1e-4f);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertEquals(1.2f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void playbackSpeedChangeAffectsSubsequentAdvancementOnly() {
        model.setCurrentTime(0f);
        model.setPlaybackSpeed(1f);
        model.setPlaying(true);
        orchestrator.tick(0.1f);
        assertEquals(0.1f, model.getCurrentTime(), 1e-4f);
        model.setPlaybackSpeed(3f);
        orchestrator.tick(0.1f);
        assertEquals(0.4f, model.getCurrentTime(), 1e-4f);
    }

    @Test
    void entityClipSourceTimeAppliesStartAndOffsetOnce() {
        var clip = new EntitySpawnClip("spawn", 2f, 5f);
        clip.setSourceClock(1.5f, null);
        assertEquals(1.5f, clip.sourceTime(2f), 1e-5f);   // at start: offset only
        assertEquals(2.5f, clip.sourceTime(3f), 1e-5f);   // local 1 + offset 1.5
        assertEquals(1.5f, clip.sourceTime(2f), 1e-5f);   // repeat eval stable
    }

    @Test
    void timelineClipUsesClosedInterval() {
        var clip = new TimelineClip("cue", 1f, 3f, 0);
        assertTrue(clip.containsTime(1f));
        assertTrue(clip.containsTime(3f));
        assertFalse(clip.containsTime(0.999f));
        assertFalse(clip.containsTime(3.001f));
    }

    @Test
    void cameraPathClipUsesHalfOpenInterval() {
        var path = new DollyPathClip("dolly", 1f, 3f);
        assertTrue(path.isActiveAt(1f));
        assertTrue(path.isActiveAt(2.999f));
        assertFalse(path.isActiveAt(3f));
    }

    @Test
    void adjacentTimelineClipsShareClosedEndpoint() {
        var a = new TimelineClip("a", 0f, 2f, 0);
        var b = new TimelineClip("b", 2f, 4f, 0);
        assertTrue(a.containsTime(2f));
        assertTrue(b.containsTime(2f)); // closed-closed overlap at joint; last-wins is sampler policy
    }

    @Test
    void minimumLengthClipStillContainsStartAndExpandedEnd() throws Exception {
        // Production TimelineClip enforces MINIMUM_LENGTH (0.05s); zero-length input expands.
        var clip = new TimelineClip("instant", 1.5f, 1.5f, 0);
        assertTrue(clip.containsTime(1.5f));
        assertTrue(clip.containsTime(1.55f));
        assertEquals(0.05f, clip.getLength(), 1e-5f);
    }

    @Test
    void resetInMemoryClearsClockState() throws Exception {
        model.setCurrentTime(7f);
        model.setPlaybackSpeed(2f);
        model.setPlaying(true);
        model.setLoopEnabled(true);
        var reset = TimelineModel.class.getDeclaredMethod("resetInMemoryToDefaults");
        reset.setAccessible(true);
        reset.invoke(model);
        assertEquals(0f, model.getCurrentTime());
        assertEquals(1f, model.getPlaybackSpeed());
        assertFalse(model.isPlaying());
        assertFalse(model.isLoopEnabled());
    }

    @Test
    void reboundModelStopsPlayingClock() {
        model.setPlaying(true);
        model.setCurrentTime(3f);
        var other = new TimelineModel(new TimelineViewportState(), false);
        other.setSuppressPersistenceWrites(true);
        other.setCurrentTime(9f);
        orchestrator.bindModel(other);
        assertFalse(other.isPlaying());
        assertEquals(9f, other.getCurrentTime());
        // Previous model is no longer advanced by the orchestrator.
        float previous = model.getCurrentTime();
        orchestrator.tick(0.2f);
        assertEquals(previous, model.getCurrentTime());
    }
}
