package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;

import java.util.UUID;

/**
 * 交换两个容器位置的命令。
 */
public class SwapContainersCommand implements ContainerCommand {

    private final ContainerManager manager;
    private final UUID firstId;
    private final UUID secondId;

    public SwapContainersCommand(ContainerManager manager, UUID firstId, UUID secondId) {
        this.manager = manager;
        this.firstId = firstId;
        this.secondId = secondId;
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        Container first = manager.getContainer(firstId);
        Container second = manager.getContainer(secondId);
        if (first == null || second == null || first == second) {
            return first == null || second == null ? Result.REJECTED : Result.NO_CHANGE;
        }
        return manager.swapContainers(first, second) ? Result.APPLIED : Result.REJECTED;
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        Container first = manager.getContainer(firstId);
        Container second = manager.getContainer(secondId);
        if (first == null || second == null || first == second) {
            return first == null || second == null ? Result.REJECTED : Result.NO_CHANGE;
        }
        return manager.swapContainers(first, second) ? Result.APPLIED : Result.REJECTED;
    }

    @Override
    public String getDescription() {
        return "交换容器位置";
    }
}

