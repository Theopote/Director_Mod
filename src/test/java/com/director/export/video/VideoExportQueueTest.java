package com.director.export.video;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VideoExportQueueTest {
    @AfterEach void clear() { VideoExportQueue.get().clear(); }

    @Test void queuedJobKeepsTheSettingsCopiedAtEnqueue() {
        var settings = job("take-one.mp4");
        settings.width = 1280;
        settings.height = 720;
        assertTrue(VideoExportQueue.get().enqueue(settings));
        settings.width = 1920;
        settings.outputPath = "take-two.mp4";
        assertTrue(VideoExportQueue.get().enqueue(settings));
        var first = VideoExportQueue.get().poll();
        assertEquals(1280, first.width);
        assertEquals("take-one.mp4", first.outputPath);
        var second = VideoExportQueue.get().poll();
        assertEquals(1920, second.width);
        settings.width = 640;
        assertEquals(1920, second.width);
        assertEquals(0, VideoExportQueue.get().size());
    }

    @Test void invalidSettingsStayOutOfTheQueue() {
        var settings = job("notes.txt");
        assertFalse(VideoExportQueue.get().enqueue(settings));
        assertFalse(VideoExportQueue.get().enqueue(null));
        assertEquals(0, VideoExportQueue.get().size());
    }

    private static VideoExportSettings job(String path) {
        var settings = new VideoExportSettings();
        settings.outputPath = path;
        return settings;
    }
}
