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
 * DIR-048-01..04: Shared intake commit path for production entry points.
 *
 * <p>Order: dimension check → ownership filter → capacity → capture → commit geometry/index
 * only for successfully captured novel blocks. Never binds dimension on failed intake.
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

        // DIR-048-01: reject cross-dimension intake for already-bound containers.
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

        Set<BlockPos> alreadyOwned = new LinkedHashSet<>();
        Set<BlockPos> novel = new LinkedHashSet<>();
        for (BlockPos pos : ownershipAccepted) {
            if (container.containsBlock(pos) || container.getBlockStore().contains(pos)) {
                alreadyOwned.add(pos);
            } else {
                novel.add(pos);
            }
        }

        Set<BlockPos> limited = manager.limitBlocksForContainer(container, novel);
        Set<BlockPos> skippedLimit = new LinkedHashSet<>(novel);
        skippedLimit.removeAll(limited);

        if (limited.isEmpty()) {
            Status status = alreadyOwned.isEmpty() && skippedOwnedByOthers.isEmpty()
                    ? Status.NO_CHANGE : Status.NO_CHANGE;
            return new Result(status, Set.of(), Collections.unmodifiableSet(alreadyOwned),
                    Set.of(), Set.of(),
                    Collections.unmodifiableSet(skippedOwnedByOthers),
                    Collections.unmodifiableSet(skippedLimit));
        }

        if (world == null) {
            // Without a world we cannot capture — do not commit coordinates alone.
            LOGGER.warn("[ContainerIntake] 容器 {} 缺少世界，无法捕获快照，未提交 {} 个方块",
                    container.getName(), limited.size());
            return new Result(Status.NO_CHANGE, Set.of(), Collections.unmodifiableSet(alreadyOwned),
                    Collections.unmodifiableSet(limited), Set.of(),
                    Collections.unmodifiableSet(skippedOwnedByOthers),
                    Collections.unmodifiableSet(skippedLimit));
        }

        BlockStore.CaptureBatchResult capture = container.getBlockStore().captureNewFromWorld(limited, world);
        Set<BlockPos> newlyCaptured = new LinkedHashSet<>(capture.captured());
        Set<BlockPos> toCommit = new LinkedHashSet<>(newlyCaptured);
        // Positions already in store but not in geometry are rare; treat as already owned.
        alreadyOwned.addAll(capture.alreadyPresent());

        if (toCommit.isEmpty()) {
            return new Result(Status.NO_CHANGE, Set.of(), Collections.unmodifiableSet(alreadyOwned),
                    Collections.unmodifiableSet(capture.missingChunk()),
                    Collections.unmodifiableSet(capture.failed()),
                    Collections.unmodifiableSet(skippedOwnedByOthers),
                    Collections.unmodifiableSet(skippedLimit));
        }

        container.addBlocks(toCommit);
        // Defensive: only keep what geometry actually accepted.
        toCommit.removeIf(pos -> !container.containsBlock(pos));

        // DIR-049-03: roll back snapshots captured this call that never entered geometry.
        rollbackUncommittedCaptures(container.getBlockStore(), newlyCaptured, toCommit);

        if (toCommit.isEmpty()) {
            return new Result(Status.NO_CHANGE, Set.of(), Collections.unmodifiableSet(alreadyOwned),
                    Collections.unmodifiableSet(capture.missingChunk()),
                    Collections.unmodifiableSet(capture.failed()),
                    Collections.unmodifiableSet(skippedOwnedByOthers),
                    Collections.unmodifiableSet(skippedLimit));
        }

        // Bind dimension only after at least one successful geometry commit (DIR-048-01 / DIR-049-03).
        if (bindDimensionWhenUnset && container.getLevelKey() == null && sourceKey != null) {
            container.setLevelKey(sourceKey);
        }

        return new Result(Status.APPLIED, Collections.unmodifiableSet(toCommit),
                Collections.unmodifiableSet(alreadyOwned),
                Collections.unmodifiableSet(capture.missingChunk()),
                Collections.unmodifiableSet(capture.failed()),
                Collections.unmodifiableSet(skippedOwnedByOthers),
                Collections.unmodifiableSet(skippedLimit));
    }

    /**
     * DIR-049-03: remove only this call's newly captured orphans; never touch pre-existing entries.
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
     * DIR-049-01: positions that may leave the selection after intake.
     * Rejected intakes return empty — never clear the whole selection.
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
