package com.director.actor.runtime;

import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.playback.entity.ActorEventSources.PlaybackWindow;
import com.director.timeline.playback.entity.EntityClipSampler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ActorEventSeekRevisionTest {
    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    @Test void seekRevisionRearmsBoundaryCueAfterPausedSampling() throws Exception {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var ctor = ActorRuntimeController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var controller = ctor.newInstance();
        var source = ActorRuntimeController.class.getDeclaredField("timelineSource");
        source.setAccessible(true);
        source.set(controller, model);

        var track = new TimelineTrack("actor", TrackType.ACTOR);
        track.getOrCreateActorTrackPayload().addClip(new EntityActionClip("cue", 0, 1));
        var runtimeClass = Class.forName(ActorRuntimeController.class.getName() + "$TrackRuntime");
        var runtimeCtor = runtimeClass.getDeclaredConstructor(ActorRuntimeController.class, TimelineTrack.class);
        runtimeCtor.setAccessible(true);
        Object runtime = runtimeCtor.newInstance(controller, track);
        @SuppressWarnings("unchecked")
        var runtimes = (Map<TimelineTrack, Object>) field(controller, "runtimes");
        runtimes.put(track, runtime);
        var sampler = (EntityClipSampler) field(runtime, "sampler");
        var first = List.of(new PlaybackWindow(0, .2f, false));
        controller.preparePlaybackEvents(first);
        assertEquals(1, sampler.samplePlayback(.2f, first).actionOccurrences.size());

        model.advancePlaybackTime(.2f);
        long revision = model.getEventSeekRevision();
        model.setCurrentTime(0);
        assertTrue(model.getEventSeekRevision() > revision);
        sampler.sampleAt(0); // A paused viewport sample already consumed the cue.
        controller.preparePlaybackEvents(first);
        assertEquals(1, sampler.samplePlayback(.2f, first).actionOccurrences.size());

        revision = model.getEventSeekRevision();
        model.advancePlaybackTime(.2f);
        assertEquals(revision, model.getEventSeekRevision());
        var second = List.of(new PlaybackWindow(.2f, .4f, false));
        controller.preparePlaybackEvents(second);
        assertEquals(0, sampler.samplePlayback(.4f, second).actionOccurrences.size());
    }

    @Test void customSourcesCanExposeASeekRevisionThroughTheRuntimePort() {
        ActorTimelineSource source = new ActorTimelineSource() {
            public float getCurrentTime() { return 0; }
            public long getEventSeekRevision() { return 42; }
            public List<TimelineTrack> getTracks() { return List.of(); }
            public void addTrackStructureListener(TrackStructureListener listener) {}
            public void removeTrackStructureListener(TrackStructureListener listener) {}
        };
        assertEquals(42, source.getEventSeekRevision());
    }
    @Test void customSourceRevisionRearmsBoundaryCue() throws Exception {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var ctor = ActorRuntimeController.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        var controller = ctor.newInstance();
        var source = ActorRuntimeController.class.getDeclaredField("timelineSource");
        source.setAccessible(true);
        var seekRevision = new java.util.concurrent.atomic.AtomicLong();
        source.set(controller, new ActorTimelineSource() {
            public float getCurrentTime() { return model.getCurrentTime(); }
            public long getEventSeekRevision() { return seekRevision.get(); }
            public List<TimelineTrack> getTracks() { return model.getTracks(); }
            public void addTrackStructureListener(TrackStructureListener listener) {}
            public void removeTrackStructureListener(TrackStructureListener listener) {}
        });

        var track = new TimelineTrack("actor", TrackType.ACTOR);
        track.getOrCreateActorTrackPayload().addClip(new EntityActionClip("cue", 0, 1));
        var runtimeClass = Class.forName(ActorRuntimeController.class.getName() + "$TrackRuntime");
        var runtimeCtor = runtimeClass.getDeclaredConstructor(ActorRuntimeController.class, TimelineTrack.class);
        runtimeCtor.setAccessible(true);
        Object runtime = runtimeCtor.newInstance(controller, track);
        @SuppressWarnings("unchecked")
        var runtimes = (Map<TimelineTrack, Object>) field(controller, "runtimes");
        runtimes.put(track, runtime);
        var sampler = (EntityClipSampler) field(runtime, "sampler");
        var first = List.of(new PlaybackWindow(0, .2f, false));
        controller.preparePlaybackEvents(first);
        assertEquals(1, sampler.samplePlayback(.2f, first).actionOccurrences.size());

        model.advancePlaybackTime(.2f);
        long revision = model.getEventSeekRevision();
        model.setCurrentTime(0);
        seekRevision.incrementAndGet();
        assertTrue(model.getEventSeekRevision() > revision);
        sampler.sampleAt(0); // A paused viewport sample already consumed the cue.
        controller.preparePlaybackEvents(first);
        assertEquals(1, sampler.samplePlayback(.2f, first).actionOccurrences.size());

        revision = model.getEventSeekRevision();
        model.advancePlaybackTime(.2f);
        assertEquals(revision, model.getEventSeekRevision());
        var second = List.of(new PlaybackWindow(.2f, .4f, false));
        controller.preparePlaybackEvents(second);
        assertEquals(0, sampler.samplePlayback(.4f, second).actionOccurrences.size());
    }


}
