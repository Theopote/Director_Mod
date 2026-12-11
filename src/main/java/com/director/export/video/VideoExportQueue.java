package com.director.export.video;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordered export jobs. Each job keeps the settings copied when it was queued,
 * so later dialog edits do not change a job that is already waiting.
 */
public final class VideoExportQueue {
    private static final VideoExportQueue INSTANCE = new VideoExportQueue();

    private final List<VideoExportSettings> pending = new ArrayList<>();

    public static VideoExportQueue get() {
        return INSTANCE;
    }

    private VideoExportQueue() {}

    public synchronized boolean enqueue(VideoExportSettings settings) {
        if (settings == null || !settings.validate()) return false;
        pending.add(settings.copy());
        return true;
    }

    public synchronized int size() {
        return pending.size();
    }

    public synchronized boolean isEmpty() {
        return pending.isEmpty();
    }

    public synchronized List<String> outputPaths() {
        List<String> paths = new ArrayList<>();
        for (VideoExportSettings settings : pending) paths.add(settings.outputPath);
        return paths;
    }

    public synchronized VideoExportSettings peek() {
        return pending.isEmpty() ? null : pending.get(0);
    }

    public synchronized VideoExportSettings poll() {
        return pending.isEmpty() ? null : pending.remove(0);
    }

    public synchronized void dropFirst() {
        if (!pending.isEmpty()) pending.remove(0);
    }

    public synchronized void clear() {
        pending.clear();
    }
}
