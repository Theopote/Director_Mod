package com.director.core.voxel;

import java.util.*;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.director.core.voxel.VoxelGraphic.*;

class VoxelPlacementTest {
    private VoxelClip sample(float yaw, float scale) {
        var pose = new Pose(-2,3,5.5,yaw,scale);
        var bits = new BitSet();
        bits.set(0);
        bits.set(6);
        bits.set(7);
        var graphic = new VoxelGraphic("L",2,4,Base64.getEncoder().encodeToString(bits.toByteArray()),
                1,Material.WHITE,pose,pose);
        return new VoxelClip("L",0,2,graphic);
    }

    @Test void gridCoordinatesUseBottomCentreAndFlipImageRows() {
        var grid = VoxelPlacement.raster(sample(0,1),1,false);
        assertEquals(Set.of(new BlockPos(-3,6,5),new BlockPos(-3,3,5),new BlockPos(-2,3,5)),grid.keySet());
    }

    @Test void scalingRotationAndSamplingBudget() {
        assertEquals(3,VoxelPlacement.raster(sample(90,.125f),1,true).size());
        assertEquals(3,VoxelPlacement.raster(sample(360,1),1,false).size());
        assertEquals(24,VoxelPlacement.raster(sample(0,2),1,false).size());
        assertTrue(VoxelPlacement.raster(sample(0,.125f),1,false).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> VoxelPlacement.raster(sample(0,64),1,false));
    }

    @Test void reliefUsesPerPixelDepthAndMaterial() {
        var image = new java.awt.image.BufferedImage(2,1,java.awt.image.BufferedImage.TYPE_INT_RGB);
        image.setRGB(1,0,0xffffff);
        var pose = new Pose(0,0,0,0,1);
        var g = VoxelImage.Source.of(image).generate("relief",2,1,true,VoxelImage.Mode.RELIEF,4,
                1,255,pose,pose,Anchor.BOTTOM);
        var grid = VoxelPlacement.raster(new VoxelClip("relief",0,2,g),1,false);
        assertEquals(5,grid.size());
        assertEquals(1,Collections.frequency(grid.values(),Material.BLACK));
        assertEquals(4,Collections.frequency(grid.values(),Material.WHITE));
    }
}
