package com.director.client.renderer;

import com.director.core.voxel.VoxelGraphic;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static net.minecraft.util.math.Direction.*;

class VoxelLightingTest implements VoxelLighting.Grid {
    private BlockPos last;
    private int ambient;

    @Override public int packed(BlockPos pos) {
        last=pos.toImmutable();
        return ambient;
    }

    @Override public float brightness(Direction side,boolean shaded) {
        if (!shaded) return .95f;
        return switch (side) {
            case UP -> 1;
            case DOWN -> .5f;
            case EAST, WEST -> .6f;
            default -> .8f;
        };
    }

    @Test void darknessSkyAndEmissionAreIndependent() {
        var light=new VoxelLighting(this,new VoxelGraphic.Pose(0,0,0,0,1));
        light.center(.5,.5,.5,1);
        assertEquals(0,light.light(UP,0));
        assertEquals(240,light.light(UP,15));
        ambient=0x00a00083;
        assertEquals(ambient,light.light(UP,3));
        assertEquals(0x00a000f0,light.light(UP,15));
        ambient=0x00f00000;
        assertEquals(ambient,light.light(UP,0));
    }

    @Test void faceSamplesFollowWorldPoseAndCellSize() {
        var light=new VoxelLighting(this,new VoxelGraphic.Pose(-4.5,67.5,3.5,90,2));
        light.center(0,0,0,1);
        light.light(SOUTH,0);
        assertEquals(new BlockPos(-4,67,3),last);
        light.light(NORTH,0);
        assertEquals(new BlockPos(-6,67,3),last);
        assertEquals(.6f,light.shade(SOUTH,true),1e-5);
        assertEquals(.95f,light.shade(SOUTH,false));
        light.center(0,1,0,.125);
        light.light(NORTH,0);
        assertEquals(new BlockPos(-5,69,3),last);
    }

    @Test void anchorDepthAndAnimationOffsetMatchDrawingCoordinates() {
        var pose=new VoxelGraphic.Pose(100,64,-99,0,1);
        var g=VoxelGraphic.create("A",12,4,VoxelGraphic.Material.WHITE,pose,pose).withAnchor(VoxelGraphic.Anchor.LEFT);
        var light=new VoxelLighting(this,pose);
        light.cell(g,0,0,0);
        light.light(NORTH,0);
        assertEquals(new BlockPos(100,58,-102),last);
        light.cell(g,1.25,2,3);
        light.light(SOUTH,0);
        assertEquals(new BlockPos(101,60,-97),last);
    }

    @Test void shadeTracksPitchAndRollWithoutAxisSnapping() {
        var light=new VoxelLighting(this,new VoxelGraphic.Pose(0,0,0,0,1,90,0));
        assertEquals(.5f,light.shade(SOUTH,true),1e-5);
        light=new VoxelLighting(this,new VoxelGraphic.Pose(0,0,0,0,1,0,45));
        assertEquals(.8f,light.shade(UP,true),1e-5);
    }
}
