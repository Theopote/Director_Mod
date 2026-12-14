package com.director.core.container;

import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 选区归属：按打包坐标和世界键查找容器。
 * 同一坐标可以在不同世界各有一个主人。世界键为空的主人匹配任何查询世界；
 * 查询世界为空时匹配任何主人。重叠槽位保留全部主人。
 */
final class ContainerOwnershipIndex {
    private final ContainerManager manager;
    private final ReentrantLock lock = new ReentrantLock();
    /** Retain every owner so removal of one cannot hide a surviving overlapping container. */
    private final Map<Long, Set<Container>> owners = new HashMap<>();

    ContainerOwnershipIndex(ContainerManager manager) {
        this.manager = manager;
    }

    void bindAndIndex(Container container) {
        if (container == null) return;
        lock.lock();
        try {
            container.bindRegisteredManager(manager);
            indexAllLocked(container);
        } finally {
            lock.unlock();
        }
    }

    void unindexAndUnbind(Container container) {
        if (container == null) return;
        lock.lock();
        try {
            unindexLocked(container);
            container.unbindRegisteredManager(manager);
        } finally {
            lock.unlock();
        }
    }

    void clearAndUnbind(Collection<Container> containers) {
        lock.lock();
        try {
            if (containers != null) {
                for (Container container : containers) {
                    if (container != null) container.unbindRegisteredManager(manager);
                }
            }
            owners.clear();
        } finally {
            lock.unlock();
        }
    }

    void indexAdded(Container container, Collection<BlockPos> positions) {
        if (container == null || positions == null || positions.isEmpty()) return;
        lock.lock();
        try {
            if (!container.isBoundTo(manager) || container.isGroup()) return;
            for (BlockPos pos : positions) {
                if (pos != null) indexIfAbsentLocked(pos.asLong(), container);
            }
        } finally {
            lock.unlock();
        }
    }

    void unindexPosition(Container container, BlockPos pos) {
        if (container == null || pos == null) return;
        lock.lock();
        try {
            if (!container.isBoundTo(manager)) return;
            removeIfOwnerLocked(pos.asLong(), container);
        } finally {
            lock.unlock();
        }
    }

    void unindexAll(Container container) {
        if (container == null) return;
        lock.lock();
        try {
            if (!container.isBoundTo(manager)) return;
            unindexLocked(container);
        } finally {
            lock.unlock();
        }
    }

    void reindex(Container container) {
        if (container == null) return;
        lock.lock();
        try {
            if (!container.isBoundTo(manager)) return;
            unindexLocked(container);
            indexAllLocked(container);
        } finally {
            lock.unlock();
        }
    }

    /** Count packed coordinates with conflicting owners, once per coordinate across all worlds. */
    int countConflicts() {
        lock.lock();
        try {
            int conflicts = 0;
            var levels = new java.util.HashSet<RegistryKey<World>>();
            for (var at : owners.values()) {
                if (at.size() < 2) continue;
                levels.clear();
                for (var owner : at) {
                    var level = owner.getLevelKey();
                    if (level == null || !levels.add(level)) {
                        conflicts++;
                        break;
                    }
                }
            }
            return conflicts;
        } finally {
            lock.unlock();
        }
    }

    void removeOwned(Set<BlockPos> accepted, RegistryKey<World> worldKey, UUID excludingContainerId) {
        if (accepted == null || accepted.isEmpty()) return;
        lock.lock();
        try {
            accepted.removeIf(pos -> pos != null && isOwnedLocked(pos.asLong(), worldKey, excludingContainerId));
        } finally {
            lock.unlock();
        }
    }

    private void indexAllLocked(Container container) {
        if (container == null || container.isGroup()) return;
        for (BlockPos pos : container.getBlocksView()) {
            if (pos != null) indexIfAbsentLocked(pos.asLong(), container);
        }
    }

    private void unindexLocked(Container container) {
        for (BlockPos pos : container.getBlocksView()) {
            if (pos != null) removeIfOwnerLocked(pos.asLong(), container);
        }
    }

    private void indexIfAbsentLocked(long packed, Container container) {
        owners.computeIfAbsent(packed, key -> java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>())).add(container);
    }

    private void removeIfOwnerLocked(long packed, Container container) {
        var at = owners.get(packed);
        if (at == null) return;
        at.remove(container);
        if (at.isEmpty()) owners.remove(packed);
    }

    private boolean isOwnedLocked(long packed, RegistryKey<World> query, UUID excludingContainerId) {
        var at = owners.get(packed);
        if (at == null) return false;
        for (var owner : at) {
            if (excludingContainerId != null && excludingContainerId.equals(owner.getId())) continue;
            var level = owner.getLevelKey();
            if (query == null || level == null || query.equals(level)) return true;
        }
        return false;
    }
}
