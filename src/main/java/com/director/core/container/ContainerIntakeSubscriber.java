package com.director.core.container;

import com.director.core.DirectorServices;
import com.director.core.selection.SelectionManager;
import com.director.core.selection.SelectionState;
import com.director.timeline.container.ContainerTimelineService;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;

/**
 * 容器实时接收订阅器
 *
 * <p>DIR-049-01: selection cleanup only removes positions that intake confirmed
 * (committed / already owned). Rejected or partial failures never wipe the selection.
 */
public final class ContainerIntakeSubscriber {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerIntakeSubscriber.class);
    private static final MinecraftClient MC = MinecraftClient.getInstance();
    
    private static ContainerIntakeSubscriber instance;
    
    private Set<BlockPos> lastSelection = new HashSet<>();
    private boolean enabled = true;
    private boolean clearSelectionAfterIntake = true;
    /** Suppress recursive intake while we surgically edit the selection. */
    private boolean suppressingSelectionEvents;
    
    private ContainerIntakeSubscriber() {
        SelectionManager selectionManager = DirectorServices.get().selection();
        if (selectionManager != null) {
            selectionManager.addSelectionChangeListener(this::onSelectionChanged);
            LOGGER.info("[ContainerIntakeSubscriber] 已注册选择变化监听器");
        } else {
            LOGGER.warn("[ContainerIntakeSubscriber] 无法获取SelectionManager,延迟注册");
        }
    }
    
    public static ContainerIntakeSubscriber getInstance() {
        if (instance == null) {
            instance = new ContainerIntakeSubscriber();
        }
        return instance;
    }
    
    public static void initialize() {
        getInstance();
        LOGGER.info("[ContainerIntakeSubscriber] 初始化完成");
    }
    
    private void onSelectionChanged(SelectionState newSelection) {
        if (!enabled || suppressingSelectionEvents) {
            return;
        }
        
        ContainerManager manager = DirectorServices.get().containers();
        if (manager == null) {
            return;
        }
        
        Container activeContainer = manager.getActive();
        if (activeContainer == null) {
            updateLastSelection(newSelection);
            return;
        }
        
        if (!activeContainer.isIntakeEnabled()) {
            updateLastSelection(newSelection);
            return;
        }

        if (isTimelineControlled(activeContainer)) {
            activeContainer.setIntakeEnabled(false);
            LOGGER.warn("[ContainerIntakeSubscriber] 容器 {} 已在时间线上，停止实时接收",
                activeContainer.getName());
            updateLastSelection(newSelection);
            return;
        }
        
        Set<BlockPos> currentSelection = newSelection != null && !newSelection.isEmpty() 
            ? new HashSet<>(newSelection.getSelectedBlocks()) 
            : new HashSet<>();
            
        Set<BlockPos> delta = calculateDelta(currentSelection);
        
        if (delta.isEmpty()) {
            updateLastSelection(newSelection);
            return;
        }
        
        World world = MC.world;
        ContainerIntake.Result intake = null;
        if (world != null) {
            intake = manager.addBlocksResult(activeContainer.getId(), delta, world);
            LOGGER.info("[ContainerIntakeSubscriber] 实时接收 {} 个方块到容器 {} (请求 {})",
                    intake.committed().size(), activeContainer.getName(), delta.size());
        }

        applySelectionCleanup(intake, true);
        updateLastSelection(DirectorServices.get().selection() != null
                ? DirectorServices.get().selection().getCurrentSelection()
                : newSelection);
    }
    
    private Set<BlockPos> calculateDelta(Set<BlockPos> currentSelection) {
        Set<BlockPos> delta = new HashSet<>(currentSelection);
        delta.removeAll(lastSelection);
        return delta;
    }
    
    private void updateLastSelection(SelectionState newSelection) {
        if (newSelection != null && !newSelection.isEmpty()) {
            lastSelection = new HashSet<>(newSelection.getSelectedBlocks());
        } else {
            lastSelection.clear();
        }
    }
    
    public void clearState() {
        lastSelection.clear();
    }
    
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        LOGGER.info("[ContainerIntakeSubscriber] {}", enabled ? "已启用" : "已禁用");
    }
    
    public boolean isEnabled() {
        return enabled;
    }
    
    public void setClearSelectionAfterIntake(boolean clear) {
        this.clearSelectionAfterIntake = clear;
    }
    
    public boolean isClearSelectionAfterIntake() {
        return clearSelectionAfterIntake;
    }
    
    /**
     * 手动触发收纳当前选区
     */
    public void intakeCurrentSelection(Container targetContainer) {
        ContainerManager manager = DirectorServices.get().containers();
        if (manager == null) {
            LOGGER.warn("[ContainerIntakeSubscriber] ContainerManager未初始化");
            return;
        }
        
        Container container = targetContainer;
        if (container == null) {
            container = manager.getActive();
        }
        if (container == null) {
            container = manager.getSelectedContainer();
        }
        if (container == null) {
            LOGGER.warn("[ContainerIntakeSubscriber] 没有可用的容器（激活或选中）");
            return;
        }
        
        if (container.getType() == ContainerType.GROUP) {
            LOGGER.warn("[ContainerIntakeSubscriber] 组容器无法收纳方块: {}", container.getName());
            return;
        }

        if (isTimelineControlled(container)) {
            container.setIntakeEnabled(false);
            LOGGER.warn("[ContainerIntakeSubscriber] 容器 {} 已在时间线上，拒绝收纳当前选区",
                container.getName());
            return;
        }
        
        SelectionManager selectionManager = DirectorServices.get().selection();
        if (selectionManager == null) {
            LOGGER.warn("[ContainerIntakeSubscriber] SelectionManager未初始化");
            return;
        }
        
        SelectionState currentSelection = selectionManager.getCurrentSelection();
        if (currentSelection == null || currentSelection.isEmpty()) {
            LOGGER.warn("[ContainerIntakeSubscriber] 当前没有选中方块");
            return;
        }
        
        Set<BlockPos> blocks = currentSelection.getSelectedBlocks();
        World world = MC.world;
        
        if (world != null && !blocks.isEmpty()) {
            ContainerIntake.Result intake = manager.addBlocksResult(container.getId(), blocks, world);
            LOGGER.info("[ContainerIntakeSubscriber] 手动收纳 {} 个方块到容器 {} (请求 {})",
                    intake.committed().size(), container.getName(), blocks.size());
            applySelectionCleanup(intake, false);
        }
    }
    
    public void intakeCurrentSelection() {
        intakeCurrentSelection(null);
    }

    /**
     * DIR-049-01: remove only intake-confirmed positions. Never {@code clearSelection()}.
     * Deferred removals use a frozen position set so later user picks are preserved.
     */
    private void applySelectionCleanup(ContainerIntake.Result intake, boolean defer) {
        if (!clearSelectionAfterIntake || intake == null) {
            return;
        }
        Set<BlockPos> removable = ContainerIntake.selectionRemovals(intake);
        if (removable.isEmpty()) {
            return;
        }
        SelectionManager selectionManager = DirectorServices.get().selection();
        if (selectionManager == null) {
            return;
        }
        Set<BlockPos> frozen = Set.copyOf(removable);
        Runnable task = () -> removePositionsFromSelection(selectionManager, frozen);
        if (defer && MC != null) {
            MC.execute(task);
        } else {
            task.run();
        }
    }

    private void removePositionsFromSelection(SelectionManager selectionManager, Set<BlockPos> positions) {
        if (selectionManager == null || positions == null || positions.isEmpty()) {
            return;
        }
        suppressingSelectionEvents = true;
        try {
            for (BlockPos pos : positions) {
                if (pos != null) {
                    selectionManager.removeFromSelection(pos);
                }
            }
        } finally {
            suppressingSelectionEvents = false;
        }
    }

    private boolean isTimelineControlled(Container container) {
        return container != null
            && DirectorServices.get().containerTimeline().isContainerOnTimeline(container.getId());
    }
}
