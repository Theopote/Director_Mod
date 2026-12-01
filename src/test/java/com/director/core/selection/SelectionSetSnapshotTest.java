package com.director.core.selection;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class SelectionSetSnapshotTest {
    @Test
    void reusesImmutableSnapshotUntilSelectionChanges() {
        SelectionSet selection = new SelectionSet();
        selection.add(BlockPos.ORIGIN);

        var first = selection.asImmutableSnapshot();
        assertSame(first, selection.asImmutableSnapshot());

        selection.add(new BlockPos(1, 0, 0));
        var second = selection.asImmutableSnapshot();
        assertNotSame(first, second);
        assertEquals(2, second.size());
        assertEquals(2, selection.getRevision());
    }

    @Test
    void cachesBoundingBoxForCurrentRevision() {
        SelectionSet selection = new SelectionSet();
        selection.add(BlockPos.ORIGIN);
        var first = selection.getBoundingBox();
        assertSame(first, selection.getBoundingBox());

        selection.add(new BlockPos(2, 3, 4));
        var second = selection.getBoundingBox();
        assertNotSame(first, second);
        assertEquals(3.0, second.maxX);
        assertEquals(4.0, second.maxY);
        assertEquals(5.0, second.maxZ);
    }
}
