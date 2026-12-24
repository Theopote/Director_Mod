package com.director.ui.actor.path;

import com.director.actor.path.ActorPathLibraryManager;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.playback.entity.ActorRouteMotion;
import com.director.timeline.playback.entity.ActorRouteSampler;
import org.joml.Vector3f;

import java.util.List;
import java.util.UUID;

/**
 * Single authority helpers for route motion authoring UI.
 * ONCE average speed uses curve length / {@link ActorRouteClip#getSourceLength()}, never visible length.
 * LOOP / PING_PONG use authored {@link ActorRouteClip#getSpeed()}.
 */
public final class ActorRouteMotionParams {
    public enum ControlMode { BY_DURATION, BY_SPEED }

    private static final float MIN_DURATION = 0.1f;
    private static final float MIN_SPEED = 0.05f;
    private static final float MAX_AUTHORED_SPEED = 20f;

    /** Soft per-clip length memo — invalidated when geometry signature changes. Not a global cache. */
    private static ActorRouteClip lengthClip;
    private static int lengthSignature;
    private static float lengthValue;

    private ActorRouteMotionParams() {}

    public static float curveLength(ActorRouteClip clip) {
        if (clip == null || clip.getWaypoints().size() < 2) return 0f;
        int signature = geometrySignature(clip);
        if (clip == lengthClip && signature == lengthSignature) return lengthValue;
        lengthClip = clip;
        lengthSignature = signature;
        lengthValue = ActorRouteSampler.computeCurveLength(clip.getWaypoints(), clip.getInterpolationMode());
        return lengthValue;
    }

    /** Average travel rate for ONCE (source clock). LOOP/PING_PONG use authored speed. */
    public static float averageSpeed(ActorRouteClip clip) {
        return averageSpeed(clip, curveLength(clip));
    }

