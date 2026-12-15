package com.director.core.voxel;

import java.util.*;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelMorph.*;
import static com.director.core.voxel.VoxelGraphic.Material.WHITE;
import static org.junit.jupiter.api.Assertions.*;

class VoxelIndexTest {
    private static Cell cell(int x,int y,int z) {
        return new Cell(new Point(x,y,z),WHITE,WHITE,WHITE);
    }

    @Test void matchesOrderedBruteForceIncludingTies() {
        var random = new Random(134);
        for (int n : new int[]{0,1,17,150,700}) {
            var cells = new ArrayList<Cell>();
            for(int i=0;i<n;i++) cells.add(cell(random.nextInt(15),random.nextInt(15),random.nextInt(3)));
            var index = new VoxelIndex(cells);
            for(int i=0;i<n+1;i++) {
                var point = new Point(random.nextInt(20)-4,random.nextInt(20),random.nextInt(4));
                int best=-1;
                double min=Double.POSITIVE_INFINITY;
                for(int j=0;j<n;j++) {
                    var cell=cells.get(j);
                    if(cell==null) continue;
                    double d=point.distance(cell.center());
                    if(d<min) { best=j; min=d; }
                }
                assertEquals(best,index.take(point));
                if(best>=0) cells.set(best,null);
            }
        }
    }

    @Test void prunesDenseOffsetGrid() {
        var cells=new ArrayList<Cell>();
        for(int i=0;i<4096;i++) cells.add(cell(i%64,i/64,0));
        var index=new VoxelIndex(cells);
        for(int i=0;i<4096;i++) assertEquals(i,index.take(new Point(i%64+.25,i/64+.25,0)));
        System.out.println("4096-cell distances: "+index.visits());
        assertTrue(index.visits()<4096*40);
    }

    @Test void revealCullsOnlyCoveredFaces() {
        var bits = new BitSet();
        bits.set(0,16);
        var pose = new VoxelGraphic.Pose(0,0,0,0,1);
        var graphic = new VoxelGraphic("X",4,4,Base64.getEncoder().encodeToString(bits.toByteArray()),3,WHITE,pose,pose);
        var clip = new VoxelClip("grid",0,2,graphic);
        var phase = new VoxelEffects.Phase(VoxelEffects.Kind.SCAN,1,1,false);
        clip.setEffects(new VoxelEffects(phase,VoxelEffects.OFF,0));
        var frame=clip.effects().frame(clip,.5f);
        int faces=0;
        for(int i=0;i<16;i++) for(int z=0;z<3;z++)
            if(frame.sample(i,z)!=null) faces+=Integer.bitCount(frame.exposed(i,z));
        assertEquals(52,faces);
        assertEquals(2,frame.exposed(5,1));
    }
}
