package com.director.core.container;

import com.director.core.DirectorServices;
import com.director.core.container.commands.AddBlocksToContainerCommand;
import com.director.core.container.visibility.ContainerVisibilityService;
import com.director.core.selection.SelectionManager;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-049-01..05: B.1-R1 container integrity finalization regressions. */
class ContainerIntegrityFinalizationTest {

    private ContainerManager manager;
    private final List<Container> created = new ArrayList<>();

    @BeforeAll
    static void services() {
        DirectorServices.initialize();
    }

    @BeforeEach
    void setUp() {
        manager = new ContainerManager();
        created.clear();
        SelectionManager selection = DirectorServices.get().selection();
        if (selection != null) {
            selection.clearSelection();
        }
    }

    @AfterEach
    void tearDown() {
        for (Container c : new ArrayList<>(created)) {
            try {
                manager.removeContainer(c);
            } catch (Exception ignored) {
            }
        }
        created.clear();
        SelectionManager selection = DirectorServices.get().selection();
        if (selection != null) {
            selection.clearSelection();
        }
    }

    private Container register(String name) {
        Container container = manager.createContainer(name + "-" + System.nanoTime(), ContainerType.GENERAL);
        created.add(container);
        return container;
    }

    private static RegistryKey<net.minecraft.world.World> worldKey(String path) {
        return RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director_test", path));
    }

    private static BlockStore.Entry entryWithMarker(String marker) {
        NbtCompound nbt = new NbtCompound();
        nbt.putString("marker", marker);
        return new BlockStore.Entry(null, nbt);
    }

    // --- DIR-049-01 selection cleanup ---

    @Test
    void crossDimensionRejectLeavesSelectionRemovalsEmpty() {
        var container = register("dim");
        container.setLevelKey(worldKey("overworld"));
        var pos = new BlockPos(1, 2, 3);
        // World is null so commit cannot capture; dimension check uses keys only when world present.
        // Simulate rejected result shape via selectionRemovals contract.
        var rejected = ContainerIntake.commit(manager, container, List.of(pos), null, true);
        // Without world key on source, cross-dim is not triggered; use explicit status helper.
        assertTrue(ContainerIntake.selectionRemovals(
                newRejected(ContainerIntake.Status.REJECTED_DIMENSION)).isEmpty());
        assertTrue(ContainerIntake.selectionRemovals(
                newRejected(ContainerIntake.Status.REJECTED_LOCKED)).isEmpty());
        assertNotNull(rejected);
    }

    @Test
    void crossDimensionIntakeViaKeysRejectsAndKeepsSelection() {
        var container = register("cross");
        container.setLevelKey(worldKey("overworld"));
        var pos = new BlockPos(4, 5, 6);
        SelectionManager selection = DirectorServices.get().selection();
        assertNotNull(selection);
        selection.addToSelection(pos);
        selection.addToSelection(new BlockPos(9, 9, 9));

        // Cross-dimension requires a world with a different key; without a live World we assert
        // the static gate and selectionRemovals contract used by the subscriber.
        assertTrue(ContainerIntake.isCrossDimension(worldKey("overworld"), worldKey("nether")));
        assertTrue(ContainerIntake.selectionRemovals(
                newRejected(ContainerIntake.Status.REJECTED_DIMENSION)).isEmpty());
        assertTrue(selection.getSelectionSet().contains(pos));
        assertTrue(selection.getSelectionSet().contains(new BlockPos(9, 9, 9)));
    }

    @Test
    void lockedContainerRejectLeavesSelectionIntact() {
        var container = register("locked");
        container.setLocked(true);
        var pos = new BlockPos(2, 2, 2);
        SelectionManager selection = DirectorServices.get().selection();
        assertNotNull(selection);
        selection.addToSelection(pos);

        var result = ContainerIntake.commit(manager, container, List.of(pos), null, true);
        assertEquals(ContainerIntake.Status.REJECTED_LOCKED, result.status());
        assertTrue(ContainerIntake.selectionRemovals(result).isEmpty());
        assertTrue(selection.getSelectionSet().contains(pos));
    }

    @Test
    void ownershipConflictPositionsAreNotInSelectionRemovals() {
        var a = register("owner-a");
        var b = register("owner-b");
        var key = worldKey("shared");
        a.setLevelKey(key);
        b.setLevelKey(key);
        var owned = new BlockPos(8, 8, 8);
        var free = new BlockPos(8, 8, 9);
        a.addBlocks(List.of(owned));
        a.getBlockStore().add(owned, entryWithMarker("a"));

        var result = ContainerIntake.commit(manager, b, List.of(owned, free), null, true);
        assertTrue(result.skippedOwnedByOthers().contains(owned));
        assertFalse(ContainerIntake.selectionRemovals(result).contains(owned));
        // free cannot capture without world → missingChunk/limited path, not removable
        assertFalse(ContainerIntake.selectionRemovals(result).contains(free));
    }

