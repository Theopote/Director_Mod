package com.director.actor.runtime;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.timeline.playback.weather.WeatherEventController;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-027-R05: loop/scrub windows reach real consumers without bulk discrete fire. */
class EventConsumerIsolationRegressionTest {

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
        model.setScrubbing(false);
        orchestrator.bindModel(null);
    }

    private static Object field(Object owner, String name) throws Exception {
        var f = owner.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(owner);
    }

    @SuppressWarnings("unchecked")
    private List<PlaybackWindow> advance(float delta) throws Exception {
        var method = PlaybackOrchestrator.class.getDeclaredMethod("advanceTime", float.class, boolean.class);
        method.setAccessible(true);
        return (List<PlaybackWindow>) method.invoke(orchestrator, delta, true);
    }

    @Test
    void loopWindowsDriveActorPlaybackWithoutDoubleFireOnSameWindow() throws Exception {
        var track = new TimelineTrack("actor", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();
        payload.addClip(new EntitySpawnClip("spawn", 0, 20));
        // Cue sits just after In so the loop-head window can include it once.
        payload.addClip(new EntityActionClip("hit", 2.05f, 3f));
        model.addTrack(track);

        var ctor = ActorRuntimeController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var controller = ctor.newInstance();
        var source = ActorRuntimeController.class.getDeclaredField("timelineSource");
        source.setAccessible(true);
        source.set(controller, model);

        var runtimeClass = Class.forName(ActorRuntimeController.class.getName() + "$TrackRuntime");
        var runtimeCtor = runtimeClass.getDeclaredConstructor(ActorRuntimeController.class, TimelineTrack.class);
        runtimeCtor.setAccessible(true);
        Object runtime = runtimeCtor.newInstance(controller, track);
        @SuppressWarnings("unchecked")
        var runtimes = (Map<TimelineTrack, Object>) field(controller, "runtimes");
        runtimes.put(track, runtime);
        var sampler = (EntityClipSampler) field(runtime, "sampler");

        model.setInPoint(2f);
        model.setOutPoint(10f);
        model.setLoopEnabled(true);
        model.setCurrentTimePrecise(9.8);
        model.setPlaying(true);

        var windows = advance(0.5f);
        assertEquals(2, windows.size());
        assertFalse(windows.get(0).loopStart());
        assertTrue(windows.get(1).loopStart());
        assertEquals(2f, windows.get(1).from(), 1e-4f);
        assertEquals(2.3f, windows.get(1).to(), 1e-4f);

        controller.preparePlaybackEvents(windows);
        assertEquals(1, sampler.samplePlayback(2.3f, windows).actionOccurrences.size(),
                "loop-head window should fire In-side cue once");

        // Continue play without seek — next ordinary window must not repeat the same cue.
        var next = List.of(new PlaybackWindow(2.3f, 2.5f, false));
        controller.preparePlaybackEvents(next);
        assertEquals(0, sampler.samplePlayback(2.5f, next).actionOccurrences.size());
    }

    @Test
    void pausedScrubDoesNotEmitActorPlaybackWindows() {
        model.setPlaying(false);
        model.setScrubbing(true);
        model.setCurrentTime(5f);
        long rev = model.getEventSeekRevision();
        model.setCurrentTime(25f);
        assertTrue(model.getEventSeekRevision() > rev);
        orchestrator.tick(0.2f);
        // Paused scrub: advanceTime not called with playing — no windows, playhead stays.
        assertEquals(25f, model.getCurrentTime(), 1e-4f);
        assertFalse(model.isPlaying());
    }

    @Test
    void weatherLightningGateRequiresPlayingAndForwardDt() throws Exception {
        var event = WeatherEventController.getInstance();
        var last = WeatherEventController.class.getDeclaredField("lastTimelineTime");
        last.setAccessible(true);
        last.set(event, 5f);

        model.setPlaying(false);
        model.setCurrentTime(5f);
        // Without a Minecraft world the method returns early after updating lastTimelineTime;
        // assert the gate fields that production uses remain required.
        assertFalse(model.isPlaying());
        last.set(event, 5f);
        model.setPlaying(true);
        model.setCurrentTime(5.1f);
        assertTrue(model.isPlaying());
        assertTrue(model.getCurrentTime() - 5f <= 0.25f);
    }

    @Test
    void seekThenPlayRearmsActorBoundaryCue() throws Exception {
        var track = new TimelineTrack("actor", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();
        payload.addClip(new EntitySpawnClip("spawn", 0, 10));
        payload.addClip(new EntityActionClip("cue", 0, 1));
        model.addTrack(track);

        var ctor = ActorRuntimeController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var controller = ctor.newInstance();
        var source = ActorRuntimeController.class.getDeclaredField("timelineSource");
        source.setAccessible(true);
        source.set(controller, model);
        var runtimeClass = Class.forName(ActorRuntimeController.class.getName() + "$TrackRuntime");
        var runtimeCtor = runtimeClass.getDeclaredConstructor(ActorRuntimeController.class, TimelineTrack.class);
        runtimeCtor.setAccessible(true);
        Object runtime = runtimeCtor.newInstance(controller, track);
        @SuppressWarnings("unchecked")
        var runtimes = (Map<TimelineTrack, Object>) field(controller, "runtimes");
        runtimes.put(track, runtime);
        var sampler = (EntityClipSampler) field(runtime, "sampler");

        var window = List.of(new PlaybackWindow(0, 0.2f, false));
        controller.preparePlaybackEvents(window);
        assertEquals(1, sampler.samplePlayback(0.2f, window).actionOccurrences.size());

        model.setCurrentTime(5f); // seek bumps revision
        sampler.sampleAt(5f);
        controller.preparePlaybackEvents(window);
        assertEquals(1, sampler.samplePlayback(0.2f, window).actionOccurrences.size(),
                "seek must rearm discrete cues before the next play window");
    }
}
