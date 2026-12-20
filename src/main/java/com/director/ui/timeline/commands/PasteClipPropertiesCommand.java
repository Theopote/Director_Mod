package com.director.ui.timeline.commands;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.playback.block.TimelineClipBlockController;
import com.director.ui.timeline.state.ContainerClipPropertiesSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * DIR-053-02: Undoable command that pastes whitelisted container clip properties onto a target
 * container clip without changing container binding, timing, track, or clip count.
 */
public final class PasteClipPropertiesCommand extends BaseTimelineCommand {

    private static final Logger LOGGER = LoggerFactory.getLogger(PasteClipPropertiesCommand.class);

    private final TimelineTrack targetTrack;
    private final TimelineClip targetClip;
    private final ContainerClipPropertiesSnapshot newProperties;
    private ContainerClipPropertiesSnapshot previousProperties;
    private String rejectionReason;
    private boolean applied;

    public PasteClipPropertiesCommand(TimelineModel model,
                                      TimelineTrack targetTrack,
                                      TimelineClip targetClip,
                                      ContainerClipPropertiesSnapshot properties) {
        super(model, "clip_properties_pasted");
        this.targetTrack = targetTrack;
        this.targetClip = targetClip;
        this.newProperties = properties != null ? properties.copy() : null;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    @Override
    protected void doExecute() {
        rejectionReason = null;
        applied = false;
        if (targetClip == null || newProperties == null) {
            rejectionReason = "缺少有效的目标片段或剪贴板属性";
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        TimelineTrack resolvedTrack = targetTrack != null ? targetTrack : targetClip.getParentTrack();
        if (resolvedTrack != null && resolvedTrack.isLocked()) {
            rejectionReason = "轨道已锁定，禁止粘贴片段属性";
            LOGGER.info("[Timeline] 轨道已锁定，拒绝粘贴片段属性: track={}, clip={}",
                    resolvedTrack.getName(), targetClip.getLabel());
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        ContainerClipPropertiesSnapshot.CompatibilityResult compat = newProperties.checkCompatibility(targetClip);
        if (!compat.compatible()) {
            rejectionReason = compat.reason();
            LOGGER.warn("[Timeline] 拒绝粘贴不兼容的片段属性: {} (target={})", compat.reason(), targetClip.getLabel());
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (previousProperties == null) {
            previousProperties = ContainerClipPropertiesSnapshot.capture(targetClip);
        }
        newProperties.applyTo(targetClip);
        applied = true;
        refreshAfterMutation();
        LOGGER.info("[Timeline] 已粘贴片段属性到容器片段: {}", targetClip.getLabel());
    }

    @Override
    protected void doUndo() {
        if (!applied || previousProperties == null || targetClip == null) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        previousProperties.applyTo(targetClip);
        refreshAfterMutation();
        LOGGER.info("[Timeline] 已撤销粘贴片段属性: {}", targetClip.getLabel());
    }

    private void refreshAfterMutation() {
        try {
            TimelineClipBlockController.getInstance().requestPreviewResync();
        } catch (Exception ignored) {
            // headless unit tests without full client context
        }
        try {
            com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                    .refreshAutoSoundEventsIfNeeded(targetClip);
        } catch (Exception ignored) {
            // audio service may be uninitialized in unit tests
        }
    }

    @Override
    public boolean canUndo() {
        return applied && previousProperties != null;
    }

    @Override
    public String getDescription() {
        return targetClip != null ? "粘贴片段属性: " + targetClip.getLabel() : "粘贴片段属性";
    }
}
