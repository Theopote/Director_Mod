package com.director.client.camera;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TakeClockTest {
    @Test void firstFrameDelayAndRepeatedPausesDoNotStretchTheTake() {
        var clock = new TakeClock();
        clock.start(123);
        long now = 4_000_000_123L;
        clock.alignFirstSample(now);
        assertEquals(0, clock.elapsed(now));
        for (int i = 1; i <= 100; i++) {
            now += 16_666_667L;
            clock.pause(now);
            clock.pause(now + 200);
            now += 15_000_000_000L;
            clock.toggle(now);
            assertEquals(i * 16_666_667L, clock.elapsed(now));
        }
    }

    @Test void pausingCountdownAndRecordingExcludesAllSuspendedTime() {
        var clock = new TakeClock();
        long s = 1_000_000_000L;
        clock.start(0);
        clock.pause(s);
        clock.pause(3*s);
        assertEquals(-2*s, clock.elapsed(9*s));
        clock.toggle(10*s);
        assertEquals(0, clock.elapsed(12*s));
        clock.toggle(13*s);
        assertTrue(clock.paused());
        assertEquals(s, clock.elapsed(23*s));
        clock.toggle(23*s);
        assertEquals(2*s, clock.elapsed(24*s));
        clock.pause(25*s);
        clock.start(26*s);
        assertFalse(clock.paused());
        assertEquals(0, clock.elapsed(29*s));
    }
}
