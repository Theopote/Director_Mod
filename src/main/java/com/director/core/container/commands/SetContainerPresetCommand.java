package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerAnimationPreset;
import com.director.core.container.ContainerManager;

import java.util.UUID;

/**
 * 设置容器默认动画预设的命令。
 */
public class SetContainerPresetCommand implements ContainerCommand {

    private final ContainerManager manager;
    private final UUID containerId;
    private final ContainerAnimationPreset newPreset;
    private ContainerAnimationPreset oldPreset;

    public SetContainerPresetCommand(ContainerManager manager, Container container, ContainerAnimationPreset newPreset) {
        this.manager = manager;
        this.containerId = container.getId();
        this.newPreset = newPreset != null ? newPreset.copy() : ContainerAnimationPreset.defaultPreset();
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "修改默认预设")) return Result.REJECTED;
        oldPreset = container.getDefaultAnimationPreset().copy();
        if (samePreset(oldPreset, newPreset)) return Result.NO_CHANGE;
        container.setDefaultAnimationPreset(newPreset);
        return Result.APPLIED;
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        Container container = manager.getContainer(containerId);
        if (!manager.requireEditable(container, "撤销默认预设修改")) return Result.REJECTED;
        if (oldPreset == null || samePreset(container.getDefaultAnimationPreset(), oldPreset)) {
            return Result.NO_CHANGE;
        }
        container.setDefaultAnimationPreset(oldPreset);
        return Result.APPLIED;
    }

    private static boolean samePreset(ContainerAnimationPreset first, ContainerAnimationPreset second) {
        return first.getMode() == second.getMode()
                && Float.compare(first.getSuggestedDuration(), second.getSuggestedDuration()) == 0
                && Float.compare(first.getDelay(), second.getDelay()) == 0
                && first.getEasing().equals(second.getEasing())
                && first.getOrdering().equals(second.getOrdering())
                && first.getParams().equals(second.getParams());
    }

    @Override
    public String getDescription() {
        return "更新容器默认动画预设";
    }
}

