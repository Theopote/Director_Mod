package com.director.core.voxel;

import com.director.core.voxel.VoxelGeometry.Kind;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelGeometry.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelGeometryParameterTest {
    private static List<VoxelStructure.Cell> cells(Kind kind,int... p) {
        var pose=new VoxelGraphic.Pose(0,0,0,0,1);
        var shape=new VoxelGeometry(kind,p[0],p[1],p[2],p[3],p[4],p[5],p[6]);
        return shape.generate("shape",VoxelGraphic.Material.WHITE,pose,pose,VoxelGraphic.Anchor.CENTER)
                .structure().cells();
    }

    @Test void eachVisibleDimensionChangesOccupiedCells() {
        for (var kind:Kind.values()) {
            int[] defaults={12,12,8,6,1,2,0};
            var baseline=cells(kind,defaults);
            boolean curve=kind==RING || kind==HELIX;
            boolean[] visible={kind==BOX,kind!=SPHERE && kind!=RING && kind!=DISC,
                    kind==BOX,kind!=BOX,curve,kind==HELIX,!curve};
            for (int axis=0;axis<visible.length;axis++) {
                if (!visible[axis]) continue;
                var edited=defaults.clone();
                edited[axis]++;
                var changed=cells(kind,edited);
                assertNotEquals(baseline,changed,kind+" field "+axis);
                if (axis==6) {
                    edited[axis]++;
                    assertTrue(cells(kind,edited).size()>changed.size(),kind.name());
                }
            }
        }
    }
}
