package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import org.joml.Vector3f;

import java.util.Optional;

/** Build a detached shot completely before the editor records a single add-track command. */
public final class FollowCameraBaker {
    private FollowCameraBaker() {}
    public static final int MAX_INTERVALS = 1800;

    public static Optional<TimelineTrack> bake(TimelineTrack source, com.director.timeline.model.camera.path.CameraPathClip clip, int fps, String name) {
        float duration = clip.getDuration();
        if (!clip.isEnabled() || !source.getCameraPathClips().contains(clip) || fps < 1
                || !Float.isFinite(duration) || duration <= 0) return Optional.empty();
        int count = (int) Math.ceil(duration * fps);
        if (count > MAX_INTERVALS) return Optional.empty();

        var isolated = new TimelineTrack(name, TrackType.CAMERA);
        isolated.setCameraDefaultInterpolation(source.getCameraDefaultInterpolation());
        for (var existing : source.getCameraPathClips()) {
            if (existing == clip || (existing.isEnabled() && existing.getStartTime() < clip.getStartTime())) {
                isolated.addCameraPathClip(existing.copy());
            }
        }
        var sampler = new CameraTrackSampler(CameraAccessor::configuredFov,
                (id, time) -> com.director.actor.runtime.ActorRuntimeController.getInstance().sampleHistoricalActorEye(id, time));
        sampler.setCameraTrack(isolated);
        sampler.setScheduledEntry(true, null);
        sampler.setKeyframes(source.getAutomationKeyframes().stream()
                .filter(CameraKeyframe.class::isInstance).map(CameraKeyframe.class::cast)
                .map(CameraKeyframe::copy).toList());

        var baked = new CustomPathClip(name, clip.getStartTime(), clip.getEndTime());
        for (int i = 0; i <= count; i++) {
            float time = i == count ? clip.getEndTime() : clip.getStartTime() + (float)i / fps;
            if (i < count && time >= clip.getEndTime()) continue;
            // The right boundary belongs to the next shot.
            float at = Math.min(time, Math.nextDown(clip.getEndTime()));
            if (clip instanceof FollowPathClip follow && follow.targetAt(at) == null) return Optional.empty();
            var sample = sampler.sample(at).orElse(null);
            if (sample == null || !Double.isFinite(sample.position().lengthSquared())) return Optional.empty();
            var key = new CameraKeyframe(name + " " + i, time);
            var p = sample.position();
            key.setPosition(new Vector3f((float)p.x, (float)p.y, (float)p.z));
            key.setRotation(new Vector3f(sample.pitch(), sample.yaw(), sample.roll()));
            key.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);
            key.setFov(sample.fov());
            key.setNearPlane(sample.nearPlane());
            key.setFarPlane(sample.farPlane());
            key.setDepthOfFieldEnabled(sample.depthOfFieldEnabled());
            key.setFocusDistance(sample.focusDistance());
            key.setAperture(sample.aperture());
            baked.addKeyframe(key);
        }
        var result = new TimelineTrack(name, TrackType.CAMERA);
        result.copyCameraViewportFrom(source);
        result.addCameraPathClip(baked);
        return Optional.of(result);
    }
}
