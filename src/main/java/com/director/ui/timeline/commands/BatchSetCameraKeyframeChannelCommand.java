package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.playback.camera.CameraCurveChannels;
import com.director.timeline.playback.camera.TimelineCameraController;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 批量修改多个摄像机关键帧在同一通道上的数值（支持一次 Undo/Redo）。
 */
public final class BatchSetCameraKeyframeChannelCommand extends BaseTimelineCommand {

    private final CameraCurveChannels channel;
    private final List<CameraKeyframe> keyframes = new ArrayList<>();
    private final List<Float> oldValues = new ArrayList<>();
    private final List<Float> newValues = new ArrayList<>();
    private final List<Integer> changedIndices = new ArrayList<>();

    public BatchSetCameraKeyframeChannelCommand(TimelineModel model,
                                                CameraCurveChannels channel,
                                                List<CameraKeyframe> keyframes,
                                                float deltaValue) {
        super(model, "camera_channel_changed_batch");
        this.channel = channel;
        if (channel != null && keyframes != null && Float.isFinite(deltaValue)) {
            for (CameraKeyframe key : keyframes) {
                if (key == null) continue;
                float oldVal = channel.read(key);
                float newVal = oldVal + deltaValue;
                if (!Float.isFinite(newVal)) continue;
                this.keyframes.add(key);
                this.oldValues.add(oldVal);
                this.newValues.add(newVal);
            }
        }
    }

    @Override
    protected void doExecute() {
        if (channel == null || keyframes.isEmpty()) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        changedIndices.clear();
        for (int i = 0; i < keyframes.size(); i++) {
            float oldVal = oldValues.get(i);
            float newVal = newValues.get(i);
            if (Float.compare(oldVal, newVal) == 0) continue;
            channel.write(keyframes.get(i), newVal);
            changedIndices.add(i);
        }
        if (changedIndices.isEmpty()) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    protected void doUndo() {
        if (changedIndices.isEmpty()) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        for (int i = changedIndices.size() - 1; i >= 0; i--) {
            int idx = changedIndices.get(i);
            channel.write(keyframes.get(idx), oldValues.get(idx));
        }
        changedIndices.clear();
        TimelineCameraController.getInstance().onKeyframeChanged();
    }

    @Override
    public boolean canUndo() {
        return !changedIndices.isEmpty();
    }

    @Override
    public String getDescription() {
        return String.format(Locale.ROOT, "批量调整 %s（%d 帧）",
                channel == null ? "?" : channel.label(), changedIndices.size());
    }
}
