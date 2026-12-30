package com.director.core.voxel;

import com.google.gson.Gson;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelGraphic.*;
import static com.director.core.voxel.VoxelLayers.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelLayersTest {
    private final Pose pose = new Pose(0,0,0,0,1);
    private VoxelStructure.State block(String id) { return new VoxelStructure.State("test:"+id,Map.of()); }
    private Mix mix(String id) { return new Mix(List.of(block(id)),null); }
    private final VoxelLayers layers = new VoxelLayers(Map.of(
            Slot.FRONT,mix("front"),Slot.BACK,mix("back"),Slot.SIDE,mix("side"),Slot.EDGE,mix("edge")),Axis.NONE);

    private VoxelGraphic text(int depth) {
        return new VoxelGraphic("A",2,4,"Aw==",depth,Material.WHITE,pose,pose,Anchor.CENTER,null,null,"Ag==");
    }

    @Test void frontPreviewMatchesTheLastLayerAtEveryDepth() {
        for (int depth : List.of(1,2,3,16)) {
            var base=text(depth);
            assertEquals(Material.WHITE,base.textFront(0,false));
            assertEquals(base.finish().edge(),base.textFront(1,true));
            var mixed=base.withPalette(List.of(block("a"),block("b")),List.of(2,3));
            assertEquals(mixed.fill(1),mixed.textFront(1,true));
            for (var graphic : List.of(base.withLayers(layers),mixed.withLayers(new VoxelLayers(Map.of(),Axis.Z)))) {
                var clip=new VoxelClip("test",0,1,graphic);
                for (int i=0;i<2;i++)
                    assertEquals(clip.layerMaterial(i,depth-1),graphic.textFront(i,i==1));
            }
        }
    }

    @Test void textUsesWholeBlocksForEachLayerAndPlacement() {
        var clip = new VoxelClip("text",0,1,text(3).withLayers(layers));
        assertEquals(block("back"),clip.layerMaterial(0,0));
        assertEquals(block("side"),clip.layerMaterial(0,1));
        assertEquals(block("front"),clip.layerMaterial(0,2));
        for (int z=0;z<3;z++) assertEquals(block("edge"),clip.layerMaterial(1,z));
        var raster = VoxelPlacement.raster(clip,0,true);
        assertEquals(Set.of(block("edge"),block("front"),block("back"),block("side")),new HashSet<>(raster.values()));
        clip.setGraphic(text(1).withLayers(layers));
        assertEquals(block("front"),clip.layerMaterial(0,0));
        assertEquals(block("edge"),clip.layerMaterial(1,0));
    }

    @Test void boxHasSeparateEdgesAndCoreAndCanRestoreBase() {
        var base = new VoxelGeometry(VoxelGeometry.Kind.BOX,3,3,3,1,1,1)
                .generate("box",Material.WHITE,pose,pose,Anchor.CENTER).withPalette(List.of(block("base")));
        var g = base.withLayers(layers);
        var gson = new Gson();
        var loaded = gson.fromJson(gson.toJson(g),VoxelGraphic.class);
        assertEquals(g,loaded);
        var clip = new VoxelClip("box",0,1,loaded);
        assertEquals(block("base"),clip.state(4,1));
        assertEquals(block("back"),clip.state(4,0));
        assertEquals(block("front"),clip.state(4,2));
        assertEquals(block("side"),clip.state(3,1));
        assertEquals(block("edge"),clip.state(0,1));
        assertEquals(base,loaded.withLayers(null));
        assertEquals(layers,loaded.withPoses(pose,pose).withAnchor(Anchor.BOTTOM).layers());
    }

    @Test void gradientsUseLocalEndpointsAndIgnoreWeights() {
        var g = text(3).withPalette(List.of(block("a"),block("b")),List.of(100,1))
                .withLayers(new VoxelLayers(Map.of(),Axis.Z));
        var clip = new VoxelClip("text",0,1,g);
        assertEquals(block("a"),clip.layerMaterial(0,0));
        assertEquals(block("b"),clip.layerMaterial(0,2));
        var middle = clip.layerMaterial(0,1);
        clip.setGraphic(g.withPoses(new Pose(10,20,30,90,2),pose));
        assertEquals(middle,clip.layerMaterial(0,1));
        clip.setGraphic(g.withLayers(new VoxelLayers(Map.of(),Axis.X)));
        assertEquals(block("a"),clip.layerMaterial(0,0));
        assertEquals(block("b"),clip.layerMaterial(1,0));
    }

    @Test void invalidMixesFailBeforePlayback() {
        assertThrows(IllegalArgumentException.class, () -> new Mix(List.of(),null));
        assertThrows(IllegalArgumentException.class, () -> new Mix(List.of(block("x")),List.of(0)));
        assertThrows(IllegalArgumentException.class, () -> new Mix(Collections.nCopies(65,block("x")),null));
    }

    @Test void radialReversesAndNoiseStaysLocalThroughSaveAndPlacement() {
        var blocks=List.of(block("a"),block("b"));
        var base=new VoxelGeometry(VoxelGeometry.Kind.BOX,5,5,5,1,1,1)
                .generate("box",Material.WHITE,pose,pose,Anchor.CENTER).withPalette(blocks);
        for (boolean reverse:List.of(false,true)) {
            var g=base.withLayers(new VoxelLayers(Map.of(),Axis.RADIAL,reverse,1,8));
            var clip=new VoxelClip("box",0,1,g);
            assertEquals(blocks.get(reverse?1:0),clip.state(12,2));
            assertEquals(blocks.get(reverse?0:1),clip.state(0,0));
        }
        var g=base.withLayers(new VoxelLayers(Map.of(),Axis.NOISE,false,42,2));
        var gson=new Gson();
        var loaded=gson.fromJson(gson.toJson(g),VoxelGraphic.class);
        assertEquals(g,loaded);
        assertEquals(g.structure(),base.withLayers(loaded.layers()).structure());
        assertNotEquals(g.structure(),base.withLayers(new VoxelLayers(Map.of(),Axis.NOISE,false,41,2)).structure());
        var clip=new VoxelClip("box",0,1,loaded);
        assertEquals(Set.copyOf(blocks),new HashSet<>(VoxelPlacement.raster(clip,0,true).values()));
        assertThrows(IllegalArgumentException.class,()->new VoxelPattern(Axis.NOISE,false,42,0));
    }

    @Test void imagePatternsKeepMaskAndReliefAndSurviveRoundTrip() {
        var bytes=java.nio.ByteBuffer.allocate(12).putInt(0xff000000).putInt(0).putInt(0xffffffff).array();
        var src=new VoxelImage.Source(3,1,Base64.getEncoder().encodeToString(bytes));
        var colors=List.of(new VoxelImage.Swatch(block("a"),0),new VoxelImage.Swatch(block("b"),0xffffff));
        var pattern=new VoxelPattern(Axis.Z,true,4,8);
        var g=src.generate("image",3,1,false,VoxelImage.Mode.RELIEF,4,1,1,pose,pose,Anchor.CENTER,colors,true,pattern);
        assertArrayEquals(new byte[]{1,1,0,0,0,4},g.image().data());
        assertFalse(g.image().dither());
        assertEquals(2,g.cells().cardinality());
        var gson=new Gson();
        assertEquals(g,gson.fromJson(gson.toJson(g),VoxelGraphic.class));
        var clip=new VoxelClip("image",0,1,g);
        assertEquals(block("b"),clip.pixel(0));
        assertEquals(block("a"),clip.pixel(2));
        assertEquals(5,VoxelPlacement.raster(clip,0,true).size());
    }
}
