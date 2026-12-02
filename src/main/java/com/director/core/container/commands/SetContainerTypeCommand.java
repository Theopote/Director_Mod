package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerType;

import java.util.UUID;

/**
 * 设置容器类型的命令。
 */
public class SetContainerTypeCommand implements ContainerCommand {

    private final ContainerManager manager;
    private final UUID containerId;
    private final ContainerType newType;
    private ContainerType oldType;

    public SetContainerTypeCommand(ContainerManager manager, Container container, ContainerType newType) {
        this.manager = manager;
        this.containerId = container.getId();
        this.newType = newType;
        this.oldType = container.getType();
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "修改类型") || newType == null || newType == ContainerType.GROUP) {
            return Result.REJECTED;
        }
        oldType = container.getType();
        if (container.getType() == newType) {
            return Result.NO_CHANGE;
        }
        container.setType(newType);
        return Result.APPLIED;
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "撤销类型修改")) {
            return Result.REJECTED;
        }
        if (container.getType() == oldType) {
            return Result.NO_CHANGE;
        }
        container.setType(oldType);
        return Result.APPLIED;
    }

    @Override
    public String getDescription() {
        return "设置容器类型为 " + (newType != null ? newType.getDisplayName() : "未知");
    }
}

