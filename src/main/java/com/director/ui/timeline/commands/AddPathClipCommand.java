package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.path.CameraPathClip;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * AddPathClipCommand - 添加 Path Clip 的命令
 * 
 * <p>用于支持撤销/重做的 Path Clip 创建操作。
 * 
 * @author Director Team
 * @version 1.0
 */
public class AddPathClipCommand extends BaseTimelineCommand {

    private static final Logger LOGGER = LoggerFactory.getLogger(AddPathClipCommand.class);
    
    private final TimelineTrack track;
    private final CameraPathClip clip;
    private final boolean strictNoOverlap;
    private boolean added;
    private com.director.timeline.model.camera.CameraKeyframe entryKey;
    
    public AddPathClipCommand(TimelineModel model, TimelineTrack track, CameraPathClip clip) {
        this(model, track, clip, false);
    }

    public AddPathClipCommand(TimelineModel model, TimelineTrack track, CameraPathClip clip, boolean strictNoOverlap) {
        super(model, "path_clip_added");
        this.track = track;
        this.clip = clip;
        this.strictNoOverlap = strictNoOverlap;
    }
    
    @Override
    protected void doExecute() {
        added = false;
        if (track == null || clip == null) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (track.isLocked() || track.getType() != com.director.timeline.model.TrackType.CAMERA) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        float originalStart = clip.getStartTime();
        float originalEnd = clip.getEndTime();
        if (!Float.isFinite(originalStart) || !Float.isFinite(originalEnd)
                || originalStart < 0f || originalEnd <= originalStart) {
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (track.getCameraPathClips().contains(clip)) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }

        if (track.hasCameraPathOverlap(originalStart, originalEnd, null)) {
            if (strictNoOverlap) {
                LOGGER.warn("[AddPathClipCommand] 拒绝重叠 Path Clip: {} @ {}s-{}s",
                        clip.getName(), originalStart, originalEnd);
                setResult(TimelineCommand.Result.REJECTED);
                return;
            }
            float length = originalEnd - originalStart;
            float resolved = track.resolvePathClipStartTime(originalStart, length, clip);
            clip.setStartTime(resolved);
            clip.setEndTime(resolved + length);
            if (track.hasCameraPathOverlap(clip.getStartTime(), clip.getEndTime(), clip)) {
                clip.setStartTime(originalStart);
                clip.setEndTime(originalEnd);
                LOGGER.warn("[AddPathClipCommand] 跳过重叠 Path Clip: {} @ {}s-{}s",
                        clip.getName(), originalStart, originalEnd);
                setResult(TimelineCommand.Result.NO_CHANGE);
                return;
            }
        }
        
        if (entryKey == null && track.getCameraPathClips().isEmpty() && !track.hasAutomationKeyframes()
                && !(clip instanceof com.director.timeline.model.camera.path.RecordedPathClip)
                && !(clip instanceof com.director.timeline.model.camera.path.CustomPathClip)
                && !(clip instanceof com.director.timeline.model.camera.path.FollowPathClip)) {
            var candidate = new com.director.timeline.model.camera.CameraKeyframe("Camera entry", clip.getStartTime());
            var capture = com.director.timeline.playback.camera.TimelineCameraController.getInstance().captureFromCurrentCamera(candidate);
            if (capture != com.director.timeline.playback.camera.TimelineCameraController.CaptureResult.CAPTURED) {
                var seed = com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
                if (seed == null || seed == com.director.timeline.playback.camera.CameraSample.EMPTY) {
                    LOGGER.warn("[AddPathClipCommand] Cannot create procedural shot without a camera entry sample ({})", capture);
                    setResult(TimelineCommand.Result.REJECTED);
                    return;
                }
                var position = seed.position();
                candidate.setPosition(new org.joml.Vector3f((float)position.x,(float)position.y,(float)position.z));
                candidate.setRotation(new org.joml.Vector3f(seed.pitch(),seed.yaw(),seed.roll()));
                candidate.setFov(seed.fov());candidate.setNearPlane(seed.nearPlane());candidate.setFarPlane(seed.farPlane());
                candidate.setDepthOfFieldEnabled(seed.depthOfFieldEnabled());candidate.setFocusDistance(seed.focusDistance());candidate.setAperture(seed.aperture());
            }
            entryKey = candidate;
        }
        if (entryKey != null && track.getAutomationKeyframes().stream().noneMatch(key -> key.getId().equals(entryKey.getId())))
            track.addAutomationKeyframe(entryKey);
        track.addCameraPathClip(clip);
        added = track.getCameraPathClips().contains(clip);
        if (!added) {
            if (entryKey != null) track.removeAutomationKeyframe(entryKey.getId());
            setResult(TimelineCommand.Result.NO_CHANGE);
        } else {
            com.director.timeline.playback.camera.TimelineCameraController.getInstance().onKeyframeChanged();
        }
        
        // ⭐ 性能优化：BaseTimelineCommand.execute() 已经会调用 notifyModelChanged() → markDirty()
        // 这里不需要再次调用 markDirty()，避免重复触发模型变更通知
    }
    
    @Override
    protected void doUndo() {
        if (track == null || clip == null || !added) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }

        track.removeCameraPathClip(clip);
        if (entryKey != null) track.removeAutomationKeyframe(entryKey.getId());
        added = false;
        com.director.timeline.playback.camera.TimelineCameraController.getInstance().onKeyframeChanged();
        
        // ⭐ 性能优化：BaseTimelineCommand.undo() 已经会调用 notifyModelChanged() → markDirty()
        // 这里不需要再次调用 markDirty()，避免重复触发模型变更通知
    }
    
    @Override
    public String getDescription() {
        return String.format("添加 Path Clip: %s @ %.2fs-%.2fs",
                clip != null ? clip.getName() : "Path Clip",
                clip != null ? clip.getStartTime() : 0f,
                clip != null ? clip.getEndTime() : 0f);
    }

    @Override
    public boolean canUndo() {
        return added;
    }
}
