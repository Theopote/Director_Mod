package com.director.core.container.commands;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.core.container.visibility.ContainerServices;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * 添加方块到容器命令 (v5.0)
 * <p>支持撤销/重做</p>
 * 
 * @author Director Team
 * @version 5.0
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
        Collection<BlockPos> acceptedBlocks = filterUnownedBlocks();
        ContainerManager manager = DirectorServices.get().containers();
        if (manager != null) {
            acceptedBlocks = manager.limitBlocksForContainer(container, acceptedBlocks);
        }
        for (BlockPos pos : acceptedBlocks) {
            if (pos != null && !container.containsBlock(pos)) {
                actuallyAdded.add(pos);
            }
        }

        // 添加方块
        container.addBlocks(acceptedBlocks);
        actuallyAdded.removeIf(pos -> pos == null || !container.containsBlock(pos));
        
        if (actuallyAdded.isEmpty()) return Result.NO_CHANGE;

        // 捕获方块快照
        if (world != null) {
            container.getBlockStore().addAllFromWorld(actuallyAdded, world);
        }

        syncHiddenContainer();
        
        // v5.2: 如果容器是隐藏状态，可见性由ContainerVisibilityService管理
        LOGGER.debug("[AddBlocksToContainerCommand] 添加 {} 个方块到容器 {}", 
            blocksToAdd.size(), container.getName());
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
        // 移除方块
        releaseFromHiddenContainer(actuallyAdded);
        for (BlockPos pos : actuallyAdded) {
            container.removeBlock(pos);
        }
        
        // v5.2: 如果容器是隐藏状态，可见性由ContainerVisibilityService管理
        LOGGER.debug("[AddBlocksToContainerCommand] 撤销：从容器 {} 移除 {} 个方块", 
            container.getName(), blocksToAdd.size());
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
            visibilityService.hideContainer(container);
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

    private Collection<BlockPos> filterUnownedBlocks() {
        ContainerManager manager = DirectorServices.get().containers();
        if (manager == null) {
            return blocksToAdd;
        }
        var worldKey = world != null ? world.getRegistryKey() : container.getLevelKey();
        return manager.filterUnownedBlocks(blocksToAdd, worldKey, container.getId());
    }
}

