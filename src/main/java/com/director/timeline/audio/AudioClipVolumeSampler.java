package com.director.timeline.audio;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.clip.ClipKeyframe;

import java.util.List;

/**
 * Pure, stateless volume automation sampler shared by preview and offline export.
 *
 * <p>Decouples offline export from preview runtime UUID maps so frozen snapshots
 * evaluate deterministically from their own {@link TimelineTrack} clips.</p>
 */
public final class AudioClipVolumeSampler {
    private static final float CLIP_RANGE_EPSILON = 0.0005f;

    private AudioClipVolumeSampler() {}

    /**
     * Resolves the volume automation multiplier for an {@link AudioEvent} against the
     * clips on its owning track, matching {@code TimelineAudioService.rebuildAudioLinksFromTimeline}
     * (last covering audio clip in track clip order wins).
     */
    public static float resolveEventVolumeMultiplier(TimelineTrack track, AudioEvent event) {
        if (track == null || event == null) {
            return 1.0f;
        }
        float time = event.getTime();
        if (!Float.isFinite(time)) {
            return 1.0f;
        }
        TimelineClip matched = null;
        for (TimelineClip clip : track.getClips()) {
            if (!isAudioVolumeClip(clip)) {
                continue;
            }
            if (time >= clip.getStartTime() - CLIP_RANGE_EPSILON
                    && time <= clip.getEndTime() + CLIP_RANGE_EPSILON) {
                matched = clip;
            }
        }
        return matched != null ? sampleClipVolume(matched, time) : 1.0f;
    }

    /**
     * Pure interpolation of {@link AudioClipKeyframe} volume automation at {@code time}.
     */
    public static float sampleClipVolume(TimelineClip clip, float time) {
        if (clip == null) {
            return 1.0f;
        }
        List<ClipKeyframe> keyframes = clip.getClipKeyframes();
        if (keyframes == null || keyframes.isEmpty()) {
            return 1.0f;
        }

        AudioClipKeyframe prev = null;
        AudioClipKeyframe next = null;
        for (ClipKeyframe kf : keyframes) {
            if (!(kf instanceof AudioClipKeyframe audioKf)) {
                continue;
            }
            if (audioKf.getTime() <= time) {
                prev = audioKf;
            }
            if (audioKf.getTime() >= time) {
                next = audioKf;
                break;
            }
        }

        if (prev == null && next == null) {
            return 1.0f;
        }
        if (prev == null) {
            return next.getVolume();
        }
        if (next == null || next == prev) {
            return prev.getVolume();
        }

        float span = next.getTime() - prev.getTime();
        if (span <= 0f) {
            return prev.getVolume();
        }
        float t = Math.clamp((time - prev.getTime()) / span, 0f, 1f);
        TimelineInterpolation interp = prev.getInterpolation();
        if (interp == TimelineInterpolation.STEP) {
            return prev.getVolume();
        }
        if (interp == TimelineInterpolation.SMOOTH) {
            t = t * t * (3f - 2f * t);
        }
        float v = prev.getVolume() + (next.getVolume() - prev.getVolume()) * t;
        return Math.clamp(v, 0f, 1f);
    }

    private static boolean isAudioVolumeClip(TimelineClip clip) {
        if (clip == null) {
            return false;
        }
        if (clip instanceof AudioTimelineClip) {
            return true;
        }
        for (ClipKeyframe kf : clip.getClipKeyframes()) {
            if (kf instanceof AudioClipKeyframe) {
                return true;
            }
        }
        return false;
    }
}
