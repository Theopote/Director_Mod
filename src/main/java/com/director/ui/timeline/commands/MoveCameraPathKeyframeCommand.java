package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.TimelineCameraController;

public class MoveCameraPathKeyframeCommand extends BaseTimelineCommand {
    private final CustomPathClip clip;
    private final CameraKeyframe keyframe;
    private final float oldTime;
    private final float newTime;
    private boolean moved;

    public MoveCameraPathKeyframeCommand(TimelineModel model, CustomPathClip clip, CameraKeyframe keyframe,
                                         float oldTime, float newTime) {
        super(model, "camera_path_keyframe_moved");
        this.clip = clip;
        this.keyframe = keyframe;
        this.oldTime = oldTime;
        this.newTime = newTime;
    }

    @Override
    protected void doExecute() {
        moved = apply(newTime);
    }

    @Override
    protected void doUndo() {
        if (!moved) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        if (apply(oldTime)) {
            moved = false;
        }
    }

    private boolean apply(float time) {
        if (clip == null || keyframe == null || !Float.isFinite(time)) {
            setResult(TimelineCommand.Result.REJECTED);
            return false;
        }
        if (isOwnerTrackLocked()) {
            setResult(TimelineCommand.Result.REJECTED);
            return false;
        }
        if (time < clip.getStartTime() - 1e-4f || time > clip.getEndTime() + 1e-4f) {
            setResult(TimelineCommand.Result.REJECTED);
            return false;
        }
        if (!clip.getKeyframes().contains(keyframe)) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return false;
        }
        if (Float.compare(keyframe.getTime(), time) == 0) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return false;
        }
        if (clip.getKeyframes().stream().anyMatch(k -> k != keyframe
                && Float.compare(k.getTime(), time) == 0)) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return false;
        }
        keyframe.setTime(time);
        clip.onKeyframeChanged();
        TimelineCameraController.getInstance().onKeyframeChanged();
        return true;
    }

    private boolean isOwnerTrackLocked() {
        if (model == null || clip == null) return false;
        for (var track : model.getTracks()) {
            if (track != null && track.getCameraPathClips().contains(clip)) {
                return track.isLocked();
            }
        }
        return false;
    }

    @Override
    public String getDescription() {
        return com.director.ui.timeline.interaction.TimelineKeyframeMoves.describe(1, newTime - oldTime);
    }

    @Override
    public boolean canUndo() {
        return moved;
    }
}