    public static float averageSpeed(ActorRouteClip clip, float curveLengthBlocks) {
        if (clip == null) return 0f;
        if (clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return Math.max(MIN_SPEED, clip.getSpeed());
        float source = Math.max(0.0001f, clip.getSourceLength());
        return Math.max(0f, curveLengthBlocks) / source;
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
     * True when the visible window's source phase lies entirely after the ONCE travel ends.
     * Runtime clamps to the endpoint — legal but worth surfacing in the inspector.
     */
    public static boolean isFullyPastSource(ActorRouteClip clip) {
        if (clip == null || clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return false;
        return clip.getSourceOffset() >= clip.getSourceLength() - 1e-4f;
    }

    /** Visible window only partially overlaps the ONCE source travel. */
    public static boolean isPartiallyPastSource(ActorRouteClip clip) {
        if (clip == null || clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return false;
        float end = clip.getSourceOffset() + clip.getLength();
        return end > clip.getSourceLength() + 1e-4f && !isFullyPastSource(clip);
    }

    /**
     * Set complete ONCE source duration (explicit retime).
     * Trimmed clips keep timeline placement and {@code sourceOffset}; untrimmed clips resize the visible range.
     * @return false when input is rejected (no mutation)
     */
    public static boolean setOnceSourceDuration(ActorRouteClip clip, float durationSeconds) {
        if (clip == null || clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return false;
        if (!Float.isFinite(durationSeconds) || durationSeconds < MIN_DURATION) return false;
        float length = curveLength(clip);
        if (!(length > 1e-6f) || !Float.isFinite(length)) return false;
        float end = clip.getStartTime() + durationSeconds;
        if (!Float.isFinite(end) || end > 1.0e6f) return false;
        // Seed authored speed for LOOP/PING_PONG switches; ONCE runtime uses sourceLength.
        float derived = length / durationSeconds;
        if (!Float.isFinite(derived) || derived <= 0f) return false;
        clip.setSpeed(Math.clamp(derived, MIN_SPEED, MAX_AUTHORED_SPEED));
        if (!isTrimmed(clip) || clip.getStoredSourceLength() == null) {
            clip.setSourceClock(0f, null);
            clip.setTimeRange(clip.getStartTime(), end);
        } else {
            clip.setSourceClock(clip.getSourceOffset(), durationSeconds);
        }
        return true;
    }

    /**
     * Set ONCE average speed by deriving source duration from curve length.
     * Rejects non-finite, out-of-authored-range, and zero-length paths.
     */
    public static boolean setOnceAverageSpeed(ActorRouteClip clip, float blocksPerSecond) {
        if (clip == null || clip.getLoopMode() != ActorRouteClip.LoopMode.ONCE) return false;
        if (!Float.isFinite(blocksPerSecond) || blocksPerSecond < MIN_SPEED || blocksPerSecond > MAX_AUTHORED_SPEED)
            return false;
        float length = curveLength(clip);
        if (!(length > 1e-6f)) return false;
        return setOnceSourceDuration(clip, length / blocksPerSecond);
    }

    /**
     * Visible-duration edit using existing Trim semantics (preserves source clock length).
     * Right-edge style: keep start, change end.
     */
    public static boolean trimVisibleDuration(ActorRouteClip clip, float visibleSeconds) {
        if (clip == null || !Float.isFinite(visibleSeconds) || visibleSeconds < MIN_DURATION) return false;
        float start = clip.getStartTime();
        float end = start + visibleSeconds;
        if (!Float.isFinite(end) || end <= start) return false;
        try {
            clip.trimTimeRange(start, end);
            return true;
        } catch (IllegalArgumentException rejected) {
            return false;
        }
    }

    /**
     * Path-sampled travel speed at timeline time (not full actor world velocity).
     * Returns 0 outside the visible window, when muted, or when the curve has no length.
     */
    public static float playheadSampleSpeed(ActorRouteClip clip, float timelineSeconds) {
        if (clip == null || clip.isMuted()) return 0f;
        if (!Float.isFinite(timelineSeconds)) return 0f;
        if (timelineSeconds < clip.getStartTime() - 1e-4f || timelineSeconds > clip.getEndTime() + 1e-4f)
            return 0f;
        float length = curveLength(clip);
        if (!(length > 1e-6f)) return 0f;
        float local = clip.sourceTime(timelineSeconds);
        if (!Float.isFinite(local)) return 0f;
        if (clip.getLoopMode() == ActorRouteClip.LoopMode.ONCE) {
            if (local <= 0f || local >= clip.getSourceLength() - 1e-4f) return 0f;
            return ActorRouteMotion.once(clip, local).speed();
        }
        if (clip.hasEndpointTurns())
            return ActorRouteMotion.stopTurn(clip, local).speed();
        return Math.max(MIN_SPEED, clip.getSpeed());
    }

    /** Drop soft length memo (project switch / independent bake / tests). */
    public static void invalidateLengthCache() {
        lengthClip = null;
        lengthSignature = 0;
        lengthValue = 0f;
    }

    /**
     * Geometry identity for length memo. Shared paths use library revision; independent paths
     * hash every control point so mid-path edits invalidate the cache.
     */
    private static int geometrySignature(ActorRouteClip clip) {
        List<Vector3f> waypoints = clip.getWaypoints();
        int hash = waypoints.size() * 31 + clip.getInterpolationMode().ordinal();
        UUID sourceId = clip.getSourcePathId();
        if (sourceId != null) {
            hash = hash * 31 + sourceId.hashCode();
            hash = hash * 31 + Long.hashCode(ActorPathLibraryManager.getInstance().geometryRevision());
        }
        for (int i = 0; i < waypoints.size(); i++) {
            Vector3f p = waypoints.get(i);
            if (p == null) {
                hash = hash * 31;
                continue;
            }
            hash = hash * 31 + Float.hashCode(p.x);
            hash = hash * 31 + Float.hashCode(p.y);
            hash = hash * 31 + Float.hashCode(p.z);
        }
        return hash;
    }
}
