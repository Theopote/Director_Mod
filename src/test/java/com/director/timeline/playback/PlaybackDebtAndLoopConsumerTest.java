package com.director.timeline.playback;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import com.director.ui.timeline.playback.audio.AudioTrackSampler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.5 DIR-020-00: playback debt across ticks + zero-length loop window consumers. */
class PlaybackDebtAndLoopConsumerTest {

    private TimelineModel model;
    private PlaybackOrchestrator orchestrator;
    private final AtomicInteger debtClears = new AtomicInteger();

    @BeforeEach
    void setUp() {
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(model);
        debtClears.set(0);
        orchestrator.setPlaybackDebtClear(debtClears::incrementAndGet);
    }

    @AfterEach
    void tearDown() {
        model.setPlaying(false);
        orchestrator.setPlaybackDebtClear(null);
        orchestrator.bindModel(null);
    }

    @Test
    void pauseResumeBetweenTicksClearsDebtViaPlaybackStateRevision() {
        model.setPlaying(true);
        orchestrator.tick(0.01f);
        int afterPlay = debtClears.get();
        assertTrue(afterPlay > 0);

        // Between ticks: pause then resume — lastPlaying stays true→true without revision.
        model.setPlaying(false);
        model.setPlaying(true);
        assertTrue(model.getPlaybackStateRevision() > 0);

        int before = debtClears.get();
        orchestrator.tick(0.01f);
        assertTrue(debtClears.get() > before, "inter-tick pause/resume must clear debt via revision");
        assertTrue(model.isPlaying());
    }

    @Test
    void zeroLengthIncludeStartWindowIsAcceptedByAudioSampler() {
        AudioTrack track = new AudioTrack("sfx");
        track.addEvent(new AudioEvent("hit", "minecraft:block.note_block.hat", 1f));
        model.addTrack(track);

        AudioTrackSampler sampler = new AudioTrackSampler(track);
        sampler.setPlaying(true);
        // Production path: Orchestrator emits (In,In,includeStart) on exact cycle landings.
        // Client may be absent in unit tests (triggerEvent no-ops); window indexing must not throw.
        assertDoesNotThrow(() -> sampler.sampleWindow(1f, 1f, true));
        assertDoesNotThrow(() -> sampler.sampleWindow(1f, 1f, false));
    }

    @Test
    void actorCollectPlaybackIncludesExactInPointOnLoopStartZeroWindow() {
        // Synthetic window contract used by Orchestrator.emitLoopHeadWindow remaining==0.
        var window = new ActorEventSources.PlaybackWindow(2f, 2f, true);
        assertEquals(2f, window.from(), 0f);
        assertEquals(2f, window.to(), 0f);
        assertTrue(window.loopStart());
        // collectPlayback with null track returns empty without throwing.
        assertEquals(List.of(), ActorEventSources.collectPlayback(null, window));
    }

    @Test
    void exactLoopLandingProducesZeroLengthLoopStartWindow() throws Exception {
        model.setInPoint(1f);
        model.setOutPoint(2f);
        model.setLoopEnabled(true);
        model.setCurrentTime(1.9f);
        model.setPlaying(true);
        var advance = PlaybackOrchestrator.class.getDeclaredMethod("advanceTime", float.class, boolean.class);
        advance.setAccessible(true);
        @SuppressWarnings("unchecked")
        var windows = (List<ActorEventSources.PlaybackWindow>) advance.invoke(orchestrator, 0.1f, true);
        assertFalse(windows.isEmpty());
        var last = windows.getLast();
        assertEquals(1f, last.from(), 1e-4f);
        assertEquals(1f, last.to(), 1e-4f);
        assertTrue(last.loopStart());
    }
}
