package com.director.core.container;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import com.director.core.DirectorServices;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.timeline.container.ContainerTimelineService;
import org.jetbrains.annotations.ApiStatus;
import net.minecraft.registry.RegistryKey;

/**
 * 容器管理器（v4.5 一体化交互系统）
 * <p>
 * 负责管理所有容器的生命周期和关系：
 * - 容器创建/删除
 * - 层级关系管理
 * - 选择状态管理
 * - 事件通知
 * - 动画应用集成
 * 
 * @author Director Team
 * @version 4.5
 */
public class ContainerManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerManager.class);
    private static final AtomicReference<ContainerManager> GLOBAL = new AtomicReference<>();
    private static volatile boolean initializing = false;  // 初始化标志，防止递归
    
    // ========== 容器存储 ==========
    private final Map<UUID, Container> containers = new LinkedHashMap<>();
    private final Map<String, Container> containersByName = new HashMap<>();
    private final List<Container> rootContainers = new ArrayList<>();
    // 读写锁：读多写少，提升并发性能
    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final java.util.concurrent.locks.Lock readLock = lock.readLock();
    private final java.util.concurrent.locks.Lock writeLock = lock.writeLock();
    private final ContainerOwnershipIndex ownership = new ContainerOwnershipIndex(this);
    /** C3-01: 单调递增的容器内容变更版本号（供归档 dirty 判定使用，与工作区自动保存独立）。 */
    private final java.util.concurrent.atomic.AtomicLong mutationRevision = new java.util.concurrent.atomic.AtomicLong(0L);

    public long getMutationRevision() { return mutationRevision.get(); }

    public void recordPersistentMutation() {
        if (!initializing && !ContainerPersistence.isLoading()) {
            mutationRevision.incrementAndGet();
        }
    }

    public int countOwnershipConflicts() { return ownership.countConflicts(); }

    ContainerOwnershipIndex ownership() { return ownership; }
    
    // ========== 选中状态 ==========
    private Container selectedContainer = null;
    private final Set<Container> selectedContainers = new LinkedHashSet<>();
    private Container lastSelectedContainer = null;  // 用于 Shift 范围选择
    
    // ========== 激活容器（v5.0 - 用于实时接收模式） ==========
    private Container activeContainer = null;
    
    // ========== 事件监听器 ==========
    private final List<ContainerListener> listeners = new CopyOnWriteArrayList<>();
    
    /**
     * 在模组启动时显式初始化全局实例（幂等）。
     * <p>优先通过 {@link com.director.core.DirectorServices#initialize()} 统一引导。
     */
    public static void initialize() {
        if (GLOBAL.get() != null) {
            return;
        }
        synchronized (ContainerManager.class) {
            if (GLOBAL.get() == null) {
                new ContainerManager();
            }
        }
    }

    public ContainerManager() {
        initializing = true;
        try {
            registerGlobalInstance(this);
            ContainerPersistence.loadForCurrentWorld(this);
            LOGGER.info("[ContainerManager] Initialized");
        } finally {
            initializing = false;
        }
    }

    private static void registerGlobalInstance(ContainerManager manager) {
        if (GLOBAL.compareAndSet(null, manager)) {
            LOGGER.info("[ContainerManager] Global instance set");
        }
    }

    /**
     * 返回已初始化的全局实例，永不返回 {@code null}。
     *
     * @throws IllegalStateException 若尚未初始化
     * @deprecated 新代码请使用 {@link com.director.core.DirectorServices#get()}{@code .containers()}
     */
    @Deprecated
    public static ContainerManager getInstance() {
        return requireInitialized();
    }

    /** 供 {@link com.director.core.DirectorServices} 启动装配；业务代码请用 {@link com.director.core.DirectorServices#get()}{@code .containers()}。 */
    @ApiStatus.Internal
    public static ContainerManager requireInitialized() {
        ContainerManager existing = GLOBAL.get();
        if (existing != null) {
            return existing;
        }
        throw new IllegalStateException(
                "[ContainerManager] Not initialized — call ContainerManager.initialize() during mod startup");
    }
    
    /**
     * 检查是否正在初始化
     */
    public static boolean isInitializing() {
        return initializing;
    }
    
    public Container createContainer(String name, ContainerType type) {
        Container container = new Container(name, type);
        // 组默认隐藏，子容器跟随（由 Container.setState 级联处理）
        if (type == ContainerType.GROUP) {
            container.setState(com.director.core.container.ContainerState.HIDDEN);
        }
        addContainer(container);
        LOGGER.info("[ContainerManager] 创建容器: {} ({})", name, type);
        return container;
    }

    /**
     * 生成在当前管理器中唯一的容器名称。
     *
     * @param baseName 名称前缀，若为空则使用 "Container"
     * @return 不与现有容器冲突的名称
     */
    public String generateUniqueName(String baseName) {
        String prefix = (baseName == null || baseName.isBlank()) ? "Container" : baseName.trim();
        readLock.lock();
        try {
            String candidate = prefix;
            int index = 1;
            while (containersByName.containsKey(candidate)) {
                candidate = prefix + "_" + index++;
            }
            return candidate;
        } finally {
            readLock.unlock();
        }
    }
    
    public void addContainer(Container container) {
        if (container == null) return;
        java.util.ArrayList<Container> added = new java.util.ArrayList<>();
        Map<UUID, Map<UUID, String>> recoveryTargets = new LinkedHashMap<>();
        writeLock.lock();
        try {
            attachHierarchyInternal(container, container.getParent(), added, recoveryTargets);
        } finally {
            writeLock.unlock();
        }
        publishAttachRecoveryTargets(recoveryTargets);
        
        // v5.2: 不再使用HiddenBlockRegistry，可见性由ContainerVisibilityService管理
        for (Container c : added) {
            syncVisibilityForAddedContainer(c);
            fireContainerAdded(c);
        }
        ContainerPersistence.requestAutoSave();
    }

    /**
     * 批量添加容器（一次加锁）。对于无父级的容器会暂时追加到根列表。
     */
    public void addContainers(java.util.Collection<Container> list) {
        if (list == null || list.isEmpty()) return;
        java.util.ArrayList<Container> added = new java.util.ArrayList<>();
        Map<UUID, Map<UUID, String>> recoveryTargets = new LinkedHashMap<>();
        writeLock.lock();
        try {
            for (Container container : list) {
                if (container == null) continue;
                attachHierarchyInternal(container, container.getParent(), added, recoveryTargets);
            }
        } finally {
            writeLock.unlock();
        }
        publishAttachRecoveryTargets(recoveryTargets);
        for (Container c : added) {
            syncVisibilityForAddedContainer(c);
            fireContainerAdded(c);
        }
        ContainerPersistence.requestAutoSave();
    }

    /**
     * 批量恢复整棵层级（一次加锁，不触发中间事件）。
     * 适用于 ClearAll 撤销、从快照恢复等场景。
     */
    public void restoreHierarchyBulk(java.util.Collection<Container> roots) {
        if (roots == null || roots.isEmpty()) return;
        java.util.ArrayList<Container> restored = new java.util.ArrayList<>();
        Map<UUID, Map<UUID, String>> recoveryTargets = new LinkedHashMap<>();
        writeLock.lock();
        try {
            for (Container root : roots) {
                if (root == null) continue;
                attachHierarchyInternal(root, null, restored, recoveryTargets, true);
            }
        } finally {
            writeLock.unlock();
        }
        publishAttachRecoveryTargets(recoveryTargets);
        // 锁外统一触发 Added 事件（子先父后影响较小，这里按 DFS 顺序触发）
        for (Container c : restored) {
            syncVisibilityForAddedContainer(c);
            fireContainerAdded(c);
        }
    }

    // 递归将容器树挂入当前管理器（假定已持有写锁），并收集用于事件触发
    private void attachHierarchyInternal(Container node, Container parent, java.util.List<Container> restored,
                                         Map<UUID, Map<UUID, String>> recoveryTargets) {
        attachHierarchyInternal(node, parent, restored, recoveryTargets, false);
    }

    private void attachHierarchyInternal(Container node, Container parent, java.util.List<Container> restored,
                                         Map<UUID, Map<UUID, String>> recoveryTargets,
                                         boolean preserveExistingNameIndex) {
        if (node == null) return;
        ensureUniqueIdForAttach(node, recoveryTargets);
        containers.put(node.getId(), node);
        Container previousByName = containersByName.get(node.getName());
        if (previousByName == null || previousByName == node) {
            containersByName.put(node.getName(), node);
        } else if (preserveExistingNameIndex) {
            // 撤销恢复不得抢走执行后新建的同名无关容器的名称索引。
            LOGGER.warn("[ContainerManager] 恢复容器 {} 时保留已有同名索引", node.getName());
        } else {
            containersByName.put(node.getName(), node);
            LOGGER.warn("[ContainerManager] 覆盖重复名称容器: {}", node.getName());
        }
        if (parent == null) {
            if (node.getParent() != null) {
                node.removeFromParent();
            }
            if (!rootContainers.contains(node)) {
                rootContainers.add(node);
            }
        } else {
            if (node.getParent() != parent || !parent.getChildrenInternal().contains(node)) {
                parent.addChildAt(node, parent.getChildCount());
            }
        }
        restored.add(node);
        ownership.bindAndIndex(node);
        for (Container child : new java.util.ArrayList<>(node.getChildrenInternal())) {
            attachHierarchyInternal(child, node, restored, recoveryTargets, preserveExistingNameIndex);
        }
    }

    private void ensureUniqueIdForAttach(Container node,
                                         Map<UUID, Map<UUID, String>> recoveryTargets) {
        Container existing = containers.get(node.getId());
        if (existing == null || existing == node) {
            return;
        }

        UUID oldId = node.getId();
        UUID newId;
        do {
            newId = UUID.randomUUID();
        } while (containers.containsKey(newId));
        node.replaceIdForRecovery(newId);
        Map<UUID, String> targets = recoveryTargets.computeIfAbsent(oldId, ignored -> new LinkedHashMap<>());
        targets.put(existing.getId(), existing.getName());
        targets.put(node.getId(), node.getName());
        LOGGER.warn("[ContainerManager] 检测到重复容器 ID，已为 {} 重建 ID: {} -> {}",
            node.getName(), oldId, newId);
    }

    private void publishAttachRecoveryTargets(Map<UUID, Map<UUID, String>> recoveryTargets) {
        if (recoveryTargets == null || recoveryTargets.isEmpty()) return;
        ContainerTimelineService.requireInitialized().registerContainerRecoveryTargets(recoveryTargets);
    }

    /**
     * 批量把若干容器恢复到指定父与索引位置（一次加锁，不触发中间事件）。
     * 适用于 Delete 批量撤销等。
     */
    public void restoreContainersAtPositions(java.util.List<Container> items,
                                             java.util.List<Container> parents,
                                             java.util.List<Integer> indices) {
        if (items == null || items.isEmpty()) return;
        if (parents == null || indices == null) return;
        if (parents.size() != items.size() || indices.size() != items.size()) return;
        java.util.ArrayList<Container> restored = new java.util.ArrayList<>();
        Map<UUID, Map<UUID, String>> recoveryTargets = new LinkedHashMap<>();
        writeLock.lock();
        try {
            for (int i = 0; i < items.size(); i++) {
                Container c = items.get(i);
                if (c == null) continue;
                Container parent = parents.get(i);
                int index = indices.get(i) != null ? indices.get(i) : -1;
                ensureUniqueIdForAttach(c, recoveryTargets);
                containers.put(c.getId(), c);
                Container previousByName = containersByName.get(c.getName());
                if (previousByName == null || previousByName == c) {
                    containersByName.put(c.getName(), c);
                } else {
                    LOGGER.warn("[ContainerManager] 恢复容器 {} 时保留已有同名索引", c.getName());
                }
                if (parent != null) {
                    int applied = index < 0 ? parent.getChildCount() : Math.min(index, parent.getChildCount());
                    parent.addChildAt(c, applied);
                } else {
                    int applied = index < 0 ? rootContainers.size() : Math.min(index, rootContainers.size());
                    rootContainers.add(applied, c);
                }
                restored.add(c);
                ownership.bindAndIndex(c);
                for (Container child : new java.util.ArrayList<>(c.getChildrenInternal())) {
                    attachHierarchyInternal(child, c, restored, recoveryTargets, true);
                }
            }
        } finally {
            writeLock.unlock();
        }
        publishAttachRecoveryTargets(recoveryTargets);
        // 统一触发 Added/Moved 事件
        for (Container c : restored) {
            if (c == null) continue;
            syncVisibilityForAddedContainer(c);
            fireContainerAdded(c);
        }
        for (int i = 0; i < items.size(); i++) {
            Container c = items.get(i);
            if (c == null) continue;
            fireContainerMoved(c, parents.get(i));
        }
    }
    
    public void removeContainer(Container container) {
        if (container == null) return;
        removeContainers(Collections.singletonList(container));
    }

    // 后序遍历收集所有子孙
    private void collectAllDescendants(Container container, List<Container> list) {
        if (container == null || list == null) return;
        for (Container child : container.getChildren()) {
            collectAllDescendants(child, list);
            list.add(child);
        }
    }

    /** 删除整棵子树前先确认每个对象仍是当前管理器注册的实例。 */
    private boolean isRegisteredTree(Container container) {
        if (!isRegistered(container)) {
            return false;
        }
        for (Container child : container.getChildren()) {
            if (!isRegisteredTree(child)) {
                return false;
            }
        }
        return true;
    }

    private void removeNameIndexIfOwned(Container container) {
        if (container == null) return;
        Container indexed = containersByName.get(container.getName());
        if (indexed == container) {
            containersByName.remove(container.getName());
        }
    }

    private void removeContainerIdIfOwned(Container container) {
        if (containers.get(container.getId()) == container) {
            containers.remove(container.getId());
            ownership.unindexAndUnbind(container);
        }
    }

    // ========== 容器查找 ==========

    /**
     * 注册身份校验。容器 {@link Container#equals(Object)} 按 UUID 比较，
     * 但管理器边界必须确认传入对象就是当前注册的实例。
     */
    public boolean isRegistered(Container container) {
        if (container == null) {
            return false;
        }
        readLock.lock();
        try {
            return containers.get(container.getId()) == container;
        } finally {
            readLock.unlock();
        }
    }

    /** 内容、属性和结构编辑的统一门禁；选择、激活和解锁不受此门禁限制。 */
    public boolean isEditable(Container container) {
        if (container == null) {
            return false;
        }
        readLock.lock();
        try {
            return containers.get(container.getId()) == container && !container.isLocked();
        } finally {
            readLock.unlock();
        }
    }

    public boolean requireEditable(Container container, String action) {
        if (isEditable(container)) {
            return true;
        }
        LOGGER.warn("[ContainerManager] 拒绝{}：容器 {} 未注册或已锁定",
            action, container != null ? container.getName() : "null");
        return false;
    }

    /** 批量编辑先完整预检，任一项目不可编辑则整批拒绝。 */
    public boolean requireAllEditable(Collection<Container> containers, String action) {
        if (containers == null || containers.isEmpty()) {
            return false;
        }
        for (Container container : containers) {
            if (!isEditable(container)) {
                LOGGER.warn("[ContainerManager] 拒绝批量{}：容器 {} 未注册或已锁定，整批未执行",
                    action, container != null ? container.getName() : "null");
                return false;
            }
        }
        return true;
    }

    /** 结构操作会连带移动整棵子树，因此子容器也必须全部可编辑。 */
    public boolean requireEditableTree(Container container, String action) {
        if (container == null) {
            return false;
        }
        List<Container> tree = new ArrayList<>();
        collectAllDescendants(container, tree);
        tree.add(container);
        return requireAllEditable(tree, action);
    }

    public Container getContainer(UUID id) {
        if (id == null) return null;
        readLock.lock();
        try {
            return containers.get(id);
        } finally {
            readLock.unlock();
        }
    }
    
    public Container getContainer(String name) {
        if (name == null) return null;
        readLock.lock();
        try {
            return containersByName.get(name);
        } finally {
            readLock.unlock();
        }
    }
    
    public List<Container> getAllContainers() {
        readLock.lock();
        try {
            return new ArrayList<>(containers.values());
        } finally {
            readLock.unlock();
        }
    }

    public List<Container> getRootContainersView() {
        readLock.lock();
        try {
            return List.copyOf(rootContainers);
        } finally {
            readLock.unlock();
        }
    }

    public int getContainerCount() {
        readLock.lock();
        try {
            return containers.size();
        } finally {
            readLock.unlock();
        }
    }
    
    // ========== 容器层级操作 ==========
    /**
     * 批量删除多个容器（一次加锁、一次事件批量触发）。会自动展开并去重子孙集合。
     */
    public void removeContainers(Collection<Container> containersToDelete) {
        removeAndReplace(containersToDelete, List.of());
    }

    public record LeafPlacement(Container item, Container parent, int index) {}

    /** Merge and undo publish the complete replacement tree before notifying observers. */
    public boolean replaceLeaves(List<Container> sources, List<LeafPlacement> replacements) {
        if (sources.isEmpty() || replacements.isEmpty()) return false;
        Set<UUID> ids = new HashSet<>();
        for (var source : sources) {
            if (!isEditable(source) || source.isGroup() || source.hasChildren() || !ids.add(source.getId())
                    || (source.getParent() != null && !isEditable(source.getParent()))) return false;
        }
        for (var placement : replacements) {
            var leaf = placement.item();
            var parent = placement.parent();
            if (leaf.isLocked() || leaf.hasChildren() || leaf.isGroup() || leaf.getParent() != null
                    || getContainer(leaf.getId()) != null || !ids.add(leaf.getId())
                    || (parent != null && (!isEditable(parent) || sources.contains(parent)))) return false;
        }
        return removeAndReplace(sources, replacements);
    }

    /** Compensate synchronous submission failures, without waiting for the server tick. */
    private boolean prepareReplacementVisibility(List<Container> sources, List<LeafPlacement> replacements) {
        var service = DirectorServices.get().visibilityOrNull();
        if (service == null) return true;
        var compensation = new ArrayList<Runnable>();
        try {
            for (var source : sources) {
                if (source.isHidden() || service.hasSnapshot(source)) {
                    if (source.isHidden()) compensation.add(() -> service.hideContainer(source));
                    service.showContainer(source);
                }
            }
            for (var placement : replacements) {
                var leaf = placement.item();
                if (leaf.getBlockCount() == 0) continue;
                if (leaf.isHidden() || (placement.parent() != null && placement.parent().isHidden())) {
                    compensation.add(() -> service.showContainer(leaf));
                    service.hideContainer(leaf);
                } else if (service.hasSnapshot(leaf)) {
                    service.showContainer(leaf);
                }
            }
            return true;
        } catch (RuntimeException failure) {
            for (var rollback : compensation.reversed()) {
                try {
                    rollback.run();
                } catch (RuntimeException secondary) {
                    if (secondary != failure) failure.addSuppressed(secondary);
                }
            }
            LOGGER.error("容器替换可见性提交失败", failure);
            return false;
        }
    }

    private boolean removeAndReplace(Collection<Container> containersToDelete, List<LeafPlacement> replacements) {
        if (containersToDelete == null || containersToDelete.isEmpty()) return false;

        // 先验证整批请求及展开后的子树；任何失效/锁定项都拒绝整批，
        // 避免可见性、时间线或选择状态发生部分修改。
        Set<Container> all = Collections.newSetFromMap(new IdentityHashMap<>());
        all.addAll(containersToDelete);
        if (all.contains(null) || all.isEmpty()) return false;
        for (Container c : all) {
            if (!isRegisteredTree(c)) {
                LOGGER.warn("[ContainerManager] 拒绝批量删除：容器 {} 未注册或层级已失效", c.getName());
                return false;
            }
        }
        for (Container c : new ArrayList<>(all)) {
            List<Container> descendants = new ArrayList<>();
            collectAllDescendants(c, descendants);
            all.addAll(descendants);
        }
        if (!requireAllEditable(all, "删除")) {
            return false;
        }
        List<Container> toRemove = new ArrayList<>(all);

        if (!replacements.isEmpty()) {
            // The command has staged clip/audio changes. Never silently discard new bindings on undo.
            var timeline = DirectorServices.get().containerTimeline();
            for (var source : toRemove) {
                if (!timeline.findClipsForContainer(source.getId()).isEmpty()) return false;
            }
            if (!prepareReplacementVisibility(toRemove, replacements)) return false;
        } else {
            // 先在锁外处理可见性恢复，避免隐藏残留
            var visibilityService = DirectorServices.get().visibilityOrNull();
            if (visibilityService != null) {
                for (Container c : toRemove) {
                    try {
                        if (c.isHidden() || visibilityService.hasSnapshot(c)) {
                            visibilityService.showContainer(c);
                        }
                    } catch (Exception e) {
                        LOGGER.warn("[ContainerManager] 恢复容器 {} 可见性失败: {}", c.getName(), e.getMessage());
                    }
                }
            }
            // 在锁外删除时间线上的对应片段（避免长时间持有锁）
            try {
                var timelineService = DirectorServices.get().containerTimeline();
                for (Container c : toRemove) {
                    int removedCount = timelineService.removeClipsForContainer(c.getId());
                    if (removedCount > 0) {
                        LOGGER.info("[ContainerManager] 容器 {} 在时间线上的 {} 个片段已自动删除", c.getName(), removedCount);
                    }
                }
            } catch (Exception ex) {
                LOGGER.warn("[ContainerManager] 批量删除容器时删除片段失败: {}", ex.getMessage());
            }
        }
        // 锁内批量移除
        boolean selectionChanged = false;
        Container oldActive = null;
        var attached = new ArrayList<Container>();
        writeLock.lock();
        try {
            for (Container c : toRemove) {
                Container parent = c.getParent();
                if (parent != null) {
                    parent.removeChild(c);
                } else {
                    rootContainers.remove(c);
                }
                removeContainerIdIfOwned(c);
                removeNameIndexIfOwned(c);
                if (deselectInternal(c)) {
                    selectionChanged = true;
                }
                if (activeContainer == c) {
                    oldActive = c;
                    activeContainer = null;
                }
            }
            for (var placement : replacements) {
                var leaf = placement.item();
                var parent = placement.parent();
                attachHierarchyInternal(leaf, parent, attached, new LinkedHashMap<>());
                if (parent == null) {
                    rootContainers.remove(leaf);
                    rootContainers.add(Math.clamp(placement.index(), 0, rootContainers.size()), leaf);
                } else {
                    parent.addChildAt(leaf, placement.index());
                }
            }
        } finally {
            writeLock.unlock();
        }
        // 锁外批量事件
        for (Container c : toRemove) {
            fireContainerRemoved(c);
        }
        if (oldActive != null) {
            fireActiveContainerChanged(oldActive, null);
        }
        if (selectionChanged) {
            fireSelectionChanged();
        }
        for (var leaf : attached) {
            fireContainerAdded(leaf);
            fireContainerMoved(leaf, leaf.getParent());
        }
        ContainerPersistence.requestAutoSave();
        return true;
    }
    
    public void moveContainerToParent(Container container, Container newParent) {
        moveContainerToParent(container, newParent, -1);
    }

    /**
     * 批量移动多个容器到同一父级（一次加锁），按提供顺序插入。
     * @param containersToMove 需要移动的容器（将自动过滤循环、去重自身父子）
     * @param newParent 目标父级（null 表示根）
     * @param startIndex 起始插入索引（<0 追加到末尾）
     */
    public void moveContainersToParent(java.util.List<Container> containersToMove, Container newParent, int startIndex) {
        if (containersToMove == null || containersToMove.isEmpty()) return;

        // 先对原始请求整批预检，再过滤循环与重复项；锁定项不能被静默跳过。
        for (Container c : containersToMove) {
            if (c == null || !requireEditableTree(c, "移动")) {
                return;
            }
            Container oldParent = c.getParent();
            if (oldParent != null && !isEditable(oldParent)) {
                LOGGER.warn("[ContainerManager] 拒绝批量移动：源父容器 {} 未注册或已锁定", oldParent.getName());
                return;
            }
        }
        if (newParent != null && !isEditable(newParent)) {
            LOGGER.warn("[ContainerManager] 拒绝批量移动：目标父容器 {} 未注册或已锁定", newParent.getName());
            return;
        }

        // 过滤非法与循环引用
        java.util.ArrayList<Container> list = new java.util.ArrayList<>();
        Set<Container> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Container c : containersToMove) {
            if (!seen.add(c)) continue;
            if (newParent != null && (newParent == c || newParent.isDescendantOf(c))) continue;
            list.add(c);
        }
        if (list.isEmpty()) return;
        java.util.List<Boolean> oldEffectiveVisibility = list.stream()
            .map(Container::isEffectivelyVisible).toList();
        writeLock.lock();
        try {
            int insertIndex = startIndex < 0
                ? (newParent != null ? newParent.getChildCount() : rootContainers.size())
                : startIndex;
            for (Container c : list) {
                Container oldParent = c.getParent();
                if (oldParent != null) {
                    oldParent.removeChild(c);
                } else {
                    rootContainers.remove(c);
                }
                if (newParent != null) {
                    int applied = Math.min(insertIndex, newParent.getChildCount());
                    newParent.addChildAt(c, applied);
                } else {
                    int applied = Math.min(insertIndex, rootContainers.size());
                    rootContainers.add(applied, c);
                }
                insertIndex++;
            }
        } finally {
            writeLock.unlock();
        }
        // 锁定仍由父组级联；可见性保留成员自身状态，只应用祖先组的有效约束。
        for (int i = 0; i < list.size(); i++) {
            Container c = list.get(i);
            if (newParent != null && newParent.isGroup()) {
                try {
                    if (newParent.isLocked() != c.isLocked()) {
                        c.setLocked(newParent.isLocked());
                    }
                } catch (Exception e) {
                    LOGGER.warn("[ContainerManager] 批量移动时应用组锁定状态出错: {}", e.getMessage());
                }
            }
            if (oldEffectiveVisibility.get(i) != c.isEffectivelyVisible())
                c.refreshEffectiveVisibility(oldEffectiveVisibility.get(i));
            fireContainerMoved(c, newParent);
        }
    }

    public void moveContainerToParent(Container container, Container newParent, int index) {
        if (container == null) return;
        if (!requireEditableTree(container, "移动")) {
            return;
        }
        Container sourceParent = container.getParent();
        if (sourceParent != null && !isEditable(sourceParent)) {
            LOGGER.warn("[ContainerManager] 拒绝移动：源父容器 {} 未注册或已锁定", sourceParent.getName());
            return;
        }
        if (newParent != null && !isEditable(newParent)) {
            LOGGER.warn("[ContainerManager] 拒绝移动：目标父容器 {} 未注册或已锁定", newParent.getName());
            return;
        }
        if (newParent != null && (newParent == container || newParent.isDescendantOf(container))) {
            LOGGER.warn("[ContainerManager] 无法将容器 {} 移动到其子孙节点 {}", container.getName(), newParent.getName());
            return;
        }

        boolean oldEffectiveVisibility = container.isEffectivelyVisible();
        writeLock.lock();
        try {
            Container oldParent = container.getParent();
            if (oldParent != null) {
                oldParent.removeChild(container);
            } else {
                rootContainers.remove(container);
            }

            if (newParent != null) {
                int insertIndex = index < 0 ? newParent.getChildCount() : Math.min(index, newParent.getChildCount());
                newParent.addChildAt(container, insertIndex);
            } else {
                int insertIndex = index < 0 ? rootContainers.size() : Math.min(index, rootContainers.size());
                rootContainers.add(insertIndex, container);
            }
        } finally {
            writeLock.unlock();
        }
        // 锁定仍由父组级联；成员自身显隐状态不被父组覆盖。
        if (newParent != null && newParent.isGroup()) {
            try {
                if (newParent.isLocked() != container.isLocked()) {
                    container.setLocked(newParent.isLocked());
                }
            } catch (Exception e) {
                LOGGER.warn("[ContainerManager] 应用组锁定状态到子容器时出错: {}", e.getMessage());
            }
        }
        if (oldEffectiveVisibility != container.isEffectivelyVisible())
            container.refreshEffectiveVisibility(oldEffectiveVisibility);
        fireContainerMoved(container, newParent);
    }

    public boolean swapContainers(Container first, Container second) {
        if (first == null || second == null || first == second) {
            return false;
        }
        if (!requireEditableTree(first, "交换") || !requireEditableTree(second, "交换")) {
            return false;
        }
        Container oldParentA = first.getParent();
        Container oldParentB = second.getParent();
        if ((oldParentA != null && !isEditable(oldParentA))
                || (oldParentB != null && !isEditable(oldParentB))) {
            LOGGER.warn("[ContainerManager] 拒绝交换：源父容器未注册或已锁定");
            return false;
        }
        if (oldParentA != oldParentB
                && (first.isDescendantOf(second) || second.isDescendantOf(first))) {
            LOGGER.warn("[ContainerManager] 拒绝交换祖先与后代容器：{} / {}", first.getName(), second.getName());
            return false;
        }

        Container parentA;
        Container parentB;
        int indexA;
        int indexB;
        writeLock.lock();
        try {
            parentA = first.getParent();
            parentB = second.getParent();
            List<Container> listA = parentA != null ? parentA.getChildrenInternal() : rootContainers;
            List<Container> listB = parentB != null ? parentB.getChildrenInternal() : rootContainers;
            indexA = parentA != null ? parentA.indexOfChild(first) : listA.indexOf(first);
            indexB = parentB != null ? parentB.indexOfChild(second) : listB.indexOf(second);
            if (indexA < 0 || indexB < 0) {
                return false;
            }

            if (listA == listB) {
                Collections.swap(listA, indexA, indexB);
            } else {
                if (parentA != null) {
                    parentA.removeChild(first);
                } else {
                    rootContainers.remove(first);
                }
                if (parentB != null) {
                    parentB.removeChild(second);
                } else {
                    rootContainers.remove(second);
                }
                if (parentB != null) {
                    parentB.addChildAt(first, indexB);
                } else {
                    rootContainers.add(Math.min(indexB, rootContainers.size()), first);
                }
                if (parentA != null) {
                    parentA.addChildAt(second, indexA);
                } else {
                    rootContainers.add(Math.min(indexA, rootContainers.size()), second);
                }
            }
        } finally {
            writeLock.unlock();
        }

        fireContainerMoved(first, parentB);
        fireContainerMoved(second, parentA);
        return true;
    }
    
    // ========== 选中管理 ==========
    
    public void selectContainer(Container container) {
        selectContainer(container, false);
    }
    
    public void selectContainer(Container container, boolean multiSelect) {
        selectContainer(container, multiSelect, false);
    }
    
    /**
     * 选择容器
     * @param container 要选择的容器
     * @param multiSelect 是否为多选模式（Ctrl）
     * @param rangeSelect 是否为范围选择模式（Shift）
     */
    public void selectContainer(Container container, boolean multiSelect, boolean rangeSelect) {
        selectContainer(container, multiSelect, rangeSelect, null);
    }

    /**
     * 选择容器（支持按「可见顺序」做 Shift 范围选择，折叠子节点不参与）
     * @param visibleOrderForRange 当 rangeSelect 且非 null 时，用此顺序替代 getAllContainersInOrder
     */
    public void selectContainer(Container container, boolean multiSelect, boolean rangeSelect,
                                List<Container> visibleOrderForRange) {
        boolean changed = false;
        writeLock.lock();
        try {
            if (rangeSelect && lastSelectedContainer != null && container != null) {
                List<Container> order = (visibleOrderForRange != null && !visibleOrderForRange.isEmpty())
                    ? visibleOrderForRange
                    : getAllContainersInOrder();
                int lastIndex = order.indexOf(lastSelectedContainer);
                int currentIndex = order.indexOf(container);
                
                if (lastIndex >= 0 && currentIndex >= 0) {
                    int start = Math.min(lastIndex, currentIndex);
                    int end = Math.max(lastIndex, currentIndex);
                    if (!multiSelect) {
                        selectedContainers.clear();
                        selectedContainer = null;
                        changed = true;
                    }
                    for (int i = start; i <= end; i++) {
                        Container c = order.get(i);
                        if (selectedContainers.add(c)) {
                            changed = true;
                        }
                    }
                } else {
                    // 如果找不到索引，回退到普通选择
                    if (!multiSelect) {
                        if (!selectedContainers.isEmpty() || selectedContainer != null) {
                            selectedContainers.clear();
                            selectedContainer = null;
                            changed = true;
                        }
                    }
                    if (selectedContainers.add(container)) {
                        changed = true;
                    }
                }
                selectedContainer = container;
                changed = true;
            } else {
                // 普通选择或多选
                if (!multiSelect && !rangeSelect) {
                    if (!selectedContainers.isEmpty() || selectedContainer != null) {
                        selectedContainers.clear();
                        selectedContainer = null;
                        changed = true;
                    }
                }

                if (container != null) {
                    if (multiSelect && selectedContainers.contains(container)) {
                        // Ctrl+Click toggle：已选中则取消选中
                        selectedContainers.remove(container);
                        if (selectedContainer == container) {
                            selectedContainer = selectedContainers.isEmpty() ? null : selectedContainers.iterator().next();
                        }
                        changed = true;
                    } else {
                        if (selectedContainers.add(container)) {
                            changed = true;
                        }
                        if (selectedContainer != container) {
                            selectedContainer = container;
                            changed = true;
                        }
                    }
                }
            }
            
            // 更新最后选中的容器（用于 Shift 范围选择）
            if (container != null) {
                lastSelectedContainer = container;
            }
        } finally {
            writeLock.unlock();
        }
        if (changed) {
            fireSelectionChanged();
        }
    }
    
    /**
     * 获取所有容器按显示顺序排列的列表（用于范围选择）
     */
    private List<Container> getAllContainersInOrder() {
        List<Container> result = new ArrayList<>();
        for (Container root : rootContainers) {
            collectContainersInOrder(root, result);
        }
        return result;
    }
    
    private void collectContainersInOrder(Container container, List<Container> result) {
        result.add(container);
        for (Container child : container.getChildren()) {
            collectContainersInOrder(child, result);
        }
    }

    public void clearSelection() {
        boolean changed;
        writeLock.lock();
        try {
            changed = clearSelectionInternal();
        } finally {
            writeLock.unlock();
        }
        if (changed) {
            fireSelectionChanged();
        }
    }
    
    public Container getSelectedContainer() {
        readLock.lock();
        try {
            return selectedContainer;
        } finally {
            readLock.unlock();
        }
    }
    
    public Set<Container> getSelectedContainers() {
        readLock.lock();
        try {
            return new LinkedHashSet<>(selectedContainers);
        } finally {
            readLock.unlock();
        }
    }

    public Set<Container> getSelectedContainersView() {
        return Collections.unmodifiableSet(getSelectedContainers());
    }

    /**
     * Replaces the current selection from a UI gesture such as marquee selection.
     * Registered instances are accepted; stale references are ignored as a batch.
     */
    public void selectContainers(Collection<Container> containers, boolean additive) {
        List<Container> valid = new ArrayList<>();
        if (containers != null) {
            Set<Container> unique = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Container container : containers) {
                if (container != null && unique.add(container) && isRegistered(container)) {
                    valid.add(container);
                }
            }
        }
        writeLock.lock();
        boolean changed;
        try {
            LinkedHashSet<Container> next = new LinkedHashSet<>();
            if (additive) {
                next.addAll(selectedContainers);
            }
            next.addAll(valid);
            changed = !next.equals(selectedContainers);
            selectedContainers.clear();
            selectedContainers.addAll(next);
            if (selectedContainer == null || !selectedContainers.contains(selectedContainer)) {
                selectedContainer = valid.isEmpty()
                    ? (selectedContainers.isEmpty() ? null : lastElement(selectedContainers))
                    : valid.getLast();
            }
            if (lastSelectedContainer == null || !selectedContainers.contains(lastSelectedContainer)) {
                lastSelectedContainer = selectedContainer;
            }
        } finally {
            writeLock.unlock();
        }
        if (changed) {
            fireSelectionChanged();
        }
    }

    private static <T> T lastElement(Collection<T> collection) {
        T last = null;
        for (T value : collection) {
            last = value;
        }
        return last;
    }

    public Container getLastSelectedContainer() {
        readLock.lock();
        try {
            return lastSelectedContainer;
        } finally {
            readLock.unlock();
        }
    }

    /**
     * 命令撤销专用：恢复快照中的选择，同时保留执行后产生的无关选择。
     * 仅接受仍在本管理器注册的对象。
     */
    public void restoreSelection(Collection<Container> selection, Container primary, Container lastSelected) {
        List<Container> restored = new ArrayList<>();
        if (selection != null) {
            for (Container container : selection) {
                if (isRegistered(container) && !restored.contains(container)) {
                    restored.add(container);
                }
            }
        }
        boolean hasUnrelatedSelection;
        Container currentPrimary;
        Container currentLast;
        readLock.lock();
        try {
            currentPrimary = selectedContainer;
            currentLast = lastSelectedContainer;
            hasUnrelatedSelection = selectedContainers.stream()
                .anyMatch(container -> isRegistered(container) && !restored.contains(container));
        } finally {
            readLock.unlock();
        }
        for (Container container : getSelectedContainers()) {
            if (isRegistered(container) && !restored.contains(container)) {
                restored.add(container);
            }
        }
        Container restoredPrimary = restored.contains(primary) ? primary
            : (restored.isEmpty() ? null : restored.getFirst());
        if (hasUnrelatedSelection && isRegistered(currentPrimary)) {
            restoredPrimary = currentPrimary;
        }
        Container restoredLast = restored.contains(lastSelected) ? lastSelected : restoredPrimary;
        if (hasUnrelatedSelection && isRegistered(currentLast)) {
            restoredLast = currentLast;
        }

        boolean changed;
        writeLock.lock();
        try {
            changed = !selectedContainers.equals(restored)
                || selectedContainer != restoredPrimary || lastSelectedContainer != restoredLast;
            selectedContainers.clear();
            selectedContainers.addAll(restored);
            selectedContainer = restoredPrimary;
            lastSelectedContainer = restoredLast;
        } finally {
            writeLock.unlock();
        }
        if (changed) {
            fireSelectionChanged();
        }
    }
    
    public boolean isSelected(Container container) {
        readLock.lock();
        try {
            return selectedContainers.contains(container);
        } finally {
            readLock.unlock();
        }
    }
    
    // ========== 激活容器管理（v5.0） ==========
    
    /**
     * 获取当前激活的容器（用于实时接收模式）
     */
    public Container getActive() {
        readLock.lock();
        try {
            return activeContainer;
        } finally {
            readLock.unlock();
        }
    }
    
    /**
     * 设置激活容器
     * 
     * @param id 容器ID，null则取消激活
     */
    public void setActive(UUID id) {
        Container newActive = null;
        if (id != null) {
            newActive = getContainer(id);
            if (newActive == null) {
                LOGGER.warn("[ContainerManager] 无法激活容器：容器 {} 不存在", id);
                return;
            }
        }
        
        Container oldActive;
        writeLock.lock();
        try {
            oldActive = activeContainer;
            activeContainer = newActive;
        } finally {
            writeLock.unlock();
        }
        
        if (oldActive != newActive) {
            fireActiveContainerChanged(oldActive, newActive);
            LOGGER.info("[ContainerManager] 激活容器: {}", 
                newActive != null ? newActive.getName() : "无");
        }
    }
    
    /**
     * 设置激活容器
     * 
     * @param container 容器对象，null则取消激活
     */
    public void setActive(Container container) {
        setActive(container != null ? container.getId() : null);
    }

    /**
     * 检查容器是否是激活的
     */
    public boolean isActive(Container container) {
        readLock.lock();
        try {
            return activeContainer == container;
        } finally {
            readLock.unlock();
        }
    }

    public void renameContainer(Container container, String newName) {
        if (container == null || newName == null) {
            return;
        }
        if (!requireEditable(container, "重命名")) {
            return;
        }
        String trimmed = sanitizeContainerName(newName);
        if (trimmed.isEmpty()) {
            return;
        }

        String oldName;
        String appliedName = trimmed;
        writeLock.lock();
        try {
            oldName = container.getName();
            if (trimmed.equals(oldName)) {
                return;
            }
            Container conflict = containersByName.get(trimmed);
            if (conflict != null && conflict != container) {
                appliedName = generateUniqueName(trimmed);
            }
            if (oldName != null) {
                removeNameIndexIfOwned(container);
            }
            container.setName(appliedName);
            containersByName.put(appliedName, container);
        } finally {
            writeLock.unlock();
        }
        fireContainerRenamed(container, oldName, appliedName);
    }

    private String sanitizeContainerName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }

        // ImGui/ImString 可能带有 '\0' 终止符或控制字符，若不清理会导致渲染时被截断。
        int nullIndex = raw.indexOf('\0');
        String effective = (nullIndex >= 0) ? raw.substring(0, nullIndex) : raw;
        return effective.replaceAll("\\p{Cntrl}", "").trim();
    }

    private boolean deselectInternal(Container container) {
        boolean changed = false;
        if (container == null) {
            return false;
        }

        if (selectedContainers.remove(container)) {
            changed = true;
        }
        if (selectedContainer == container) {
            selectedContainer = selectedContainers.isEmpty() ? null : selectedContainers.iterator().next();
            changed = true;
        }
        if (lastSelectedContainer == container) {
            lastSelectedContainer = null;
            changed = true;
        }
        return changed;
    }

    private boolean clearSelectionInternal() {
        if (!selectedContainers.isEmpty() || selectedContainer != null || lastSelectedContainer != null) {
            selectedContainers.clear();
            selectedContainer = null;
            lastSelectedContainer = null;
            return true;
        }
        return false;
    }
    
    // ========== 容器与选区交互（v5.0） ==========
    
    /**
     * 从选区创建容器
     * 
     * @param sel 选区状态
     * @param world 世界对象（用于捕获方块快照）
     * @param hiddenDefault 是否默认隐藏
     * @return 新创建的容器
     */
    public Container createFromSelection(com.director.core.selection.SelectionState sel, 
                                        net.minecraft.world.World world, 
                                        boolean hiddenDefault) {
        if (sel == null || sel.isEmpty()) {
            LOGGER.warn("[ContainerManager] 无法从空选区创建容器");
            return null;
        }
        
        String name = generateUniqueName("选区容器");
        Container container = createContainer(name, ContainerType.GENERAL);

        // DIR-048-01..04: capture before commit; bind dimension only on success.
        ContainerIntake.Result intake = ContainerIntake.commit(
                this, container, sel.getSelectedBlocks(), world, true);
        if (!intake.applied()) {
            // Roll back empty shell — do not leave a dimension-bound empty container.
            removeContainer(container);
            if (intake.status() == ContainerIntake.Status.REJECTED_DIMENSION) {
                LOGGER.warn("[ContainerManager] 无法从选区创建容器：维度不匹配");
            } else if (!intake.missingChunk().isEmpty()) {
                LOGGER.warn("[ContainerManager] 无法从选区创建容器：区块未加载，缺少快照 {} 个",
                        intake.missingChunk().size());
            } else {
                LOGGER.warn("[ContainerManager] 无法从选区创建容器：无可用方块（占用/上限/捕获失败）");
            }
            return null;
        }

        if (hiddenDefault) {
            container.setState(ContainerState.HIDDEN);
        } else {
            container.setState(ContainerState.VISIBLE);
        }

        // Leave uncaptured blocks in the selection (DIR-048-03).
        try {
            var selectionManager = DirectorServices.get().selection();
            if (selectionManager != null) {
                for (net.minecraft.util.math.BlockPos pos : intake.committed()) {
                    selectionManager.removeFromSelection(pos);
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[ContainerManager] 从选区移除已收纳方块失败: {}", e.getMessage());
        }

        LOGGER.info("[ContainerManager] 从选区创建容器: {} (提交 {} 个方块, 未加载跳过 {})",
                name, intake.committed().size(), intake.missingChunk().size());
        return container;
    }
    
    /**
     * 添加方块到容器
     * 
     * @param id 容器ID
     * @param positions 方块位置集合
     * @param world 世界对象（用于捕获方块快照）
     */
    public void addBlocks(UUID id, Collection<net.minecraft.util.math.BlockPos> positions, 
                         net.minecraft.world.World world) {
        addBlocksResult(id, positions, world);
    }

    /**
     * DIR-048 intake entry used by production callers; returns the commit breakdown.
     */
    public ContainerIntake.Result addBlocksResult(UUID id,
                                                  Collection<net.minecraft.util.math.BlockPos> positions,
                                                  net.minecraft.world.World world) {
        Container container = getContainer(id);
        if (container == null) {
            LOGGER.warn("[ContainerManager] 无法添加方块：容器 {} 不存在", id);
            return ContainerIntake.commit(this, null, positions, world, true);
        }
        if (!requireEditable(container, "添加方块")) {
            return ContainerIntake.commit(this, container, java.util.List.of(), world, true);
        }

        ContainerIntake.Result intake = ContainerIntake.commit(this, container, positions, world, true);
        if (intake.status() == ContainerIntake.Status.REJECTED_DIMENSION) {
            LOGGER.warn("[ContainerManager] 容器 {} 添加方块失败：维度与容器绑定不一致",
                    container.getName());
            return intake;
        }
        if (!intake.skippedOwnedByOthers().isEmpty()) {
            LOGGER.warn("[ContainerManager] 容器 {} 跳过 {} 个已被其他容器占用的方块",
                    container.getName(), intake.skippedOwnedByOthers().size());
        }
        if (!intake.skippedLimit().isEmpty()) {
            LOGGER.warn("[ContainerManager] 容器 {} 因数量上限跳过 {} 个方块",
                    container.getName(), intake.skippedLimit().size());
        }
        if (!intake.missingChunk().isEmpty()) {
            LOGGER.warn("[ContainerManager] 容器 {} 跳过 {} 个未加载区块中的方块（保留在选区）",
                    container.getName(), intake.missingChunk().size());
        }
        if (!intake.applied()) {
            if (intake.committed().isEmpty() && intake.alreadyOwned().isEmpty()
                    && intake.skippedOwnedByOthers().isEmpty() && intake.skippedLimit().isEmpty()
                    && intake.missingChunk().isEmpty()) {
                LOGGER.warn("[ContainerManager] 容器 {} 添加方块失败：无可用方块", container.getName());
            }
            return intake;
        }

        if (container.isHidden()) {
            // DIR-049-04: data commit succeeded; visibility sync is separate and retried.
            var visibilityService = DirectorServices.get().visibilityOrNull();
            if (visibilityService != null) {
                visibilityService.requestHideAfterIntake(container);
            }
        }

        try {
            var selectionManager = DirectorServices.get().selection();
            if (selectionManager != null) {
                var selectionSet = selectionManager.getSelectionSet();
                if (selectionSet != null && !selectionSet.isEmpty()) {
                    int removedCount = 0;
                    for (net.minecraft.util.math.BlockPos pos : intake.committed()) {
                        if (selectionSet.contains(pos)) {
                            selectionManager.removeFromSelection(pos);
                            removedCount++;
                        }
                    }
                    if (removedCount > 0) {
                        LOGGER.debug("[ContainerManager] 从选区中移除了 {} 个已收纳的方块", removedCount);
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[ContainerManager] 从选区移除已收纳方块失败 (容器 {}): {}",
                    container.getName(), e.getMessage());
        }

        LOGGER.debug("[ContainerManager] 容器 {} 添加 {} 个方块",
                container.getName(), intake.committed().size());
        return intake;
    }

    public java.util.Set<net.minecraft.util.math.BlockPos> filterUnownedBlocks(
            Collection<net.minecraft.util.math.BlockPos> positions,
            RegistryKey<net.minecraft.world.World> worldKey,
            UUID excludingContainerId) {
        java.util.Set<net.minecraft.util.math.BlockPos> accepted = new java.util.LinkedHashSet<>();
        if (positions == null || positions.isEmpty()) {
            return accepted;
        }

        for (net.minecraft.util.math.BlockPos pos : positions) {
            if (pos != null) {
                accepted.add(pos);
            }
        }
        if (accepted.isEmpty()) {
            return accepted;
        }

        readLock.lock();
        try {
            ownership.removeOwned(accepted, worldKey, excludingContainerId);
        } finally {
            readLock.unlock();
        }
        return accepted;
    }

    public java.util.Set<net.minecraft.util.math.BlockPos> limitBlocksForContainer(
            Container container,
            Collection<net.minecraft.util.math.BlockPos> positions) {
        java.util.Set<net.minecraft.util.math.BlockPos> limited = new java.util.LinkedHashSet<>();
        if (container == null || positions == null || positions.isEmpty()) {
            return limited;
        }

        int maxBlocks = getMaxBlocksPerContainer();
        int current = container.getBlockCount();
        int capacity = maxBlocks <= 0 ? Integer.MAX_VALUE : Math.max(0, maxBlocks - current);
        if (capacity <= 0) {
            return limited;
        }

        for (net.minecraft.util.math.BlockPos pos : positions) {
            if (pos == null || container.containsBlock(pos)) {
                continue;
            }
            limited.add(pos);
            if (limited.size() >= capacity) {
                break;
            }
        }

        int finalCount = current + limited.size();
        if (positions.size() > limited.size() && maxBlocks > 0) {
            LOGGER.warn("[ContainerManager] 容器 {} 添加方块被上限裁剪: 请求 {}，实际 {}，上限 {}",
                    container.getName(), positions.size(), limited.size(), maxBlocks);
            ContainerStatusFeedback.onBlocksTruncated(
                    container.getName(), positions.size(), limited.size(), maxBlocks);
        }
        warnIfLargeContainer("容器 " + container.getName(), finalCount);
        return limited;
    }

    private int getWarnBlocksPerContainer() {
        try {
            return Math.max(0, com.director.config.DirectorConfig.getConfig().performance.warnBlocksPerContainer);
        } catch (Exception ignored) {
            return 50000;
        }
    }

    private int getMaxBlocksPerContainer() {
        try {
            return Math.max(0, com.director.config.DirectorConfig.getConfig().performance.maxBlocksPerContainer);
        } catch (Exception ignored) {
            return 200000;
        }
    }

    private void warnIfLargeContainer(String context, int blockCount) {
        int warnBlocks = getWarnBlocksPerContainer();
        if (warnBlocks > 0 && blockCount >= warnBlocks) {
            LOGGER.warn("[ContainerManager] {} 方块数较大: {}，隐藏/恢复/保存可能需要更长时间",
                    context, blockCount);
            ContainerStatusFeedback.onLargeContainer(context, blockCount);
        }
    }

    private void syncVisibilityForAddedContainer(Container container) {
        if (container == null || container.getBlockCount() <= 0) {
            return;
        }
        try {
            var visibilityService = DirectorServices.get().visibilityOrNull();
            if (visibilityService == null) {
                return;
            }
            if (container.isHidden()) {
                visibilityService.hideContainer(container);
            } else if (visibilityService.hasSnapshot(container)) {
                visibilityService.showContainer(container);
            }
        } catch (Exception e) {
            LOGGER.warn("[ContainerManager] 同步新增容器 {} 可见性失败: {}",
                    container.getName(), e.getMessage());
        }
    }

    /**
     * 当前选中容器数量是否满足合并条件
     */
    public boolean canMergeSelection() {
        return selectedContainers.size() >= 2
            && selectedContainers.stream().noneMatch(Container::isGroup);
    }

    /**
     * 过滤掉那些其祖先也包含在集合中的容器，只保留顶层容器。
     */
    public List<Container> getTopLevelSelection(Collection<Container> containers) {
        if (containers == null || containers.isEmpty()) {
            return Collections.emptyList();
        }

        List<Container> ordered;
        if (containers instanceof List<?> list) {
            ordered = new ArrayList<>(list.size());
            for (Object element : list) {
                if (element instanceof Container container) {
                    ordered.add(container);
                }
            }
        } else {
            ordered = new ArrayList<>(containers);
        }

        if (ordered.size() <= 1) {
            return new ArrayList<>(ordered);
        }

        Set<Container> candidateSet = new HashSet<>(ordered);
        ordered.removeIf(container -> container == null || hasAncestorInSet(container, candidateSet));
        return ordered;
    }

    private boolean hasAncestorInSet(Container container, Set<Container> candidates) {
        Container current = container.getParent();
        while (current != null) {
            if (candidates.contains(current)) {
                return true;
            }
            current = current.getParent();
        }
        return false;
    }
    
    // ========== 工具方法 ==========
    
    public void clear() {
        List<Container> removedContainers;
        boolean selectionChanged;
        Container oldActive;
        writeLock.lock();
        try {
            removedContainers = new ArrayList<>(containers.values());
            ownership.clearAndUnbind(removedContainers);
            containers.clear();
            containersByName.clear();
            rootContainers.clear();
            selectionChanged = !selectedContainers.isEmpty()
                || selectedContainer != null || lastSelectedContainer != null;
            selectedContainers.clear();
            selectedContainer = null;
            lastSelectedContainer = null;
            oldActive = activeContainer;
            activeContainer = null;
        } finally {
            writeLock.unlock();
        }

        // 普通清空也必须归还隐藏方块；存档加载只替换管理器状态。
        if (!ContainerPersistence.isLoading()) {
            try {
                var visibilityService = DirectorServices.get().visibilityOrNull();
                if (visibilityService != null) {
                    for (Container c : removedContainers) {
                        if (c.isHidden() || visibilityService.hasSnapshot(c)) {
                            visibilityService.showContainer(c);
                        }
                    }
                }
            } catch (Exception ex) {
                LOGGER.warn("[ContainerManager] 清空容器时恢复方块失败: {}", ex.getMessage());
            }
        }

        // 持久化加载负责按世界替换/保留恢复映射；普通清空才丢弃旧映射。
        if (!ContainerPersistence.isLoading()) {
            ContainerTimelineService.requireInitialized().clearContainerRecoveryMapping();
        }

        // 在锁外删除所有容器在时间线上的片段。
        // 加载存档时 clear() 仅用于切换世界，不应改写时间线存档。
        if (!ContainerPersistence.isLoading()) {
            try {
                var timelineService = DirectorServices.get().containerTimeline();
                int totalRemoved = 0;
                for (Container c : removedContainers) {
                    int removedCount = timelineService.removeClipsForContainer(c.getId());
                    totalRemoved += removedCount;
                }
                if (totalRemoved > 0) {
                    LOGGER.info("[ContainerManager] 清空容器时，时间线上的 {} 个片段已自动删除", totalRemoved);
                }
            } catch (Exception ex) {
                LOGGER.warn("[ContainerManager] 清空容器时删除片段失败: {}", ex.getMessage());
            }
        }
        
        LOGGER.info("[ContainerManager] 清空所有容器: {}", removedContainers.size());
        for (int i = removedContainers.size() - 1; i >= 0; i--) {
            fireContainerRemoved(removedContainers.get(i));
        }
        if (oldActive != null) {
            fireActiveContainerChanged(oldActive, null);
        }
        if (selectionChanged) {
            fireSelectionChanged();
        }
    }
    
    // ========== 事件系统 ==========
    
    public void addListener(ContainerListener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    /**
     * 移除容器事件监听器
     * <p>
     * 在组件销毁时调用此方法，避免内存泄漏
     *
     * @param listener 要移除的监听器
     */
    public void removeListener(ContainerListener listener) {
        listeners.remove(listener);
    }

    // Notifications run after commit. A failing observer must not invalidate undo history.
    private void notifyListeners(java.util.function.Consumer<ContainerListener> event) {
        for (var listener : listeners) {
            try {
                event.accept(listener);
            } catch (RuntimeException failure) {
                LOGGER.error("[ContainerManager] 容器监听器异常: {}", listener.getClass().getName(), failure);
            }
        }
    }

    private void fireContainerAdded(Container container) {
        recordPersistentMutation();
        notifyListeners(listener -> listener.onContainerAdded(container));
    }
    
    private void fireContainerRemoved(Container container) {
        recordPersistentMutation();
        notifyListeners(listener -> listener.onContainerRemoved(container));
    }
    
    private void fireContainerMoved(Container container, Container newParent) {
        recordPersistentMutation();
        notifyListeners(listener -> listener.onContainerMoved(container, newParent));
    }

    private void fireContainerRenamed(Container container, String oldName, String newName) {
        recordPersistentMutation();
        notifyListeners(listener -> listener.onContainerRenamed(container, oldName, newName));
    }
    
    private void fireSelectionChanged() {
        notifyListeners(listener -> listener.onSelectionChanged(getSelectedContainers()));
    }
    
    private void fireActiveContainerChanged(Container oldActive, Container newActive) {
        notifyListeners(listener -> listener.onActiveContainerChanged(oldActive, newActive));
    }
    
    // ========== 监听器接口 ==========
    
    public interface ContainerListener {
        default void onContainerAdded(Container container) {}
        default void onContainerRemoved(Container container) {}
        default void onContainerMoved(Container container, Container newParent) {}
        default void onSelectionChanged(Set<Container> selected) {}
        default void onContainerRenamed(Container container, String oldName, String newName) {}
        default void onActiveContainerChanged(Container oldActive, Container newActive) {}
    }
}
