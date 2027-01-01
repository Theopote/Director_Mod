package com.director.ui.timeline.state;

import com.director.ui.timeline.commands.DeleteClipCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 时间线剪贴板管理器（单例）
 */
public final class ClipboardManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClipboardManager.class);
    private static final ClipboardManager INSTANCE = new ClipboardManager();
    
    public static ClipboardManager getInstance() {
        return INSTANCE;
    }
    
    private TimelineClip clip;
    private java.util.List<com.director.timeline.model.camera.path.CameraPathClip> pathClips = java.util.List.of();
    private ContainerClipPropertiesSnapshot containerClipProperties;
    private TimelineClip cutSource;
    private TimelineModel cutSourceModel;
    private boolean isCut;
    private com.director.lighting.PointLight lightAsset;
    private void captureLight(TimelineClip clip,TimelineModel model) {
        lightAsset=clip instanceof com.director.lighting.LightTimelineClip light && model!=null
            ? model.getPointLight(light.lightId()) : null;
    }
    private java.util.function.Consumer<TimelineClip> initializeAudio = ignored -> {};

    private ClipboardManager() {
    }

    /**
     * 剪切片段
     */
    public void cut(TimelineClip clip, TimelineTrack track, TimelineModel model, TimelineCommandHistory history) {
        if (clip == null || track == null) {
            return;
        }
        
        // ★ 轨道锁定功能：如果轨道锁定，禁止剪切
        if (track.isLocked()) {
            LOGGER.info("[Timeline] 轨道已锁定，禁止剪切片段 (轨道: {})", track.getName());
            return;
        }
        
        var lightSnapshot = clip instanceof com.director.lighting.LightTimelineClip light && model != null
                ? model.getPointLight(light.lightId()) : null;
        TimelineClip copied = com.director.timeline.model.TimelineClipCopies.copyForCut(clip);
        var audioInitializer = com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                .captureAudioCopy(clip, true);
        DeleteClipCommand cmd = new DeleteClipCommand(model, clip, track.getClips());
        history.executeCommand(cmd);
        if (!cmd.canUndo()) {
            return;
        }

        this.lightAsset = lightSnapshot;
        this.clip = copied;
        this.initializeAudio = audioInitializer;
        this.cutSource = clip;
        this.cutSourceModel = model;
        this.isCut = true;
        model.setSelectedClip(null);
        LOGGER.info("[Timeline] 剪切片段: {}", clip.getLabel());
    }

    public static boolean isContainerClip(TimelineClip clip) {
        if (clip == null) {
            return false;
        }
        if (clip instanceof com.director.timeline.model.audio.AudioTimelineClip
                || clip instanceof com.director.lighting.LightTimelineClip
                || clip instanceof com.director.core.voxel.VoxelClip
                || clip instanceof com.director.atmosphere.ParticleEmitterClip
                || clip instanceof com.director.dialogue.DialogueClip
                || clip instanceof com.director.timeline.model.entity.EntityTimelineClip) {
            return false;
        }
        if (clip.getBoundContainerId() != null) {
            return true;
        }
        TimelineTrack parent = clip.getParentTrack();
        return parent != null && parent.getType() == TrackType.CONTAINER;
    }

    /** DIR-053-02: Copy whitelisted animation/fade/effect properties of a container clip. */
    public void copyContainerClipProperties(TimelineClip sourceClip) {
        if (sourceClip == null) {
            return;
        }
        this.containerClipProperties = ContainerClipPropertiesSnapshot.capture(sourceClip);
        LOGGER.info("[Timeline] 已复制容器片段属性: {}", sourceClip.getLabel());
    }

    public boolean hasContainerClipProperties() {
        return containerClipProperties != null;
    }

    public ContainerClipPropertiesSnapshot getContainerClipProperties() {
        return containerClipProperties != null ? containerClipProperties.copy() : null;
    }

    public void clearContainerClipProperties() {
        containerClipProperties = null;
    }

    /**
     * 复制片段
     */
    public void copy(TimelineClip clip) {
        copy(clip,clip instanceof com.director.lighting.LightTimelineClip?com.director.ui.lighting.PointLightEditor.model():null);
    }
    public void copy(TimelineClip clip,TimelineModel model) {
        if (clip == null) {
            return;
        }
        // DIR-053-02: Container clips never duplicate via Ctrl+C; copy their whitelisted properties instead.
        if (isContainerClip(clip)) {
            copyContainerClipProperties(clip);
            return;
        }
        captureLight(clip,model);
        this.clip = com.director.timeline.model.TimelineClipCopies.copy(clip);
        this.initializeAudio = com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                .captureAudioCopy(clip, false);
        this.cutSource = null;
        this.cutSourceModel = null;
        this.isCut = false;
        LOGGER.info("[Timeline] 复制片段: {}", clip.getLabel());
    }

    /**
     * 粘贴片段到指定轨道
     */
    public void pasteToTrack(TimelineTrack track, TimelineModel model) {
        if (!hasClip() || track == null || track.isLocked()) {
            return;
        }

        if (!canPasteToTrack(track, model)) {
            LOGGER.info("[Timeline] 剪贴板片段不能粘贴到轨道: clip={}, track={}",
                clip.getLabel(), track.getName());
            return;
        }
        
        // 创建副本
        TimelineClip newClip = isCut
                ? com.director.timeline.model.TimelineClipCopies.copyForCut(clip)
                : com.director.timeline.model.TimelineClipCopies.copy(clip);
        
        // 调整时间以避免重叠
        float pasteTime = model.getCurrentTime();
        float delta = pasteTime - newClip.getStartTime();
        newClip.offsetTime(delta);
        
        // 添加到轨道
        var insertion = new com.director.ui.timeline.commands.InsertClipCommand(model, track, newClip, initializeAudio, lightAsset);
        com.director.ui.timeline.commands.TimelineCommandBridge.execute(insertion);
        if (!insertion.canUndo()) {
            LOGGER.info("[Timeline] 粘贴片段失败，轨道拒绝接收: {} -> {}",
                newClip.getLabel(), track.getName());
            return;
        }
        model.setSelectedClip(newClip);
        model.markDirty();
        model.markDurationDirty();
        
        LOGGER.info("[Timeline] 粘贴片段: {} 到轨道 {}", newClip.getLabel(), track.getName());
        
        // 如果是剪切操作，清空剪贴板
        if (isCut) {
            clear();
        }
    }

    public void copyPathClip(com.director.timeline.model.camera.path.CameraPathClip source) {
        if (source == null) {
            return;
        }
        copyPathClips(java.util.List.of(source));
    }

    public void copyPathClips(java.util.List<com.director.timeline.model.camera.path.CameraPathClip> sources) {
        if (sources == null || sources.isEmpty()) {
            return;
        }
        java.util.List<com.director.timeline.model.camera.path.CameraPathClip> copies = new java.util.ArrayList<>();
        for (var src : sources) {
            if (src != null) {
                copies.add(src.copy());
            }
        }
        if (copies.isEmpty()) {
            return;
        }
        copies.sort(java.util.Comparator.comparingDouble(com.director.timeline.model.camera.path.CameraPathClip::getStartTime));
        this.clip = null;
        this.cutSource = null;
        this.cutSourceModel = null;
        this.lightAsset = null;
        this.isCut = false;
        this.pathClips = java.util.List.copyOf(copies);
        LOGGER.info("[Timeline] 已复制 {} 个摄像机路径片段", copies.size());
    }

    public boolean hasPathClips() {
        return pathClips != null && !pathClips.isEmpty();
    }

    /**
     * 将剪贴板中的摄像机路径片段粘贴到指定摄像机轨道的 {@code pasteStartTime} 处。
     * <p>若目标轨道锁定、非摄像机轨道、或任意副本与目标轨道现有片段/彼此重叠，则拒绝整批粘贴且不修改模型。</p>
     */
    public java.util.List<com.director.timeline.model.camera.path.CameraPathClip> pastePathClipsToTrack(
            TimelineTrack targetTrack, TimelineModel model, TimelineCommandHistory history, float pasteStartTime) {
        if (!hasPathClips() || targetTrack == null || model == null) {
            return java.util.List.of();
        }
        if (targetTrack.getType() != TrackType.CAMERA || targetTrack.isLocked()) {
            LOGGER.info("[Timeline] 目标轨道锁定或非摄像机轨道，拒绝粘贴摄像机片段: {}", targetTrack.getName());
            return java.util.List.of();
        }
        float anchorTime = Float.isFinite(pasteStartTime) ? Math.max(0f, pasteStartTime) : Math.max(0f, model.getCurrentTime());
        float baseStart = pathClips.getFirst().getStartTime();
        java.util.List<com.director.timeline.model.camera.path.CameraPathClip> prepared = new java.util.ArrayList<>(pathClips.size());
        for (var template : pathClips) {
            var copy = template.copy();
            float offset = template.getStartTime() - baseStart;
            float newStart = anchorTime + offset;
            float dur = Math.max(0f, template.getEndTime() - template.getStartTime());
            float newEnd = newStart + dur;
            if (!Float.isFinite(newStart) || !Float.isFinite(newEnd) || newStart < 0f || newEnd <= newStart) {
                return java.util.List.of();
            }
            if (copy instanceof com.director.timeline.model.camera.path.CustomPathClip custom) {
                custom.offsetKeyframes(newStart - copy.getStartTime());
            } else if (copy instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho) {
                ortho.regenerateKeyframeIds();
                ortho.offsetKeyframes(newStart - copy.getStartTime());
            }
            copy.setStartTime(newStart);
            copy.setEndTime(newEnd);
            if (targetTrack.hasCameraPathOverlap(newStart, newEnd, null)) {
                LOGGER.info("[Timeline] 粘贴摄像机片段冲突（与已有片段重叠）: {} @ {}s-{}s",
                        copy.getName(), newStart, newEnd);
                return java.util.List.of();
            }
            for (var other : prepared) {
                if (newStart < other.getEndTime() - 1e-4f && newEnd > other.getStartTime() + 1e-4f) {
                    LOGGER.info("[Timeline] 粘贴摄像机片段内部重叠，拒绝粘贴");
                    return java.util.List.of();
                }
            }
            prepared.add(copy);
        }

        com.director.ui.timeline.commands.TimelineCommand cmd;
        if (prepared.size() == 1) {
            cmd = new com.director.ui.timeline.commands.AddPathClipCommand(model, targetTrack, prepared.getFirst(), true);
        } else {
            java.util.List<com.director.ui.timeline.commands.AddPathClipCommand> subCmds = new java.util.ArrayList<>(prepared.size());
            for (var p : prepared) {
                subCmds.add(new com.director.ui.timeline.commands.AddPathClipCommand(model, targetTrack, p, true));
            }
            cmd = new com.director.ui.timeline.commands.BaseTimelineCommand(model, "path_clips_pasted_batch") {
                private final java.util.List<com.director.ui.timeline.commands.AddPathClipCommand> applied = new java.util.ArrayList<>();
                @Override
                protected void doExecute() {
                    applied.clear();
                    for (var c : subCmds) {
                        if (c.executeResult() == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
                            applied.add(c);
                        } else {
                            for (int i = applied.size() - 1; i >= 0; i--) applied.get(i).undoResult();
                            applied.clear();
                            setResult(com.director.ui.timeline.commands.TimelineCommand.Result.REJECTED);
                            return;
                        }
                    }
                }
                @Override
                protected void doUndo() {
                    for (int i = applied.size() - 1; i >= 0; i--) applied.get(i).undoResult();
                    applied.clear();
                }
                @Override
                public String getDescription() {
                    return String.format("粘贴 %d 个摄像机路径片段", subCmds.size());
                }
            };
        }

        com.director.ui.timeline.commands.TimelineCommand.Result res = history != null
                ? history.executeCommand(cmd)
                : com.director.ui.timeline.commands.TimelineCommandBridge.execute(cmd);
        if (res != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            return java.util.List.of();
        }
        model.clearSelection();
        for (var pasted : prepared) {
            model.selectItem(pasted, true);
        }
        model.markDurationDirty();
        return prepared;
    }

    /**
     * 粘贴片段（自动选择目标轨道）
     */
    public void paste(TimelineModel model) {
        paste(model, null);
    }

    public void paste(TimelineModel model, TimelineCommandHistory history) {
        if (model == null) {
            return;
        }
        if (hasPathClips()) {
            TimelineTrack targetCamera = resolveTargetCameraTrackForPaste(model);
            if (targetCamera != null) {
                pastePathClipsToTrack(targetCamera, model, history, model.getCurrentTime());
            }
            return;
        }
        // DIR-053-02: When a container clip is selected and property clipboard is populated,
        // Ctrl+V pastes whitelisted properties instead of attempting to duplicate a container clip.
        TimelineClip selected = model.getSelectedClip();
        if (selected != null && isContainerClip(selected) && hasContainerClipProperties() && !isCut) {
            TimelineTrack track = model.findTrackForClip(selected);
            var cmd = new com.director.ui.timeline.commands.PasteClipPropertiesCommand(
                    model, track, selected, getContainerClipProperties());
            com.director.ui.timeline.commands.TimelineCommandBridge.execute(cmd);
            return;
        }
        if (!hasClip()) {
            return;
        }
        
        TimelineTrack targetTrack = null;
        
        // 优先粘贴到选中片段所在的轨道
        if (model.getSelectedClip() != null) {
            targetTrack = model.findTrackForClip(model.getSelectedClip());
        }
        
        // 如果没有选中片段，粘贴到第一个轨道
        if (targetTrack == null && !model.getTracks().isEmpty()) {
            targetTrack = model.getTracks().getFirst();
        }
        
        if (targetTrack != null) {
            pasteToTrack(targetTrack, model);
        }
    }

    /**
     * 删除选中的片段
     */
    public void deleteSelected(TimelineModel model, TimelineCommandHistory history) {
        TimelineClip selectedClip = model.getSelectedClip();
        if (selectedClip == null) {
            return;
        }
        
        TimelineTrack track = model.findTrackForClip(selectedClip);
        if (track != null) {
            // ★ 轨道锁定功能：如果轨道锁定，禁止删除
            if (track.isLocked()) {
                LOGGER.info("[Timeline] 轨道已锁定，禁止删除片段 (轨道: {})", track.getName());
                return;
            }
            
            DeleteClipCommand cmd = new DeleteClipCommand(model, selectedClip, track.getClips());
            history.executeCommand(cmd);
            model.setSelectedClip(null);
            LOGGER.info("[Timeline] 删除片段");
        }
    }

    private static TimelineTrack resolveTargetCameraTrackForPaste(TimelineModel model) {
        for (Object item : model.getSelectedItems()) {
            if (item instanceof com.director.timeline.model.camera.path.CameraPathClip pathClip) {
                for (TimelineTrack t : model.getTracks()) {
                    if (t != null && t.getType() == TrackType.CAMERA && !t.isLocked()
                            && t.getCameraPathClips().contains(pathClip)) {
                        return t;
                    }
                }
            }
        }
        var active = com.director.timeline.playback.camera.TimelineCameraController.getInstance().getActiveCameraTrack();
        if (active != null && active.getType() == TrackType.CAMERA && !active.isLocked()
                && model.getTracks().contains(active)) {
            return active;
        }
        for (TimelineTrack t : model.getTracks()) {
            if (t != null && t.getType() == TrackType.CAMERA && !t.isLocked()) {
                return t;
            }
        }
        return null;
    }

    public void clear() {
        clip = null;
        pathClips = java.util.List.of();
        cutSource = null;
        cutSourceModel = null;
        lightAsset = null;
        initializeAudio = ignored -> {};
        isCut = false;
    }

    public boolean hasClip() {
        return clip != null;
    }

    private boolean canPasteToTrack(TimelineTrack track, TimelineModel model) {
        if (clip == null || track == null || model == null || !model.getAllTracks().contains(track)) {
            return false;
        }
        if (isCut && cutSource != null && cutSourceModel != null
                && cutSourceModel.getAllTracks().stream().anyMatch(item -> item.getClips().contains(cutSource))) {
            return false;
        }
        if ((clip instanceof com.director.core.voxel.VoxelClip) != (track.getType() == TrackType.VOXEL)) return false;
        if ((clip instanceof com.director.atmosphere.ParticleEmitterClip) != (track.getType() == TrackType.PARTICLE)) return false;
        if ((clip instanceof com.director.dialogue.DialogueClip) != (track.getType() == TrackType.DIALOGUE)) return false;
        if (clip instanceof com.director.lighting.LightTimelineClip) return track.getType()==TrackType.LIGHT;
        if (track.getType()==TrackType.LIGHT) return false;
        if (clip instanceof com.director.timeline.model.entity.EntityTimelineClip) return track.getType() == TrackType.ACTOR;
        if (clip instanceof com.director.timeline.model.audio.AudioTimelineClip) return track.getType() == TrackType.AUDIO;
        if (clip.getBoundContainerId() == null) {
            return true;
        }
        if (track.getType() != TrackType.CONTAINER) {
            return false;
        }
        return model.getAllTracks().stream()
                .filter(item -> item != null && item.getType() == TrackType.CONTAINER)
                .flatMap(item -> item.getClips().stream())
                .noneMatch(item -> item != null && clip.getBoundContainerId().equals(item.getBoundContainerId()));
    }
}

