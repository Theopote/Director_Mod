package com.director.core.container;

import com.director.core.DirectorServices;
import com.director.core.selection.SelectionManager;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-050-01..03: geometry/store consistency and exception-safe intake. */
class ContainerExceptionSafetyTest {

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

    private static BlockStore.Entry entryWithMarker(String marker) {
        NbtCompound nbt = new NbtCompound();
        nbt.putString("marker", marker);
        return new BlockStore.Entry(null, nbt);
    }

    @Test
    void storeOnlyOrphanIsHealedThroughCommitAndMayLeaveSelection() {
        var container = register("orphan");
        var pos = new BlockPos(3, 3, 3);
        container.getBlockStore().add(pos, entryWithMarker("orphan"));
        assertFalse(container.containsBlock(pos));

        SelectionManager selection = DirectorServices.get().selection();
        assertNotNull(selection);
        selection.addToSelection(pos);

        // Production entry: manager.addBlocksResult → ContainerIntake.commit
        var result = manager.addBlocksResult(container.getId(), List.of(pos), null);
        assertTrue(result.applied());
        assertTrue(result.committed().contains(pos));
        assertTrue(container.containsBlock(pos));
        assertEquals("orphan", container.getBlockStore().get(pos).beNbt.getString("marker").orElse(""));
        assertTrue(ContainerIntake.selectionRemovals(result).contains(pos));
        // Ownership index follows geometry via notifyBlocksAdded — other containers are blocked.
        var other = register("other");
        var accepted = manager.filterUnownedBlocks(Set.of(pos), container.getLevelKey(), other.getId());
        assertTrue(accepted.isEmpty());
        assertTrue(manager.filterUnownedBlocks(Set.of(pos), container.getLevelKey(), container.getId())
                .contains(pos));
    }

    @Test
    void geometryOnlyMissingSnapshotFailsWithoutClearingSelection() {
        var container = register("geo-only");
        var pos = new BlockPos(4, 4, 4);
        container.addBlocks(List.of(pos));
        assertFalse(container.getBlockStore().contains(pos));

        SelectionManager selection = DirectorServices.get().selection();
        assertNotNull(selection);
        selection.addToSelection(pos);

        var result = manager.addBlocksResult(container.getId(), List.of(pos), null);
        assertFalse(result.applied());
        assertTrue(result.failed().contains(pos));
        assertTrue(container.containsBlock(pos));
        assertFalse(container.getBlockStore().contains(pos));
        assertTrue(ContainerIntake.selectionRemovals(result).isEmpty());
        assertTrue(selection.getSelectionSet().contains(pos));
    }

    @Test
    void storeOnlyOrphanWithoutHealingKeepsSelection() {
        // Empty classification path: position requested but not in ownershipAccepted won't apply.
        // Direct commit with store entry that heal treats as usable — covered above.
        // Unusable: null entry cannot exist in store map; simulate failed heal by locked container.
        var container = register("locked-orphan");
        var pos = new BlockPos(5, 5, 5);
        container.getBlockStore().add(pos, entryWithMarker("keep"));
        container.setLocked(true);

        SelectionManager selection = DirectorServices.get().selection();
        assertNotNull(selection);
        selection.addToSelection(pos);

        var result = manager.addBlocksResult(container.getId(), List.of(pos), null);
        assertEquals(ContainerIntake.Status.REJECTED_LOCKED, result.status());
        assertTrue(ContainerIntake.selectionRemovals(result).isEmpty());
        assertTrue(selection.getSelectionSet().contains(pos));
        assertEquals("keep", container.getBlockStore().get(pos).beNbt.getString("marker").orElse(""));
        assertFalse(container.containsBlock(pos));
    }

    @Test
    void geometryCommitExceptionRollsBackOnlyNewCapturesAndKeepsHistory() {
        ThrowingContainer boom = new ThrowingContainer("boom-" + System.nanoTime(), 1);
        manager.addContainer(boom);
        created.add(boom);

        var history = new BlockPos(0, 0, 0);
        var first = new BlockPos(1, 0, 0);
        var second = new BlockPos(2, 0, 0);
        boom.getBlockStore().add(history, entryWithMarker("history"));
        boom.getBlockStore().add(first, entryWithMarker("new-1"));
        boom.getBlockStore().add(second, entryWithMarker("new-2"));

        Set<BlockPos> candidates = new LinkedHashSet<>();
        candidates.add(first);
        candidates.add(second);
        Set<BlockPos> newlyCaptured = Set.copyOf(candidates);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> ContainerIntake.commitGeometrySafely(boom, candidates, newlyCaptured));
        assertTrue(thrown.getMessage().contains("inject-addBlocks"));

