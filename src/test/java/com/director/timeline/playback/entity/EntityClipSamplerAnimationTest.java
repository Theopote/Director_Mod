package com.director.timeline.playback.entity;

import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityAnimationClip;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EntityClipSamplerAnimationTest {
    @Test void multiLapAdvanceEmitsOneCuePerCrossing() {
        ActorTrack track = new ActorTrack("actor");
        track.addClip(new com.director.timeline.model.entity.EntityActionClip("cue", .25f, .3f));
        var sampler = new EntityClipSampler(track);
        sampler.sampleAt(.5f);
        var sample = sampler.samplePlayback(.5f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(.5f,1f,false),
                new ActorEventSources.PlaybackWindow(0,1f,true),
                new ActorEventSources.PlaybackWindow(0,1f,true),
                new ActorEventSources.PlaybackWindow(0,.5f,true)));
        assertEquals(3,sample.actionOccurrences.size());
        assertEquals(0,sampler.sampleAt(.5f).actionOccurrences.size());
    }
    @Test void seekAndReplayIncludeTheActionAtTheNewStart() {
        ActorTrack track = new ActorTrack("actor");
        track.addClip(new com.director.timeline.model.entity.EntityActionClip("start", 0f, .1f));
        track.addClip(new com.director.timeline.model.entity.EntityActionClip("seek", 2f, 2.1f));
        var sampler = new EntityClipSampler(track);
        sampler.sampleAt(3);
        assertEquals(1, sampler.samplePlayback(.2f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(0,.2f,false))).actionOccurrences.size());
        sampler.sampleAt(3);
        assertEquals(1, sampler.samplePlayback(2.2f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(2,2.2f,false))).actionOccurrences.size());
    }

    @Test
    void playbackCrossesShortActionsAndRestartsActionsAtLoopInPoint() {
        ActorTrack track = new ActorTrack("actor");
        var longAction = new com.director.timeline.model.entity.EntityActionClip("spanning", 0f, 5f);
        var tail = new com.director.timeline.model.entity.EntityActionClip("tail", 3.75f, 3.8f);
        var head = new com.director.timeline.model.entity.EntityActionClip("head", 1.1f, 1.15f);
        track.addClip(longAction);
        track.addClip(tail);
        track.addClip(head);
        var sampler = new EntityClipSampler(track);
        sampler.sampleAt(3.5f);

        var sample = sampler.samplePlayback(1.25f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(3.5f, 4f, false),
                new ActorEventSources.PlaybackWindow(1f, 1.25f, true)));
        assertEquals(java.util.List.of(tail.getId().toString(), longAction.getId().toString(), head.getId().toString()),
                sample.actionOccurrences.stream().map(ActorEventSources.Occurrence::id).toList());
        assertEquals(0, sampler.sampleAt(1.25f).actionOccurrences.size());
        assertEquals(0, sampler.samplePlayback(1.5f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(1.25f, 1.5f, false))).actionOccurrences.size());
    }

    @Test
    void freshPlaybackIncludesAnActionAtTheFirstFrame() {
        ActorTrack track = new ActorTrack("actor");
        track.addClip(new com.director.timeline.model.entity.EntityActionClip("cue", 0f, 0.05f));
        var sampler = new EntityClipSampler(track);
        var sample = sampler.samplePlayback(0.2f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(0f, 0.2f, false)));
        assertEquals(java.util.List.of(0f),
                sample.actionOccurrences.stream().map(ActorEventSources.Occurrence::time).toList());
    }

    @Test
    void exposesAnimationTimeRelativeToClipStart() {
        ActorTrack track = new ActorTrack("actor");
        EntityAnimationClip clip = new EntityAnimationClip("walk", 2f, 6f);
        clip.setAnimationId("walk");
        track.addClip(clip);

        EntitySample sample = new EntityClipSampler(track).sampleAt(3.25f);

        assertEquals("walk", sample.animationId);
        assertEquals(1.25f, sample.animationLocalTime, 1.0e-5f);
    }

    @Test void changingPlaybackStepsAndInterleavedSamplesDoNotReplayLeftBoundary() {
        ActorTrack track = new ActorTrack("actor");
        track.addClip(new com.director.timeline.model.entity.EntityActionClip("boundary", .25f, .26f));
        track.addClip(new com.director.timeline.model.entity.EntityActionClip("fast", .75f, .76f));
        var sampler = new EntityClipSampler(track);
        assertEquals(1, sampler.samplePlayback(.25f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(0,.25f,false))).actionOccurrences.size());
        sampler.sampleAt(.3f);
        assertEquals(1, sampler.samplePlayback(1, java.util.List.of(
                new ActorEventSources.PlaybackWindow(.25f,1,false))).actionOccurrences.size());
        sampler.sampleSnapshot(5);
        assertEquals(0, sampler.samplePlayback(1.125f, java.util.List.of(
                new ActorEventSources.PlaybackWindow(1,1.125f,false))).actionOccurrences.size());
    }

}
