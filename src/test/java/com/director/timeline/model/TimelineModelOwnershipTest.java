package com.director.timeline.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 1.1: track list ownership — external callers must not mutate via getters.
 */
class TimelineModelOwnershipTest {

    @Test
    void getTracksAndGetAllTracksAreUnmodifiableViews() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        TimelineTrack track = new TimelineTrack("cam", TrackType.CAMERA);
        model.addTrack(track);

        assertEquals(1, model.getTracks().size());
        assertSame(model.getTracks().getFirst(), model.getAllTracks().getFirst());

        assertThrows(UnsupportedOperationException.class, () -> model.getTracks().add(new TimelineTrack("x", TrackType.CAMERA)));
        assertThrows(UnsupportedOperationException.class, () -> model.getAllTracks().clear());
        assertEquals(1, model.getTrackCount());
    }

    @Test
    void insertTrackAtIndexKeepsOrderWithoutGetterMutation() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        TimelineTrack a = new TimelineTrack("a", TrackType.CAMERA);
        TimelineTrack b = new TimelineTrack("b", TrackType.AUDIO);
        TimelineTrack mid = new TimelineTrack("mid", TrackType.CAMERA);
        model.addTrack(a);
        model.addTrack(b);
        model.insertTrack(1, mid);

        assertEquals(List.of("a", "mid", "b"),
                model.getTracks().stream().map(TimelineTrack::getName).toList());
    }
}
