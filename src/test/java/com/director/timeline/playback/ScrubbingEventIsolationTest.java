package com.director.timeline.playback;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-027-06: Seek/scrub updates continuous state without bulk discrete event fire. */
class ScrubbingEventIsolationTest {

    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(60f);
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
    void seekBumpsEventRevisionWithoutEmittingPlaybackWindows() throws Exception {
        model.setPlaying(false);
        model.setCurrentTimePrecise(5.0);
        long before = model.getEventSeekRevision();

        model.setScrubbing(true);
        model.setCurrentTimePrecise(30.0);
        model.setScrubbing(false);

        assertTrue(model.getEventSeekRevision() > before);
        assertEquals(30.0, model.getCurrentTimePrecise(), 0.0);

        var advance = PlaybackOrchestrator.class.getDeclaredMethod("advanceTime", float.class, boolean.class);
        advance.setAccessible(true);
        // Paused: tick must not invent windows; seek already bumped revision for consumers.
        orchestrator.tick(0.2f);
        assertEquals(30.0, model.getCurrentTimePrecise(), 0.0);
    }

    @Test
    void reverseAndForwardSeekDoNotBatchActorActionEventsViaSnapshot() {
        var track = new TimelineTrack("actor", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();
        payload.addClip(new EntitySpawnClip("spawn", 0, 40));
        payload.addClip(new EntityActionClip("wave", 10, 12));
        payload.addClip(new EntityActionClip("clap", 20, 22));
        model.addTrack(track);

        var sampler = new EntityClipSampler(payload);
        // Snapshot is seek-safe: no discrete action events for any jump order.
        assertTrue(sampler.sampleSnapshot(5f).actionEvents.isEmpty());
        assertTrue(sampler.sampleSnapshot(30f).actionEvents.isEmpty());
        assertTrue(sampler.sampleSnapshot(5f).actionEvents.isEmpty());
        assertTrue(sampler.sampleSnapshot(15f).actionEvents.isEmpty());
        assertTrue(sampler.sampleSnapshot(15f).active);
    }

    @Test
    void scrubThenPlayUsesFreshSeekRevision() {
        model.setCurrentTimePrecise(5.0);
        model.setScrubbing(true);
        model.setCurrentTimePrecise(12.0);
        long scrubRev = model.getEventSeekRevision();
        model.setScrubbing(false);
        model.setPlaying(true);
        assertEquals(scrubRev, model.getEventSeekRevision());
        assertTrue(model.isPlaying());
        assertFalse(model.isScrubbing());
    }
}
