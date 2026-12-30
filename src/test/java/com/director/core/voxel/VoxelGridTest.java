package com.director.core.voxel;

import com.director.core.voxel.VoxelGraphic.Pose;
import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import org.joml.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VoxelGridTest {
    final Pose p=new Pose(-13.2,64.25,17.1,82,.125f,5,176);
    final VoxelGraphic g=VoxelGraphic.create("T",12,3,VoxelGraphic.Material.WHITE,p,p);

    @Test void allAnchorsAndAxesPlaceOneBlockPerCell() {
        for (var anchor:VoxelGraphic.Anchor.values()) for (int yaw:new int[]{0,90,-90,180})
            for (int pitch:new int[]{0,90}) for (int roll:new int[]{0,-90}) {
                var graphic=g.withAnchor(anchor);
                var a=VoxelGrid.WORLD.snap(graphic,new Pose(-13.2,64.25,17.1,yaw,.125f,pitch,roll));
                assertEquals(a,VoxelGrid.WORLD.snap(graphic,a));
                var o=new Vector3d(graphic.offsetX(),graphic.offsetY(),-1.5)
                        .rotate(new Quaterniond().rotationYXZ(java.lang.Math.toRadians(yaw),java.lang.Math.toRadians(pitch),java.lang.Math.toRadians(roll)))
                        .add(a.x(),a.y(),a.z());
                for (double v:new double[]{o.x,o.y,o.z}) assertEquals(java.lang.Math.rint(v),v,1e-7);
                var clip=new VoxelClip("T",0,5,graphic.withPoses(a,a));
                assertEquals(clip.count(),VoxelPlacement.raster(clip,1,false).size());
            }
    }

    @Test void updatingAnAssetCompensatesDepthOnKeysAndUndoRestoresThem() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        model.setSuppressPersistenceWrites(true);
        var track=new TimelineTrack("test",TrackType.VOXEL);
        model.addTrack(track);
        var start=VoxelGrid.WORLD.snap(g,new Pose(1,3,2,0,1));
        var clip=new VoxelClip("T",0,5,g.withPoses(start,start));
        clip.setGrid(VoxelGrid.WORLD);
        clip.addKeyframe(new VoxelKeyframe(2,start));
        track.addClip(clip);
        var other=VoxelGraphic.create("T",12,2,VoxelGraphic.Material.WHITE,start,start);
        var asset=VoxelAsset.capture(new VoxelClip("T",0,5,other),VoxelAsset.Kind.GRAPHIC,"new");
        var edit=com.director.ui.voxel.VoxelEdits.change(model,"change",java.util.List.of(asset),
                java.util.List.of(clip),asset,true);
        edit.execute();
        assertTrue(VoxelGrid.aligned(other,clip.sample(2)));
        assertNotEquals(start,clip.sample(2));
        edit.undo();
        assertEquals(start,clip.sample(2));
        assertEquals(g.depth(),clip.graphic().depth());
    }

    @Test void fractionalStepsAndIntegerScales() {
        assertSame(p,VoxelGrid.FREE.snap(g,p));
        var step=new VoxelGrid(VoxelGrid.Mode.STEP,.25f,15,.125f,false);
        assertEquals(new Pose(-13.25,64.25,17,75,.125f,0,180),step.snap(g,p));
        var large=VoxelGrid.WORLD.snap(g,new Pose(1.2,5.7,8.4,10,2.1f));
        assertEquals(new Pose(1,6,8,0,2),large);
        assertEquals(1,VoxelGrid.align(g,large,true).scale());
    }

    @Test void projectAndTemplatesRememberGridAndPlaybackStaysSmooth() {
        var a=VoxelGrid.WORLD.snap(g,p);
        var z=new Pose(a.x()+1,a.y(),a.z(),a.yaw(),1,a.pitch(),a.roll());
        var clip=new VoxelClip("T",1,3,g.withPoses(a,z));
        clip.setGrid(VoxelGrid.WORLD);
        assertEquals(a.x()+.5,clip.sample(2).x());
        assertEquals(VoxelGrid.WORLD,clip.snapshot().grid());
        var asset=VoxelAsset.capture(clip,VoxelAsset.Kind.ANIMATION,"T");
        var inserted=asset.instantiate(5,p,false);
        assertEquals(VoxelGrid.WORLD,inserted.grid());
        assertTrue(VoxelGrid.aligned(g,inserted.graphic().from()));
        var model=new TimelineModel(new TimelineViewportState(),false);
        model.setSuppressPersistenceWrites(true);
        var track=new TimelineTrack("T",TrackType.VOXEL);
        track.addClip(clip);
        model.addTrack(track);
        model.setVoxelAssets(java.util.List.of(asset));
        var json=TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model,null));
        var loaded=TimelineModelPersistence.decodeToStagingStrict(TimelineModelPersistence.fromJson(json));
        assertEquals(VoxelGrid.WORLD,loaded.getVoxelAssets().getFirst().grid());
        assertEquals(VoxelGrid.WORLD,com.director.ui.voxel.VoxelEdits.scene(loaded).getFirst().grid());
    }
}
