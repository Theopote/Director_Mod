package com.director.timeline.model;

import com.director.timeline.model.entity.EntitySpawnClip;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.3: dynamic duration cache + EntityClip source-time mapping. */
class TimelineDurationAndSourceTimeTest {

    @Test
    void removingLongestClipShrinksDurationCache() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(1f);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        var longClip = new TimelineClip("long", 0f, 12f, 0);
        var shortClip = new TimelineClip("short", 0f, 2f, 0);
        assertTrue(track.addClip(longClip));
        assertTrue(track.addClip(shortClip));
        model.markDurationDirty();
        assertEquals(12f, model.getDuration(), 1e-4f);

        track.removeClip(longClip);
        model.markDurationDirty();
        assertEquals(2f, model.getDuration(), 1e-4f);
    }

    @Test
    void currentTimeClampsWhenEffectiveDurationShrinks() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(1f);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        var clip = new TimelineClip("long", 0f, 15f, 0);
        assertTrue(track.addClip(clip));
        model.markDurationDirty();
        model.setCurrentTime(12f);
        assertEquals(15f, model.getDuration(), 1e-4f);
        long seekBefore = model.getAudioSeekRevision();
        long editBefore = model.getActorEditContextRevision();

        track.removeClip(clip);
        assertEquals(1f, model.getDuration(), 1e-4f);
        assertEquals(1f, model.getCurrentTime(), 1e-4f);
        assertTrue(model.getAudioSeekRevision() > seekBefore, "shrink must notify seek revision");
        assertTrue(model.getActorEditContextRevision() > editBefore);
    }

    @Test
    void getDurationDoesNotSilentlyMutatePlayhead() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        model.setCurrentTime(15f);

        // Dirty cache without reconcile: getter stays pure.
        model.markDurationDirty();
        float before = model.getCurrentTime();
        long seekBefore = model.getAudioSeekRevision();
        assertEquals(20f, model.getDuration(), 1e-4f);
        assertEquals(before, model.getCurrentTime(), 1e-4f);
        assertEquals(seekBefore, model.getAudioSeekRevision());
    }

    @Test
    void setDurationReconcilesPlayheadWhenEffectiveLengthShrinks() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(20f);
        model.setCurrentTime(15f);
        long seekBefore = model.getAudioSeekRevision();

        model.setDuration(5f);
        assertEquals(5f, model.getDuration(), 1e-4f);
        assertEquals(5f, model.getCurrentTime(), 1e-4f);
        assertTrue(model.getAudioSeekRevision() > seekBefore);
    }

    @Test
    void entitySourceTimeAppliesOffsetOnceAndIsStable() {
        var clip = new EntitySpawnClip("spawn", 2f, 8f);
        clip.setSourceClock(1.25f, 10f);
        assertEquals(1.25f, clip.sourceTime(2f), 1e-5f);
        assertEquals(3.25f, clip.sourceTime(4f), 1e-5f);
        assertEquals(3.25f, clip.sourceTime(4f), 1e-5f);
    }

    @Test
    void entityClipRejectsInvalidSourceClock() {
        var clip = new EntitySpawnClip("spawn", 0f, 2f);
        assertThrows(IllegalArgumentException.class, () -> clip.setSourceClock(Float.NaN, null));
        assertThrows(IllegalArgumentException.class, () -> clip.setSourceClock(-1f, null));
        assertThrows(IllegalArgumentException.class, () -> clip.setSourceClock(0f, -2f));
    }
}
