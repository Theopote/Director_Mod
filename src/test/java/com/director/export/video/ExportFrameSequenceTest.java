package com.director.export.video;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;

class ExportFrameSequenceTest {
    @Test void slowAndUnevenConsumersCannotChangeSixtyFpsSamplingOrDropFrames() throws Exception {
        var times = new ArrayList<Float>();
        long[] wallMillis = {0};
        ExportFrameSequence.render(3f, VideoExportSettings.frameCount(3, 4, 60), 60, (index, time) -> {
            assertEquals(times.size(), index);
            // Simulate a 40 FPS machine, with occasional much slower frames.
            wallMillis[0] += index % 7 == 0 ? 200 : 25;
            times.add(time);
        });
        assertTrue(wallMillis[0] > 1500);
        assertEquals(60, times.size());
        for (int index = 0; index < 60; index++) assertEquals(3 + index / 60d, times.get(index), 0.000001);
    }

    @Test void failedOrCanceledFrameStopsBeforeAdvancing() {
        var indices = new ArrayList<Integer>();
        assertThrows(CancellationException.class, () -> ExportFrameSequence.render(0, 60, 60, (index, time) -> {
            indices.add(index);
            if (index == 2) throw new CancellationException();
        }));
        assertEquals(java.util.List.of(0, 1, 2), indices);
    }

    @Test void stillPreservesExactTime() throws Exception {
        ExportFrameSequence.render(123.456f, 1, 60, (index, time) -> assertEquals(123.456f, time));
    }
}
