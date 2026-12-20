package com.director.core.container;

import net.minecraft.registry.RegistryKey;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Shared intake commit path for production entry points.
 *
 * <p>Order: dimension check → ownership filter → classify geometry/store → heal orphans /
 * repair missing snapshots → capacity → capture → commit geometry/index only for successfully
 * captured novel blocks. Never binds dimension on failed intake. Exception paths roll back
 * only this call's uncommitted captures.
 */
public final class ContainerIntake {
    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerIntake.class);

    public enum Status {
        APPLIED,
        NO_CHANGE,
        REJECTED_DIMENSION,
        REJECTED_EMPTY,
        REJECTED_LOCKED
    }

    public static final class Result {
        private final Status status;
        private final Set<BlockPos> committed;
        private final Set<BlockPos> alreadyOwned;
        private final Set<BlockPos> missingChunk;
        private final Set<BlockPos> failed;
        private final Set<BlockPos> skippedOwnedByOthers;
        private final Set<BlockPos> skippedLimit;

        Result(Status status, Set<BlockPos> committed, Set<BlockPos> alreadyOwned,
               Set<BlockPos> missingChunk, Set<BlockPos> failed,
               Set<BlockPos> skippedOwnedByOthers, Set<BlockPos> skippedLimit) {
            this.status = status;
            this.committed = committed;
            this.alreadyOwned = alreadyOwned;
            this.missingChunk = missingChunk;
            this.failed = failed;
            this.skippedOwnedByOthers = skippedOwnedByOthers;
            this.skippedLimit = skippedLimit;
        }

        public Status status() { return status; }
        public Set<BlockPos> committed() { return committed; }
        public Set<BlockPos> alreadyOwned() { return alreadyOwned; }
        public Set<BlockPos> missingChunk() { return missingChunk; }
        public Set<BlockPos> failed() { return failed; }
        public Set<BlockPos> skippedOwnedByOthers() { return skippedOwnedByOthers; }
        public Set<BlockPos> skippedLimit() { return skippedLimit; }
        public boolean applied() { return status == Status.APPLIED && !committed.isEmpty(); }
    }

    private ContainerIntake() {}

    /** DIR-048-01: true when both keys are set and disagree. */
    public static boolean isCrossDimension(RegistryKey<World> boundKey, RegistryKey<World> sourceKey) {
        return boundKey != null && sourceKey != null && !boundKey.equals(sourceKey);
    }

    /**
     * Commit novel blocks into {@code container} after capturing base snapshots from {@code world}.
     *
     * @param bindDimensionWhenUnset when true and intake succeeds, bind {@code world}'s dimension
     *                               if the container has no level key yet
     */
    public static Result commit(ContainerManager manager, Container container,
                                Collection<BlockPos> positions, World world,
                                boolean bindDimensionWhenUnset) {
        if (container == null || manager == null) {
            return empty(Status.REJECTED_EMPTY);
        }
        if (container.isLocked() || container.isGroup()) {
            return empty(Status.REJECTED_LOCKED);
        }
        if (positions == null || positions.isEmpty()) {
            return empty(Status.NO_CHANGE);
        }

        RegistryKey<World> sourceKey = world != null ? world.getRegistryKey() : null;
        RegistryKey<World> boundKey = container.getLevelKey();

        if (isCrossDimension(boundKey, sourceKey)) {
            LOGGER.warn("[ContainerIntake] 拒绝跨维度收纳：容器 {} 绑定 {}，来源 {}",
                    container.getName(), boundKey.getValue(), sourceKey.getValue());
            return empty(Status.REJECTED_DIMENSION);
        }

        RegistryKey<World> ownershipKey = boundKey != null ? boundKey : sourceKey;
        Set<BlockPos> requested = new LinkedHashSet<>();
        for (BlockPos pos : positions) {
            if (pos != null) requested.add(pos.toImmutable());
        }
        if (requested.isEmpty()) {
            return empty(Status.NO_CHANGE);
        }

        Set<BlockPos> ownershipAccepted = manager.filterUnownedBlocks(
                requested, ownershipKey, container.getId());
        Set<BlockPos> skippedOwnedByOthers = new LinkedHashSet<>(requested);
        skippedOwnedByOthers.removeAll(ownershipAccepted);

        // DIR-050-01: four geometry × store states — never OR them into alreadyOwned.
        Set<BlockPos> alreadyOwned = new LinkedHashSet<>();
        Set<BlockPos> orphanStore = new LinkedHashSet<>();
        Set<BlockPos> missingSnapshot = new LinkedHashSet<>();
        Set<BlockPos> novel = new LinkedHashSet<>();
        BlockStore store = container.getBlockStore();
        for (BlockPos pos : ownershipAccepted) {
            boolean inGeometry = container.containsBlock(pos);
            boolean inStore = store.contains(pos);
            if (inGeometry && inStore) {
                alreadyOwned.add(pos);
            } else if (!inGeometry && !inStore) {
                novel.add(pos);
            } else if (!inGeometry) {
                orphanStore.add(pos);
            } else {
                missingSnapshot.add(pos);
            }
        }

        Set<BlockPos> committed = new LinkedHashSet<>();
        Set<BlockPos> failed = new LinkedHashSet<>();
        Set<BlockPos> missingChunk = new LinkedHashSet<>();
        Set<BlockPos> skippedLimit = new LinkedHashSet<>();

        // Store-only orphans: heal geometry from the existing snapshot; never delete history.
        healOrphanSnapshots(container, orphanStore, committed, failed);

        // Geometry-only: try to restore missing snapshots; keep geometry on failure.
        repairMissingSnapshots(container, missingSnapshot, world, alreadyOwned, failed, missingChunk);

        Set<BlockPos> limited = manager.limitBlocksForContainer(container, novel);
        skippedLimit.addAll(novel);
        skippedLimit.removeAll(limited);

        if (!limited.isEmpty()) {
            if (world == null) {
                LOGGER.warn("[ContainerIntake] 容器 {} 缺少世界，无法捕获快照，未提交 {} 个方块",
                        container.getName(), limited.size());
                missingChunk.addAll(limited);
            } else {
                commitNovelCaptures(container, limited, world, committed, failed, missingChunk);
            }
        }

        if (committed.isEmpty()) {
            return new Result(Status.NO_CHANGE,
                    Set.of(),
                    Collections.unmodifiableSet(alreadyOwned),
                    Collections.unmodifiableSet(missingChunk),
                    Collections.unmodifiableSet(failed),
                    Collections.unmodifiableSet(skippedOwnedByOthers),
                    Collections.unmodifiableSet(skippedLimit));
        }

        // Bind dimension only after ≥1 successful geometry+snapshot commit.
        if (bindDimensionWhenUnset && container.getLevelKey() == null && sourceKey != null) {
            container.setLevelKey(sourceKey);
        }

        return new Result(Status.APPLIED,
                Collections.unmodifiableSet(committed),
                Collections.unmodifiableSet(alreadyOwned),
                Collections.unmodifiableSet(missingChunk),
                Collections.unmodifiableSet(failed),
                Collections.unmodifiableSet(skippedOwnedByOthers),
                Collections.unmodifiableSet(skippedLimit));
    }

    /**
     * DIR-050-01: store-only orphan → add geometry when a snapshot entry exists.
     * Unhealable orphans stay in the store (history preserved) and are reported as failed —
     * they must not appear in {@link #selectionRemovals}.
     */
    private static void healOrphanSnapshots(Container container,
                                           Set<BlockPos> orphanStore,
                                           Set<BlockPos> committed,
                                           Set<BlockPos> failed) {
        if (orphanStore.isEmpty()) {
            return;
        }
        BlockStore store = container.getBlockStore();
        Set<BlockPos> healable = new LinkedHashSet<>();
        for (BlockPos pos : orphanStore) {
            BlockStore.Entry entry = store.get(pos);
            if (hasUsableSnapshot(entry)) {
                healable.add(pos);
            } else {
                LOGGER.warn("[ContainerIntake] 容器 {} 坐标 {} 存在不可用孤立快照，保留原数据",
                        container.getName(), pos);
                failed.add(pos);
            }
        }
        if (healable.isEmpty()) {
            return;
        }
        Set<BlockPos> accepted = commitGeometrySafely(container, healable, Set.of());
        for (BlockPos pos : healable) {
            if (accepted.contains(pos) && container.containsBlock(pos) && store.contains(pos)) {
                committed.add(pos);
            } else {
                LOGGER.warn("[ContainerIntake] 容器 {} 无法修复孤立快照几何 {}，保留快照",
                        container.getName(), pos);
                failed.add(pos);
            }
        }
    }

    /**
     * DIR-050-01: geometry without snapshot → capture when world allows; else keep geometry and fail.
     * Successfully repaired positions become alreadyOwned (dual presence). Incomplete stays out of
     * selection removals until repaired.
     */
    private static void repairMissingSnapshots(Container container,
                                               Set<BlockPos> missingSnapshot,
                                               World world,
                                               Set<BlockPos> alreadyOwned,
                                               Set<BlockPos> failed,
                                               Set<BlockPos> missingChunk) {
        if (missingSnapshot.isEmpty()) {
            return;
        }
        if (world == null) {
            LOGGER.warn("[ContainerIntake] 容器 {} 有 {} 个缺失快照且无世界，保留几何并报告失败",
                    container.getName(), missingSnapshot.size());
            failed.addAll(missingSnapshot);
            return;
        }
        BlockStore.CaptureBatchResult capture =
                container.getBlockStore().captureNewFromWorld(missingSnapshot, world);
        for (BlockPos pos : capture.captured()) {
            if (container.containsBlock(pos) && container.getBlockStore().contains(pos)) {
                alreadyOwned.add(pos);
            } else {
                failed.add(pos);
            }
        }
        // alreadyPresent with geometry should be rare; treat as owned if dual.
        for (BlockPos pos : capture.alreadyPresent()) {
            if (container.containsBlock(pos) && container.getBlockStore().contains(pos)) {
                alreadyOwned.add(pos);
            } else {
                failed.add(pos);
            }
        }
        missingChunk.addAll(capture.missingChunk());
        failed.addAll(capture.failed());
        for (BlockPos pos : missingSnapshot) {
            if (!alreadyOwned.contains(pos)
                    && !failed.contains(pos)
                    && !missingChunk.contains(pos)) {
                failed.add(pos);
            }
        }
    }

    /**
     * Novel path: capture then commit, with exception-safe rollback of this batch only.
     */
    private static void commitNovelCaptures(Container container,
                                            Set<BlockPos> limited,
                                            World world,
                                            Set<BlockPos> committed,
                                            Set<BlockPos> failed,
                                            Set<BlockPos> missingChunk) {
        BlockStore.CaptureBatchResult capture =
                container.getBlockStore().captureNewFromWorld(limited, world);
        Set<BlockPos> newlyCaptured = new LinkedHashSet<>(capture.captured());
        missingChunk.addAll(capture.missingChunk());
        failed.addAll(capture.failed());

        // Store-present without geometry should have been classified as orphans earlier;
        // if capture reports alreadyPresent, do not treat as selection-removable owned.
        for (BlockPos pos : capture.alreadyPresent()) {
            if (container.containsBlock(pos) && container.getBlockStore().contains(pos)) {
                // True dual ownership discovered mid-path.
                // Leave for caller alreadyOwned via reclassify — fold into committed only if geo added.
            } else if (!container.containsBlock(pos) && container.getBlockStore().contains(pos)) {
                LOGGER.warn("[ContainerIntake] 容器 {} 捕获阶段发现孤立快照 {}，交由修复语义保留",
                        container.getName(), pos);
                failed.add(pos);
            }
        }

        if (newlyCaptured.isEmpty()) {
            return;
        }

        Set<BlockPos> accepted = commitGeometrySafely(container, newlyCaptured, newlyCaptured);
        committed.addAll(accepted);
        for (BlockPos pos : newlyCaptured) {
            if (!accepted.contains(pos)) {
                failed.add(pos);
            }
        }
    }

    /**
     * DIR-050-02: addBlocks may throw or partially accept. Always reconcile geometry vs this
     * call's captures and roll back only uncommitted new snapshots. Never deletes pre-existing
     * store entries. Rethrows after cleanup so callers never see a false APPLIED.
     *
     * @param rollbackCaptures positions captured in this call that may be rolled back
     * @return positions actually present in geometry after the attempt
     */
    static Set<BlockPos> commitGeometrySafely(Container container,
                                              Set<BlockPos> candidates,
                                              Set<BlockPos> rollbackCaptures) {
        if (container == null || candidates == null || candidates.isEmpty()) {
            return Set.of();
        }
        Set<BlockPos> accepted = new LinkedHashSet<>();
        try {
            container.addBlocks(candidates);
            for (BlockPos pos : candidates) {
                if (pos != null && container.containsBlock(pos)) {
                    accepted.add(pos);
                }
            }
        } catch (RuntimeException ex) {
            for (BlockPos pos : candidates) {
                if (pos != null && container.containsBlock(pos)) {
                    accepted.add(pos);
                }
            }
            rollbackUncommittedCaptures(container.getBlockStore(), rollbackCaptures, accepted);
            LOGGER.error("[ContainerIntake] 容器 {} 几何提交异常，已回滚未提交快照 (accepted={}): {}",
                    container.getName(), accepted.size(), ex.toString());
            throw ex;
        }
        rollbackUncommittedCaptures(container.getBlockStore(), rollbackCaptures, accepted);
        return accepted;
    }

    static boolean hasUsableSnapshot(BlockStore.Entry entry) {
        return entry != null;
    }

    /**
     * DIR-049-03 / DIR-050-02: remove only this call's newly captured orphans;
     * never touch pre-existing entries.
     */
    static void rollbackUncommittedCaptures(BlockStore store,
                                            Set<BlockPos> newlyCaptured,
                                            Set<BlockPos> committed) {
        if (store == null || newlyCaptured == null || newlyCaptured.isEmpty()) {
            return;
        }
        for (BlockPos pos : newlyCaptured) {
            if (pos != null && (committed == null || !committed.contains(pos))) {
                store.remove(pos);
            }
        }
    }

    /**
     * DIR-049-01 / DIR-050-01: positions that may leave the selection after intake.
     * Only true dual-ownership ({@code alreadyOwned}) and successfully committed geometry.
     * Orphans, missing snapshots, and rejects are never removed.
     */
    public static Set<BlockPos> selectionRemovals(Result intake) {
        if (intake == null) {
            return Set.of();
        }
        if (intake.status() == Status.REJECTED_DIMENSION
                || intake.status() == Status.REJECTED_LOCKED
                || intake.status() == Status.REJECTED_EMPTY) {
            return Set.of();
        }
        Set<BlockPos> removable = new LinkedHashSet<>();
        removable.addAll(intake.committed());
        removable.addAll(intake.alreadyOwned());
        return Collections.unmodifiableSet(removable);
    }

    private static Result empty(Status status) {
        return new Result(status, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
    }
}
