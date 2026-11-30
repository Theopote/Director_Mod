package com.director.timeline.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TimelineTrackRangeQueryTest {
    @Test
    void rangeQueryUsesClosedIntervalsAndSortedClipOrder() {
        TimelineTrack track = new TimelineTrack("clips");
        TimelineClip first = clip("first", 0f, 2f);
        TimelineClip second = clip("second", 2f, 4f);
        TimelineClip third = clip("third", 6f, 8f);
        track.replaceClips(List.of(third, first, second));

        assertEquals(List.of(first, second, third), track.getClips());
        assertEquals(List.of(first, second), track.getClipsInRange(2f, 2f));
        assertEquals(List.of(second), track.getClipsInRange(3f, 5f));
        assertTrue(track.getClipsInRange(4.1f, 5.9f).isEmpty());
        assertTrue(track.getClipsInRange(8f, 2f).isEmpty());
        assertTrue(track.getClipsInRange(Float.NaN, 4f).isEmpty());
    }

    @Test
    void rangeQueryIncludesEarlierLongOverlappingClips() {
        TimelineTrack track = new TimelineTrack("clips");
        TimelineClip longClip = clip("long", 0f, 100f);
        TimelineClip shortClip = clip("short", 10f, 11f);
        track.replaceClips(List.of(longClip, shortClip));

        assertEquals(List.of(longClip, shortClip), track.getClipsInRange(10.5f, 10.5f));
        assertEquals(List.of(longClip), track.getClipsInRange(50f, 51f));
    }

    @Test
    void timeChangesAndRemovalInvalidateOrderAndRangeIndex() {
        TimelineTrack track = new TimelineTrack("clips");
        TimelineClip first = clip("first", 0f, 1f);
        TimelineClip second = clip("second", 2f, 3f);
        TimelineClip third = clip("third", 4f, 100f);
        track.replaceClips(List.of(first, second, third));

        first.offsetTime(10f);
        assertEquals(List.of(second, third, first), track.getClips());
        assertEquals(List.of(third, first), track.getClipsInRange(10f, 10f));

        first.setTimeRange(1f, 2f);
        assertEquals(List.of(first, second, third), track.getClips());
        assertEquals(List.of(first, second), track.getClipsInRange(2f, 2f));

        track.removeClip(third);
        assertTrue(track.getClipsInRange(50f, 51f).isEmpty());
        assertNull(third.getParentTrack());
    }

    @Test
    void stableRangeQueryDoesNotScanEveryClip() {
        TimelineTrack track = new TimelineTrack("clips");
        List<TimelineClip> clips = new ArrayList<>();
        for (int i = 0; i < 8192; i++) {
            clips.add(new CountingClip(i));
        }
        track.replaceClips(clips);
        assertEquals(List.of(clips.get(4095), clips.get(4096)), track.getClipsInRange(4096f, 4096f));
        clips.forEach(clip -> ((CountingClip) clip).resetReads());

        assertEquals(List.of(clips.get(4095), clips.get(4096)), track.getClipsInRange(4096f, 4096f));
        int reads = clips.stream().mapToInt(clip -> ((CountingClip) clip).startReads + ((CountingClip) clip).endReads).sum();
        assertTrue(reads < 64, "expected logarithmic range lookup, read times " + reads);
    }

    private static TimelineClip clip(String name, float start, float end) {
        return new TimelineClip(name, start, end, 0);
    }

    private static final class CountingClip extends TimelineClip {
        private int startReads;
        private int endReads;

        private CountingClip(float start) {
            super("count", start, start + 1f, 0);
        }

        private void resetReads() {
            startReads = 0;
            endReads = 0;
        }

        @Override
        public float getStartTime() {
            startReads++;
            return super.getStartTime();
        }

        @Override
        public float getEndTime() {
            endReads++;
            return super.getEndTime();
        }
    }
}
