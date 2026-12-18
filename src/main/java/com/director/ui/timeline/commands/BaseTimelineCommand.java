package com.director.ui.timeline.commands;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.director.timeline.model.TimelineModel;

/**
 * Timeline 命令基类
 * 
 * <p>提供统一的模型更新和事件通知机制，所有 Timeline 命令应该继承此类。
 * 
 * <p>功能：
 * <ul>
 *   <li>自动调用 model.markDirty() 标记模型已变更</li>
 *   <li>自动触发 onModelChanged 事件通知</li>
 *   <li>提供统一的变更类型标识</li>
 * </ul>
 * 
 * @author Director Team
 * @version 6.0
 */
public abstract class BaseTimelineCommand implements TimelineCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(BaseTimelineCommand.class);
    
    protected final TimelineModel model;
    private final String changeType;
    private Result result = TimelineCommand.Result.NO_CHANGE;
    
    /**
     * 构造函数
     * @param model Timeline 模型实例
     * @param changeType 变更类型（如 "clip_added", "track_deleted" 等）
     */
    protected BaseTimelineCommand(TimelineModel model, String changeType) {
        this.model = model;
        this.changeType = changeType;
    }
    
    /**
     * 执行命令（模板方法）
     * 子类实现 doExecute() 来执行具体逻辑
     */
    @Override
    public final void execute() {
        executeResult();
    }

    /**
     * Executes the command.
     * <p>Existing contract: subclasses set {@code canUndo()} based on whether a reversible
     * mutation occurred (e.g. {@code added}/{@code moved} flags). When {@code doExecute()}
     * leaves the result as {@link Result#APPLIED} but {@code canUndo()} is false, the result
     * is remapped to {@link Result#NO_CHANGE} so history is not polluted and Dirty is not
     * raised. This is not a general "irreversible APPLIED" path — irreversible mutations
     * must call {@link #setResult(Result)} explicitly if they ever need a different contract.
     */
    @Override
    public final Result executeResult() {
        result = TimelineCommand.Result.APPLIED;
        try {
            doExecute();
            // Compatible remapping: APPLIED + !canUndo means "no reversible change recorded".
            if (result == TimelineCommand.Result.APPLIED && !canUndo()) {
                result = TimelineCommand.Result.NO_CHANGE;
            }
            if (result == TimelineCommand.Result.APPLIED) {
                // Post-notify failures must not compensate/un-apply business mutations or drop history.
                notifyModelChangedSafely("execute");
            }
            return result;
        } catch (RuntimeException | Error e) {
            result = TimelineCommand.Result.REJECTED;
            compensate(e, this::compensateExecute);
            throw e;
        }
    }
    
    /**
     * 撤销命令（模板方法）
     * 子类实现 doUndo() 来执行具体撤销逻辑
     */
    @Override
    public final void undo() {
        undoResult();
    }

    @Override
    public final Result undoResult() {
        result = TimelineCommand.Result.APPLIED;
        try {
            doUndo();
            if (result == TimelineCommand.Result.APPLIED) {
                notifyModelChangedSafely("undo");
            }
            return result;
        } catch (RuntimeException | Error e) {
            result = TimelineCommand.Result.REJECTED;
            compensate(e, this::compensateUndo);
            throw e;
        }
    }

    protected final void setResult(TimelineCommand.Result result) {
        this.result = result;
    }
    
    /**
     * 子类实现此方法来执行具体命令逻辑
     */
    protected abstract void doExecute();
    
    /**
     * 子类实现此方法来执行具体撤销逻辑
     */
    protected abstract void doUndo();

    protected void compensateExecute() {
    }

    protected void compensateUndo() {
    }

    private void compensate(Throwable failure, Runnable compensation) {
        try {
            compensation.run();
        } catch (RuntimeException | Error rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
            LOGGER.error("[{}] 命令补偿失败", changeType, rollbackFailure);
        }
    }
    
    /**
     * 通知模型已变更
     */
    protected void notifyModelChanged() {
        if (model != null) {
            model.markDirty(); // also marks duration dirty
            // Successful commands may shrink effective length (delete/move/fade); reconcile once.
            model.reconcilePlaybackBounds();
            LOGGER.debug("[{}] 命令执行完成，通知模型变更", changeType);
        }
    }

    /**
     * Runs {@link #notifyModelChanged()} without turning a successful mutation into REJECTED.
     * Listeners / reconcile failures are logged; the command result stays APPLIED for history.
     */
    private void notifyModelChangedSafely(String phase) {
        try {
            notifyModelChanged();
        } catch (RuntimeException | Error notifyFailure) {
            LOGGER.error("[{}] post-{} notify failed after successful mutation; keeping APPLIED",
                    changeType, phase, notifyFailure);
        }
    }
    
    /**
     * 获取变更类型
     */
    protected String getChangeType() {
        return changeType;
    }
    
    @Override
    public abstract String getDescription();
}

