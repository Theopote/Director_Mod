package com.director.core.voxel;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelGraphic.*;
import static com.director.core.voxel.VoxelGeometry.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelGeometryTest {
    private VoxelGraphic build(VoxelGeometry shape) {
        var pose = new Pose(0,64,0,0,1);
        return shape.generate("geometry",Material.RED,pose,pose,Anchor.CENTER);
    }

    @Test void allShapesRoundTripAndPlace() {
        var gson = new Gson();
        for (var kind : VoxelGeometry.Kind.values()) {
            var shape = VoxelGeometry.defaults(kind);
            var g = build(shape);
            assertEquals(g,gson.fromJson(gson.toJson(g),VoxelGraphic.class));
            assertEquals(shape,g.structure().geometry());
            assertEquals("minecraft:red_concrete",g.structure().palette().getFirst().id());
            var c = new VoxelClip("geometry",0,3,g);
            assertEquals(g.structure().cells().size(),VoxelPlacement.raster(c.snapshot(),1,true).size());
        }
    }

    @Test void taperedShapesAndShells() {
        assertEquals(6,build(new VoxelGeometry(CONE,1,2,1,1,1,1)).structure().cells().size());
        assertEquals(10,build(new VoxelGeometry(PYRAMID,1,2,1,1,1,1)).structure().cells().size());
        assertEquals(4,build(new VoxelGeometry(DISC,1,1,1,1,1,1,1)).structure().cells().size());
        assertEquals(98,build(new VoxelGeometry(BOX,5,5,5,1,1,1,1)).structure().cells().size());
        assertEquals(124,build(new VoxelGeometry(BOX,5,5,5,1,1,1,2)).structure().cells().size());
        assertEquals(6,build(new VoxelGeometry(SPHERE,1,1,1,1,1,1,1)).structure().cells().size());
        assertThrows(IllegalArgumentException.class,()->new VoxelGeometry(BOX,5,5,5,1,1,1,17));
    }

    @Test void volumesAndHoles() {
        assertEquals(12*12*8,build(VoxelGeometry.defaults(BOX)).structure().cells().size());
        assertEquals(7,build(new VoxelGeometry(SPHERE,1,1,1,1,1,1)).structure().cells().size());
        assertEquals(15,build(new VoxelGeometry(CYLINDER,1,3,1,1,1,1)).structure().cells().size());
        var ring = build(VoxelGeometry.defaults(RING));
        assertEquals(1,ring.height());
        assertTrue(ring.structure().cells().stream().noneMatch(c -> c.x()==6 && c.z()==6));
        assertEquals(12,build(VoxelGeometry.defaults(HELIX)).height());
    }

    @Test void rejectsOversizedOrInvalidShapes() {
        assertThrows(IllegalArgumentException.class,()-> build(new VoxelGeometry(BOX,64,64,64,1,1,1)));
        assertThrows(IllegalArgumentException.class,()-> new VoxelGeometry(RING,1,1,1,2,3,1));
    }
}
