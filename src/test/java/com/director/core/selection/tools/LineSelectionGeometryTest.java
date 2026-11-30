package com.director.core.selection.tools;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LineSelectionGeometryTest {
    @Test
    void thinLineIncludesBothEndpointsAndIntermediateVoxels() {
        assertEquals(List.of(new BlockPos(-2, 3, 4), new BlockPos(-1, 3, 4),
                new BlockPos(0, 3, 4), new BlockPos(1, 3, 4)),
            List.copyOf(LineSelectionGeometry.centerLine(new BlockPos(-2, 3, 4), new BlockPos(1, 3, 4))));
        assertEquals(Set.of(BlockPos.ORIGIN), LineSelectionGeometry.centerLine(BlockPos.ORIGIN, BlockPos.ORIGIN));
    }

    @Test
    void thickLineIncludesRoundedEnds() {
        BlockPos start = BlockPos.ORIGIN;
        BlockPos end = new BlockPos(1, 0, 0);
        assertEquals(Set.of(start, end, start.west(), end.east(), start.up(), end.up(),
                start.down(), end.down(), start.north(), end.north(), start.south(), end.south()),
            sweep(start, end, 1));
    }

    @Test
    void slicedSweepMatchesExhaustiveScanOnAllDominantAxesAndInBothDirections() {
        BlockPos start = new BlockPos(-8, 3, 12);
        for (BlockPos offset : List.of(new BlockPos(9, -5, 4), new BlockPos(4, 9, 5),
                new BlockPos(-4, 5, -9), new BlockPos(9, 9, 9), BlockPos.ORIGIN)) {
            BlockPos end = start.add(offset);
            int radius = 3;
            Set<BlockPos> expected = new HashSet<>();
            for (int x = -12; x <= 12; x++) {
                for (int y = -12; y <= 12; y++) {
                    for (int z = -12; z <= 12; z++) {
                        BlockPos candidate = start.add(x, y, z);
                        if (LineSelectionGeometry.withinRadius(candidate, start, Vec3d.of(offset), radius)) {
                            expected.add(candidate);
                        }
                    }
                }
            }
            assertEquals(expected, sweep(start, end, radius));
            assertEquals(expected, sweep(end, start, radius));
        }
    }

    private Set<BlockPos> sweep(BlockPos start, BlockPos end, int radius) {
        Set<BlockPos> result = new HashSet<>();
        var delta = Vec3d.of(end.subtract(start));
        LineSelectionGeometry.sweepCandidates(start, end, radius).forEachRemaining(candidate -> {
            if (LineSelectionGeometry.withinRadius(candidate, start, delta, radius)) result.add(candidate);
        });
        return result;
    }
}
