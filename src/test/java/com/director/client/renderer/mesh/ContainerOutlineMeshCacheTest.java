package com.director.client.renderer.mesh;

import com.director.core.container.Container;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class ContainerOutlineMeshCacheTest {
    private static final class CountingContainer extends Container {
        int reads;
        CountingContainer() { super("outline"); }
        @Override public Set<BlockPos> getBlocks() { throw new AssertionError("Full copies are forbidden"); }
        @Override public Set<BlockPos> getBlocksView() { reads++; return super.getBlocksView(); }
    }

    @Test void cachedOutlineDoesNotReadPositionsAfterMetadataEdits() {
        var container = new CountingContainer(); container.addBlocks(List.of(BlockPos.ORIGIN));
        var cache = new ContainerOutlineMeshCache();
        var mesh = cache.getOrCreateMesh(container);
        container.setName("new name"); container.setColor(123); container.setOpacity(0.5f);
        for (int i = 0; i < 100; i++) assertSame(mesh, cache.getOrCreateMesh(container));
        assertEquals(1, container.reads);
    }

    @Test void equalSizePositionReplacementAndCloneClearingRebuildOutlines() {
        var container = new CountingContainer(); container.addBlocks(List.of(BlockPos.ORIGIN));
        var cache = new ContainerOutlineMeshCache();
        var original = cache.getOrCreateMesh(container);
        container.removeBlock(BlockPos.ORIGIN); container.addBlocks(List.of(new BlockPos(10, 0, 0)));
        var moved = cache.getOrCreateMesh(container);
        assertNotEquals(original, moved);
        assertEquals(2, container.reads);
        var clone = container.clone();
        assertEquals(moved, cache.getOrCreateMesh(clone));
        clone.clearBlockReferencesForClone();
        assertTrue(cache.getOrCreateMesh(clone).quads().isEmpty());
        cache.clear();
        assertEquals(moved, cache.getOrCreateMesh(container));
    }

    @Test void sparseDistantBlocksDoNotAllocateTheBoundingBoxVolume() {
        var container = new CountingContainer();
        container.addBlocks(List.of(
            BlockPos.ORIGIN,
            new BlockPos(2_000, 0, 2_000)
        ));

        var mesh = assertTimeoutPreemptively(Duration.ofSeconds(2),
            () -> new ContainerOutlineMeshCache().getOrCreateMesh(container));

        assertEquals(12, mesh.quads().size());
        assertFalse(mesh.lines().isEmpty());
    }

    @Test void switchingSelectionReusesTheMeshForAnUnchangedContainer() {
        Container first = new Container("first");
        first.addBlocks(List.of(BlockPos.ORIGIN, new BlockPos(1, 0, 0)));
        Container second = new Container("second");
        second.addBlocks(List.of(new BlockPos(4, 0, 0), new BlockPos(5, 0, 0)));
        var cache = new ContainerOutlineMeshCache();
        var firstMesh = cache.getOrCreateMesh(first);
        var secondMesh = cache.getOrCreateMesh(second);
        assertNotSame(firstMesh, secondMesh);
        assertSame(firstMesh, cache.getOrCreateMesh(first));
        assertSame(secondMesh, cache.getOrCreateMesh(second));
        first.addBlocks(List.of(new BlockPos(2, 0, 0)));
        assertNotSame(firstMesh, cache.getOrCreateMesh(first));
        cache.clear();
        assertNotSame(secondMesh, cache.getOrCreateMesh(second));
    }

    @Test void oversizedMeshIsRenderedButNotRetained() {
        var container=new CountingContainer();container.addBlocks(List.of(BlockPos.ORIGIN));
        var cache=new ContainerOutlineMeshCache(1);
        var first=cache.getOrCreateMesh(container);
        assertFalse(first.quads().isEmpty());
        assertNotSame(first,cache.getOrCreateMesh(container));
        assertEquals(2,container.reads);
    }
    @Test void memoryPressureEvictsOldestMeshBeforeCountLimit() {
        var a=new Container("a");a.addBlocks(List.of(BlockPos.ORIGIN));
        var b=new Container("b");b.addBlocks(List.of(new BlockPos(10,0,0)));
        var measure=new ContainerOutlineMeshCache();
        long bytes=ContainerOutlineMeshCache.estimatedBytes(measure.getOrCreateMesh(a));
        var cache=new ContainerOutlineMeshCache(bytes);
        var first=cache.getOrCreateMesh(a);
        cache.getOrCreateMesh(b);
        assertNotSame(first,cache.getOrCreateMesh(a));
    }
}
