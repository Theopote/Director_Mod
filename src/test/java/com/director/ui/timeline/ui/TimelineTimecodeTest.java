package com.director.ui.timeline.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TimelineTimecodeTest {
    @Test
    void formatsWithCarryAcrossMinutesHoursAndDays() {
        assertEquals("00:00:00.00", TimelineTimecode.format(0));
        assertEquals("00:01:00.00", TimelineTimecode.format(59.999f));
        assertEquals("01:00:00.00", TimelineTimecode.format(3599.999f));
        assertEquals("24:00:00.00", TimelineTimecode.format(86400));
        assertEquals("01:02:03.45", TimelineTimecode.format(3723.45f));
    }

    @Test
    void parsesTimecodesAndLegacySeconds() {
        assertEquals(3723.45, TimelineTimecode.parse(" 01:02:03.45 ").orElseThrow(), 0.00001);
        assertEquals(86400, TimelineTimecode.parse("24:00:00").orElseThrow());
        assertEquals(12.345, TimelineTimecode.parse("12.345").orElseThrow());
        for (String invalid : new String[] {"", "1:60:00", "1:00:60", "1:2", "-1", "NaN", "1e9", "1:00:-1"}) {
            assertTrue(TimelineTimecode.parse(invalid).isEmpty(), invalid);
        }
        assertTrue(TimelineTimecode.parse("9".repeat(400)).isEmpty());
    }
}