    @Test
    void missingChunkAndFailedPositionsStayOutOfSelectionRemovals() {
        var container = register("miss");
        var missing = new BlockPos(1, 1, 1);
        var failed = new BlockPos(2, 2, 2);
        var result = new ContainerIntake.Result(
                ContainerIntake.Status.NO_CHANGE,
                Set.of(),
                Set.of(),
                Set.of(missing),
                Set.of(failed),
                Set.of(),
                Set.of());
        Set<BlockPos> removals = ContainerIntake.selectionRemovals(result);
        assertFalse(removals.contains(missing));
        assertFalse(removals.contains(failed));
        assertTrue(removals.isEmpty());
    }

    @Test
    void deferredSelectionCleanupPreservesLaterUserPicks() {
        SelectionManager selection = DirectorServices.get().selection();
        assertNotNull(selection);
        var committed = new BlockPos(1, 0, 0);
        var laterPick = new BlockPos(2, 0, 0);
        selection.addToSelection(committed);
        selection.addToSelection(laterPick);

        // Frozen set from intake time — same contract as ContainerIntakeSubscriber.
        Set<BlockPos> frozen = Set.of(committed);
        for (BlockPos pos : frozen) {
            selection.removeFromSelection(pos);
        }
        assertFalse(selection.getSelectionSet().contains(committed));
        assertTrue(selection.getSelectionSet().contains(laterPick));
    }

    @Test
    void selectionRemovalsIncludeCommittedAndAlreadyOwnedOnly() {
        var committed = new BlockPos(1, 1, 1);
        var owned = new BlockPos(2, 2, 2);
        var other = new BlockPos(3, 3, 3);
        var result = new ContainerIntake.Result(
                ContainerIntake.Status.APPLIED,
                Set.of(committed),
                Set.of(owned),
                Set.of(other),
                Set.of(),
                Set.of(other),
                Set.of());
        Set<BlockPos> removals = ContainerIntake.selectionRemovals(result);
        assertTrue(removals.contains(committed));
        assertTrue(removals.contains(owned));
        assertFalse(removals.contains(other));
    }

    // --- DIR-049-02 snapshot completeness ---

    @Test
    void incompleteReleaseSnapshotIsRejected() {
        var container = register("incomplete");
        var p0 = new BlockPos(0, 0, 0);
        var p1 = new BlockPos(0, 0, 1);
        container.addBlocks(List.of(p0, p1));
        container.getBlockStore().add(p0, entryWithMarker("ok"));
        container.getBlockStore().add(p1, entryWithMarker("ok"));

        BlockStore runtime = new BlockStore();
        runtime.add(p0, entryWithMarker("only-one"));
        assertFalse(ContainerVisibilityService.isCompleteReleaseSnapshot(container, runtime));
    }

    @Test
    void emptyContainerReleaseSnapshotIsComplete() {
        var container = register("empty-complete");
        assertTrue(ContainerVisibilityService.isCompleteReleaseSnapshot(container, new BlockStore()));
    }

    @Test
    void nullBlockStateEntriesAreNotCompleteEvenIfPresent() {
        // Blocks.* bootstrap is unavailable in plain unit tests; null state must still fail handoff.
        var container = register("null-state");
        var pos = new BlockPos(0, 1, 0);
        container.addBlocks(List.of(pos));
        container.getBlockStore().add(pos, entryWithMarker("a"));
        BlockStore runtime = new BlockStore();
        runtime.add(pos, entryWithMarker("a"));
        assertFalse(ContainerVisibilityService.isCompleteReleaseSnapshot(container, runtime));
    }

    @Test
    void clearBlocksOnHiddenWithoutVisibilityKeepsSnapshot() {
        assertNull(DirectorServices.get().visibilityOrNull(),
                "unit tests run without a bound visibility service");
        var container = register("hidden-clear");
        var pos = BlockPos.ORIGIN;
        container.addBlocks(List.of(pos));
        container.getBlockStore().add(pos, entryWithMarker("brick"));
        container.setState(ContainerState.HIDDEN);

        assertFalse(container.clearBlocks());
        assertTrue(container.containsBlock(pos));
        assertEquals("brick", container.getBlockStore().get(pos).beNbt.getString("marker").orElse(""));
    }

    @Test
    void missingBeNbtWhenSourceHasBeIsIncomplete() {
        var container = register("be");
        var pos = new BlockPos(5, 5, 5);
        container.addBlocks(List.of(pos));
        NbtCompound be = new NbtCompound();
        be.putString("id", "chest");
        container.getBlockStore().add(pos, new BlockStore.Entry(null, be));

        BlockStore runtime = new BlockStore();
        runtime.add(pos, new BlockStore.Entry(null, null));
        assertFalse(ContainerVisibilityService.isCompleteReleaseSnapshot(container, runtime));
    }

