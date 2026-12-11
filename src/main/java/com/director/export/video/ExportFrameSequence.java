package com.director.export.video;

/** The export clock advances only after a frame has been fully consumed. */
final class ExportFrameSequence {
    @FunctionalInterface interface FrameConsumer {
        void accept(int index, float time) throws Exception;
    }

    static void render(float start, int count, int fps, FrameConsumer consumer) throws Exception {
        if (!Float.isFinite(start) || start < 0 || count < 1 || fps < 1 || fps > 240)
            throw new IllegalArgumentException("Invalid frame sequence");
        for (int index = 0; index < count; index++)
            consumer.accept(index, (float) (start + index / (double) fps));
    }
}
