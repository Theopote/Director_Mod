package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;

import java.util.List;

/** 单个容器与批量删除共用同一套撤销快照。 */
public class DeleteContainerCommand extends DeleteContainersCommand {
    private final Container container;

    public DeleteContainerCommand(ContainerManager manager, Container container) {
        super(manager, List.of(container));
        this.container = container;
    }

    @Override
    public String getDescription() {
        return "删除容器: " + container.getName();
    }
}
