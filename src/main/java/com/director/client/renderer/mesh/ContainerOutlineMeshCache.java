package com.director.client.renderer.mesh;

import com.director.core.container.Container;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** 按容器和几何版本保留少量轮廓网格，来回点选时不再重建。 */
public final class ContainerOutlineMeshCache {
    private static final int MAX_ENTRIES = 8;
    private final BlockOutlineMeshCache builder = new BlockOutlineMeshCache();
    private final Map<OutlineKey, BlockOutlineMeshCache.Mesh> meshes = new LinkedHashMap<>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<OutlineKey, BlockOutlineMeshCache.Mesh> eldest) {
            return size() > MAX_ENTRIES;
        }
    };

    public BlockOutlineMeshCache.Mesh getOrCreateMesh(Container source) {
        OutlineKey key = new OutlineKey(source.getId(), source.getGeometryRevision());
        BlockOutlineMeshCache.Mesh cached = meshes.get(key);
        if (cached != null) return cached;
        // 共享 builder 在版本号相同时会直接交还上一份网格，换容器前必须清掉。
        builder.clear();
        BlockOutlineMeshCache.Mesh mesh = builder.getOrCreateMesh(source.getBlocksView(), source.getGeometryRevision());
        meshes.put(key, mesh);
        return mesh;
    }

    public void clear() {
        meshes.clear();
        builder.clear();
    }

    private record OutlineKey(UUID id, long revision) {}
}
