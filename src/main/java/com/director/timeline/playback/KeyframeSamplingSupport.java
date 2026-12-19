package com.director.timeline.playback;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.ToDoubleFunction;

/**
 * Shared helpers for continuous keyframe sampling (DIR-026 / DIR-026-R03).
 * <p>
 * Interval policy: half-open {@code [a, b)} with the last keyframe handled separately,
 * so an exact key time evaluates to that key (STEP switches immediately).
 * <p>
 * Same-time continuous keys: keep a single effective key per distinct time (last wins
 * after stable time→id sort). User keyframes are not deleted from the project model.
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

    /**
     * Collapse consecutive same-time keys in an already sorted list, keeping the last
     * entry for each distinct time (stable last-wins for continuous state tracks).
     */
    public static <T> List<T> collapseSameTimeKeys(List<T> sortedKeys, ToDoubleFunction<T> timeOf) {
        Objects.requireNonNull(timeOf, "timeOf");
        if (sortedKeys == null || sortedKeys.isEmpty()) {
            return List.of();
        }
        List<T> out = new ArrayList<>(sortedKeys.size());
        T pending = sortedKeys.getFirst();
        double pendingTime = timeOf.applyAsDouble(pending);
        for (int i = 1; i < sortedKeys.size(); i++) {
            T next = sortedKeys.get(i);
            double nextTime = timeOf.applyAsDouble(next);
            if (Double.compare(nextTime, pendingTime) == 0) {
                pending = next; // last wins at this time
                continue;
            }
            out.add(pending);
            pending = next;
            pendingTime = nextTime;
        }
        out.add(pending);
        return List.copyOf(out);
    }
}
