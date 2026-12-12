package com.director.core.container;

import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ContainerReadConcurrencyTest {
    @Test void editorMutationDoesNotInvalidateServerIterators() throws Exception {
        var container = new Container("live");
        var store = container.getBlockStore();
        container.addBlocks(List.of(BlockPos.ORIGIN, BlockPos.ORIGIN.up()));
        store.add(BlockPos.ORIGIN, new BlockStore.Entry(null, null));
        store.add(BlockPos.ORIGIN.up(), new BlockStore.Entry(null, null));
        var geometry = container.getBlocksView().iterator();
        var snapshots = store.positions().iterator();
        long revision = container.getGeometryRevision();
        CompletableFuture.runAsync(() -> container.removeBlock(BlockPos.ORIGIN)).get(5, TimeUnit.SECONDS);
        geometry.forEachRemaining(pos -> assertNotNull(pos));
        snapshots.forEachRemaining(pos -> assertNotNull(pos));
        assertTrue(container.getGeometryRevision() > revision);
        assertFalse(container.containsBlock(BlockPos.ORIGIN));
        assertFalse(store.contains(BlockPos.ORIGIN));
    }
}
