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
 * DIR-032 / DIR-033 / DIR-046-02: Reject camera-track exports that cannot be sampled
 * deterministically across the actual export window.
 *
 * <p>Runs once per export task (not per frame). Shares coverage-hold semantics with
 * {@link ExportCameraCoverage} / {@code TimelineCameraController.applySampleForExport}.
 * Must finish before FFmpeg, audio encode, or world capture.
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
        return blockingIssue(track, range[0], range[1], settings.fps);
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

    /** Defaults to 30 fps probe density when settings are unavailable. */
    public static Optional<String> blockingIssue(TimelineTrack track, float rangeStart, float rangeEnd) {
        return blockingIssue(track, rangeStart, rangeEnd, 30);
    }

    /**
     * Validate relative-entry clips and full coverage (including hold regions) for
     * {@code [rangeStart, rangeEnd]} (still: single time).
     */
    public static Optional<String> blockingIssue(TimelineTrack track, float rangeStart, float rangeEnd,
                                                 int fps) {
        if (track == null || track.getType() != TrackType.CAMERA) {
            return Optional.empty();
        }
        if (track.isMuted()) {
            return Optional.of(formatIssue(track, null, rangeStart, -1,
                    "Selected camera track is muted",
                    "Unmute the camera track, or choose another camera track for export."));
        }
        if (!Float.isFinite(rangeStart) || !Float.isFinite(rangeEnd) || rangeStart < 0f) {
            return Optional.of("Invalid export range for camera entry preflight");
        }
        boolean still = rangeEnd == rangeStart;
        if (!still && rangeEnd <= rangeStart) {
            return Optional.of("Invalid export range for camera entry preflight");
        }

        boolean hasPathClips = track.hasCameraPathClips();
        List<CameraKeyframe> keyframes = collectTrackCameraKeyframes(track);
        if (!hasPathClips && keyframes.isEmpty()) {
            return Optional.of(formatIssue(track, null, rangeStart, -1,
                    "Selected camera track has no camera clips or keyframes",
                    "Add a camera path clip covering the export range."));
        }

        var probe = new CameraTrackSampler();

        // 1) Relative clips that need deterministic entry (DIR-032/033).
        Optional<String> relative = relativeEntryIssue(track, keyframes, probe, rangeStart, rangeEnd, still);
        if (relative.isPresent()) {
            return relative;
        }

        // 2) Coverage across the export window (DIR-046-02), including hold gaps.
        if (hasPathClips) {
            Optional<String> coverage = coverageIssue(track, keyframes, probe, rangeStart, rangeEnd, fps);
            if (coverage.isPresent()) {
                return coverage;
            }
        }

        return Optional.empty();
    }

    static void requireOrThrow(TimelineModel model, VideoExportSettings settings, float timelineDuration) {
        blockingIssue(model, settings, timelineDuration).ifPresent(reason -> {
            throw new IllegalStateException(reason);
        });
    }

    private static Optional<String> relativeEntryIssue(TimelineTrack track, List<CameraKeyframe> keyframes,
                                                       CameraTrackSampler probe, float rangeStart,
                                                       float rangeEnd, boolean still) {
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
            if (track.findActivePathClip(probeTime) != clip) {
                continue;
            }
            if (probe.sampleSnapshot(track, keyframes, probeTime).isEmpty()) {
                String name = clipName(clip);
                return Optional.of(formatIssue(track, name, probeTime, -1,
                        "Camera clip '" + name + "' has no deterministic entry for export",
                        "Fix its start anchor in the inspector, or place a preceding shot / cut."));
            }
        }
        return Optional.empty();
    }

    private static Optional<String> coverageIssue(TimelineTrack track, List<CameraKeyframe> keyframes,
                                                  CameraTrackSampler probe, float rangeStart,
                                                  float rangeEnd, int fps) {
        List<Float> probes = ExportCameraCoverage.coverageProbeTimes(track, rangeStart, rangeEnd, fps);
        int frameIndex = 0;
        for (Float time : probes) {
            if (time == null || !Float.isFinite(time)) {
                continue;
            }
            if (!ExportCameraCoverage.canResolve(probe, track, keyframes, time)) {
                String clipLabel = activeOrNeighborClipName(track, time);
                String reason = track.findActivePathClip(time) != null
                        ? "Camera sample unavailable inside clip"
                        : "Camera coverage gap cannot hold a deterministic pose";
                String advice = track.findActivePathClip(time) != null
                        ? "Repair the clip data or relative entry anchors around this time."
                        : "Extend the camera clip to cover this time, or ensure the preceding/following "
                        + "shot has a sampleable start/end pose.";
                return Optional.of(formatIssue(track, clipLabel, time, frameIndex, reason, advice));
            }
            frameIndex++;
        }
        return Optional.empty();
    }

    private static String activeOrNeighborClipName(TimelineTrack track, float time) {
        CameraPathClip active = track.findActivePathClip(time);
        if (active != null) {
            return clipName(active);
        }
        CameraPathClip pred = ExportCameraCoverage.latestClipEndingOnOrBefore(track, time);
        if (pred != null) {
            return clipName(pred);
        }
        CameraPathClip first = ExportCameraCoverage.earliestEnabledClip(track);
        return first == null ? null : clipName(first);
    }

    private static String clipName(CameraPathClip clip) {
        if (clip == null) {
            return null;
        }
        return clip.getName() == null || clip.getName().isBlank()
                ? clip.getClass().getSimpleName()
                : clip.getName();
    }

    private static String formatIssue(TimelineTrack track, String clipName, float time, int frameIndex,
                                      String reason, String advice) {
        StringBuilder sb = new StringBuilder();
        sb.append(reason);
        sb.append(" (track='").append(track != null ? track.getName() : "?").append('\'');
        if (clipName != null && !clipName.isBlank()) {
            sb.append(", clip='").append(clipName).append('\'');
        }
        sb.append(", time=").append(String.format(java.util.Locale.ROOT, "%.3f", time)).append('s');
        if (frameIndex >= 0) {
            sb.append(", probe#").append(frameIndex);
        }
        sb.append("). ").append(advice);
        return sb.toString();
    }

    /** Half-open window overlap, or exact still time inside the clip. */
    private static boolean clipTouchesExportWindow(CameraPathClip clip, float rangeStart, float rangeEnd,
                                                   boolean still) {
        if (still) {
            return clip.isActiveAt(rangeStart)
                    || (rangeStart == clip.getEndTime() && clip.getEndTime() > clip.getStartTime());
        }
        return clip.getStartTime() < rangeEnd && clip.getEndTime() > rangeStart;
    }

    private static float probeTime(CameraPathClip clip, float rangeStart, float rangeEnd, boolean still) {
        float clipStart = clip.getStartTime();
        float clipEnd = clip.getEndTime();
        if (still) {
            if (clip.isActiveAt(rangeStart)) {
                return rangeStart;
            }
            return Math.nextDown(clipEnd);
        }
        float windowStart = Math.max(clipStart, rangeStart);
        float windowEnd = Math.min(clipEnd, rangeEnd);
        if (!(windowEnd > windowStart)) {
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
