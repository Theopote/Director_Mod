package com.director.core.voxel;

import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import java.nio.file.*;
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
}
