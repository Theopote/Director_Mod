package com.director.export.video;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.playback.camera.CameraTrackSampler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * DIR-032-02 / DIR-033: Reject relative camera clips that cannot be sampled without a player pose.
 *
 * <p>Runs once per export task (not per frame). Scopes checks to the actual export time window while
 * still allowing predecessors outside that window to supply deterministic entry. Uses the same
 * track-level keyframes and {@link CameraTrackSampler#sampleSnapshot} rules as export sampling.
 */
public final class ExportCameraEntryPreflight {
    private static final AtomicInteger INVOCATIONS = new AtomicInteger();

    private ExportCameraEntryPreflight() {}

    /** Test seam: full content preflight calls since process start / last reset. */
    static int invocationCount() {
        return INVOCATIONS.get();
    }

    static void resetInvocationCount() {
        INVOCATIONS.set(0);
    }

    /**
     * Resolve the export sample window using the same rules as {@link VideoExportTask}.
     *
     * @return {@code [start, end]} where still frames use {@code start == end == stillTime}
     */
    public static float[] resolveExportRange(VideoExportSettings settings, float timelineDuration) {
        if (settings == null) {
            return new float[]{0f, 0f};
        }
        if (settings.format == VideoExportSettings.FORMAT_PNG_STILL) {
            float t = settings.stillTime;
            return new float[]{t, t};
        }
        if (settings.rangeMode == VideoExportSettings.RANGE_CUSTOM) {
            return new float[]{settings.customStartTime, settings.customEndTime};
        }
        float end = timelineDuration > 0f && Float.isFinite(timelineDuration) ? timelineDuration : 0f;
        return new float[]{0f, end};
    }

    /**
     * Full content preflight for a camera-track export. No-op for player-camera mode.
     * Increments the invocation counter exactly once per call.
     */
    public static Optional<String> blockingIssue(TimelineModel model, VideoExportSettings settings,
                                                 float timelineDuration) {
        if (settings == null || settings.cameraMode != VideoExportSettings.CAMERA_TRACK) {
            return Optional.empty();
        }
        INVOCATIONS.incrementAndGet();
        if (model == null) {
            return Optional.of("Timeline is unavailable");
        }
        TimelineTrack track;
        try {
            track = VideoRenderPipeline.requireCameraTrack(model, settings);
        } catch (IllegalStateException identity) {
            return Optional.of(identity.getMessage() == null ? "Selected timeline camera track is unavailable"
                    : identity.getMessage());
        }
        float[] range = resolveExportRange(settings, timelineDuration);
        return blockingIssue(track, range[0], range[1]);
    }

    /**
     * Full-track scan when no export window is available. Prefer
     * {@link #blockingIssue(TimelineTrack, float, float)} for task-scoped checks.
     */
    public static Optional<String> blockingIssue(TimelineTrack track) {
        if (track == null) {
            return Optional.empty();
        }
        float end = 0f;
        for (CameraPathClip clip : track.getCameraPathClips()) {
            if (clip != null) {
                end = Math.max(end, clip.getEndTime());
            }
        }
        return blockingIssue(track, 0f, end <= 0f ? Float.MAX_VALUE : end);
    }

    /**
     * Check relative clips that can be active in {@code [rangeStart, rangeEnd)} (still: single time).
     * Predecessors before {@code rangeStart} remain available through snapshot entry resolution.
     */
    public static Optional<String> blockingIssue(TimelineTrack track, float rangeStart, float rangeEnd) {
        if (track == null || track.getType() != TrackType.CAMERA) {
            return Optional.empty();
        }
        if (track.isMuted()) {
            return Optional.of("Selected camera track is muted");
        }
        if (!track.hasCameraPathClips()) {
            return Optional.empty();
        }
        if (!Float.isFinite(rangeStart) || !Float.isFinite(rangeEnd) || rangeStart < 0f) {
            return Optional.of("Invalid export range for camera entry preflight");
        }
        boolean still = rangeEnd == rangeStart;
        if (!still && rangeEnd <= rangeStart) {
            return Optional.of("Invalid export range for camera entry preflight");
        }

        List<CameraKeyframe> keyframes = collectTrackCameraKeyframes(track);
        var probe = new CameraTrackSampler();

        for (CameraPathClip clip : track.getCameraPathClips()) {
            if (clip == null || !clip.isEnabled() || clip.getEndTime() <= clip.getStartTime()) {
                continue;
            }
            if (!CameraTrackSampler.needsRelativeDeterministicEntry(clip)) {
                continue;
            }
            if (!clipTouchesExportWindow(clip, rangeStart, rangeEnd, still)) {
                continue;
            }
            float probeTime = probeTime(clip, rangeStart, rangeEnd, still);
            // Covered / inactive at the probe: formal sampling will not use this clip there.
            if (track.findActivePathClip(probeTime) != clip) {
                continue;
            }
            if (probe.sampleSnapshot(track, keyframes, probeTime).isEmpty()) {
                String name = clip.getName() == null || clip.getName().isBlank()
                        ? clip.getClass().getSimpleName()
                        : clip.getName();
                return Optional.of("Camera clip '" + name
                        + "' has no deterministic entry for export. "
                        + "Fix its start anchor in the inspector, or place a preceding shot / cut.");
            }
        }
        return Optional.empty();
    }

    static void requireOrThrow(TimelineModel model, VideoExportSettings settings, float timelineDuration) {
        blockingIssue(model, settings, timelineDuration).ifPresent(reason -> {
            throw new IllegalStateException(reason);
        });
    }

    /** Half-open window overlap, or exact still time inside the clip. */
    private static boolean clipTouchesExportWindow(CameraPathClip clip, float rangeStart, float rangeEnd,
                                                   boolean still) {
        if (still) {
            return clip.isActiveAt(rangeStart)
                    || (rangeStart == clip.getEndTime() && clip.getEndTime() > clip.getStartTime());
        }
        // Overlap of [start,end) with export [rangeStart, rangeEnd)
        return clip.getStartTime() < rangeEnd && clip.getEndTime() > rangeStart;
    }

    private static float probeTime(CameraPathClip clip, float rangeStart, float rangeEnd, boolean still) {
        float clipStart = clip.getStartTime();
        float clipEnd = clip.getEndTime();
        if (still) {
            if (clip.isActiveAt(rangeStart)) {
                return rangeStart;
            }
            // Endpoint hold: sample just inside the clip that ends at the still time.
            return Math.nextDown(clipEnd);
        }
        float windowStart = Math.max(clipStart, rangeStart);
        float windowEnd = Math.min(clipEnd, rangeEnd);
        if (!(windowEnd > windowStart)) {
            // Degenerate overlap at a boundary — probe just inside the clip if possible.
            return clipStart < clipEnd ? Math.min(clipStart, Math.nextDown(clipEnd)) : clipStart;
        }
        float span = windowEnd - windowStart;
        float probe = windowStart + Math.min(0.05f, Math.max(1e-4f, span * 0.25f));
        if (probe >= windowEnd) {
            probe = Math.nextDown(windowEnd);
        }
        if (probe < windowStart) {
            probe = windowStart;
        }
        // Keep probe inside the half-open clip interval.
        if (probe >= clipEnd) {
            probe = Math.nextDown(clipEnd);
        }
        if (probe < clipStart) {
            probe = clipStart;
        }
        return probe;
    }

    /** Same track-level keyframes as {@code TimelineCameraController.collectTrackCameraKeyframes}. */
    static List<CameraKeyframe> collectTrackCameraKeyframes(TimelineTrack track) {
        List<CameraKeyframe> result = new ArrayList<>();
        if (track == null || track.getType() != TrackType.CAMERA) {
            return result;
        }
        for (TimelineSelectable selectable : track.getAutomationKeyframes()) {
            if (selectable instanceof CameraKeyframe ck) {
                result.add(ck);
            }
        }
        result.sort(Comparator.comparing(CameraKeyframe::getTime));
        return result;
    }
}
