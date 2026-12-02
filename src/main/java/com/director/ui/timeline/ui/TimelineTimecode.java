package com.director.ui.timeline.ui;

import java.util.Locale;
import java.util.OptionalDouble;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class TimelineTimecode {
    private static final Pattern TIMECODE =
            Pattern.compile("([0-9]+):([0-9]{1,2}):([0-9]{1,2}(?:\\.[0-9]+)?)");
    private static final Pattern SECONDS = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");

    private TimelineTimecode() {}

    static String format(float seconds) {
        if (!Float.isFinite(seconds) || seconds < 0f) {
            throw new IllegalArgumentException("Invalid timeline time: " + seconds);
        }
        long centiseconds = Math.round((double) seconds * 100.0);
        long hours = centiseconds / 360000;
        long minutes = centiseconds / 6000 % 60;
        long wholeSeconds = centiseconds / 100 % 60;
        long fraction = centiseconds % 100;
        return String.format(Locale.ROOT, "%02d:%02d:%02d.%02d", hours, minutes, wholeSeconds, fraction);
    }

    static OptionalDouble parse(String text) {
        String input = text.strip();
        Matcher match = TIMECODE.matcher(input);
        try {
            double seconds;
            if (match.matches()) {
                double hours = Double.parseDouble(match.group(1));
                int minutes = Integer.parseInt(match.group(2));
                double remainder = Double.parseDouble(match.group(3));
                if (minutes >= 60 || remainder >= 60) {
                    return OptionalDouble.empty();
                }
                seconds = hours * 3600 + minutes * 60 + remainder;
            } else if (SECONDS.matcher(input).matches()) {
                seconds = Double.parseDouble(input);
            } else {
                return OptionalDouble.empty();
            }
            return Double.isFinite(seconds) && seconds <= Float.MAX_VALUE
                    ? OptionalDouble.of(seconds) : OptionalDouble.empty();
        } catch (NumberFormatException e) {
            return OptionalDouble.empty();
        }
    }
}
