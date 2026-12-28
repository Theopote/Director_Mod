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
        
        // 空轨道首次添加未固化起点的程序化片段（Dolly/Crane/Orbit）时，直接把当前相机状态固化到片段自身，
        // 不再向轨道注入孤立的 "Camera entry" 关键帧。
        if (track.getCameraPathClips().isEmpty() && !track.hasAutomationKeyframes()
                && com.director.timeline.playback.camera.CameraTrackSampler.needsRelativeDeterministicEntry(clip)) {
            var candidate = new com.director.timeline.model.camera.CameraKeyframe("Camera entry", clip.getStartTime());
            var capture = com.director.timeline.playback.camera.TimelineCameraController.getInstance().captureFromCurrentCamera(candidate);
            net.minecraft.util.math.Vec3d seedPos;
            float seedYaw;
            float seedPitch;
            if (capture == com.director.timeline.playback.camera.TimelineCameraController.CaptureResult.CAPTURED) {
                var p = candidate.getPosition();
                var r = candidate.getRotation();
                seedPos = new net.minecraft.util.math.Vec3d(p.x, p.y, p.z);
                seedPitch = r.x;
                seedYaw = r.y;
            } else {
                var seed = com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
                if (seed == null || seed == com.director.timeline.playback.camera.CameraSample.EMPTY) {
                    LOGGER.warn("[AddPathClipCommand] Cannot create procedural shot without a camera entry sample ({})", capture);
                    setResult(TimelineCommand.Result.REJECTED);
                    return;
                }
                seedPos = seed.position();
                seedYaw = seed.yaw();
                seedPitch = seed.pitch();
            }
            var ctx = new com.director.timeline.model.camera.path.CameraPathEnterContext(seedPos, seedYaw, seedPitch);
            if (clip instanceof com.director.timeline.model.camera.path.DollyPathClip dolly) {
                dolly.alignFromContext(ctx);
                dolly.setAlignStartToCurrentPosition(false);
            } else if (clip instanceof com.director.timeline.model.camera.path.CranePathClip crane) {
                crane.alignFromContext(ctx);
                crane.setAlignStartToCurrentPosition(false);
            } else if (clip instanceof com.director.timeline.model.camera.path.OrbitPathClip orbit) {
                orbit.alignFromCurrentCamera(ctx, orbit.getCenter());
                orbit.setRadiusMode(com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode.ABSOLUTE);
                orbit.setHeightMode(com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.ABSOLUTE);
                orbit.setStartAngleMode(com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode.CUSTOM);
            }
        }
        track.addCameraPathClip(clip);
        added = track.getCameraPathClips().contains(clip);
        if (!added) {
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
