package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.timeline.playback.camera.ProceduralToCustomCameraConverter;
import com.director.timeline.playback.camera.TimelineCameraController;

/**
 * Phase 2.9-C.4 (C4-08): 将程序化摄像机片段原子转换为 Custom 摄像机片段（支持单次 Undo/Redo）。
 * 转换失败时拒绝执行并保持原片段与轨道状态完全不变。
 */
public final class ConvertProceduralCameraToCustomCommand extends BaseTimelineCommand {

    private final TimelineTrack track;
    private final CameraPathClip sourceClip;
    private final CameraTrackSampler sampler;

    private CustomPathClip convertedClip;
    private ProceduralToCustomCameraConverter.ConversionMetrics metrics;
    private String rejectReason;
    private boolean applied;

    public ConvertProceduralCameraToCustomCommand(TimelineModel model, TimelineTrack track, CameraPathClip sourceClip) {
        this(model, track, sourceClip, new CameraTrackSampler());
    }

    public ConvertProceduralCameraToCustomCommand(TimelineModel model, TimelineTrack track,
                                                  CameraPathClip sourceClip, CameraTrackSampler sampler) {
        super(model, "convert_procedural_camera_to_custom");
        this.track = track;
        this.sourceClip = sourceClip;
        this.sampler = sampler != null ? sampler : new CameraTrackSampler();
    }

    public CustomPathClip getConvertedClip() {
        return convertedClip;
    }

    public ProceduralToCustomCameraConverter.ConversionMetrics getMetrics() {
        return metrics;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    @Override
    protected void doExecute() {
        applied = false;
        rejectReason = null;

        if (track == null || sourceClip == null || !track.getCameraPathClips().contains(sourceClip)) {
            reject("gui.director.camera.convert.err_invalid");
            return;
        }
        if (track.isLocked()) {
            reject("gui.director.camera.convert.err_locked");
            return;
        }

        if (convertedClip == null) {
            var res = ProceduralToCustomCameraConverter.convert(track, sourceClip, sampler);
            if (!res.isSuccess()) {
                reject(res.errorKey());
                return;
            }
            convertedClip = res.customClip();
            metrics = res.metrics();
        }

        track.removeCameraPathClip(sourceClip);
        track.addCameraPathClip(convertedClip);

        if (model != null && model.isSelected(sourceClip)) {
            model.selectItem(convertedClip, false);
        }
        TimelineCameraController.getInstance().onKeyframeChanged();
        applied = true;
    }

    @Override
    protected void doUndo() {
        if (!applied || track == null || convertedClip == null || sourceClip == null) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        track.removeCameraPathClip(convertedClip);
        track.addCameraPathClip(sourceClip);
        if (model != null && model.isSelected(convertedClip)) {
            model.selectItem(sourceClip, false);
        }
        TimelineCameraController.getInstance().onKeyframeChanged();
        applied = false;
    }

    @Override
    public boolean canUndo() {
        return applied;
    }

    private void reject(String reasonKey) {
        this.rejectReason = reasonKey;
        this.applied = false;
        setResult(TimelineCommand.Result.REJECTED);
    }

    @Override
    public String getDescription() {
        return "Convert procedural camera clip to Custom Camera";
    }
}
