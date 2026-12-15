package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.google.gson.Gson;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.director.core.voxel.VoxelEffects.*;

class VoxelEffectsTest {
    private VoxelClip clip(Kind kind) {
        var pose = new VoxelGraphic.Pose(0,0,0,0,1);
        var g = VoxelGraphic.create("AB",12,2,VoxelGraphic.Material.WHITE,pose,pose);
        var clip = new VoxelClip("title",2,6,g);
        clip.setEffects(new VoxelEffects(new Phase(kind,1,8,false),new Phase(kind,1,8,true),42));
        return clip;
    }

    @Test void scratchVectorNeverCarriesMotionBetweenCellsOrTimes() {
        var out = new org.joml.Vector3d();
        for (var kind : Kind.values()) {
            if (kind==Kind.NONE) continue;
            var c = clip(kind);
            for (float time : new float[]{2.55f,6,5.25f,2,2.9f}) {
                var frame = c.effects().frame(c,time);
                for (int i=c.nextCell(0);i>=0;i=c.nextCell(i+1)) {
                    out.set(Double.NaN);
                    var expected = frame.sample(i,1);
                    assertEquals(expected!=null,frame.sampleInto(i,1,out));
                    if (expected==null || expected==STILL) assertEquals(0,out.lengthSquared());
                    else assertEquals(expected,new Offset(out.x,out.y,out.z));
                }
            }
        }
    }

    @Test void typewriterKeepsEachCharacterTogether() {
        var c = clip(Kind.TYPE);
        var first = c.effects().frame(c,2.5f);
        var last = c.effects().frame(c,5.5f);
        var groups = new HashSet<Double>();
        for(int i=c.nextCell(0);i>=0;i=c.nextCell(i+1)) {
            groups.add(c.group(i));
            assertEquals(c.group(i)<.5,first.sample(i,0)!=null);
            assertEquals(first.sample(i,0),last.sample(i,1));
        }
        assertEquals(Set.of(.25,.75),groups);
        assertTrue(VoxelPlacement.raster(c,2,true).isEmpty());
        assertEquals(c.count(),VoxelPlacement.raster(c,4,true).size());
        assertEquals(VoxelPlacement.raster(c,2.5f,true),VoxelPlacement.raster(c,5.5f,true));
    }

    @Test void randomAccessAndCopyAreDeterministic() {
        for (Kind kind : Kind.values()) {
            if (kind==Kind.NONE) continue;
            var c = clip(kind);
            int i=c.nextCell(0);
            assertNull(c.effects().frame(c,2).sample(i,0));
            assertNull(c.effects().frame(c,6).sample(i,0));
            assertNull(c.effects().frame(c,3));
            var expected = VoxelPlacement.raster(c,2.62f,true);
            VoxelPlacement.raster(c,5.73f,true);
            assertEquals(expected,VoxelPlacement.raster(c.duplicateShallow(),2.62f,true));
            assertEquals(expected,VoxelPlacement.raster(c,2.62f,true));
        }
    }

    @Test void shortClipAndSplit() {
        var c = clip(Kind.SWIRL);
        c.setEndTime(3);
        assertTrue(c.effects().frame(c,2.25f).progress() == .5);
        assertTrue(c.effects().frame(c,2.75f).leaving());
        c.setEndTime(6);
        var model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("test",TrackType.VOXEL);
        model.addTrack(track);
        track.addClip(c);
        assertFalse(SplitClipCommand.canSplit(c,2.5f));
        var split = new SplitClipCommand(model,track,c,4);
        var state = c.snapshot();
        split.execute();
        assertEquals(OFF,c.effects().exit());
        assertEquals(OFF,((VoxelClip)split.rightClip()).effects().entrance());
        split.undo();
        assertTrue(c.hasSameStateAs(state));
    }

    @Test void projectRoundTrip() {
        var c = clip(Kind.BURST);
        var model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("test",TrackType.VOXEL);
        model.addTrack(track);
        track.addClip(c);
        var gson = new Gson();
        var json = gson.toJson(TimelineModelPersistence.toDTO(model,null));
        TimelineModelPersistence.fromDTO(gson.fromJson(json,TimelineModelPersistence.TimelineDTO.class),model,null);
        var loaded = (VoxelClip)model.getTracks().stream().filter(t->t.getType()==TrackType.VOXEL)
                .findFirst().orElseThrow().getClips().getFirst();
        assertEquals(c.effects(),loaded.effects());
        assertEquals(c.graphic().glyphs(),loaded.graphic().glyphs());
        assertEquals(VoxelPlacement.raster(c,2.4f,true),VoxelPlacement.raster(loaded,2.4f,true));
    }
}
