package com.director.core.container.commands;

import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerState;
import com.director.config.DirectorConfig;
import com.director.core.container.persistence.ContainerPersistence;
import net.minecraft.util.math.BlockPos;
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
        if (executed) return;
        mergedContainer = null;
        if (targets.size() < 2 || new HashSet<>(targets).size() != targets.size()) {
            LOGGER.warn("[MergeCommand] 合并失败：需要至少两个容器");
            return;
        }
        if (targets.stream().anyMatch(c -> c.isGroup() || c.hasChildren())) {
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

        int limit = DirectorConfig.getConfig().performance.maxBlocksPerContainer;
        limit = limit > 0 ? Math.min(limit, ContainerPersistence.MAX_ENTRIES_PER_CONTAINER)
                : ContainerPersistence.MAX_ENTRIES_PER_CONTAINER;
        Set<BlockPos> positions = new LinkedHashSet<>();
        for (var target : targets) {
            for (var pos : target.getBlocksView()) {
                if (positions.add(pos) && positions.size() > limit) {
                    LOGGER.warn("[MergeCommand] 合并方块数超过上限 {}", limit);
                    return;
                }
            }
        }

        String baseName = (preferredName == null || preferredName.isBlank())
            ? targets.getFirst().getName() + "_合并"
            : preferredName.trim();
        String uniqueName = manager.generateUniqueName(baseName);

        var prepared = new Container(uniqueName, targets.getFirst().getType());
        if (levelKey != null) prepared.setLevelKey(levelKey);
        prepared.setState(ContainerState.HIDDEN, false);
        prepared.addBlocks(positions);
        Map<BlockPos, com.director.core.container.BlockStore.Entry> copied = new LinkedHashMap<>();
        for (var source : targets) {
            for (var pos : source.getBlocksView()) {
                var entry = source.getBlockStore().get(pos);
                if (entry != null) copied.put(pos, entry.copy());
            }
        }
        prepared.getBlockStore().addAll(copied);
        // Only fill genuine gaps. An overlapping source may already own a saved snapshot.
        positions.removeAll(copied.keySet());
        if (!positions.isEmpty()) {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            if (client != null && client.world != null && Objects.equals(client.world.getRegistryKey(), levelKey)) {
                prepared.getBlockStore().addAllFromWorld(positions, client.world);
            }
        }

        deleteSources = new DeleteContainersCommand(manager, targets);
        if (!deleteSources.replaceWith(prepared, mergedParent, mergedInsertIndex)) return;
        mergedContainer = prepared;
        manager.selectContainer(mergedContainer);
        executed = true;
    }

    @Override
    public Result executeResult() {
        if (executed) return Result.NO_CHANGE;
        execute();
        return executed ? Result.APPLIED : Result.REJECTED;
    }

    @Override
    public void undo() {
        if (!executed || !manager.requireEditableTree(mergedContainer, "撤销合并")) {
            return;
        }
        if (deleteSources.restoreReplacing(mergedContainer)) executed = false;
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
}
