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

    @Test void largeBuildingRoundTripsWithoutIncreasingWorldEditBudget() {
        var blocks = new HashMap<BlockPos,VoxelStructure.State>();
        for (int x=0; x<128; x++)
            for (int y=0; y<128; y++) blocks.put(new BlockPos(x,y,0),stone);
        var shape = VoxelStructure.capture("large",blocks);
        var gson = new Gson();
        var loaded = gson.fromJson(gson.toJson(shape),VoxelGraphic.class);
        assertEquals(shape,loaded);
        var large = new VoxelClip("large",0,3,loaded);
        assertEquals(16384,large.snapshot().count());
        assertEquals(4096,VoxelGraphic.LIMIT);
        assertThrows(IllegalArgumentException.class,() -> VoxelPlacement.raster(large,1,true));
        blocks.put(new BlockPos(0,0,1),stone);
        assertThrows(IllegalArgumentException.class,() -> VoxelStructure.capture("over",blocks));
    }

    @Test void cachedFacesMatchVisibleNeighboursDuringRevealAndExit() {
        var blocks = new HashMap<BlockPos,VoxelStructure.State>();
        for (int x=0;x<4;x++) for (int y=0;y<3;y++) for (int z=0;z<3;z++)
            if (x!=1 || y!=1 || z!=1) blocks.put(new BlockPos(x,y,z),stone);
        var g = VoxelStructure.capture("shell",blocks);
        var c = new VoxelClip("shell",0,3,g);
        var directions = List.of(net.minecraft.util.math.Direction.WEST,net.minecraft.util.math.Direction.EAST,
                net.minecraft.util.math.Direction.UP,net.minecraft.util.math.Direction.DOWN,
                net.minecraft.util.math.Direction.NORTH,net.minecraft.util.math.Direction.SOUTH);
        for (var kind : List.of(VoxelEffects.Kind.SCAN,VoxelEffects.Kind.GROW,
                VoxelEffects.Kind.DISSOLVE,VoxelEffects.Kind.TYPE)) {
            c.setEffects(new VoxelEffects(new VoxelEffects.Phase(kind,1,1,false),
                    new VoxelEffects.Phase(kind,1,1,true),42));
            for (float t : new float[]{.5f,2.4f,.95f}) {
                var frame = c.effects().frame(c,t);
                var visible = VoxelPlacement.raster(c,t,true);
                int index = 0;
                for (var cell : g.structure().cells()) {
                    int cached = c.visibleFaces(index++);
                    var pos = new BlockPos(cell.x(),cell.y(),cell.z());
                    if (!visible.containsKey(pos)) continue;
                    int expected = 0;
                    for (int bit=0; bit<6; bit++)
                        if (!visible.containsKey(pos.offset(directions.get(bit)))) expected |= 1<<bit;
                    assertEquals(expected,frame.exposed(cell.column(g.width(),g.height()),cell.z(),cached));
                }
            }
        }
    }

    @Test void placementYawMatchesPreviewNorthVector() {
        var north = net.minecraft.util.math.Direction.NORTH;
        for (int yaw=-720; yaw<=720; yaw+=90) {
            var expected = new org.joml.Vector3d(0,0,-1).rotateY(Math.toRadians(yaw));
            var actual = VoxelPlacement.horizontalRotation(yaw).rotate(north);
            assertEquals(expected.x,actual.getOffsetX(),1e-6);
            assertEquals(expected.z,actual.getOffsetZ(),1e-6);
        }
        assertEquals(north,VoxelPlacement.horizontalRotation(-44).rotate(north));
        assertEquals(net.minecraft.util.math.Direction.EAST,VoxelPlacement.horizontalRotation(-46).rotate(north));
    }

    @Test void mixedStructureKeepsPropertiesAndRevealsScanBoundary() {
        var stairs = new VoxelStructure.State("minecraft:oak_stairs", Map.of("facing","north",
                "half","top","shape","inner_left","waterlogged","false"));
        var glass = new VoxelStructure.State("minecraft:blue_stained_glass",Map.of());
        var blocks = Map.of(BlockPos.ORIGIN,stairs,BlockPos.ORIGIN.east(),glass);
        var clip = new VoxelClip("mixed",0,3,VoxelStructure.capture("mixed",blocks)).snapshot();
        assertEquals(blocks,VoxelPlacement.raster(clip,1,false));
        assertEquals(stairs,clip.state(0,0));
        assertEquals(glass,clip.state(1,0));
        clip.setEffects(new VoxelEffects(new VoxelEffects.Phase(VoxelEffects.Kind.SCAN,1,1,false),
                VoxelEffects.OFF,1,VoxelEffects.Morph.MOVE,1));
        var frame = clip.effects().frame(clip,.5f);
        assertNotNull(frame.sample(0,0));
        assertNull(frame.sample(1,0));
        assertEquals(63,frame.exposed(0,0));
    }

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

    @Test void frameIndicesFollowReplacedStructuresAndPreserveSparseGaps() {
        var c=clip();
        for (var shape:List.of(c.graphic(),VoxelStructure.capture("single",Map.of(BlockPos.ORIGIN,stone)))) {
            c.setGraphic(shape);
            var frame=new VoxelEffects.Frame(c,new VoxelEffects.Phase(VoxelEffects.Kind.SCAN,1,0,false),1,false,0);
            int index=0;
            for (var cell:shape.structure().cells()) {
                int i=cell.column(shape.width(),shape.height());
                assertEquals(index,c.cellIndex(i,cell.z()));
                assertEquals(shape.structure().palette().get(cell.material()),c.state(i,cell.z()));
                assertEquals(c.structureFaces(i,cell.z()),frame.exposed(i,cell.z(),c.visibleFaces(index)));
                index++;
            }
            assertEquals(-1,c.cellIndex(-1,0));
            assertEquals(-1,c.cellIndex(0,VoxelStructure.SPAN));
            assertEquals(-1,c.cellIndex(0,2));
            assertNull(c.state(0,2));
        }
        var pose=new VoxelGraphic.Pose(0,0,0,0,1);
        c.setGraphic(VoxelGraphic.create("X",8,1,VoxelGraphic.Material.WHITE,pose,pose));
        assertEquals(-1,c.cellIndex(0,0));
        assertNull(c.state(0,0));
    }
}
