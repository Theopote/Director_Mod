package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * ResizePathClipCommand - 调整 Path Clip 大小的命令（左/右边缘拉伸）。
 *
 * <p>对 {@link CustomPathClip} 在首次执行前精确快照每个关键帧时间，确保 Undo 无浮点精度漂移。</p>
 */
public class ResizePathClipCommand extends BaseTimelineCommand {

    private final TimelineTrack track;
    private final CameraPathClip clip;
    private final float oldStart;
    private final float oldEnd;
    private final float newStart;
    private final float newEnd;
    private Map<UUID, Float> originalKeyframeTimes;
    private boolean resized;

    public ResizePathClipCommand(TimelineModel model, TimelineTrack track, CameraPathClip clip,
                                 float oldStart, float oldEnd, float newStart, float newEnd) {
        super(model, "path_clip_resized");
        this.track = track;
        this.clip = clip;
        this.oldStart = oldStart;
        this.oldEnd = oldEnd;
        this.newStart = newStart;
        this.newEnd = newEnd;
    }

    @Override
    protected void doExecute() {
        resized = false;
        if (track == null || clip == null) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (track.isLocked() || track.getType() != TrackType.CAMERA) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (!Float.isFinite(newStart) || !Float.isFinite(newEnd) || newStart < 0f || newEnd <= newStart) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (!track.getCameraPathClips().contains(clip)) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        if (track.hasCameraPathOverlap(newStart, newEnd, clip)) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (Float.compare(clip.getStartTime(), newStart) == 0
                && Float.compare(clip.getEndTime(), newEnd) == 0) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        if (clip instanceof CustomPathClip custom && originalKeyframeTimes == null) {
            originalKeyframeTimes = new HashMap<>();
            for (CameraKeyframe kf : custom.getKeyframes()) {
                if (kf != null && kf.getId() != null) {
                    originalKeyframeTimes.put(kf.getId(), kf.getTime());
                }
            }
        } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho && originalKeyframeTimes == null) {
            originalKeyframeTimes = new HashMap<>();
            for (var kf : ortho.getKeyframes()) {
                if (kf != null && kf.getId() != null) {
                    originalKeyframeTimes.put(kf.getId(), kf.getTime());
                }
            }
        }

        float previousStart = clip.getStartTime();
        float previousEnd = clip.getEndTime();
        if (clip instanceof CustomPathClip customPathClip) {
            customPathClip.remapKeyframes(previousStart, previousEnd, newStart, newEnd);
        } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip orthoPathClip) {
            orthoPathClip.remapKeyframes(previousStart, previousEnd, newStart, newEnd);
        }
        clip.setStartTime(newStart);
        clip.setEndTime(newEnd);
        resized = true;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    protected void doUndo() {
        if (!resized) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        if (!track.getCameraPathClips().contains(clip)) {
            throw new IllegalStateException("Path clip is missing from track: " + clip.getName());
        }
        if (clip instanceof CustomPathClip custom && originalKeyframeTimes != null) {
            for (CameraKeyframe kf : custom.getKeyframes()) {
                if (kf != null && kf.getId() != null && originalKeyframeTimes.containsKey(kf.getId())) {
                    kf.setTime(originalKeyframeTimes.get(kf.getId()));
                }
            }
            custom.onKeyframeChanged();
        } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho && originalKeyframeTimes != null) {
            for (var kf : ortho.getKeyframes()) {
                if (kf != null && kf.getId() != null && originalKeyframeTimes.containsKey(kf.getId())) {
                    kf.setTime(originalKeyframeTimes.get(kf.getId()));
                }
            }
            ortho.sortKeyframes();
        }
        clip.setStartTime(oldStart);
        clip.setEndTime(oldEnd);
        resized = false;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    public String getDescription() {
        return String.format("调整 Path Clip: %s (%.2fs-%.2fs -> %.2fs-%.2fs)",
                clip != null ? clip.getName() : "Path Clip",
                oldStart, oldEnd, newStart, newEnd);
    }

    @Override
    public boolean canUndo() {
        return resized;
    }
}
