package com.director.core.voxel;

import com.director.core.voxel.VoxelGraphic.*;
import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.*;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static com.director.timeline.model.TimelineInterpolation.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelTransformChannelsTest {
    private final Pose start=new Pose(0,0,0,0,1);
    private final Pose end=new Pose(10,20,-10,180,3,45,-90,4,5);
    private final VoxelGraphic shape=new VoxelGraphic("X",1,4,"AQ==",1,Material.WHITE,start,end,Anchor.CUSTOM)
            .withPivot(new Pivot(.25f,3,.75f));
    private final TimelineModel model=new TimelineModel(new TimelineViewportState());
    private final TimelineTrack track=new TimelineTrack("graphics",TrackType.VOXEL);
    private final VoxelClip clip=new VoxelClip("X",0,10,shape);

    VoxelTransformChannelsTest() {
        model.setSuppressPersistenceWrites(true);
        model.addTrack(track);
        assertTrue(track.addClip(clip));
        var first=new VoxelKeyframe(0,start);
        first.setInterpolation(SMOOTH);
        first.setChannels(new VoxelChannels(VoxelChannels.DEFAULT,new VoxelChannels.Curve(STEP,0,1),
                new VoxelChannels.Curve(SMOOTH,0,1)));
        clip.addKeyframe(first);
        var rotation=new VoxelKeyframe(4,new Pose(99,99,99,90,9));
        rotation.setChannels(new VoxelChannels(null,VoxelChannels.DEFAULT,null));
        clip.addKeyframe(rotation);
    }

    @Test void sparseChannelsAndHistory() {
        assertEquals(3.52,clip.sample(4).x(),1e-9);
        assertEquals(0,clip.sample(3.99f).yaw());
        assertEquals(90,clip.sample(4).yaw());
        assertEquals(135,clip.sample(7).yaw());
        assertEquals(2.5f,clip.sample(5).scaleY());
        assertEquals(3,clip.sample(5).scaleZ());
        var key=(VoxelKeyframe)clip.findKeyframeAt(4,0);
        var edit=new EditVoxelKeyCommand(model,clip,key,key.value(),LINEAR,VoxelChannels.ALL);
        edit.execute();
        assertEquals(99,clip.sample(4).x());
        edit.undo();
        assertEquals(3.52,clip.sample(4).x(),1e-9);
        var asset=VoxelAsset.capture(clip,VoxelAsset.Kind.ANIMATION,"moves");
        var restored=asset.instantiate(1,start,false);
        assertEquals(clip.sample(3),restored.sample(4));
        assertEquals(clip.sample(6),restored.sample(7));
    }

    private void same(Pose a,Pose b) {
        assertEquals(a.x(),b.x(),1e-9);
        assertEquals(a.y(),b.y(),1e-9);
        assertEquals(a.z(),b.z(),1e-9);
        assertEquals(a.yaw(),b.yaw(),.0001);
        assertEquals(a.pitch(),b.pitch(),.0001);
        assertEquals(a.roll(),b.roll(),.0001);
        assertEquals(a.scale(),b.scale(),.00001);
        assertEquals(a.scaleY(),b.scaleY(),.00001);
        assertEquals(a.scaleZ(),b.scaleZ(),.00001);
    }

    @Test void repeatedCutsAtAndBetweenKeysSurviveSaveUndoAndRedo() {
        var source=clip.snapshot();
        var split=new SplitClipCommand(model,track,clip,2);
        for (int attempt=0;attempt<2;attempt++) {
            split.execute();
            var middle=(VoxelClip)split.rightClip();
            var again=new SplitClipCommand(model,track,middle,4);
            again.execute();
            var right=(VoxelClip)again.rightClip();
            var third=new SplitClipCommand(model,track,right,7);
            third.execute();
            var gson=new Gson();
            var restored=new TimelineModel(new TimelineViewportState());
            restored.setSuppressPersistenceWrites(true);
            var json=gson.toJson(TimelineModelPersistence.toDTO(model,null));
            TimelineModelPersistence.fromDTO(gson.fromJson(json,TimelineModelPersistence.TimelineDTO.class),restored,null);
            var saved=restored.getTracks().stream().filter(t->t.getType()==TrackType.VOXEL).findFirst().orElseThrow();
            assertEquals(4,saved.getClips().size());
            for (int i=0;i<1000;i++) {
                float time=i*.01f;
                var part=(VoxelClip)saved.getClips().stream().filter(k->k.containsTime(time)).findFirst().orElseThrow();
                assertEquals(shape.pivot(),part.graphic().pivot());
                same(source.sample(time),part.sample(time));
            }
            third.undo();
            again.undo();
            split.undo();
            assertTrue(clip.hasSameStateAs(source));
        }
    }

    @Test void longThinStructuresOnlyScanTheirTransformedBounds() {
        var bar=new VoxelGeometry(VoxelGeometry.Kind.BOX,1,10,1,1,1,1)
                .generate("bar",Material.WHITE,start,start,Anchor.CUSTOM).withPivot(new Pivot(.375f,2.25f,-.5f));
        for (int yaw:new int[]{0,90,180,270})
            for (int pitch:new int[]{0,90})
                for (int roll:new int[]{0,90}) {
                    var p=VoxelGrid.WORLD.snap(bar,new Pose(10,20,30,yaw,64,pitch,roll,1,1));
                    assertEquals(p,VoxelGrid.WORLD.snap(bar,p));
                    var fixed=new VoxelClip("bar",0,1,bar.withPoses(p,p));
                    assertEquals(640,VoxelPlacement.raster(fixed,0,false).size());
                }
    }

    @Test void gizmoInsertionDoesNotInterruptOtherCurves() {
        var before=clip.snapshot();
        var p=clip.sample(3);
        var rotated=new Pose(p.x(),p.y(),p.z(),17,p.scale(),p.pitch(),p.roll(),p.scaleY(),p.scaleZ());
        var command=com.director.client.gizmo.VoxelGizmo.edit(model,clip,3,rotated);
        command.execute();
        assertEquals(rotated,clip.sample(3));
        for (int i=0;i<100;i++) {
            float t=i*.1f;
            assertEquals(before.sample(t).x(),clip.sample(t).x());
            assertEquals(before.sample(t).scaleY(),clip.sample(t).scaleY());
        }
        command.undo();
        assertTrue(clip.hasSameStateAs(before));
    }

    @Test void keyGizmoRestoresOnlyTheEditedGroup() {
        var p=clip.sample(4);
        var moved=new Pose(p.x()+1,p.y(),p.z(),p.yaw(),p.scale(),p.pitch(),p.roll(),p.scaleY(),p.scaleZ());
        var command=com.director.client.gizmo.VoxelGizmo.edit(model,clip,4,moved);
        command.execute();
        var key=(VoxelKeyframe)clip.findKeyframeAt(4,0);
        assertNotNull(key.channels().position());
        assertNull(key.channels().scale());
        assertEquals(moved,clip.sample(4));
        command.undo();
        assertNull(key.channels().position());
        assertEquals(p,clip.sample(4));
    }

    @Test void rotatedGridPlacementMatchesIndependentAxesAndPivot() {
        for (int yaw:new int[]{0,90,180,270}) {
            var p=VoxelGrid.WORLD.snap(shape,new Pose(0,0,0,yaw,2,0,0,3,4));
            assertTrue(VoxelGrid.aligned(shape,p));
            var fixed=new VoxelClip("X",0,1,shape.withPoses(p,p));
            assertEquals(24,VoxelPlacement.raster(fixed,0,false).size());
            var unit=VoxelGrid.align(shape,p,true);
            fixed.setGraphic(shape.withPoses(unit,unit));
            assertEquals(1,VoxelPlacement.raster(fixed,0,true).size());
        }
    }
}
