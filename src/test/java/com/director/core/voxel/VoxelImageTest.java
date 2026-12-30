package com.director.core.voxel;

import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.director.core.voxel.VoxelGraphic.*;
import static com.director.core.voxel.VoxelImage.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelImageTest {
    private final Pose a = new Pose(0,0,0,0,1);
    private VoxelGraphic graphic(Source src, Mode mode, int threshold, int palette) {
        return src.generate("image",src.width(),src.height(),true,mode,4,threshold,palette,a,a,Anchor.CENTER);
    }

    @Test void importAndRestoreWithoutSourceFile(@TempDir Path dir) throws Exception {
        for (String format : new String[]{"png","jpg"}) {
            var input = new BufferedImage(3,2,BufferedImage.TYPE_INT_RGB);
            input.setRGB(0,0,0xffffff);
            var path = dir.resolve("test."+format);
            assertTrue(ImageIO.write(input,format,path.toFile()));
            var graphic = graphic(read(path), Mode.FLAT, 0, 65535);
            Files.delete(path);
            var gson = new Gson();
            var loaded = gson.fromJson(gson.toJson(graphic),VoxelGraphic.class);
            assertEquals(graphic,loaded);
            assertEquals(6,new VoxelClip("test",0,1,loaded).count());
            assertEquals(1,loaded.depth());
            assertEquals(loaded.image(),loaded.withPoses(a,a).image());
        }
    }

    @Test void reliefCullsSharedFacesOnly() {
        var input = new BufferedImage(2,1,BufferedImage.TYPE_INT_RGB);
        input.setRGB(1,0,0xffffff);
        var clip = new VoxelClip("test",0,1,graphic(Source.of(input),Mode.RELIEF,1,255));
        assertEquals(5,clip.count());
        assertEquals(Material.BLACK,clip.pixel(0));
        assertEquals(Material.WHITE,clip.pixel(1));
        assertEquals(0,clip.sides(1,0)&1);
        assertEquals(1,clip.sides(1,1)&1);
    }

    @Test void alphaAndRestrictedPalette() {
        var input = new BufferedImage(3,1,BufferedImage.TYPE_INT_ARGB);
        input.setRGB(1,0,0x7fffffff);
        input.setRGB(2,0,0x80ffffff);
        var source = Source.of(input);
        var clip = new VoxelClip("test",0,1,graphic(source,Mode.EXTRUDE,128,4));
        assertEquals(4,clip.count());
        assertEquals(2,clip.nextCell(0));
        assertEquals(Material.RED,clip.pixel(2));
        assertEquals(2,graphic(source,Mode.FLAT,0,255).cells().cardinality());
        assertThrows(IllegalArgumentException.class,()->graphic(source,Mode.FLAT,255,255));
        assertThrows(IllegalArgumentException.class,()->graphic(source,Mode.FLAT,0,0));
    }

    @Test void sparsePixelsSurviveDownsamplingAndProjectSave() {
        var input = new BufferedImage(16,16,BufferedImage.TYPE_INT_ARGB);
        input.setRGB(0,0,0xffffffff);
        var g = Source.of(input).generate("logo",1,1,true,Mode.FLAT,1,1,255,a,a,Anchor.CENTER);
        var viewport = new com.director.timeline.model.TimelineViewportState();
        var model = new com.director.timeline.model.TimelineModel(viewport);
        model.setSuppressPersistenceWrites(true);
        var track = new com.director.timeline.model.TimelineTrack("image",com.director.timeline.model.TrackType.VOXEL);
        model.addTrack(track);
        assertTrue(track.addClip(new VoxelClip("logo",0,2,g)));
        var gson = new Gson();
        var json = gson.toJson(com.director.timeline.persistence.TimelineModelPersistence.toDTO(model,null));
        var dto = gson.fromJson(json,com.director.timeline.persistence.TimelineModelPersistence.TimelineDTO.class);
        com.director.timeline.persistence.TimelineModelPersistence.fromDTO(dto,model,null);
        var clip = model.getTracks().stream().flatMap(t -> t.getClips().stream())
                .filter(VoxelClip.class::isInstance).map(VoxelClip.class::cast).findFirst().orElseThrow();
        assertEquals(g,clip.graphic());
        assertEquals(Material.WHITE,clip.pixel(0));
    }

    @Test void rejectOversizeAndInvalidData(@TempDir Path dir) throws Exception {
        var src = Source.of(new BufferedImage(64,64,BufferedImage.TYPE_INT_RGB));
        assertThrows(IllegalArgumentException.class,()->graphic(src,Mode.EXTRUDE,1,255));
        assertEquals(4096,graphic(src,Mode.RELIEF,1,255).cells().cardinality());
        var invalid = Files.writeString(dir.resolve("test.png"),"bad");
        assertThrows(java.io.IOException.class,()->read(invalid));
    }

    @Test void customPaletteSurvivesSaveAndPlacementBeyondBitMask() {
        var input = new BufferedImage(3,1,BufferedImage.TYPE_INT_ARGB);
        input.setRGB(0,0,0xff020202);
        input.setRGB(1,0,0xfffefefe);
        var colors = new ArrayList<Swatch>();
        for (int i=0;i<64;i++) colors.add(new Swatch(
                new VoxelStructure.State("test:block_"+i, Map.of()), i==63 ? 0xffffff : 0));
        var first = colors.getFirst().block();
        var last = colors.getLast().block();
        var g = Source.of(input).generate("test",3,1,true,Mode.RELIEF,3,1,1,a,a,Anchor.CENTER,colors);
        colors.clear();
        var gson = new Gson();
        var restored = gson.fromJson(gson.toJson(g),VoxelGraphic.class);
        assertEquals(g,restored);
        var clip = new VoxelClip("test",0,1,restored);
        assertEquals(first,clip.pixel(0));
        assertEquals(last,clip.pixel(1));
        assertEquals(0,clip.layers(2));
        assertEquals(0xffffff,restored.image().previewColor(63));
        assertEquals(Set.of(first,last),new HashSet<>(VoxelPlacement.raster(clip,0,true).values()));
    }

    @Test void rejectOutOfRangeImagePalette() {
        var src = Source.of(new BufferedImage(1,1,BufferedImage.TYPE_INT_RGB));
        var color = new Swatch(new VoxelStructure.State("minecraft:stone",Map.of()),0);
        assertThrows(IllegalArgumentException.class, () -> src.generate("test",1,1,true,Mode.FLAT,
                1,1,1,a,a,Anchor.CENTER,Collections.nCopies(65,color)));
        var image = new VoxelImage(src,Mode.FLAT,1,1,true,
                Base64.getEncoder().encodeToString(new byte[]{1,1}),List.of(color),false);
        assertThrows(IllegalArgumentException.class, () -> image.validate(1,1,1,BitSet.valueOf(new long[]{1})));
    }

    @Test void ditherPreservesReliefAndStopsAtTransparentGaps() {
        var input = new BufferedImage(5,1,BufferedImage.TYPE_INT_ARGB);
        for (int x : new int[]{0,1,3,4}) input.setRGB(x,0,0xff777777);
        var colors = List.of(new Swatch(new VoxelStructure.State("test:black",Map.of()),0),
                new Swatch(new VoxelStructure.State("test:white",Map.of()),0xffffff));
        var src = Source.of(input);
        var plain = src.generate("test",5,1,true,Mode.RELIEF,5,1,1,a,a,Anchor.CENTER,colors);
        var mixed = src.generate("test",5,1,true,Mode.RELIEF,5,1,1,a,a,Anchor.CENTER,colors,true);
        assertArrayEquals(new int[]{12,0},plain.image().usage());
        assertArrayEquals(new int[]{6,6},mixed.image().usage());
        assertArrayEquals(new byte[]{0,3,1,3,0,0,0,3,1,3},mixed.image().data());
        assertEquals(plain.cells(),mixed.cells());
        var gson = new Gson();
        assertEquals(mixed,gson.fromJson(gson.toJson(mixed),VoxelGraphic.class));
    }

    @Test void ditherRespectsBuiltInSubsetOnNarrowImages() {
        var src = Source.of(new BufferedImage(1,4,BufferedImage.TYPE_INT_RGB));
        var g = src.generate("test",1,4,true,Mode.EXTRUDE,2,0,4,a,a,Anchor.CENTER,List.of(),true);
        assertEquals(8,g.image().usage()[2]);
        assertEquals(8,Arrays.stream(g.image().usage()).sum());
    }

    @Test void paintOnlyFacesRespectReliefDepthOnBothEndpoints() {
        var bytes=java.nio.ByteBuffer.allocate(8).putInt(0xff000000).putInt(0xffffffff).array();
        var g=graphic(new Source(2,1,Base64.getEncoder().encodeToString(bytes)),Mode.RELIEF,1,1);
        var clip=new VoxelClip("relief",0,1,g);
        for (boolean leaving:List.of(false,true)) {
            var frame=new VoxelEffects.Frame(clip,new VoxelEffects.Phase(VoxelEffects.Kind.SCAN,1,0,false),
                    leaving ? 0 : 1,leaving,0);
            assertEquals(63-2,frame.exposed(0,0));
            assertEquals(2|4|8|16,frame.exposed(1,0));
            assertEquals(1|2|4|8,frame.exposed(1,1));
            assertEquals(1|2|4|8|32,frame.exposed(1,3));
        }
    }
}
