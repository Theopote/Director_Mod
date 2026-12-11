package com.director.timeline.navigation;

/** Visible time window of the timeline canvas. The curve editor uses the same window. */
public final class TimelineViewRange {
    private TimelineViewRange() {}

    public static float start(float scrollX, float pixelsPerSecond) {
        float pps = pixelsPerSecond > 0.0001f ? pixelsPerSecond : 80f;
        float scroll = Float.isFinite(scrollX) ? Math.max(0f, scrollX) : 0f;
        return scroll / pps;
    }

    /**
     * End of the visible window. A missing content width falls back to the full duration
     * so the curve still has a span before the first layout.
     */
    public static float end(float scrollX, float contentWidth, float pixelsPerSecond, float duration) {
        float pps = pixelsPerSecond > 0.0001f ? pixelsPerSecond : 80f;
        float start = start(scrollX, pps);
        float safeDuration = Float.isFinite(duration) && duration > 0f ? duration : 0.001f;
        if (!(contentWidth > 1f)) return Math.max(start + 0.001f, safeDuration);
        return Math.max(start + 0.001f, start + contentWidth / pps);
    }
}
