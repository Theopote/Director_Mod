package com.director.actor.animation.asset;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Editable, sorted keyframe channel with deterministic sampling. */
public final class KeyframeTrack<T> {
    private static final float TIME_EPSILON = 1.0e-5f;
    private final ChannelValueAdapter<T> values;
    private final List<ChannelKeyframe<T>> keyframes = new ArrayList<>();
    private final Runnable ownerChanged;
    private Runnable changed = () -> {};

    public void onChanged(Runnable listener) { changed = listener == null ? () -> {} : listener; }

    public KeyframeTrack(ChannelValueAdapter<T> values) {
        this(values, () -> {});
    }

    KeyframeTrack(ChannelValueAdapter<T> values, Runnable ownerChanged) {
        this.values = Objects.requireNonNull(values, "values");
        this.ownerChanged = Objects.requireNonNull(ownerChanged);
    }

    private void notifyChanged() {
        ownerChanged.run();
        changed.run();
    }

    public void put(float time, T value, InterpolationMode interpolation) {
        putKey(time, value, interpolation, null, true);
    }

    public void put(float time, T value, InterpolationMode interpolation, BezierEase ease) {
        putKey(time, value, interpolation, ease, false);
    }

    // A match returns its index. Otherwise return the complemented sorted insertion point.
    private int locate(float time) {
        int lo = 0, hi = keyframes.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (keyframes.get(mid).time() < time) lo = mid + 1;
            else hi = mid;
        }
        float left = lo > 0 ? time - keyframes.get(lo - 1).time() : Float.POSITIVE_INFINITY;
        float right = lo < keyframes.size() ? keyframes.get(lo).time() - time : Float.POSITIVE_INFINITY;
        if (left <= TIME_EPSILON && left <= right) return lo - 1;
        if (right <= TIME_EPSILON) return lo;
        return ~lo;
    }

    private void putKey(float time, T value, InterpolationMode interpolation, BezierEase ease, boolean preserveEase) {
        if (!Float.isFinite(time) || time < 0) throw new IllegalArgumentException("Invalid keyframe time");
        int index = locate(time);
        if (index >= 0) {
            var old = keyframes.get(index);
            if (preserveEase && interpolation == InterpolationMode.BEZIER) ease = old.ease();
            // A replacement must never create two keys the loader would treat as duplicates.
            if ((index > 0 && time - keyframes.get(index - 1).time() <= TIME_EPSILON)
                    || (index + 1 < keyframes.size() && keyframes.get(index + 1).time() - time <= TIME_EPSILON))
                time = old.time();
        }
        var inserted = copied(new ChannelKeyframe<>(time, value, interpolation, ease));
        if (index >= 0) keyframes.set(index, inserted);
        else keyframes.add(~index, inserted);
        notifyChanged();
    }

    public boolean removeAt(float time) {
        int index = locate(time);
        if (index < 0) return false;
        keyframes.remove(index);
        notifyChanged();
        return true;
    }

    public Optional<ChannelKeyframe<T>> findAt(float time) {
        int index = locate(time);
        return index < 0 ? Optional.empty() : Optional.of(copied(keyframes.get(index)));
    }

    public T sample(float time, T fallback) {
        if (keyframes.isEmpty()) return values.copy(fallback);
        return sampleKeyed(time);
    }

    T sampleIfKeyed(float time) {
        return keyframes.isEmpty() ? null : sampleKeyed(time);
    }

    private T sampleKeyed(float time) {
        if (time <= keyframes.getFirst().time()) return values.copy(keyframes.getFirst().value());
        if (time >= keyframes.getLast().time()) return values.copy(keyframes.getLast().value());

        int low = 0;
        int high = keyframes.size() - 1;
        while (low + 1 < high) {
            int middle = (low + high) >>> 1;
            if (keyframes.get(middle).time() <= time) low = middle; else high = middle;
        }
        ChannelKeyframe<T> from = keyframes.get(low);
        ChannelKeyframe<T> to = keyframes.get(high);
        if (from.interpolation() == InterpolationMode.STEP) return values.copy(from.value());
        float amount = (time - from.time()) / (to.time() - from.time());
        if (from.interpolation() == InterpolationMode.SMOOTH) amount = amount * amount * (3f - 2f * amount);
        if (from.interpolation() == InterpolationMode.BEZIER) amount = from.ease().map(amount);
        return values.interpolate(from.value(), to.value(), amount);
    }

    public List<ChannelKeyframe<T>> keyframes() {
        List<ChannelKeyframe<T>> copy = new ArrayList<>(keyframes.size());
        for (ChannelKeyframe<T> frame : keyframes) copy.add(copied(frame));
        return Collections.unmodifiableList(copy);
    }

    public boolean isEmpty() { return keyframes.isEmpty(); }
    public int size() { return keyframes.size(); }

    private ChannelKeyframe<T> copied(ChannelKeyframe<T> frame) {
        return new ChannelKeyframe<>(frame.time(), values.copy(frame.value()), frame.interpolation(), frame.ease());
    }
}
