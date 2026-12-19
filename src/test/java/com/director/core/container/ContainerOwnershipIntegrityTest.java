package com.director.core.container;

import com.director.core.DirectorServices;
import com.director.core.container.commands.AddBlocksToContainerCommand;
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
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** DIR-048-01..06: container intake / snapshot / clear integrity. */
class ContainerOwnershipIntegrityTest {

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
    }

    private Container register(String name) {
        Container container = manager.createContainer(name + "-" + System.nanoTime(), ContainerType.GENERAL);
        created.add(container);
        return container;
    }

    private static RegistryKey<net.minecraft.world.World> worldKey(String path) {
        return RegistryKey.of(RegistryKeys.WORLD, Identifier.of("director_test", path));
    }

    @Test
    void crossDimensionKeysAreRejected() {
        assertTrue(ContainerIntake.isCrossDimension(worldKey("overworld"), worldKey("nether")));
        assertFalse(ContainerIntake.isCrossDimension(worldKey("overworld"), worldKey("overworld")));
        assertFalse(ContainerIntake.isCrossDimension(null, worldKey("nether")));
        assertFalse(ContainerIntake.isCrossDimension(worldKey("overworld"), null));
    }

    @Test
    void intakeWithoutWorldDoesNotBindDimensionOrCommitGeometry() {
        var container = register("unbound");
        var pos = new BlockPos(1, 2, 3);
        var result = ContainerIntake.commit(manager, container, List.of(pos), null, true);
        assertEquals(ContainerIntake.Status.NO_CHANGE, result.status());
        assertTrue(result.committed().isEmpty());
        assertFalse(container.containsBlock(pos));
        assertNull(container.getLevelKey());
        assertTrue(container.getBlockStore().isEmpty());
    }

    @Test
    void existingSnapshotIsNotOverwrittenByAddAllFromWorldNull() {
        var store = new BlockStore();
        var pos = BlockPos.ORIGIN;
        var nbt = new NbtCompound();
        nbt.putString("marker", "base");
        store.add(pos, new BlockStore.Entry(null, nbt));
        long rev = store.getRevision();
        // Null world must not invent/overwrite entries (same guard as captureNewFromWorld).
        var capture = store.captureNewFromWorld(List.of(pos), null);
        assertTrue(capture.captured().isEmpty());
        store.addAllFromWorld(List.of(pos), null);
        assertEquals(rev, store.getRevision());
        assertEquals("base", store.get(pos).beNbt.getString("marker").orElse(""));
        // Already-present path still refuses overwrite when entry exists.
        assertTrue(store.contains(pos));
    }

    @Test
    void reIntakeOfExistingBlockIsNoChangeAndKeepsSnapshot() {
        var container = register("owned");
        var pos = new BlockPos(3, 4, 5);
        container.addBlocks(List.of(pos));
        var nbt = new NbtCompound();
        nbt.putInt("v", 7);
        container.getBlockStore().add(pos, new BlockStore.Entry(null, nbt));
        var result = ContainerIntake.commit(manager, container, List.of(pos), null, true);
        assertTrue(result.committed().isEmpty());
        assertTrue(result.alreadyOwned().contains(pos));
        assertEquals(7, container.getBlockStore().get(pos).beNbt.getInt("v").orElse(0));
    }

    @Test
    void addBlocksCommandUndoOnlyRemovesWhatItAdded() {
        var container = register("cmd");
        var existing = new BlockPos(0, 10, 0);
        container.addBlocks(List.of(existing));
        var nbt = new NbtCompound();
        nbt.putString("keep", "yes");
        container.getBlockStore().add(existing, new BlockStore.Entry(null, nbt));

        var command = new AddBlocksToContainerCommand(container, List.of(existing), null);
        assertEquals(AddBlocksToContainerCommand.Result.NO_CHANGE, command.executeResult());
        assertEquals(AddBlocksToContainerCommand.Result.NO_CHANGE, command.undoResult());
        assertEquals(AddBlocksToContainerCommand.Result.NO_CHANGE, command.executeResult());
        assertTrue(container.containsBlock(existing));
        assertEquals("yes", container.getBlockStore().get(existing).beNbt.getString("keep").orElse(""));
    }

    @Test
    void clearBlocksOnHiddenWithoutVisibilityKeepsSnapshot() {
        assertNull(DirectorServices.get().visibilityOrNull());
        var container = register("hidden");
        var pos = BlockPos.ORIGIN;
        container.addBlocks(List.of(pos));
        var nbt = new NbtCompound();
        nbt.putString("brick", "1");
        container.getBlockStore().add(pos, new BlockStore.Entry(null, nbt));
        container.setState(ContainerState.HIDDEN);
        assertFalse(container.clearBlocks());
        assertTrue(container.containsBlock(pos));
        assertFalse(container.getBlockStore().isEmpty());
        assertEquals("1", container.getBlockStore().get(pos).beNbt.getString("brick").orElse(""));
    }

    @Test
    void clearBlocksOnVisibleContainerSucceeds() {
        var container = register("visible");
        container.addBlocks(List.of(BlockPos.ORIGIN));
        container.getBlockStore().add(BlockPos.ORIGIN, new BlockStore.Entry(null, null));
        container.setState(ContainerState.VISIBLE);
        assertTrue(container.clearBlocks());
        assertEquals(0, container.getBlockCount());
        assertTrue(container.getBlockStore().isEmpty());
    }

    @Test
    void ownershipConflictExcludesOtherContainers() {
        var a = register("a");
        var b = register("b");
        var key = worldKey("shared");
        a.setLevelKey(key);
        b.setLevelKey(key);
        var pos = new BlockPos(8, 8, 8);
        a.addBlocks(List.of(pos));
        var accepted = manager.filterUnownedBlocks(Set.of(pos), key, b.getId());
        assertTrue(accepted.isEmpty());
        accepted = manager.filterUnownedBlocks(Set.of(pos), key, a.getId());
        assertTrue(accepted.contains(pos));
    }

    @Test
    void blockStoreRevisionIncrementsOnFormalAdd() {
        var store = new BlockStore();
        long before = store.getRevision();
        store.add(BlockPos.ORIGIN, new BlockStore.Entry(null, null));
        assertTrue(store.getRevision() > before);
    }

    @Test
    void failedCreateFromSelectionDoesNotLeaveEmptyRegisteredContainer() {
        int before = manager.getRootContainersView().size();
        // No world → capture cannot succeed → createFromSelection rolls back.
        var fakeSelection = new com.director.core.selection.SelectionState("test");
        fakeSelection.addBlock(new BlockPos(1, 1, 1));
        Container created = manager.createFromSelection(fakeSelection, null, false);
        assertNull(created);
        assertEquals(before, manager.getRootContainersView().size());
    }
}
