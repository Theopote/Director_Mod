package com.director.export.video;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.playback.camera.CameraTrackSampler;

import java.util.Optional;

/**
 * DIR-032-02: Reject relative camera clips that cannot be sampled without a player/runtime pose.
 *
 * <p>Does not invent export entry from the live free-look camera. Users can fix clips via existing
 * Dolly/Crane start-anchor UI ({@code AlignStartToCurrentPosition=false} + start position) or by
 * placing a preceding deterministic shot / cut seed.
 */
public final class ExportCameraEntryPreflight {
    private ExportCameraEntryPreflight() {}

    /**
     * @return empty when the track is exportable; otherwise a blocking English reason
     *         (same style as {@link VideoRenderPipeline#requireCameraTrack}).
     */
    public static Optional<String> blockingIssue(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.CAMERA) {
            return Optional.empty();
        }
        if (track.isMuted()) {
            return Optional.of("Selected camera track is muted");
        }
        if (!track.hasCameraPathClips()) {
            return Optional.empty();
        }
        var probe = new CameraTrackSampler();
        for (CameraPathClip clip : track.getCameraPathClips()) {
            if (clip == null || !clip.isEnabled() || clip.getEndTime() <= clip.getStartTime()) {
                continue;
            }
            if (!CameraTrackSampler.needsRelativeDeterministicEntry(clip)) {
                continue;
            }
            float mid = clip.getStartTime()
                    + Math.min(0.05f, Math.max(1e-4f, (clip.getEndTime() - clip.getStartTime()) * 0.25f));
            if (probe.sampleSnapshot(track, java.util.List.of(), mid).isEmpty()) {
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
}
