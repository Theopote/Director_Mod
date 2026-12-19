package com.director.timeline.playback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Optional call-order probe for DIR-028 regression tests.
 * Production paths leave the ThreadLocal unset (zero cost).
 */
public final class PlaybackSubsystemTrace {
    private static final ThreadLocal<List<String>> TRACE = new ThreadLocal<>();

    private PlaybackSubsystemTrace() {}

    public static void begin() {
        TRACE.set(new ArrayList<>());
    }

    public static void end() {
        TRACE.remove();
    }

    public static List<String> snapshot() {
        List<String> current = TRACE.get();
        return current == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(current));
    }

    public static List<String> current() {
        return TRACE.get();
    }

    public static void record(String name) {
        List<String> current = TRACE.get();
        if (current != null) {
            current.add(name);
        }
    }
}
