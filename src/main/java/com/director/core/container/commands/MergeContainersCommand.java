package com.director.core.container.commands;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.core.container.ContainerType;
import net.minecraft.registry.RegistryKey;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * 合并多个容器为新的组合容器的命令。
 */
public class MergeContainersCommand implements ContainerCommand {

    private static final Logger LOGGER = LoggerFactory.getLogger(MergeContainersCommand.class);

    private final ContainerManager manager;
    private final List<Container> targets;
    private final String preferredName;

    private DeleteContainersCommand deleteSources;

    private Container mergedContainer;
    private Container mergedParent;
    private int mergedInsertIndex = -1;
    private boolean executed;

    public MergeContainersCommand(ContainerManager manager, Collection<Container> selection, String preferredName) {
        this.manager = manager;
        this.targets = manager.getTopLevelSelection(selection);
        this.preferredName = preferredName;
    }

    @Override
    public void execute() {
        if (targets.size() < 2) {
            LOGGER.warn("[MergeCommand] 合并失败：需要至少两个容器");
            return;
        }
        if (targets.stream().anyMatch(Container::isGroup)) {
            LOGGER.warn("[MergeCommand] 拒绝合并组容器，避免丢失组内子树");
            return;
        }

        mergedParent = determineCommonParent();
        mergedInsertIndex = computeInsertIndex();
        for (Container target : targets) {
            if (!manager.requireEditableTree(target, "合并")
                    || (target.getParent() != null && !manager.isEditable(target.getParent()))
                    || (mergedParent != null && !manager.isEditable(mergedParent))) {
                return;
            }
        }

        RegistryKey<World> levelKey = null;
        for (Container target : targets) {
            if (target.getBlockCount() == 0) continue;
            RegistryKey<World> targetLevel = target.getLevelKey();
            if (targetLevel == null || (levelKey != null && !levelKey.equals(targetLevel))) {
                LOGGER.warn("[MergeCommand] 拒绝合并：包含未绑定世界或不同维度的方块容器");
                return;
            }
            levelKey = targetLevel;
        }
        if (levelKey == null) {
            for (Container target : targets) {
                if (target.getLevelKey() != null) {
                    levelKey = target.getLevelKey();
                    break;
                }
            }
        }

        deleteSources = new DeleteContainersCommand(manager, targets);
        deleteSources.captureSnapshot();

        String baseName = (preferredName == null || preferredName.isBlank())
            ? targets.getFirst().getName() + "_合并"
            : preferredName.trim();
        String uniqueName = manager.generateUniqueName(baseName);

        // 合并后的容器类型：保持非组类型（如果首个为组则退回为 GENERAL）
        ContainerType resultType = targets.getFirst().getType();
        if (resultType == ContainerType.GROUP) {
            resultType = ContainerType.GENERAL;
        }
        mergedContainer = manager.createContainer(uniqueName, resultType);
        if (levelKey != null) {
            mergedContainer.setLevelKey(levelKey);
        }
        mergedContainer.setState(ContainerState.HIDDEN, false);
        manager.moveContainerToParent(mergedContainer, mergedParent, mergedInsertIndex);

        net.minecraft.client.MinecraftClient mc = net.minecraft.client.MinecraftClient.getInstance();
        net.minecraft.world.World world = mc != null && mc.world != null
                && Objects.equals(mc.world.getRegistryKey(), levelKey) ? mc.world : null;
        Map<net.minecraft.util.math.BlockPos, com.director.core.container.BlockStore.Entry> copied = new LinkedHashMap<>();
        List<net.minecraft.util.math.BlockPos> missingSnapshots = new ArrayList<>();
        for (Container container : targets) {
            Set<net.minecraft.util.math.BlockPos> sourceBlocks = container.getBlocksView();
            mergedContainer.addBlocks(sourceBlocks);
            for (net.minecraft.util.math.BlockPos pos : sourceBlocks) {
                var entry = container.getBlockStore().get(pos);
                if (entry != null) {
                    copied.put(pos, entry.copy());
                } else if (world != null) {
                    missingSnapshots.add(pos);
                }
            }
        }
        if (!copied.isEmpty()) {
            mergedContainer.getBlockStore().addAll(copied);
        }
        if (!missingSnapshots.isEmpty()) {
            mergedContainer.getBlockStore().addAllFromWorld(missingSnapshots, world);
        }

        if (deleteSources.executeResult() != Result.APPLIED) {
            manager.removeContainer(mergedContainer);
            return;
        }
        syncMergedContainerVisibility();
        manager.selectContainer(mergedContainer);
        executed = true;
    }

    @Override
    public Result executeResult() {
        execute();
        return executed ? Result.APPLIED : Result.REJECTED;
    }

    @Override
    public void undo() {
        if (!executed || !manager.requireEditableTree(mergedContainer, "撤销合并")) {
            return;
        }
        for (Container container : targets) {
            if (container.isLocked() || manager.getContainer(container.getId()) != null) {
                return;
            }
        }
        if (!deleteSources.canRestore()) {
            return;
        }

        manager.removeContainer(mergedContainer);
        if (manager.isRegistered(mergedContainer)) {
            return;
        }
        deleteSources.undo();
        executed = false;
    }

    @Override
    public Result undoResult() {
        if (!executed) {
            return Result.NO_CHANGE;
        }
        undo();
        return executed ? Result.REJECTED : Result.APPLIED;
    }

    @Override
    public String getDescription() {
        return "合并容器 (" + targets.size() + ")";
    }

    private Container determineCommonParent() {
        Container firstParent = targets.getFirst().getParent();
        boolean sameParent = targets.stream().allMatch(c -> c.getParent() == firstParent);
        return sameParent ? firstParent : null;
    }

    private int computeInsertIndex() {
        if (mergedParent == null) {
            return manager.getRootContainersView().size();
        }
        int minIndex = Integer.MAX_VALUE;
        for (Container container : targets) {
            if (container.getParent() == mergedParent) {
                int idx = mergedParent.indexOfChild(container);
                if (idx >= 0 && idx < minIndex) {
                    minIndex = idx;
                }
            }
        }
        return minIndex == Integer.MAX_VALUE ? mergedParent.getChildCount() : minIndex;
    }

    public Container getMergedContainer() {
        return mergedContainer;
    }

    private void syncMergedContainerVisibility() {
        if (mergedContainer == null || mergedContainer.getBlockCount() == 0) {
            return;
        }

        var visibilityService = DirectorServices.get().visibilityOrNull();
        if (visibilityService == null) {
            LOGGER.warn("[MergeCommand] ContainerVisibilityService未初始化，无法同步合并后容器可见性: {}", mergedContainer.getName());
            return;
        }

        try {
            if (mergedContainer.isHidden()) {
                visibilityService.hideContainer(mergedContainer);
            } else {
                visibilityService.showContainer(mergedContainer);
            }
        } catch (Exception e) {
            LOGGER.warn("[MergeCommand] 同步合并后容器可见性失败: {} - {}", mergedContainer.getName(), e.getMessage(), e);
        }
    }
}

