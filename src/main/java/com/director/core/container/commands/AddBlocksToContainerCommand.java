package com.director.core.container.commands;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerIntake;
import com.director.core.container.ContainerManager;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * 添加方块到容器命令 (v5.0 / DIR-048)
 * <p>支持撤销/重做；与 {@link ContainerIntake} 共享捕获-提交语义。</p>
 */
public class AddBlocksToContainerCommand implements ContainerCommand {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(AddBlocksToContainerCommand.class);
    
    private final Container container;
    private final Set<BlockPos> blocksToAdd;
    private final World world;
    private final Set<BlockPos> actuallyAdded = new HashSet<>();
    
    public AddBlocksToContainerCommand(Container container, 
                                       Collection<BlockPos> blocks, 
                                       World world) {
        this.container = container;
        this.blocksToAdd = new HashSet<>(blocks);
        this.world = world;
    }
    
    @Override
    public void execute() {
        executeResult();
    }

    @Override
    public Result executeResult() {
        if (container.isLocked() || container.isGroup()) return Result.REJECTED;
        actuallyAdded.clear();

        ContainerManager manager = DirectorServices.get().containers();
        if (manager == null) {
            return Result.REJECTED;
        }

        ContainerIntake.Result intake = ContainerIntake.commit(
                manager, container, blocksToAdd, world, true);
        if (intake.status() == ContainerIntake.Status.REJECTED_DIMENSION
                || intake.status() == ContainerIntake.Status.REJECTED_LOCKED) {
            return Result.REJECTED;
        }
        actuallyAdded.addAll(intake.committed());
        if (actuallyAdded.isEmpty()) {
            return Result.NO_CHANGE;
        }

        syncHiddenContainer();
        LOGGER.debug("[AddBlocksToContainerCommand] 添加 {} 个方块到容器 {} (请求 {})",
                actuallyAdded.size(), container.getName(), blocksToAdd.size());
        return Result.APPLIED;
    }
    
    @Override
    public void undo() {
        undoResult();
    }

    @Override
    public Result undoResult() {
        if (container.isLocked()) return Result.REJECTED;
        if (actuallyAdded.isEmpty()) return Result.NO_CHANGE;
        // Only remove blocks this command introduced — never wipe pre-existing snapshots.
        releaseFromHiddenContainer(actuallyAdded);
        for (BlockPos pos : actuallyAdded) {
            container.removeBlock(pos);
        }
        LOGGER.debug("[AddBlocksToContainerCommand] 撤销：从容器 {} 移除 {} 个方块",
                container.getName(), actuallyAdded.size());
        return Result.APPLIED;
    }
    
    @Override
    public String getDescription() {
        return String.format("添加 %d 个方块到容器 \"%s\"", 
            blocksToAdd.size(), 
            container.getName());
    }

    private void syncHiddenContainer() {
        if (!container.isHidden()) {
            return;
        }
        var visibilityService = DirectorServices.get().visibilityOrNull();
        if (visibilityService != null) {
            // DIR-049-04: enqueue + one deferred retry; do not roll back snapshots.
            visibilityService.requestHideAfterIntake(container);
        }
    }

    private void releaseFromHiddenContainer(Collection<BlockPos> blocks) {
        if (!container.isHidden() || blocks == null || blocks.isEmpty()) {
            return;
        }
        var visibilityService = DirectorServices.get().visibilityOrNull();
        if (visibilityService != null) {
            visibilityService.restoreContainerBlocks(container, blocks);
        }
    }
}
