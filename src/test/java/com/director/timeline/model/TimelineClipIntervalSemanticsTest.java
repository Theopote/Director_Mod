package com.director.timeline.model;

import com.director.timeline.model.camera.path.DollyPathClip;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.3: clip interval legality and boundary semantics on production types. */
class TimelineClipIntervalSemanticsTest {

    @Test
    void timelineClipRejectsNonFiniteAndUnorderedRanges() {
        assertThrows(IllegalArgumentException.class, () -> new TimelineClip("bad", Float.NaN, 1f, 0));
        assertThrows(IllegalArgumentException.class, () -> new TimelineClip("bad", 2f, 1f, 0));
    }

    @Test
    void timelineClipEnforcesMinimumLength() {
        var clip = new TimelineClip("short", 1f, 1f, 0);
        assertEquals(0.05f, clip.getLength(), 1e-5f);
        assertTrue(clip.containsTime(1f));
        assertTrue(clip.containsTime(1.05f));
    }

    @Test
    void timelineClipUsesClosedIntervalWhileTrackQueryIsHalfOpen() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        var a = new TimelineClip("a", 0f, 2f, 0);
        var b = new TimelineClip("b", 2f, 4f, 0);
        assertTrue(track.addClip(a));
        assertTrue(track.addClip(b));

        assertTrue(a.containsTime(2f));
        assertTrue(b.containsTime(2f));
        // findClipAtTime uses [start, end) for positive-length clips → prefers the later clip at joint.
        assertSame(b, track.findClipAtTime(2f));
        assertSame(a, track.findClipAtTime(1.999f));
    }

    @Test
    void cameraPathClipRemainsHalfOpen() {
        var path = new DollyPathClip("dolly", 1f, 3f);
        assertTrue(path.isActiveAt(1f));
        assertFalse(path.isActiveAt(3f));
    }

    @Test
    void containerTrackRejectsDuplicateContainerBinding() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        var id = java.util.UUID.randomUUID();
        var first = new TimelineClip("one", 0f, 1f, 0);
        first.setBoundContainerId(id);
        var second = new TimelineClip("two", 2f, 3f, 0);
        second.setBoundContainerId(id);
        assertTrue(track.addClip(first));
        assertFalse(track.addClip(second));
    }
}
