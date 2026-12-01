package com.director.ui.container;

import com.director.core.container.commands.ContainerCommand;
import com.director.ui.timeline.commands.TimelineCommand;

/**
 * 将 ContainerCommand 适配为 TimelineCommand，以复用统一的命令历史系统。
 */
public class ContainerTimelineCommandAdapter implements TimelineCommand {

    private final ContainerCommand delegate;

    public ContainerTimelineCommandAdapter(ContainerCommand delegate) {
        this.delegate = delegate;
    }

    @Override
    public void execute() {
        delegate.execute();
    }

    @Override
    public Result executeResult() {
        return switch (delegate.executeResult()) {
            case APPLIED -> Result.APPLIED;
            case NO_CHANGE -> Result.NO_CHANGE;
            case REJECTED -> Result.REJECTED;
        };
    }

    @Override
    public void undo() {
        delegate.undo();
    }

    @Override
    public Result undoResult() {
        return switch (delegate.undoResult()) {
            case APPLIED -> Result.APPLIED;
            case NO_CHANGE -> Result.NO_CHANGE;
            case REJECTED -> Result.REJECTED;
        };
    }

    @Override
    public String getDescription() {
        return delegate.getDescription();
    }
}
