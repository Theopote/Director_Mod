package com.director.core.selection;

import com.director.config.DirectorConfig;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void largeFlatSnapshotAvoidsQuadraticHashProbingAndRemainsImmutable() {
        SelectionSet selection = new SelectionSet();
        var blocks = new ArrayList<BlockPos>();
        for (int z = 0; z < 10; z++) {
            for (int x = 0; x < 2000; x++) {
                blocks.add(new CountingBlockPos(x, -44, z + 3700));
            }
        }
        selection.addAll(blocks);
        CountingBlockPos.comparisons = 0;
        var snapshot = selection.asImmutableSnapshot();
        assertTrue(CountingBlockPos.comparisons < 1_000_000,
                "Snapshot creation should not perform quadratic coordinate comparisons");
        assertEquals(20_000, snapshot.size());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.clear());
        selection.clear();
        assertEquals(20_000, snapshot.size());
    }

    @Test
    void capsSelectionAtConfiguredLimit() {
        int previous = DirectorConfig.getConfig().performance.maxSelectedBlocks;
        DirectorConfig.getConfig().performance.maxSelectedBlocks = 250;
        try {
            SelectionSet selection = new SelectionSet();
            var blocks = new ArrayList<BlockPos>();
            for (int x = 0; x < 500; x++) {
                blocks.add(new BlockPos(x, 0, 0));
            }
            assertEquals(250, selection.addAll(blocks));
            assertEquals(250, selection.size());
            assertEquals(0, selection.addAll(blocks.subList(250, 500)));
        } finally {
            DirectorConfig.getConfig().performance.maxSelectedBlocks = previous;
        }
    }

    @Test
    void geometryGenerationStopsAtSelectionLimit() {
        int previous = DirectorConfig.getConfig().performance.maxSelectedBlocks;
        DirectorConfig.getConfig().performance.maxSelectedBlocks = 120;
        try {
            var config = new com.director.core.selection.tools.geometry.GeometryConfig();
            config.setRadius(32);
            config.setHeight(64);
            var blocks = com.director.core.selection.tools.geometry.GeometryShapeGenerator.generate(
                    BlockPos.ORIGIN,
                    com.director.core.selection.tools.geometry.GeometryShape.BOX,
                    config);
            assertEquals(120, blocks.size());
        } finally {
            DirectorConfig.getConfig().performance.maxSelectedBlocks = previous;
        }
    }

    @Test
    void toolStateAlsoRespectsGlobalLimit() {
        int previous = DirectorConfig.getConfig().performance.maxSelectedBlocks;
        DirectorConfig.getConfig().performance.maxSelectedBlocks = 32;
        try {
            SelectionState state = SelectionState.empty();
            for (int x = 0; x < 100; x++) {
                state.addBlock(new BlockPos(x, 0, 0));
            }
            assertEquals(32, state.size());
        } finally {
            DirectorConfig.getConfig().performance.maxSelectedBlocks = previous;
        }
    }

    private static final class CountingBlockPos extends BlockPos {
        private static long comparisons;

        private CountingBlockPos(int x, int y, int z) {
            super(x, y, z);
        }

        @Override
        public boolean equals(Object other) {
            comparisons++;
            return super.equals(other);
        }

        @Override
        public int hashCode() {
            return super.hashCode();
        }
    }
}