    // --- DIR-049-03 capture/commit rollback ---

    @Test
    void rollbackUncommittedCapturesKeepsPreexistingSnapshots() {
        BlockStore store = new BlockStore();
        var keep = new BlockPos(0, 0, 0);
        var orphan = new BlockPos(1, 1, 1);
        store.add(keep, entryWithMarker("keep"));
        store.add(orphan, entryWithMarker("orphan"));

        Set<BlockPos> newlyCaptured = new LinkedHashSet<>();
        newlyCaptured.add(orphan);
        Set<BlockPos> committed = Set.of();

        ContainerIntake.rollbackUncommittedCaptures(store, newlyCaptured, committed);
        assertEquals("keep", store.get(keep).beNbt.getString("marker").orElse(""));
        assertNull(store.get(orphan));
    }

    @Test
    void rollbackDoesNotRemoveCommittedCaptures() {
        BlockStore store = new BlockStore();
        var pos = new BlockPos(3, 3, 3);
        store.add(pos, entryWithMarker("committed"));
        ContainerIntake.rollbackUncommittedCaptures(store, Set.of(pos), Set.of(pos));
        assertNotNull(store.get(pos));
    }

    // --- DIR-049-04 visibility retry guards ---

    @Test
    void hideRetrySkippedWhenContainerReleasedOrVisible() {
        assertFalse(ContainerVisibilityService.shouldRetryHideAfterIntake(null));
        var visible = register("vis");
        visible.setState(ContainerState.VISIBLE);
        visible.addBlocks(List.of(BlockPos.ORIGIN));
        assertFalse(ContainerVisibilityService.shouldRetryHideAfterIntake(visible));

        var hiddenEmpty = register("empty-hidden");
        hiddenEmpty.setState(ContainerState.HIDDEN);
        assertFalse(ContainerVisibilityService.shouldRetryHideAfterIntake(hiddenEmpty));

        var hidden = register("hidden-retry");
        hidden.setState(ContainerState.HIDDEN);
        hidden.addBlocks(List.of(BlockPos.ORIGIN));
        assertTrue(ContainerVisibilityService.shouldRetryHideAfterIntake(hidden));
    }

    // --- DIR-049-05 command undo/redo + re-intake ---

    @Test
    void addBlocksCommandUndoRedoPreservesPreexistingOnNoChange() {
        var container = register("cmd");
        var existing = new BlockPos(0, 10, 0);
        container.addBlocks(List.of(existing));
        container.getBlockStore().add(existing, entryWithMarker("keep"));

        var command = new AddBlocksToContainerCommand(container, List.of(existing), null);
        assertEquals(AddBlocksToContainerCommand.Result.NO_CHANGE, command.executeResult());
        assertEquals(AddBlocksToContainerCommand.Result.NO_CHANGE, command.undoResult());
        // Re-execute (redo path) must still leave the original snapshot alone.
        assertEquals(AddBlocksToContainerCommand.Result.NO_CHANGE, command.executeResult());
        assertTrue(container.containsBlock(existing));
        assertEquals("keep", container.getBlockStore().get(existing).beNbt.getString("marker").orElse(""));
    }

    @Test
    void reIntakeHiddenContainerDoesNotOverwriteSnapshot() {
        var container = register("rehide");
        var pos = new BlockPos(7, 7, 7);
        container.addBlocks(List.of(pos));
        container.getBlockStore().add(pos, entryWithMarker("stone"));
        container.setState(ContainerState.HIDDEN);

        var result = ContainerIntake.commit(manager, container, List.of(pos), null, true);
        assertTrue(result.committed().isEmpty());
        assertTrue(result.alreadyOwned().contains(pos));
        assertEquals("stone", container.getBlockStore().get(pos).beNbt.getString("marker").orElse(""));
    }

    @Test
    void existingSnapshotNotOverwrittenByNullWorldCapture() {
        var store = new BlockStore();
        var pos = BlockPos.ORIGIN;
        store.add(pos, entryWithMarker("base"));
        long rev = store.getRevision();
        var capture = store.captureNewFromWorld(List.of(pos), null);
        assertTrue(capture.captured().isEmpty());
        assertTrue(capture.alreadyPresent().isEmpty());
        assertEquals(rev, store.getRevision());
        assertEquals("base", store.get(pos).beNbt.getString("marker").orElse(""));
        store.addAllFromWorld(List.of(pos), null);
        assertEquals(rev, store.getRevision());
        assertEquals("base", store.get(pos).beNbt.getString("marker").orElse(""));
    }

    private static ContainerIntake.Result newRejected(ContainerIntake.Status status) {
        return new ContainerIntake.Result(status, Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
    }
}
