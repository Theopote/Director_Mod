package com.director.timeline.model.audio;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AudioTrackTest {
    @Test
    void batchAddSortsOnceAndKeepsIdentityIndexInSync() {
        CountingSortTrack track = new CountingSortTrack("sound");
        AudioEvent late = event("late", 5f);
        AudioEvent early = event("early", 1f);
        AudioEvent middle = event("middle", 3f);

        assertEquals(3, track.addEvents(Arrays.asList(late, early, middle, early, null)));
        assertEquals(1, track.sortCalls);
        assertEquals(List.of(early, middle, late), track.getEvents());
        assertSame(early, track.getEventById(early.getId()));
        assertNull(track.getEventById(null));

        track.removeEvent(early.getId());
        assertNull(track.getEventById(early.getId()));
        assertEquals(List.of(middle, late), track.getEvents());

        track.removeEvent(late);
        assertNull(track.getEventById(late.getId()));
        track.clearEvents();
        assertTrue(track.getEvents().isEmpty());
        assertTrue(track.getAutomationKeyframes().isEmpty());
    }

    @Test
    void rangeQueryIncludesBoundariesAndHonorsResorting() {
        AudioTrack track = new AudioTrack("sound");
        AudioEvent first = event("first", 1f);
        AudioEvent second = event("second", 2f);
        AudioEvent third = event("third", 3f);
        track.addEvents(List.of(third, first, second));

        assertEquals(List.of(first, second), track.getEventsInRange(1f, 2f));
        assertEquals(List.of(second), track.getEventsInRange(2f, 2f));
        assertTrue(track.getEventsInRange(3f, 1f).isEmpty());
        assertTrue(track.getEventsInRange(Float.NaN, 2f).isEmpty());

        AudioEvent zero = event("zero", -0.0f);
        track.addEvent(zero);
        assertEquals(List.of(zero), track.getEventsInRange(0f, 0f));
        track.removeEvent(zero);

        second.setTime(4f);
        track.sortEvents();
        assertEquals(List.of(first, third), track.getEventsInRange(1f, 3f));
        assertSame(second, track.getEventById(second.getId()));
    }

    @Test
    void rangeQueryUsesBinarySearchRatherThanScanningEveryEvent() {
        AudioTrack track = new AudioTrack("sound");
        List<AudioEvent> events = new ArrayList<>();
        for (int i = 0; i < 8192; i++) {
            events.add(new CountingTimeEvent(i));
        }
        track.addEvents(events);
        for (AudioEvent event : events) {
            ((CountingTimeEvent) event).timeReads = 0;
        }

        assertEquals(List.of(events.get(4096)), track.getEventsInRange(4096f, 4096f));
        int timeReads = events.stream().mapToInt(event -> ((CountingTimeEvent) event).timeReads).sum();
        assertTrue(timeReads < 64, "expected logarithmic range lookup, read times " + timeReads);
    }

    @Test
    void automationViewIsLiveReadOnlyAndDoesNotCopyEvents() {
        AudioTrack track = new AudioTrack("sound");
        List<com.director.timeline.model.TimelineSelectable> view = track.getAutomationKeyframes();
        AudioEvent event = event("event", 1f);
        track.addEvent(event);

        assertSame(view, track.getAutomationKeyframes());
        assertSame(event, view.getFirst());
        assertThrows(UnsupportedOperationException.class, () -> view.add(event));
        track.removeEvent(event);
        assertTrue(view.isEmpty());
    }

    private static AudioEvent event(String name, float time) {
        return new AudioEvent(name, "minecraft:block.stone.place", time);
    }

    private static final class CountingSortTrack extends AudioTrack {
        private int sortCalls;

        private CountingSortTrack(String name) {
            super(name);
        }

        @Override
        public void sortEvents() {
            sortCalls++;
            super.sortEvents();
        }
    }

    private static final class CountingTimeEvent extends AudioEvent {
        private int timeReads;

        private CountingTimeEvent(float time) {
            super("count", "", time);
        }

        @Override
        public float getTime() {
            timeReads++;
            return super.getTime();
        }
    }
}
