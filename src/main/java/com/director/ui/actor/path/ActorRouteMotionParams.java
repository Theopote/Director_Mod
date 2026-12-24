package com.director.ui.actor.path;

import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteSampler;

/**
 * Single authority helpers for route motion authoring UI.
 * ONCE average speed uses curve length / {@link ActorRouteClip#getSourceLength()}, never visible length.
 */
public final class ActorRouteMotionParams {
    public enum ControlMode { BY_DURATION, BY_SPEED }

    private ActorRouteMotionParams() {}

    public static float curveLength(ActorRouteClip clip) {
        if (clip == null || clip.getWaypoints().size() < 2) return 0f;
        return ActorRouteSampler.computeCurveLength(clip.getWaypoints(), clip.getInterpolationMode());
    }

    /** Average travel rate for ONCE (source clock). LOOP/PING_PONG use authored speed. */
    public static float averageSpeed(ActorRouteClip clip) {
        if (clip == null) return 0f;
        if (clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return Math.max(0.05f, clip.getSpeed());
        float length = curveLength(clip);
        float source = Math.max(0.0001f, clip.getSourceLength());
        return length / source;
    }

    public static float visibleLength(ActorRouteClip clip) {
        return clip == null ? 0f : Math.max(0f, clip.getLength());
    }

    public static float sourceLength(ActorRouteClip clip) {
        return clip == null ? 0f : Math.max(0f, clip.getSourceLength());
    }

    public static float sourceOffset(ActorRouteClip clip) {
        return clip == null ? 0f : Math.max(0f, clip.getSourceOffset());
    }

    public static boolean isTrimmed(ActorRouteClip clip) {
        if (clip == null) return false;
        return clip.getStoredSourceLength() != null
                || Math.abs(clip.getSourceOffset()) > 1e-4f
                || Math.abs(clip.getSourceLength() - clip.getLength()) > 1e-3f;
    }

    /**
     * Set complete ONCE source duration. Untrimmed clips also resize the visible range from start.
     * Trimmed clips keep the visible window and only update the source clock length.
     */
    public static void setOnceSourceDuration(ActorRouteClip clip, float durationSeconds) {
        if (clip == null || clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return;
        float duration = Math.max(0.1f, durationSeconds);
        if (!Float.isFinite(duration)) return;
        float length = curveLength(clip);
        float speed = Math.clamp(length / duration, 0.05f, 20f);
        clip.setSpeed(speed);
        if (!isTrimmed(clip) || clip.getStoredSourceLength() == null) {
            clip.setSourceClock(0f, null);
            clip.setTimeRange(clip.getStartTime(), clip.getStartTime() + duration);
        } else {
            clip.setSourceClock(clip.getSourceOffset(), duration);
        }
    }

    /** Set ONCE average speed by deriving source duration from curve length. */
    public static void setOnceAverageSpeed(ActorRouteClip clip, float blocksPerSecond) {
        if (clip == null || clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return;
        if (!Float.isFinite(blocksPerSecond)) return;
        float speed = Math.clamp(blocksPerSecond, 0.05f, 20f);
        float length = curveLength(clip);
        if (!(length > 1e-6f)) return;
        setOnceSourceDuration(clip, length / speed);
    }
}
