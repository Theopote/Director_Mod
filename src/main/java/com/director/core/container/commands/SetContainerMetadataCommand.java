package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;

import java.util.UUID;

/**
 * 设置容器元数据的命令。
 */
public class SetContainerMetadataCommand implements ContainerCommand {

    private final ContainerManager manager;
    private final UUID containerId;
    private final String key;
    private final Object newValue;
    private Object oldValue;
    private boolean hadKey;

    public SetContainerMetadataCommand(ContainerManager manager, Container container, String key, Object newValue) {
        this.manager = manager;
        this.containerId = container.getId();
        this.key = key;
        this.newValue = newValue;
        this.oldValue = container.getMetadata(key, null);
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "修改元数据")) return Result.REJECTED;
        hadKey = container.hasMetadata(key);
        oldValue = container.getMetadata(key);
        if (hadKey && java.util.Objects.equals(oldValue, newValue)) return Result.NO_CHANGE;
        container.setMetadata(key, newValue);
        return Result.APPLIED;
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "修改元数据")) return Result.REJECTED;
        if (hadKey) container.setMetadata(key, oldValue);
        else container.removeMetadata(key);
        return Result.APPLIED;
    }

    @Override
    public String getDescription() {
        return String.format("设置容器元数据: %s", key);
    }
}

