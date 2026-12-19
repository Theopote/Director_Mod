package com.director.export.video;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * DIR-046-01: Deterministic camera coverage for export gaps.
 *
 * <p>When the playhead sits outside every path clip's half-open {@code [start, end)} interval,
 * export holds a pose computed from timeline data (never runtime {@code lastSample} / player view):
 * <ul>
 *   <li>Tail or mid-gap after a clip → last sampleable instant of that predecessor</li>
 *   <li>Leading gap before the first clip → that clip's start pose</li>
 *   <li>Contiguous boundary → next clip is active; no hold</li>
 * </ul>
 * Active clips that fail to sample (corrupt / relative without entry) are not masked.
 */
public final class ExportCameraCoverage {
    private ExportCameraCoverage() {}

    /**
     * Resolve a hold pose when {@code timeSeconds} has no active path clip.
     *
     * @return empty when hold is not applicable or the held instant itself cannot sample
     */
    public static Optional<CameraSample> holdSample(CameraTrackSampler sampler, TimelineTrack track,
                                                    List<CameraKeyframe> keyframes, float timeSeconds) {
        if (sampler == null || track == null || track.getType() != TrackType.CAMERA || track.isMuted()) {
            return Optional.empty();
        }
        if (!Float.isFinite(timeSeconds) || timeSeconds < 0f) {
            return Optional.empty();
        }
        // Active clip with empty live sample must surface as failure — do not invent a hold.
        if (track.findActivePathClip(timeSeconds) != null) {
            return Optional.empty();
        }

        CameraPathClip predecessor = latestClipEndingOnOrBefore(track, timeSeconds);
        if (predecessor != null) {
            float holdAt = holdInstantForClipEnd(predecessor);
            if (!Float.isFinite(holdAt)) {
                return Optional.empty();
            }
            return sampler.sampleSnapshot(track, keyframes, holdAt);
        }

        CameraPathClip first = earliestEnabledClip(track);
        if (first != null && timeSeconds < first.getStartTime()) {
            return sampler.sampleSnapshot(track, keyframes, first.getStartTime());
        }
        return Optional.empty();
    }

    /** Last sampleable time inside {@code [start, end)} for a finished clip. */
    public static float holdInstantForClipEnd(CameraPathClip clip) {
        if (clip == null) {
            return Float.NaN;
        }
        float start = clip.getStartTime();
        float end = clip.getEndTime();
        if (!(end > start)) {
            return Float.NaN;
        }
        float holdAt = Math.nextDown(end);
        if (holdAt < start) {
            holdAt = start;
        }
        return holdAt;
    }

    public static CameraPathClip latestClipEndingOnOrBefore(TimelineTrack track, float timeSeconds) {
        if (track == null) {
            return null;
        }
        CameraPathClip best = null;
        for (CameraPathClip clip : track.getCameraPathClips()) {
            if (!isSampleableClip(clip)) {
                continue;
            }
            if (clip.getEndTime() <= timeSeconds) {
                if (best == null
                        || clip.getEndTime() > best.getEndTime()
                        || (Float.compare(clip.getEndTime(), best.getEndTime()) == 0
                        && clip.getStartTime() > best.getStartTime())) {
                    best = clip;
                }
            }
        }
        return best;
    }

    public static CameraPathClip earliestEnabledClip(TimelineTrack track) {
        if (track == null) {
            return null;
        }
        CameraPathClip best = null;
        for (CameraPathClip clip : track.getCameraPathClips()) {
            if (!isSampleableClip(clip)) {
                continue;
            }
            if (best == null || clip.getStartTime() < best.getStartTime()) {
                best = clip;
            }
        }
        return best;
    }

    public static boolean isSampleableClip(CameraPathClip clip) {
        return clip != null && clip.isEnabled() && clip.getEndTime() > clip.getStartTime();
    }

    /**
     * Whether export can resolve a camera pose at {@code time} under the same rules as
     * {@link com.director.timeline.playback.camera.TimelineCameraController#applySampleForExport}.
     */
    public static boolean canResolve(CameraTrackSampler sampler, TimelineTrack track,
                                     List<CameraKeyframe> keyframes, float timeSeconds) {
        if (sampler == null || track == null || track.isMuted()) {
            return false;
        }
        if (track.findActivePathClip(timeSeconds) != null) {
            return sampler.sampleSnapshot(track, keyframes, timeSeconds).isPresent();
        }
        return holdSample(sampler, track, keyframes, timeSeconds).isPresent();
    }

    /**
     * Boundary-aware probe times for {@code [rangeStart, rangeEnd]} (still: single instant).
     * Caps density so preflight stays offline-cheap.
     */
    public static List<Float> coverageProbeTimes(TimelineTrack track, float rangeStart, float rangeEnd,
                                                 int fps) {
        List<Float> probes = new ArrayList<>();
        if (!Float.isFinite(rangeStart) || !Float.isFinite(rangeEnd) || rangeStart < 0f) {
            return probes;
        }
        boolean still = Float.compare(rangeStart, rangeEnd) == 0;
        if (still) {
            probes.add(rangeStart);
            return probes;
        }
        if (!(rangeEnd > rangeStart)) {
            return probes;
        }

        probes.add(rangeStart);
        if (track != null) {
            for (CameraPathClip clip : track.getCameraPathClips()) {
                if (!isSampleableClip(clip)) {
                    continue;
                }
                addBoundary(probes, clip.getStartTime(), rangeStart, rangeEnd);
                addBoundary(probes, clip.getEndTime(), rangeStart, rangeEnd);
                float holdAt = holdInstantForClipEnd(clip);
                if (Float.isFinite(holdAt)) {
                    addBoundary(probes, holdAt, rangeStart, rangeEnd);
                }
            }
        }

        int safeFps = Math.max(1, Math.min(fps, 120));
        float step = 1f / safeFps;
        // Hard cap: interval analysis + at most ~2 minutes of frame-grid at 30fps-equivalent.
        int maxGrid = 3600;
        int added = 0;
        for (float t = rangeStart + step; t < rangeEnd && added < maxGrid; t += step, added++) {
            probes.add(t);
        }
        probes.add(rangeEnd);
        probes.sort(Comparator.naturalOrder());
        // Deduplicate near-identical floats from boundary + grid.
        List<Float> unique = new ArrayList<>(probes.size());
        Float last = null;
        for (Float t : probes) {
            if (last == null || Float.compare(last, t) != 0) {
                unique.add(t);
                last = t;
            }
        }
        return unique;
    }

    private static void addBoundary(List<Float> probes, float time, float rangeStart, float rangeEnd) {
        if (!Float.isFinite(time)) {
            return;
        }
        if (time >= rangeStart && time <= rangeEnd) {
            probes.add(time);
        }
    }
}
