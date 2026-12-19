package com.director.export.video;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    @ParameterizedTest
    @ValueSource(ints = {24, 25, 30, 60, 120, 240})
    void commonFpsSeriesStayOnExactIndexOverFpsGrid(int fps) throws Exception {
        float start = 1.5f;
        float end = start + 1f;
        int count = VideoExportSettings.frameCount(start, end, fps);
        assertEquals(fps, count);
        var times = new ArrayList<Float>();
        ExportFrameSequence.render(start, count, fps, (index, time) -> times.add(time));
        assertEquals(count, times.size());
        assertEquals(start, times.getFirst(), 1e-6f);
        for (int i = 0; i < count; i++) {
            assertEquals(start + i / (double) fps, times.get(i), 1e-5,
                    "fps=" + fps + " index=" + i);
        }
        float last = times.getLast();
        assertTrue(last < end + 1e-5f, "last frame must not pass exclusive end: " + last);
        assertEquals(start + (count - 1) / (double) fps, last, 1e-5);
    }

    @Test void nonIntegerStartAndDurationKeepFirstAndLastSemantics() throws Exception {
        float start = 0.333f;
        float end = 1.777f;
        int fps = 30;
        int count = VideoExportSettings.frameCount(start, end, fps);
        var times = new ArrayList<Float>();
        ExportFrameSequence.render(start, count, fps, (index, time) -> times.add(time));
        assertEquals(start, times.getFirst(), 1e-5f);
        assertEquals(start + (count - 1) / (double) fps, times.getLast(), 1e-5);
        assertTrue(times.getLast() < end + 1e-4f);
    }

    @Test void rejectsInvalidStartCountOrFps() {
        assertThrows(IllegalArgumentException.class, () -> ExportFrameSequence.render(-1, 1, 30, (i, t) -> {}));
        assertThrows(IllegalArgumentException.class, () -> ExportFrameSequence.render(Float.NaN, 1, 30, (i, t) -> {}));
        assertThrows(IllegalArgumentException.class, () -> ExportFrameSequence.render(0, 0, 30, (i, t) -> {}));
        assertThrows(IllegalArgumentException.class, () -> ExportFrameSequence.render(0, 1, 0, (i, t) -> {}));
        assertThrows(IllegalArgumentException.class, () -> ExportFrameSequence.render(0, 1, 241, (i, t) -> {}));
    }
}
