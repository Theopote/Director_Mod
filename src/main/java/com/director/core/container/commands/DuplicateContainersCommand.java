package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 复制容器的命令。
 */
public class DuplicateContainersCommand implements ContainerCommand {

    private final ContainerManager manager;
    private final List<Container> sources;
    private final List<Container> duplicates = new ArrayList<>();

    public DuplicateContainersCommand(ContainerManager manager, Collection<Container> sources) {
        this.manager = manager;
        this.sources = manager.getTopLevelSelection(sources);
    }

    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        if (sources.isEmpty()) {
            return Result.REJECTED;
        }
        duplicates.clear();

        java.util.List<Container> rootView = manager.getRootContainersView();
        for (Container source : sources) {
            Container clone = source.clone();
            clone.clearBlockReferencesForClone();
            clone.setName(manager.generateUniqueName(clone.getName()));
            manager.addContainer(clone);
            Container parent = source.getParent();
            int insertIndex = parent != null
                ? parent.indexOfChild(source) + 1
                : rootView.indexOf(source) + 1;
            manager.moveContainerToParent(clone, parent, insertIndex);
            duplicates.add(clone);
        }

        if (!duplicates.isEmpty()) {
            manager.selectContainer(duplicates.getLast());
        }
        return duplicates.isEmpty() ? Result.NO_CHANGE : Result.APPLIED;
    }

    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        if (duplicates.isEmpty()) return Result.NO_CHANGE;
        if (!duplicates.stream().allMatch(manager::isRegistered)) return Result.REJECTED;
        manager.removeContainers(duplicates);
        if (duplicates.stream().anyMatch(manager::isRegistered)) return Result.REJECTED;
        duplicates.clear();
        return Result.APPLIED;
    }

    @Override
    public String getDescription() {
        return "复制容器 (" + sources.size() + ")";
    }
}

