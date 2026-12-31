package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;

/**
 * MovePathClipCommand - 移动 Path Clip 的命令（支持同轨道与跨摄像机轨道移动及 Undo/Redo）。
 */
public class MovePathClipCommand extends BaseTimelineCommand {

    private final TimelineTrack sourceTrack;
    private final TimelineTrack targetTrack;
    private final CameraPathClip clip;
    private final float oldStart;
    private final float oldEnd;
    private final float newStart;
    private final float newEnd;
    private boolean moved;

    public MovePathClipCommand(TimelineModel model, TimelineTrack track, CameraPathClip clip,
                               float oldStart, float oldEnd, float newStart, float newEnd) {
        this(model, track, track, clip, oldStart, oldEnd, newStart, newEnd);
    }

    public MovePathClipCommand(TimelineModel model, TimelineTrack sourceTrack, TimelineTrack targetTrack,
                               CameraPathClip clip, float oldStart, float oldEnd,
                               float newStart, float newEnd) {
        super(model, "path_clip_moved");
        this.sourceTrack = sourceTrack;
        this.targetTrack = targetTrack;
        this.clip = clip;
        this.oldStart = oldStart;
        this.oldEnd = oldEnd;
        this.newStart = newStart;
        this.newEnd = newEnd;
    }

    @Override
    protected void doExecute() {
        moved = false;
        if (sourceTrack == null || targetTrack == null || clip == null) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (sourceTrack.isLocked() || targetTrack.isLocked()) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (sourceTrack.getType() != TrackType.CAMERA || targetTrack.getType() != TrackType.CAMERA) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (!Float.isFinite(newStart) || !Float.isFinite(newEnd) || newStart < 0f || newEnd <= newStart) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (!sourceTrack.getCameraPathClips().contains(clip)) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        boolean crossTrack = sourceTrack != targetTrack;
        if (crossTrack && targetTrack.getCameraPathClips().contains(clip)) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (targetTrack.hasCameraPathOverlap(newStart, newEnd, crossTrack ? null : clip)) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (!crossTrack
                && Float.compare(clip.getStartTime(), newStart) == 0
                && Float.compare(clip.getEndTime(), newEnd) == 0) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }

        if (crossTrack) {
            sourceTrack.removeCameraPathClip(clip);
            targetTrack.addCameraPathClip(clip);
        }
        applyTimes(newStart, newEnd);
        moved = true;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    private void applyTimes(float start, float end) {
        if (clip instanceof CustomPathClip customPathClip) {
            customPathClip.offsetKeyframes(start - clip.getStartTime());
        } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip orthoPathClip) {
            orthoPathClip.offsetKeyframes(start - clip.getStartTime());
        }
        clip.setStartTime(start);
        clip.setEndTime(end);
    }

    @Override
    protected void doUndo() {
        if (!moved) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        if (!targetTrack.getCameraPathClips().contains(clip)) {
            throw new IllegalStateException("Path clip is missing from track: " + clip.getName());
        }
        if (sourceTrack != targetTrack) {
            targetTrack.removeCameraPathClip(clip);
            sourceTrack.addCameraPathClip(clip);
        }
        applyTimes(oldStart, oldEnd);
        moved = false;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    public String getDescription() {
        return String.format("移动 Path Clip: %s (%.2fs-%.2fs -> %.2fs-%.2fs)",
                clip != null ? clip.getName() : "Path Clip",
                oldStart, oldEnd, newStart, newEnd);
    }

    @Override
    public boolean canUndo() {
        return moved;
    }
}
