package com.director.ui.timeline.commands;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.director.timeline.model.TimelineModel;

import java.util.ArrayList;
import java.util.List;

/**
 * 时间轴命令历史管理器。
 * <p>
 * 提供撤销 / 重做栈，并负责命令执行的统一入口。
 *
 * <p>功能：
 * <ul>
 *   <li>自动管理撤销/重做栈</li>
 *   <li>自动触发模型更新事件（如果提供了 TimelineModel）</li>
 *   <li>支持最大历史记录数量限制</li>
 * </ul>
 */
public class TimelineCommandHistory {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineCommandHistory.class);

    private final List<TimelineCommand> undoStack = new ArrayList<>();
    private final List<TimelineCommand> redoStack = new ArrayList<>();
    private int maxHistorySize = 100;
    private boolean mutatingHistory;
    /** Set when timeline_reset/project_restored arrives during a history mutation. */
    private boolean clearDeferred;

    // 可选的 TimelineModel 引用（用于自动触发模型更新）
    private TimelineModel model;
    private final TimelineModel.ModelChangeListener workspaceListener = change -> {
        // timeline_reset: empty workspace; project_restored: same TimelineModel instance reloaded.
        if ("timeline_reset".equals(change) || "project_restored".equals(change)) {
            com.director.ui.util.EffectClipboardManager.clear();
            com.director.ui.properties.adapters.TimelineClipEditSession.cancelAllPending();
            if (mutatingHistory) {
                clearDeferred = true;
            } else {
                clear();
            }
        }
    };

    /**
     * 设置 TimelineModel（可选）。
     * 模型实例真正变化时清空历史；重复绑定同一实例保留历史；解除绑定清空历史。
     */
    public void setModel(TimelineModel model) {
        if (this.model == model) {
            return;
        }
        if (this.model != null) {
            this.model.removeModelChangeListener(workspaceListener);
        }
        TimelineModel previous = this.model;
        this.model = model;
        if (previous != model) {
            clear();
        }
        if (model != null) {
            model.addModelChangeListener(workspaceListener);
        }
    }

    /**
     * 获取关联的 TimelineModel
     */
    public TimelineModel getModel() {
        return model;
    }

    /**
     * 执行命令并加入撤销栈。
     * 如果设置了 TimelineModel，会自动触发模型更新事件。
     * ⭐ 性能优化：BaseTimelineCommand 已经会调用 markDirty()，这里不需要重复调用
     */
    public TimelineCommand.Result executeCommand(TimelineCommand command) {
        if (com.director.export.video.VideoExportManager.getInstance().blockEditingDuringExport()) {
            return TimelineCommand.Result.REJECTED;
        }
        if (mutatingHistory) {
            LOGGER.warn("[Timeline] 拒绝重入命令执行: {}", command.getDescription());
            return TimelineCommand.Result.REJECTED;
        }
        if (!acceptsCommandModel(command)) {
            LOGGER.warn("[Timeline] 拒绝跨工程命令: {}", command.getDescription());
            return TimelineCommand.Result.REJECTED;
        }
        // Exceptions propagate after BaseTimelineCommand compensation; redo must stay intact
        // because this method clears redo only after a successful APPLIED result.
        mutatingHistory = true;
        clearDeferred = false;
        try {
            TimelineCommand.Result result = command.executeResult();
            if (clearDeferred) {
                LOGGER.warn("[Timeline] 命令执行期间工程身份变化，丢弃历史入栈: {}", command.getDescription());
                return result;
            }
            if (result != TimelineCommand.Result.APPLIED) {
                LOGGER.debug("[Timeline] 跳过未生效命令: {} ({})", command.getDescription(), result);
                return result;
            }

            redoStack.clear();
            if (command.canUndo()) {
                undoStack.add(command);
                trimToCapacity();
            }
            pruneDetachedSelectionsAfterMutation();
            LOGGER.debug("[Timeline] 执行命令: {}", command.getDescription());

            // ⭐ 性能优化：BaseTimelineCommand.execute() 已经会调用 notifyModelChanged() → markDirty()
            // 这里不需要再次调用，避免重复触发模型变更通知和保存操作
            // 只有非 BaseTimelineCommand 的命令才需要手动触发更新
            if (!(command instanceof BaseTimelineCommand)) {
                notifyModelChanged("command_executed");
            }
            return result;
        } finally {
            finishHistoryMutation();
        }
    }

    /**
     * Ends uncommitted continuous-edit sessions before history mutation.
     * Returns false if a session could not be discarded safely.
     * Caller must hold {@code mutatingHistory}.
     */
    private boolean discardUncommittedEdits() {
        try {
            var actor = com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
            if (actor.isDragging()) {
                actor.cancelGizmoDrag();
            }
            var bone = com.director.ui.actor.pose.ActorBoneGizmoController.getInstance();
            if (bone.isDragging()) {
                bone.cancelDraft();
            }
            com.director.ui.camera.path.CameraPathEditController.getInstance().discardUncommittedGizmoEdit();
            com.director.ui.properties.adapters.TimelineClipEditSession.cancelAllPending();
            return true;
        } catch (RuntimeException failure) {
            LOGGER.error("[Timeline] 无法安全结束未提交编辑会话，取消 Undo/Redo", failure);
            return false;
        }
    }

    private void pruneDetachedSelectionsAfterMutation() {
        if (model == null) {
            return;
        }
        model.pruneDetachedSelection();
        if (!com.director.core.DirectorServices.isInitialized()) {
            return;
        }
        var uiSel = com.director.core.DirectorServices.get().uiSelection();
        var type = uiSel.getSelectionType();
        Object payload = uiSel.getSelectionPayload();
        if (payload != null
                && (type == com.director.ui.selection.SelectionType.TRACK
                || type == com.director.ui.selection.SelectionType.CLIP
                || type == com.director.ui.selection.SelectionType.KEYFRAME)
                && !(payload instanceof com.director.timeline.model.selection.TimelineKeyframeMultiSelection)
                && !model.containsSelectable(payload)) {
            uiSel.clearSelection();
            com.director.ui.properties.PropertyContextService.get().clear();
        }
    }

    public boolean undo() {
        if (com.director.export.video.VideoExportManager.getInstance().blockEditingDuringExport()) return false;
        if (undoStack.isEmpty()) {
            LOGGER.debug("[Timeline] 无可撤销的命令");
            return false;
        }
        if (mutatingHistory) {
            LOGGER.warn("[Timeline] 拒绝重入撤销");
            return false;
        }
        mutatingHistory = true;
        clearDeferred = false;
        long revisionAtStart = model == null ? -1L : model.getProjectRevision();
        try {
            // Discard drafts under the same reentrancy guard so listeners cannot nest history ops.
            if (!discardUncommittedEdits()) {
                return false;
            }
            if (clearDeferred || projectIdentityChanged(revisionAtStart) || undoStack.isEmpty()) {
                LOGGER.warn("[Timeline] 撤销前工程身份或历史已变化，取消撤销");
                return false;
            }

            TimelineCommand command = undoStack.getLast();
            // On throw, command remains on the undo stack (removeLast runs only after APPLIED).
            TimelineCommand.Result result = command.undoResult();
            if (clearDeferred || projectIdentityChanged(revisionAtStart)) {
                LOGGER.warn("[Timeline] 撤销期间工程身份变化，保留原栈: {}", command.getDescription());
                return false;
            }
            if (result != TimelineCommand.Result.APPLIED) {
                LOGGER.warn("[Timeline] 撤销未生效，保留命令: {} ({})", command.getDescription(), result);
                return false;
            }
            if (undoStack.isEmpty() || undoStack.getLast() != command) {
                LOGGER.warn("[Timeline] 撤销栈在执行后已变化，跳过移动: {}", command.getDescription());
                return false;
            }
            undoStack.removeLast();
            redoStack.add(command);
            trimToCapacity();
            pruneDetachedSelectionsAfterMutation();
            LOGGER.info("[Timeline] 撤销命令: {}", command.getDescription());

            if (!(command instanceof BaseTimelineCommand)) {
                notifyModelChanged("command_undone");
            }
            return true;
        } finally {
            finishHistoryMutation();
        }
    }

    public boolean redo() {
        if (com.director.export.video.VideoExportManager.getInstance().blockEditingDuringExport()) return false;
        if (redoStack.isEmpty()) {
            LOGGER.debug("[Timeline] 无可重做的命令");
            return false;
        }
        if (mutatingHistory) {
            LOGGER.warn("[Timeline] 拒绝重入重做");
            return false;
        }
        mutatingHistory = true;
        clearDeferred = false;
        long revisionAtStart = model == null ? -1L : model.getProjectRevision();
        try {
            if (!discardUncommittedEdits()) {
                return false;
            }
            if (clearDeferred || projectIdentityChanged(revisionAtStart) || redoStack.isEmpty()) {
                LOGGER.warn("[Timeline] 重做前工程身份或历史已变化，取消重做");
                return false;
            }

            TimelineCommand command = redoStack.getLast();
            // On throw, command remains on the redo stack (removeLast runs only after APPLIED).
            TimelineCommand.Result result = command.executeResult();
            if (clearDeferred || projectIdentityChanged(revisionAtStart)) {
                LOGGER.warn("[Timeline] 重做期间工程身份变化，保留原栈: {}", command.getDescription());
                return false;
            }
            if (result != TimelineCommand.Result.APPLIED) {
                LOGGER.warn("[Timeline] 重做未生效，保留命令: {} ({})", command.getDescription(), result);
                return false;
            }
            if (redoStack.isEmpty() || redoStack.getLast() != command) {
                LOGGER.warn("[Timeline] 重做栈在执行后已变化，跳过移动: {}", command.getDescription());
                return false;
            }
            redoStack.removeLast();
            if (command.canUndo()) {
                undoStack.add(command);
            }
            trimToCapacity();
            pruneDetachedSelectionsAfterMutation();
            LOGGER.info("[Timeline] 重做命令: {}", command.getDescription());

            if (!(command instanceof BaseTimelineCommand)) {
                notifyModelChanged("command_redone");
            }
            return true;
        } finally {
            finishHistoryMutation();
        }
    }

    private boolean projectIdentityChanged(long revisionAtStart) {
        return model != null && revisionAtStart >= 0L && model.getProjectRevision() != revisionAtStart;
    }

    private void finishHistoryMutation() {
        mutatingHistory = false;
        if (clearDeferred) {
            clearDeferred = false;
            clear();
        }
    }

    private void notifyModelChanged(String changeType) {
        if (model != null) {
            model.markDirty();
        }
    }

    /** Reject BaseTimelineCommand instances bound to a different TimelineModel instance. */
    private boolean acceptsCommandModel(TimelineCommand command) {
        if (!(command instanceof BaseTimelineCommand base) || model == null || base.model == null) {
            return true;
        }
        return base.model == model;
    }

    /**
     * 清空历史记录。
     */
    public void clear() {
        undoStack.clear();
        redoStack.clear();
        LOGGER.debug("[Timeline] 清空命令历史");
    }

    public int getUndoSize() {
        return undoStack.size();
    }

    public int getRedoSize() {
        return redoStack.size();
    }

    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    public void setMaxHistorySize(int size) {
        this.maxHistorySize = Math.max(10, size);
        trimToCapacity();
    }

    public int getMaxHistorySize() {
        return maxHistorySize;
    }

    private void trimToCapacity() {
        while (undoStack.size() > maxHistorySize) {
            undoStack.removeFirst();
        }
        // Prefer keeping undo capacity; drop oldest redos when over budget combined.
        while (undoStack.size() + redoStack.size() > maxHistorySize && !redoStack.isEmpty()) {
            redoStack.removeFirst();
        }
        while (undoStack.size() > maxHistorySize) {
            undoStack.removeFirst();
        }
    }

    public record HistoryRow(String description, boolean current, boolean future, int distance) {}

    /** Newest 30 steps, oldest first. distance &lt; 0 undoes, distance &gt; 0 redoes. */
    public List<HistoryRow> visibleHistory(int limit) {
        int capped = Math.max(1, limit);
        int undoCount = undoStack.size();
        int total = undoCount + redoStack.size();
        int start = Math.max(0, total - capped);
        int current = undoCount - 1;
        List<HistoryRow> rows = new ArrayList<>();
        for (int index = start; index < total; index++) {
            String description = index < undoCount
                    ? undoStack.get(index).getDescription()
                    : redoStack.get(redoStack.size() - 1 - (index - undoCount)).getDescription();
            rows.add(new HistoryRow(description, index == current, index > current, index - current));
        }
        return rows;
    }

    public void jump(int distance) {
        if (distance > 0) {
            for (int step = 0; step < distance; step++) {
                if (!redo()) break;
            }
        } else if (distance < 0) {
            for (int step = 0; step < -distance; step++) {
                if (!undo()) break;
            }
        }
    }
}
