package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;

import java.util.UUID;

/**
 * 设置容器标记颜色的命令。
 */
public class SetContainerColorCommand implements ContainerCommand {

    private final ContainerManager manager;
    private final UUID containerId;
    private final int newColor;
    private int oldColor;

    public SetContainerColorCommand(ContainerManager manager, Container container, int newColor) {
        this.manager = manager;
        this.containerId = container.getId();
        this.newColor = newColor;
        this.oldColor = container.getColor();
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "修改颜色")) {
            return Result.REJECTED;
        }
        oldColor = container.getColor();
        if (container.getColor() == newColor) {
            return Result.NO_CHANGE;
        }
        container.setColor(newColor);
        return Result.APPLIED;
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "撤销颜色修改")) {
            return Result.REJECTED;
        }
        if (container.getColor() == oldColor) {
            return Result.NO_CHANGE;
        }
        container.setColor(oldColor);
        return Result.APPLIED;
    }

    @Override
    public String getDescription() {
        return String.format("设置容器颜色: #%08X", newColor);
    }
}