        assertTrue(boom.containsBlock(first));
        assertFalse(boom.containsBlock(second));
        assertEquals("history", boom.getBlockStore().get(history).beNbt.getString("marker").orElse(""));
        assertEquals("new-1", boom.getBlockStore().get(first).beNbt.getString("marker").orElse(""));
        assertNull(boom.getBlockStore().get(second));
        assertNull(boom.getLevelKey());
    }

    @Test
    void partialGeometryBeforeExceptionDoesNotBindDimensionViaCommit() {
        ThrowingContainer boom = new ThrowingContainer("partial-" + System.nanoTime(), 1);
        manager.addContainer(boom);
        created.add(boom);

        // Orphan heal path uses commitGeometrySafely; force throw after accepting one of two orphans.
        var a = new BlockPos(10, 0, 0);
        var b = new BlockPos(11, 0, 0);
        boom.getBlockStore().add(a, entryWithMarker("a"));
        boom.getBlockStore().add(b, entryWithMarker("b"));

        assertThrows(RuntimeException.class,
                () -> ContainerIntake.commit(manager, boom, List.of(a, b), null, true));
        assertNull(boom.getLevelKey());
        // First may be healed; second rolled back only if it was a new capture — orphans are not
        // in rollbackCaptures, so both store entries remain; geometry may contain only first.
        assertNotNull(boom.getBlockStore().get(a));
        assertNotNull(boom.getBlockStore().get(b));
        assertTrue(boom.containsBlock(a));
        assertFalse(boom.containsBlock(b));
    }

    @Test
    void dualOwnershipIsSelectionRemovableButFailedIsNot() {
        var dual = new BlockPos(1, 1, 1);
        var failed = new BlockPos(2, 2, 2);
        var result = new ContainerIntake.Result(
                ContainerIntake.Status.NO_CHANGE,
                Set.of(),
                Set.of(dual),
                Set.of(),
                Set.of(failed),
                Set.of(),
                Set.of());
        Set<BlockPos> removals = ContainerIntake.selectionRemovals(result);
        assertTrue(removals.contains(dual));
        assertFalse(removals.contains(failed));
    }

    @Test
    void hideRetryGuardSkipsReleasedAndVisibleContainers() {
        assertFalse(com.director.core.container.visibility.ContainerVisibilityService
                .shouldRetryHideAfterIntake(null));
        var visible = register("vis");
        visible.setState(ContainerState.VISIBLE);
        visible.addBlocks(List.of(BlockPos.ORIGIN));
        assertFalse(com.director.core.container.visibility.ContainerVisibilityService
                .shouldRetryHideAfterIntake(visible));

        var hidden = register("hid");
        hidden.setState(ContainerState.HIDDEN);
        hidden.addBlocks(List.of(BlockPos.ORIGIN));
        assertTrue(com.director.core.container.visibility.ContainerVisibilityService
                .shouldRetryHideAfterIntake(hidden));

        // Released: remove from manager — getContainer returns null → retry skipped.
        manager.removeContainer(hidden);
        assertNull(manager.getContainer(hidden.getId()));
        assertFalse(com.director.core.container.visibility.ContainerVisibilityService
                .shouldRetryHideAfterIntake(manager.getContainer(hidden.getId())));
        // Detached instance keeps its geometry; hide retry must not mutate released containers.
        assertEquals(1, hidden.getBlockCount());
        assertEquals(ContainerState.HIDDEN, hidden.getState());
    }

    @Test
    void rollbackNeverRemovesPreexistingWhenCommittedEmpty() {
        BlockStore store = new BlockStore();
        var keep = BlockPos.ORIGIN;
        var orphan = new BlockPos(1, 1, 1);
        store.add(keep, entryWithMarker("keep"));
        store.add(orphan, entryWithMarker("new"));
        ContainerIntake.rollbackUncommittedCaptures(store, Set.of(orphan), Set.of());
        assertEquals("keep", store.get(keep).beNbt.getString("marker").orElse(""));
        assertNull(store.get(orphan));
    }

    /** Accepts {@code acceptCount} positions then throws (DIR-050-02 injection). */
    private static final class ThrowingContainer extends Container {
        private final int acceptCount;

        ThrowingContainer(String name, int acceptCount) {
            super(name, ContainerType.GENERAL);
            this.acceptCount = acceptCount;
        }

        @Override
        public void addBlocks(Collection<BlockPos> positions) {
            List<BlockPos> list = new ArrayList<>();
            for (BlockPos pos : positions) {
                if (pos != null) {
                    list.add(pos.toImmutable());
                }
            }
            if (list.isEmpty()) {
                return;
            }
            int take = Math.min(acceptCount, list.size());
            super.addBlocks(list.subList(0, take));
            if (list.size() > acceptCount) {
                throw new RuntimeException("inject-addBlocks");
            }
        }
    }
}
