package com.director.timeline.navigation;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;

import java.util.ArrayList;
import java.util.List;

/** Frame steps and the edit points around the playhead. Pure model math, no UI. */
public final class TimelineNavigationPoints {
    public static final int TIME_UNIT_TICKS = 2;
    public static final float TICKS_PER_SECOND = 20f;
    private static final float EDGE = 0.0001f;

    private TimelineNavigationPoints() {}

    /** One displayed step. Ticks use 1/20 s. Seconds and frames use one frame. */
    public static float stepSeconds(float frameRate, int timeUnit) {
        if (timeUnit == TIME_UNIT_TICKS) return 1f / TICKS_PER_SECOND;
        float rate = frameRate >= 1f ? frameRate : TICKS_PER_SECOND;
        return 1f / rate;
    }

    public static float shift(float current, float duration, float step, boolean forward) {
        float limit = Float.isFinite(duration) ? Math.max(0f, duration) : 0f;
        float next = (Float.isFinite(current) ? current : 0f) + (forward ? step : -step);
        return Math.max(0f, Math.min(limit, next));
    }

    /** Nearest edit point strictly before or after the playhead. */
    public static Float neighbor(float current, List<Float> points, boolean forward) {
        float best = forward ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
        boolean found = false;
        if (points == null) return null;
        for (float point : points) {
            if (!Float.isFinite(point)) continue;
            if (forward) {
                if (point > current + EDGE && point < best) {
                    best = point;
                    found = true;
                }
            } else if (point < current - EDGE && point > best) {
                best = point;
                found = true;
            }
        }
        return found ? best : null;
    }

    /** Clip edges, keyframes and markers. Markers stay available when no track is selected. */
    public static List<Float> editPoints(TimelineModel model, TimelineTrack track) {
        List<Float> points = new ArrayList<>();
        if (model != null) {
            for (TimelineMarker marker : model.getMarkers()) {
                if (marker != null) points.add(marker.getTime());
            }
        }
        if (track == null) return points;
        for (TimelineClip clip : track.getClips()) {
            if (clip == null) continue;
            points.add(clip.getStartTime());
            points.add(clip.getEndTime());
            for (var key : clip.getClipKeyframes()) {
                if (key != null) points.add(key.getTime());
            }
        }
        for (TimelineSelectable key : track.getAutomationKeyframes()) {
            if (key != null) points.add(key.getStartTime());
        }
        for (var path : track.getCameraPathClips()) {
            if (path == null) continue;
            points.add(path.getStartTime());
            points.add(path.getEndTime());
            if (path instanceof CustomPathClip custom) {
                for (CameraKeyframe key : custom.getKeyframes()) {
                    if (key != null) points.add(key.getTime());
                }
            }
        }
        return points;
    }

    /** Track that owns the selected clip or key. Markers alone do not choose a track. */
    public static TimelineTrack trackForSelection(TimelineModel model) {
        if (model == null) return null;
        TimelineClip selected = model.getSelectedClip();
        if (selected != null && selected.getParentTrack() != null) return selected.getParentTrack();
        for (Object item : model.getSelectedItems()) {
            TimelineTrack owner = owner(model, item);
            if (owner != null) return owner;
        }
        return null;
    }

    private static TimelineTrack owner(TimelineModel model, Object item) {
        if (item instanceof TimelineClip clip) return clip.getParentTrack();
        for (TimelineTrack track : model.getTracks()) {
            if (track == null) continue;
            if (item instanceof TimelineSelectable selectable && track.getAutomationKeyframes().contains(selectable)) {
                return track;
            }
            for (TimelineClip clip : track.getClips()) {
                if (clip.getClipKeyframes().contains(item)) return track;
            }
            if (item instanceof CameraKeyframe key) {
                for (var path : track.getCameraPathClips()) {
                    if (path instanceof CustomPathClip custom && custom.getKeyframes().contains(key)) return track;
                }
            }
        }
        return null;
    }
}
