package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.google.gson.Gson;
import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelEffects.*;
import static com.director.core.voxel.VoxelGraphic.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelMorphTest {
    private final Pose a = new Pose(0,0,0,0,1);
    private final Pose b = new Pose(4,3,1,90,1);
    private final TimelineTrack track = new TimelineTrack("graphics",TrackType.VOXEL);
    private final VoxelClip source = new VoxelClip("first",0,3,create("ABC",12,1,Material.WHITE,a,a));
    private final VoxelClip target = new VoxelClip("second",3,6,create("Z",12,1,Material.RED,b,b));
    private final Phase dissolve = new Phase(Kind.DISSOLVE,1,5,false);

    VoxelMorphTest() {
        track.addClip(source);
        track.addClip(target);
        source.setEffects(new VoxelEffects(OFF,dissolve,1,Morph.MOVE,1));
        target.setEffects(new VoxelEffects(dissolve,OFF,1));
    }

    private VoxelGraphic image(int width) {
        var input = new BufferedImage(width,4,BufferedImage.TYPE_INT_RGB);
        return VoxelImage.Source.of(input).generate("pic",width,4,true,VoxelImage.Mode.FLAT,1,1,255,b,b,Anchor.BOTTOM);
    }

    @Test void unequalCountsAndAllCombinations() {
        var textA = source.graphic();
        var textB = target.graphic();
        for (var from : java.util.List.of(textA,image(1))) {
            for (var to : java.util.List.of(textB,image(5))) {
                source.setGraphic(from);
                target.setGraphic(to);
                var start = VoxelMorph.sample(source,2);
                var end = VoxelMorph.sample(source,3);
                assertEquals(source.count(),start.blocks().size());
                assertEquals(target.count(),end.blocks().size());
                assertEquals(from.from(),start.pose());
                assertEquals(to.from(),end.pose());
                assertEquals(VoxelPlacement.raster(target,3,false),VoxelPlacement.raster(source,3,false));
                var middle = VoxelMorph.sample(source,2.5f);
                assertEquals(Math.max(source.count(),target.count()),middle.blocks().size());
                VoxelMorph.sample(source,2.1f);
                assertEquals(middle,VoxelMorph.sample(source,2.5f));
            }
        }
    }

    @Test void invalidatesPairingAndRestoresNormalEffects() {
        assertNull(source.effects().frame(source,2.5f));
        assertNull(target.effects().frame(target,3.5f));
        var plan = source.planFor(target);
        assertSame(plan,source.planFor(target));
        target.setGraphic(image(3));
        assertNotSame(plan,source.planFor(target));
        target.setStartTime(3.1f);
        assertNull(VoxelMorph.sample(source,2.5f));
        assertNotNull(source.effects().frame(source,2.5f));
        assertNotNull(target.effects().frame(target,3.5f));
        target.setStartTime(2.9f);
        assertNull(VoxelMorph.target(source));
        target.setStartTime(3);
        assertSame(target,VoxelMorph.target(source));
        track.removeClip(target);
        assertNull(VoxelMorph.target(source));
    }

    @Test void exactMatchesStayInPlaceAndRemainderRebuilds() {
        source.setGraphic(image(3));
        target.setGraphic(image(5));
        source.setEffects(new VoxelEffects(OFF,OFF,1,Morph.REBUILD,1));
        var frame = VoxelMorph.sample(source,2.5f);
        assertEquals(12,frame.blocks().stream().filter(block -> block.size()==1).count());
        assertEquals(8,frame.blocks().stream().filter(block -> block.size()==.5).count());
    }

    @Test void splitAndStorage() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        model.addTrack(track);
        source.setEffects(new VoxelEffects(OFF,OFF,1,Morph.ARC,1));
        var expected = VoxelMorph.sample(source,2.5f);
        assertFalse(SplitClipCommand.canSplit(source,2.5f));
        var split = new SplitClipCommand(model,track,source,1);
        split.execute();
        assertEquals(expected,VoxelMorph.sample((VoxelClip)split.rightClip(),2.5f));
        split.undo();
        assertEquals(expected,VoxelMorph.sample(source,2.5f));
        var gson = new Gson();
        String json = gson.toJson(TimelineModelPersistence.toDTO(model,null));
        TimelineModelPersistence.fromDTO(gson.fromJson(json,TimelineModelPersistence.TimelineDTO.class),model,null);
        var loaded = model.getTracks().stream().filter(t->t.getType()==TrackType.VOXEL).findFirst().orElseThrow();
        assertEquals(expected,VoxelMorph.sample((VoxelClip)loaded.getClips().getFirst(),2.5f));
    }
}
