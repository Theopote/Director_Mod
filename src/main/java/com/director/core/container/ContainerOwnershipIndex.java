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
 * 查询世界为空时匹配任何主人。同一槽位先登记的容器保留所有权。
 */
final class ContainerOwnershipIndex {
    private final ContainerManager manager;
    private final ReentrantLock lock = new ReentrantLock();
    /** 世界键为空的主人。匹配每一个查询世界。 */
    private final Map<Long, Container> nullWorldOwners = new HashMap<>();
    /** 打包坐标 → 世界 → 主人。 */
    private final Map<Long, Map<RegistryKey<World>, Container>> worldOwners = new HashMap<>();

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
            nullWorldOwners.clear();
            worldOwners.clear();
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
        RegistryKey<World> level = container.getLevelKey();
        if (level == null) {
            nullWorldOwners.putIfAbsent(packed, container);
            return;
        }
        worldOwners.computeIfAbsent(packed, key -> new HashMap<>()).putIfAbsent(level, container);
    }

    private void removeIfOwnerLocked(long packed, Container container) {
        if (nullWorldOwners.get(packed) == container) {
            nullWorldOwners.remove(packed);
        }
        Map<RegistryKey<World>, Container> byWorld = worldOwners.get(packed);
        if (byWorld == null) return;
        byWorld.entrySet().removeIf(entry -> entry.getValue() == container);
        if (byWorld.isEmpty()) worldOwners.remove(packed);
    }

    private boolean isOwnedLocked(long packed, RegistryKey<World> query, UUID excludingContainerId) {
        if (rejects(nullWorldOwners.get(packed), excludingContainerId)) return true;
        Map<RegistryKey<World>, Container> byWorld = worldOwners.get(packed);
        if (byWorld == null || byWorld.isEmpty()) return false;
        if (query == null) {
            for (Container owner : byWorld.values()) {
                if (rejects(owner, excludingContainerId)) return true;
            }
            return false;
        }
        return rejects(byWorld.get(query), excludingContainerId);
    }

    private static boolean rejects(Container owner, UUID excludingContainerId) {
        return owner != null && (excludingContainerId == null || !excludingContainerId.equals(owner.getId()));
    }
}
