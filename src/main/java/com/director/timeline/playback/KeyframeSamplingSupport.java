package com.director.timeline.playback;

/**
 * Shared helpers for continuous keyframe sampling (DIR-026).
 * <p>
 * Interval policy: half-open {@code [a, b)} with the last keyframe handled separately,
 * so an exact key time evaluates to that key (STEP switches immediately).
 */
public final class KeyframeSamplingSupport {
    private KeyframeSamplingSupport() {}

    /**
     * Normalize sample time for non-strict track samplers.
     * Non-finite → 0; negative → 0. Does not clamp to project duration
     * (callers that own {@link com.director.timeline.model.TimelineModel} should use the model clock).
     */
    public static float sanitizeSampleTime(float timeSeconds) {
        if (!Float.isFinite(timeSeconds)) {
            return 0f;
        }
        return Math.max(0f, timeSeconds);
    }

    /** True when {@code time} lies in half-open {@code [a, b)}. */
    public static boolean inHalfOpen(float time, float a, float b) {
        return time >= a && time < b;
    }
}
