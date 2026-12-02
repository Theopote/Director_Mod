package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;

import java.util.UUID;

/**
 * 设置容器不透明度的命令。
 */
public class SetContainerOpacityCommand implements ContainerCommand {

    private final ContainerManager manager;
    private final UUID containerId;
    private final float newOpacity;
    private float oldOpacity;

    public SetContainerOpacityCommand(ContainerManager manager, Container container, float newOpacity) {
        this.manager = manager;
        this.containerId = container.getId();
        if (!Float.isFinite(newOpacity)) {
            throw new IllegalArgumentException("Opacity must be finite");
        }
        this.newOpacity = Math.max(0.0f, Math.min(1.0f, newOpacity));
        this.oldOpacity = container.getOpacity();
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "设置不透明度")) {
            return Result.REJECTED;
        }
        if (container.getOpacity() == newOpacity) {
            return Result.NO_CHANGE;
        }
        container.setOpacity(newOpacity);
        return Result.APPLIED;
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "撤销不透明度修改")) {
            return Result.REJECTED;
        }
        if (container.getOpacity() == oldOpacity) {
            return Result.NO_CHANGE;
        }
        container.setOpacity(oldOpacity);
        return Result.APPLIED;
    }

    @Override
    public String getDescription() {
        return String.format("设置容器不透明度: %.2f", newOpacity);
    }
}

