package com.director.client.renderer;

import com.director.core.voxel.VoxelStructure.Cell;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelSectionsTest {
    private static Set<Integer> visible(VoxelSections<Integer> mesh, Matrix4f transform) {
        var view = transform == null ? null : new FrustumIntersection(transform);
        var seen = new HashSet<Integer>();
        for (var section : mesh.sections()) {
            if (!section.visible(view)) continue;
            for (var entry : section.entries) assertTrue(seen.add(entry.geometry()));
        }
        return seen;
    }

    @Test void dynamicBoundsFollowMovedCentreAndMorphScale() {
        var view = new FrustumIntersection(new Matrix4f().translate(-32,0,0));
        assertFalse(VoxelSections.visibleCell(view,0,0,0,1));
        assertTrue(VoxelSections.visibleCell(view,32,0,0,1));
        assertTrue(VoxelSections.visibleCell(view,34,0,0,1));
        assertFalse(VoxelSections.visibleCell(view,34,0,0,.1));
        assertTrue(VoxelSections.visibleCell(null,1000,0,0,1));
    }

    @Test void partitionsLargePlaneWithoutDroppingOrDuplicatingEntries() {
        var mesh = new VoxelSections<Integer>();
        for (int x=0; x<128; x++)
            for (int y=0; y<128; y++)
                mesh.add(new Cell(x,y,0,0),x*128+y);
        assertEquals(64,mesh.sections().size());
        assertEquals(16384,visible(mesh,null).size());
        var view = new Matrix4f().ortho(2,14,2,14,-10,10);
        assertEquals(256,visible(mesh,view).size());
        assertEquals(0,visible(mesh,view.translate(200,0,0)).size());
    }

    @Test void localBoundsTrackTransformedCameraAndKeepProtrudingModels() {
        var mesh = new VoxelSections<Integer>();
        mesh.add(new Cell(0,0,0,0),0);
        mesh.add(new Cell(32,0,0,0),1);
        mesh.add(new Cell(0,32,0,0),2);
        mesh.add(new Cell(0,0,32,0),3);
        assertEquals(4,mesh.sections().size());
        assertEquals(Set.of(0),visible(mesh,new Matrix4f().translate(1.5f,0,0)));
        var rotated = new Matrix4f().translate(0,0,64).rotateY((float)Math.PI/2).scale(2);
        assertEquals(Set.of(1),visible(mesh,rotated));
    }

    @Test void allSectionKeysAreDistinctAcrossFullSpan() {
        var mesh = new VoxelSections<Integer>();
        for (int i=0; i<4096; i++)
            mesh.add(new Cell(i>>8<<4,(i>>4&15)<<4,(i&15)<<4,0),i);
        assertEquals(4096,mesh.sections().size());
    }
}
