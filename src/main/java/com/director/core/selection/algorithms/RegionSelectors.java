package com.director.core.selection.algorithms;

import com.director.core.selection.block_filters.BlockFilter;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Set;

/** Incremental cuboid scan for tools that read the client world. */
public final class RegionSelectors {
    private RegionSelectors() {}

    public static final class BoxScan {
        private static final int BLOCKS_PER_BATCH = 16_384;
        private static final long BATCH_BUDGET_NANOS = 2_000_000L;

        private final World world;
        private final BlockFilter filter;
        private final int maxResults;
        private final Iterator<BlockPos> positions;
        private final Set<BlockPos> blocks = new LinkedHashSet<>();

        public BoxScan(World world, Box box, BlockFilter filter, int maxResults) {
            this.world = world;
            this.filter = filter;
            this.maxResults = maxResults;
            positions = BlockPos.iterate(
                (int) Math.floor(box.minX), (int) Math.floor(box.minY), (int) Math.floor(box.minZ),
                (int) Math.floor(box.maxX) - 1, (int) Math.floor(box.maxY) - 1,
                (int) Math.floor(box.maxZ) - 1).iterator();
        }

        public boolean isForWorld(World currentWorld) {
            return world == currentWorld;
        }

        public boolean advance() {
            long deadline = System.nanoTime() + BATCH_BUDGET_NANOS;
            int visited = 0;
            while (positions.hasNext() && blocks.size() < maxResults
                    && visited < BLOCKS_PER_BATCH && System.nanoTime() < deadline) {
                BlockPos pos = positions.next();
                if (filter.test(world, pos, world.getBlockState(pos))) {
                    blocks.add(pos.toImmutable());
                }
                visited++;
            }
            return !positions.hasNext() || blocks.size() >= maxResults;
        }

        public Set<BlockPos> blocks() {
            return blocks;
        }
    }
}
