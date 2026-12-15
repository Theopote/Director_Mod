package com.director.client.renderer;

import com.director.core.voxel.VoxelStructure.Cell;
import org.joml.FrustumIntersection;
import java.util.*;

/** Local coordinates keep the partition valid across rigid motion and uniform scaling. */
final class VoxelSections<T> {
    /** Centre and size are in the same local space as the current view. Allow model overhang. */
    static boolean visibleCell(FrustumIntersection view, double x, double y, double z, double size) {
        if (view==null) return true;
        double r = 1.5*size + .001;
        return view.testAab((float)(x-r),(float)(y-r),(float)(z-r),
                (float)(x+r),(float)(y+r),(float)(z+r));
    }

    record Entry<T>(Cell cell, T geometry) {}

    static final class Section<T> {
        private int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        private int x1, y1, z1;
        final List<Entry<T>> entries = new ArrayList<>();

        private void add(Cell cell, T geometry) {
            x0 = Math.min(x0,cell.x());
            y0 = Math.min(y0,cell.y());
            z0 = Math.min(z0,cell.z());
            x1 = Math.max(x1,cell.x()+1);
            y1 = Math.max(y1,cell.y()+1);
            z1 = Math.max(z1,cell.z()+1);
            entries.add(new Entry<>(cell,geometry));
        }

        boolean visible(FrustumIntersection view) {
            return view == null || view.testAab(x0-1,y0-1,z0-1,x1+1,y1+1,z1+1);
        }
    }

    // Each axis of a structure spans at most 256 cells.
    private final Map<Integer,Section<T>> groups = new LinkedHashMap<>();

    void add(Cell cell, T geometry) {
        int key = ((cell.x() >> 4) << 8) | ((cell.y() >> 4) << 4) | (cell.z() >> 4);
        groups.computeIfAbsent(key, ignored -> new Section<>()).add(cell,geometry);
    }

    Collection<Section<T>> sections() { return groups.values(); }
}
