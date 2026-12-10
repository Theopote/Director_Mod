package com.director.client.renderer.mesh;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BlockOutlineVersionScopeTest {
    @Test void equalRevisionsFromDifferentSourcesDoNotReuseWrongGeometry() {
        var cache=new BlockOutlineMeshCache();
        var first=java.util.Set.of(BlockPos.ORIGIN);
        var second=java.util.Set.of(new BlockPos(20,0,0));
        var original=cache.getOrCreateMesh(first,1);
        var moved=cache.getOrCreateMesh(second,1);
        assertNotEquals(original,moved);
        assertSame(moved,cache.getOrCreateMesh(second,1));
    }
    @Test void emptyInputClearsPreviousSourceProof() {
        var cache=new BlockOutlineMeshCache();var points=new java.util.HashSet<BlockPos>();points.add(BlockPos.ORIGIN);
        var first=cache.getOrCreateMesh(points,1);points.clear();
        assertTrue(cache.getOrCreateMesh(points,1).quads().isEmpty());
        points.add(new BlockPos(20,0,0));assertNotEquals(first,cache.getOrCreateMesh(points,1));
    }
    @Test void equalContentsAcrossSourcesRefreshSourceAndVersionProof() throws Exception {
        var cache=new BlockOutlineMeshCache();
        var first=new java.util.HashSet<BlockPos>();first.add(BlockPos.ORIGIN);
        var second=new java.util.HashSet<BlockPos>(first);
        var mesh=cache.getOrCreateMesh(first,1);
        assertSame(mesh,cache.getOrCreateMesh(second,9));
        var version=BlockOutlineMeshCache.class.getDeclaredField("cachedVersion");version.setAccessible(true);
        var source=BlockOutlineMeshCache.class.getDeclaredField("cachedSource");source.setAccessible(true);
        assertEquals(9,version.getLong(cache));
        assertSame(second,((java.lang.ref.WeakReference<?>)source.get(cache)).get());
        assertSame(mesh,cache.getOrCreateMesh(second,10));
        assertEquals(10,version.getLong(cache));
    }
}
