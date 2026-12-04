package com.director.client.renderer.mesh;

import com.director.core.container.Container;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 按容器和几何版本保留少量轮廓网格，来回点选时不再重建。 */
public final class ContainerOutlineMeshCache {
    private static final int MAX_ENTRIES = 8;
    private final BlockOutlineMeshCache builder = new BlockOutlineMeshCache();
    private static final long DEFAULT_BUDGET = 64L * 1024 * 1024;
    private final long budget;
    private final Map<OutlineKey, BlockOutlineMeshCache.Mesh> meshes = new LinkedHashMap<>(8, 0.75f, true);

    public ContainerOutlineMeshCache() { this(DEFAULT_BUDGET); }
    ContainerOutlineMeshCache(long budget) { this.budget = Math.max(0, budget); }

    // Conservative object/coordinate/list-reference estimate, not a JVM layout guarantee.
    static long estimatedBytes(BlockOutlineMeshCache.Mesh mesh) {
        return 64L + mesh.quads().size() * 192L + mesh.lines().size() * 80L;
    }

    public BlockOutlineMeshCache.Mesh getOrCreateMesh(Container source) {
        OutlineKey key = new OutlineKey(source.getId(), source.getGeometryRevision());
        BlockOutlineMeshCache.Mesh cached = meshes.get(key);
        if (cached != null) return cached;
        // 共享 builder 在版本号相同时会直接交还上一份网格，换容器前必须清掉。
        builder.clear();
        BlockOutlineMeshCache.Mesh mesh = builder.getOrCreateMesh(source.getBlocksView(), source.getGeometryRevision());
        builder.clear(); // Do not retain a second, unbudgeted reference to an oversized mesh.
        meshes.keySet().removeIf(old -> old.id().equals(key.id()));
        long bytes = estimatedBytes(mesh);
        if (bytes > budget) return mesh;
        long resident = meshes.values().stream().mapToLong(ContainerOutlineMeshCache::estimatedBytes).sum();
        var oldest = meshes.entrySet().iterator();
        while (oldest.hasNext() && (meshes.size() >= MAX_ENTRIES || resident + bytes > budget)) {
            resident -= estimatedBytes(oldest.next().getValue());
            oldest.remove();
        }
        meshes.put(key, mesh);
        return mesh;
    }

    public void clear() {
        meshes.clear();
        builder.clear();
    }

    private record OutlineKey(UUID id, long revision) {}
}
