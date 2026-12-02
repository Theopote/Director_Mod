package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;

/**
 * 设置容器锁定状态的命令。
 */
public class SetContainerLockedCommand implements ContainerCommand {

    private final BatchSetContainerLockedCommand delegate;
    private final boolean newLocked;

    public SetContainerLockedCommand(ContainerManager manager, Container container, boolean newLocked) {
        this.delegate = new BatchSetContainerLockedCommand(manager, java.util.List.of(container), newLocked);
        this.newLocked = newLocked;
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        return delegate.executeResult();
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        return delegate.undoResult();
    }

    @Override
    public String getDescription() {
        return (newLocked ? "锁定" : "解锁") + "容器";
    }
}

