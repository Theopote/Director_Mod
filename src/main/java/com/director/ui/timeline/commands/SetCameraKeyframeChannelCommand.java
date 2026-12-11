package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.playback.camera.CameraCurveChannels;
import com.director.timeline.playback.camera.TimelineCameraController;

import java.util.Locale;

/** Changes one camera-key channel and keeps the previous value for undo. */
public final class SetCameraKeyframeChannelCommand extends BaseTimelineCommand {
    private final CameraKeyframe keyframe;
    private final CameraCurveChannels channel;
    private final float oldValue;
    private final float newValue;
    private boolean applied;

    public SetCameraKeyframeChannelCommand(TimelineModel model, CameraKeyframe keyframe,
                                           CameraCurveChannels channel, float newValue) {
        super(model, "camera_channel_changed");
        this.keyframe = keyframe;
        this.channel = channel;
        this.oldValue = keyframe == null || channel == null ? 0f : channel.read(keyframe);
        this.newValue = newValue;
    }

    @Override
    protected void doExecute() {
        if (keyframe == null || channel == null || Float.compare(oldValue, newValue) == 0) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        channel.write(keyframe, newValue);
        applied = true;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    protected void doUndo() {
        if (!applied) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        channel.write(keyframe, oldValue);
        applied = false;
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    public boolean canUndo() {
        return applied;
    }

    @Override
    public String getDescription() {
        if (channel == CameraCurveChannels.FOV) {
            return String.format(Locale.ROOT, "改 FOV %.0f→%.0f", oldValue, newValue);
        }
        return String.format(Locale.ROOT, "改 %s %.2f→%.2f", channel == null ? "?" : channel.label(), oldValue, newValue);
    }
}
