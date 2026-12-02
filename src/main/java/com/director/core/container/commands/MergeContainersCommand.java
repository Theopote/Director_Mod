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

    private final List<Container> originalParents = new ArrayList<>();
    private final List<Integer> originalIndices = new ArrayList<>();
    private final List<List<Container>> originalChildren = new ArrayList<>();
    private final List<Container> removedContainers = new ArrayList<>();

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

        clearSnapshots();

        for (Container container : targets) {
            Container parent = container.getParent();
            int index = parent != null
                ? parent.indexOfChild(container)
                : manager.getRootContainersView().indexOf(container);
            originalParents.add(parent);
            originalIndices.add(index);
            originalChildren.add(new ArrayList<>(container.getChildren()));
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

        for (Container container : targets) {
            if (container == mergedContainer) {
                continue;
            }

            // 并入方块集合
            Set<net.minecraft.util.math.BlockPos> sourceBlocks = container.getBlocksView();
            mergedContainer.addBlocks(sourceBlocks);

            // 同步方块快照与世界归属，使可见性服务能在显示时正确还原方块
            // 拷贝或补全方块快照：优先复用源容器快照，若缺失则尝试从当前世界读取补齐
            net.minecraft.client.MinecraftClient mc = net.minecraft.client.MinecraftClient.getInstance();
            net.minecraft.world.World world = mc != null && mc.world != null
                    && Objects.equals(mc.world.getRegistryKey(), levelKey) ? mc.world : null;
            List<net.minecraft.util.math.BlockPos> missingSnapshots = new ArrayList<>();
            for (net.minecraft.util.math.BlockPos pos : sourceBlocks) {
                var entry = container.getBlockStore().get(pos);
                if (entry != null) {
                    mergedContainer.getBlockStore().add(pos, entry.copy());
                } else if (world != null) {
                    missingSnapshots.add(pos);
                }
            }
            if (!missingSnapshots.isEmpty()) {
                mergedContainer.getBlockStore().addAllFromWorld(missingSnapshots, world);
            }
            
            // 仅当结果为组时才迁移子容器；否则合并仅包含方块
            if (mergedContainer.getType() == ContainerType.GROUP) {
                List<Container> childrenSnapshot = new ArrayList<>(container.getChildren());
                for (Container child : childrenSnapshot) {
                    manager.moveContainerToParent(child, mergedContainer, mergedContainer.getChildCount());
                }
            }

            removedContainers.add(container);
        }

        // ★ 功能：容器合并时，删除被合并容器在时间线上的片段
        var timelineService = DirectorServices.get().containerTimeline();
        for (Container container : removedContainers) {
            int removedCount = timelineService.removeClipsForContainer(container.getId());
            if (removedCount > 0) {
                LOGGER.info("[MergeCommand] 容器 {} 在时间线上的 {} 个片段已删除（合并操作）", 
                    container.getName(), removedCount);
            }
        }

        // 统一批量删除所有被合并的原容器（一次加锁、一次事件触发），删除前已在上方补齐快照
        manager.removeContainers(removedContainers);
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
        if (mergedContainer == null || !manager.requireEditableTree(mergedContainer, "撤销合并")) {
            return;
        }
        for (Container container : removedContainers) {
            Container parent = originalParents.get(removedContainers.indexOf(container));
            if (container.isLocked() || manager.getContainer(container.getId()) != null
                    || (parent != null && !manager.isEditable(parent))) {
                return;
            }
        }

        // 按保存的顺序恢复容器
        for (int i = 0; i < removedContainers.size(); i++) {
            Container container = removedContainers.get(i);
            Container parent = originalParents.get(i);
            int index = originalIndices.get(i);
            List<Container> children = originalChildren.get(i);

            manager.addContainer(container);
            manager.moveContainerToParent(container, parent, index);

            int insertIndex = 0;
            for (Container child : children) {
                if (child.getParent() == mergedContainer) {
                    manager.moveContainerToParent(child, container, insertIndex++);
                }
            }
        }

        manager.removeContainer(mergedContainer);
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

    private void clearSnapshots() {
        originalParents.clear();
        originalIndices.clear();
        originalChildren.clear();
        removedContainers.clear();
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

