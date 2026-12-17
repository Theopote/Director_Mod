package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelGraphic.*;
import static com.director.core.voxel.VoxelEffects.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelPaintTest {
    private final Pose pose = new Pose(0,0,0,0,1);
    private final VoxelGraphic box = new VoxelGeometry(VoxelGeometry.Kind.BOX,4,2,2,1,1,1)
            .generate("Box",Material.RED,pose,pose,Anchor.BOTTOM);
    private final VoxelClip clip = new VoxelClip("A",0,4,box);

    private VoxelEffects effects(VoxelPaint.Mode mode) {
        return new VoxelEffects(OFF,OFF,42,Morph.OFF,1,new VoxelPaint(mode,Material.BLUE,2,0));
    }

    @Test void randomAccessSnapshotsAndPresetRoundTrip() {
        for (var mode : java.util.EnumSet.range(VoxelPaint.Mode.RISE,VoxelPaint.Mode.CYCLE)) {
            var effects = effects(mode);
            clip.setEffects(effects);
            var gson = new Gson();
            assertEquals(effects,gson.fromJson(gson.toJson(effects),VoxelEffects.class));
            assertEquals(effects.paint(),VoxelPreset.TITLE.apply(effects).paint());
            var halfway = VoxelPlacement.raster(clip,.75f,true);
            assertFalse(VoxelPlacement.raster(clip,0,true).containsValue(Material.BLUE));
            float peak = mode==VoxelPaint.Mode.CYCLE ? 1 : 2;
            assertEquals(16,VoxelPlacement.raster(clip,peak,true).values().stream().filter(m->m==Material.BLUE).count());
            assertEquals(halfway,VoxelPlacement.raster(clip.snapshot(),.75f,true));
        }
        assertEquals(VoxelPlacement.raster(clip,0,true),VoxelPlacement.raster(clip,2,true));
    }

    @Test void sequencesWaveDirectionsAndPhaseAreStable() {
        var colors = java.util.List.of(Material.BLUE,Material.GOLD_BLOCK,Material.RED,Material.LIME);
        var seq = new VoxelPaint(VoxelPaint.Mode.SEQUENCE,Material.WHITE,2,0,colors,null);
        for (int i=0;i<4;i++) assertEquals(colors.get(i),seq.sample(box,i*.5,0).at(3,1));
        for (var axis : VoxelPaint.Axis.values()) {
            var wave = new VoxelPaint(VoxelPaint.Mode.WAVE,Material.WHITE,2,0,colors,axis);
            var gson = new Gson();
            assertEquals(wave,gson.fromJson(gson.toJson(wave),VoxelPaint.class));
            var reversed = new VoxelPaint(wave.mode(),wave.target(),2,0,colors,
                    VoxelPaint.Axis.values()[axis.ordinal()^1]);
            assertEquals(wave.sample(box,.1,0).at(0,0),reversed.sample(box,.1,0).at(7,1));
            assertEquals(wave.sample(box,1.25,0).at(3,1),wave.shifted(1).sample(box,.25,0).at(3,1));
            clip.setEffects(new VoxelEffects(OFF,OFF,1,Morph.OFF,1,wave));
            var grid = VoxelPlacement.raster(clip,0,true);
            assertEquals(grid,VoxelPlacement.raster(clip.snapshot(),2,true));
            assertTrue(grid.values().stream().distinct().count()>1);
        }
        assertThrows(IllegalArgumentException.class,()->new VoxelPaint(seq.mode(),seq.target(),1,0,
                java.util.List.of(Material.WHITE),null));
    }

    @Test void pulseAndRainbowLoop() {
        for (var mode : java.util.List.of(VoxelPaint.Mode.FLASH,VoxelPaint.Mode.BREATH)) {
            clip.setEffects(effects(mode));
            assertEquals(VoxelPlacement.raster(clip,0,true),VoxelPlacement.raster(clip,2,true));
            assertTrue(VoxelPlacement.raster(clip,1,true).values().stream().allMatch(m->m==Material.BLUE));
        }
        clip.setEffects(effects(VoxelPaint.Mode.RAINBOW));
        assertNotEquals(VoxelPlacement.raster(clip,0,true),VoxelPlacement.raster(clip,.5f,true));
        assertEquals(VoxelPlacement.raster(clip,0,true),VoxelPlacement.raster(clip,2,true));
    }

    @Test void splitPreservesPaintPhase() {
        var model = new TimelineModel(new TimelineViewportState(),false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("v",TrackType.VOXEL);
        model.addTrack(track);
        track.addClip(clip);
        clip.setEffects(effects(VoxelPaint.Mode.SCAN));
        var expected = VoxelPlacement.raster(clip,1.5f,true);
        assertEquals(12,expected.values().stream().filter(m->m==Material.BLUE).count());
        var split = new SplitClipCommand(model,track,clip,1);
        split.execute();
        assertEquals(expected,VoxelPlacement.raster((VoxelClip)track.getClips().getLast(),1.5f,true));
        split.undo();
        assertEquals(expected,VoxelPlacement.raster(clip,1.5f,true));
        split.execute();
        assertEquals(expected,VoxelPlacement.raster((VoxelClip)split.rightClip(),1.5f,true));
    }

    @Test void paintedFrameCacheTracksBothClipsAndDraft() {
        var track = new TimelineTrack("v",TrackType.VOXEL);
        var next = new VoxelClip("next",4,8,box);
        track.addClip(clip);
        track.addClip(next);
        var base = new VoxelEffects(OFF,OFF,42,Morph.MOVE,1,effects(VoxelPaint.Mode.SCAN).paint());
        clip.setEffects(base);
        var frame = VoxelMorph.sample(clip,3.25f);
        assertSame(frame,VoxelMorph.sample(clip,3.25f));
        var alternative = new VoxelEffects(OFF,OFF,42,Morph.MOVE,1,null);
        assertNotEquals(frame,VoxelMorph.sample(clip,3.25f,alternative));
        assertEquals(frame,VoxelMorph.sample(clip,3.25f));
        var before = VoxelMorph.sample(clip,3.75f);
        next.setEffects(effects(VoxelPaint.Mode.WAVE));
        var after = VoxelMorph.sample(clip,3.75f);
        assertNotEquals(before,after);
        assertSame(after,VoxelMorph.sample(clip,3.75f));
        next.setEffects(VoxelEffects.NONE);
        assertEquals(before,VoxelMorph.sample(clip,3.75f));
    }

    @Test void legacyPaintAndGeometryWithoutNewFieldsStillLoad() {
        var gson = new Gson();
        var legacy = gson.toJsonTree(effects(VoxelPaint.Mode.SCAN)).getAsJsonObject();
        var paint = legacy.getAsJsonObject("paint");
        assertFalse(paint.has("sequence"));
        assertFalse(paint.has("axis"));
        assertEquals(effects(VoxelPaint.Mode.SCAN),gson.fromJson(legacy,VoxelEffects.class));
        legacy.remove("paint");
        assertNull(gson.fromJson(legacy,VoxelEffects.class).paint());
        var saved = gson.toJsonTree(box).getAsJsonObject();
        var structure = saved.getAsJsonObject("structure");
        structure.getAsJsonObject("geometry").remove("wall");
        assertEquals(box,gson.fromJson(saved,VoxelGraphic.class));
        structure.remove("geometry");
        assertNull(gson.fromJson(saved,VoxelGraphic.class).structure().geometry());
    }

    @Test void morphStartsWithPaintedText() {
        var track = new TimelineTrack("v",TrackType.VOXEL);
        var text = new VoxelClip("T",0,4,create("T",12,2,Material.WHITE,pose,pose));
        track.addClip(text);
        track.addClip(new VoxelClip("B",4,8,box));
        text.setEffects(new VoxelEffects(OFF,OFF,1,Morph.MOVE,1,effects(VoxelPaint.Mode.RISE).paint()));
        var cells = VoxelMorph.sample(text,3).blocks();
        assertFalse(cells.isEmpty());
        assertTrue(cells.stream().allMatch(c->c.surface().front()==Material.BLUE));
    }
}
