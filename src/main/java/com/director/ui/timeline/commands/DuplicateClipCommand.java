package com.director.ui.timeline.commands;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;

/**
 * 复制片段命令（支持撤销）。
 * 
 * <p>优化：继承 BaseTimelineCommand 以确保模型更新和一致性。
 * 注意：TimelineClip 的拷贝构造函数已经实现了深拷贝（包括 keyframes），
 * 因此无需额外处理。
 */
public class DuplicateClipCommand extends BaseTimelineCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(DuplicateClipCommand.class);
    private static final float DUPLICATE_OFFSET = 0.5f;

    private final TimelineTrack track;
    private final TimelineClip originalClip;
    private TimelineClip duplicatedClip;
    private InsertClipCommand insertion;

    public DuplicateClipCommand(TimelineModel model, TimelineTrack track, TimelineClip clip) {
        super(model, "clip_duplicated");
        this.track = track;
        this.originalClip = clip;
    }

    @Override
    protected void doExecute() {
        if (track == null || originalClip == null) {
            LOGGER.warn("[Timeline] 复制片段失败：track 或 originalClip 为 null");
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (track.isLocked()) {
            LOGGER.info("[Timeline] 轨道已锁定，拒绝复制片段: {}", originalClip.getLabel());
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }
        if (originalClip.getBoundContainerId() != null
            && !(originalClip instanceof com.director.timeline.model.audio.AudioTimelineClip)) {
            LOGGER.warn("[Timeline] 容器片段不支持直接复制，请从容器列表重新拖入或移动现有片段: {}",
                originalClip.getLabel());
            setResult(TimelineCommand.Result.REJECTED);
            return;
        }

        // 创建副本（拷贝构造函数已实现深拷贝，包括 keyframes）
        if (insertion != null) {
            TimelineCommand.Result result = insertion.executeResult();
            setResult(result);
            if (result != TimelineCommand.Result.APPLIED) {
                duplicatedClip = null;
            }
            return;
        }
        duplicatedClip = com.director.timeline.model.TimelineClipCopies.copy(originalClip);
        duplicatedClip.setLabel(originalClip.getLabel() + " (副本)");

        // 偏移时间以避免重叠（ClipKeyframe 插值已随 copy 带走）
        float offset = originalClip.getLength() + DUPLICATE_OFFSET;
        duplicatedClip.offsetTime(offset);

        // 添加到轨道
        insertion = new InsertClipCommand(model, track, duplicatedClip,
                com.director.ui.timeline.audio.TimelineAudioService.getInstance().captureClipEvents(originalClip), offset);
        TimelineCommand.Result result = insertion.executeResult();
        if (result != TimelineCommand.Result.APPLIED) {
            duplicatedClip = null;
            setResult(result);
            LOGGER.warn("[Timeline] 复制片段失败：轨道拒绝接收 {}", originalClip.getLabel());
            return;
        }

        LOGGER.debug("[Timeline] 复制片段: {} -> {}", originalClip.getLabel(), duplicatedClip.getLabel());
    }

    @Override
    protected void doUndo() {
        if (duplicatedClip != null && track != null && insertion != null) {
            TimelineCommand.Result result = insertion.undoResult();
            setResult(result);
            if (result == TimelineCommand.Result.APPLIED) {
                LOGGER.debug("[Timeline] 撤销复制片段");
            }
        }
    }

    @Override
    public String getDescription() {
        return originalClip != null ? "复制片段: " + originalClip.getLabel() : "复制片段";
    }

    @Override
    public boolean canUndo() {
        return duplicatedClip != null && insertion != null && insertion.canUndo();
    }

    /**
     * 获取复制的片段（用于选中）
     */
    public TimelineClip getDuplicatedClip() {
        return duplicatedClip;
    }
}

