package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.AddTrackCommand;
import com.google.gson.Gson;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VoxelStructureTest {
    private final VoxelStructure.State oak = new VoxelStructure.State("minecraft:oak_log",Map.of("axis","x"));
    private final VoxelStructure.State stone = new VoxelStructure.State("minecraft:stone",Map.of());
    private final Map<BlockPos,VoxelStructure.State> source = new LinkedHashMap<>(Map.of(
            new BlockPos(-4,64,-21),stone, new BlockPos(-4,64,-20),oak,
            new BlockPos(-4,64,11),stone, new BlockPos(-2,65,-21),oak));

    private VoxelClip clip() { return new VoxelClip("structure",0,3,VoxelStructure.capture("structure",source)); }

    @Test void sparseRoundTripPreservesHolesAndStateAndDoesNotRetainSource() {
        var clip = clip();
        var expected = Map.copyOf(source);
        source.clear();
        assertEquals(4,clip.count());
        assertEquals(33,clip.graphic().depth());
        assertEquals(2,clip.graphic().structure().palette().size());
        assertEquals(expected,VoxelPlacement.raster(clip,0,false));
        assertEquals(expected,VoxelPlacement.raster(clip.duplicateShallow(),2,true));
        assertEquals(expected,VoxelPlacement.raster(clip.snapshot(),1,false));
        assertNull(clip.state(3,2));
        assertEquals(31,clip.structureFaces(3,0));
        assertEquals(47,clip.structureFaces(3,1));
    }

    @Test void cachedFacesRespectHolesAndAdjacentRowsAfterEdits() {
        var c = clip();
        for (int pass=0;pass<2;pass++) {
            var g = c.graphic();
            int index=0;
            for (var cell:g.structure().cells())
                assertEquals(c.structureFaces(cell.column(g.width(),g.height()),cell.z()), c.visibleFaces(index++));
            c.setGraphic(g.withAnchor(VoxelGraphic.Anchor.TOP));
        }
        c.setGraphic(VoxelStructure.capture("one",Map.of(BlockPos.ORIGIN,oak)));
        assertEquals(63,c.visibleFaces(0));
    }

    @Test void rejectsOverflowAndAmbiguousData() {
        assertThrows(IllegalArgumentException.class,()->VoxelStructure.capture("empty",Map.of()));
        assertThrows(IllegalArgumentException.class,()->VoxelStructure.capture("wide",Map.of(
                BlockPos.ORIGIN,stone,new BlockPos(256,1,0),oak)));
        var c = new VoxelStructure.Cell(0,0,0,0);
        assertThrows(IllegalArgumentException.class,()->new VoxelStructure(List.of(oak),List.of(c,c)));
        assertThrows(IllegalArgumentException.class,()->new VoxelStructure(List.of(oak),
                List.of(new VoxelStructure.Cell(1,1,1,1))));
    }

    @Test void storageAndTrackUndo() {
        var model = new TimelineModel(new TimelineViewportState(),false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("test",TrackType.VOXEL);
        var clip = clip();
        assertTrue(track.addClip(clip));
        var add = new AddTrackCommand(model,track);
        add.execute();
        add.undo();
        assertFalse(model.getTracks().contains(track));
        add.execute();
        var gson = new Gson();
        String json = gson.toJson(TimelineModelPersistence.toDTO(model,null));
        TimelineModelPersistence.fromDTO(gson.fromJson(json,TimelineModelPersistence.TimelineDTO.class),model,null);
        var loaded = (VoxelClip)model.getTracks().getFirst().getClips().getFirst();
        assertEquals(clip.graphic(),loaded.graphic());
        assertEquals(source,VoxelPlacement.raster(loaded,1,false));
    }

    @Test void changesAnchorAndMovesAllLayers() {
        var clip = clip();
        var g = clip.graphic();
        var a = g.from();
        var pose = new VoxelGraphic.Pose(a.x()+10,a.y(),a.z(),0,1);
        clip.setGraphic(g.withAnchor(VoxelGraphic.Anchor.CENTER).withPoses(pose,pose));
        var placed = VoxelPlacement.raster(clip,1,false);
        source.forEach((pos,state) -> assertEquals(state,placed.get(pos.add(10,-1,0))));
    }

    @Test void animationAndMorphUseActualCells() {
        var track = new TimelineTrack("test",TrackType.VOXEL);
        var clip = clip();
        var p = clip.graphic().from();
        var text = new VoxelClip("text",3,6,VoxelGraphic.create("T",8,1,VoxelGraphic.Material.BLUE,p,p));
        track.addClip(clip);
        track.addClip(text);
        clip.setEffects(new VoxelEffects(new VoxelEffects.Phase(VoxelEffects.Kind.GROW,1,1,false),
                VoxelEffects.OFF,1,VoxelEffects.Morph.MOVE,1));
        assertEquals(3,VoxelPlacement.raster(clip,.5f,false).size());
        assertEquals(source,VoxelPlacement.raster(clip,2,false));
        assertEquals(source.size(),VoxelMorph.sample(clip,2).blocks().size());
        assertEquals(VoxelPlacement.raster(text,3,false),VoxelPlacement.raster(clip,3,false));
    }
}
