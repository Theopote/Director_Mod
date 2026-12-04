package com.director.core.container.persistence;

import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ContainerEncodeCacheTest {
    @AfterEach
    void clearCache() {
        ContainerPersistence.clearEncodedCache();
    }

    @Test void renamingOneContainerDoesNotReencodeAnother() {
        Container kept = container("kept", 1);
        Container renamed = container("renamed", 2);
        int before = ContainerPersistence.encodedCompoundBuilds();
        NbtCompound first = ContainerPersistence.compoundForSave(kept);
        assertEquals(before + 1, ContainerPersistence.encodedCompoundBuilds());
        assertSame(first, ContainerPersistence.compoundForSave(kept));

        renamed.setName("renamed-now");
        assertSame(first, ContainerPersistence.compoundForSave(kept));
        assertEquals(before + 1, ContainerPersistence.encodedCompoundBuilds());
        NbtCompound renamedCompound = ContainerPersistence.compoundForSave(renamed);
        assertEquals(before + 2, ContainerPersistence.encodedCompoundBuilds());
        assertNotSame(first, renamedCompound);

        Container group = new Container("group", ContainerType.GROUP);
        group.addChild(kept);
        NbtCompound moved = ContainerPersistence.compoundForSave(kept);
        assertNotSame(first, moved);
        assertEquals(group.getId(), uuid(moved.getIntArray("parent").get()));
    }

    @Test void encodeBudgetFinishesOneDirtyContainerPerCall() {
        ContainerPersistence.clearEncodedCache();
        int before = ContainerPersistence.encodedCompoundBuilds();
        List<Container> containers = new ArrayList<>();
        for (int i = 0; i < 3; i++) containers.add(container("budget-" + i, i));
        assertFalse(ContainerPersistence.encodeDirtyWithinBudget(containers, 0L));
        assertFalse(ContainerPersistence.encodeDirtyWithinBudget(containers, 0L));
        assertTrue(ContainerPersistence.encodeDirtyWithinBudget(containers, 0L));
        assertEquals(before + 3, ContainerPersistence.encodedCompoundBuilds());
        assertTrue(ContainerPersistence.encodeDirtyWithinBudget(containers, 0L));
        assertEquals(before + 3, ContainerPersistence.encodedCompoundBuilds());

        List<Container> remaining = List.of(containers.getFirst());
        assertTrue(ContainerPersistence.encodeDirtyWithinBudget(remaining, 0L));
        ContainerPersistence.compoundForSave(containers.get(1));
        assertEquals(before + 4, ContainerPersistence.encodedCompoundBuilds());
    }

    private static Container container(String name, int x) {
        Container container = new Container(name);
        container.addBlocks(List.of(new BlockPos(x, 1, 2), new BlockPos(x, 3, 4)));
        return container;
    }

    private static java.util.UUID uuid(int[] raw) {
        return net.minecraft.util.Uuids.toUuid(raw);
    }
}
