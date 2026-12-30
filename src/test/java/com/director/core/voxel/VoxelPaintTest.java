package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.google.gson.Gson;
import java.util.List;
import java.util.Map;
import com.director.core.voxel.VoxelLayers.Slot;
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

    @Test void localPaintRestoresBaseInsteadOfLeakingGlobalDuringPause() {
        var text = new VoxelGraphic("T",2,4,"Aw==",3,Material.WHITE,pose,pose,Anchor.CENTER,null,null,"Ag==");
        var title = new VoxelClip("T",0,5,text);
        var overall = new VoxelPaint(VoxelPaint.Mode.SCAN,Material.BLUE,1,0);
        var front = new VoxelPaint(VoxelPaint.Mode.FLASH,Material.RED,2,0);
        var edge = new VoxelPaint(VoxelPaint.Mode.FLASH,Material.YELLOW,4,0);
        var effects = new VoxelEffects(OFF,OFF,1,Morph.OFF,1,overall,Map.of(Slot.FRONT,front,Slot.EDGE,edge));
        title.setEffects(effects);
        var frame = effects.paintAt(title,1.5f);
        assertEquals(Material.RED,frame.at(0,2));
        assertEquals(Material.BLUE,frame.at(0,0));
        assertNull(frame.at(1,2));
        var before = VoxelPlacement.raster(title,1.5f,true);
        assertTrue(before.containsValue(Material.WHITE));
        assertTrue(before.containsValue(Material.RED));
        assertTrue(before.containsValue(Material.BLUE));
        var later = effects.paintAt(title,2.5f);
        assertNull(later.at(0,2));
        assertEquals(Material.YELLOW,later.at(1,2));
        assertEquals(before,VoxelPlacement.raster(title.snapshot(),1.5f,true));
        assertEquals(effects.layerPaints(),VoxelPreset.TITLE.apply(effects).layerPaints());
    }

    @Test void sweepTravelsAndClearsInBothDirections() {
        var target = new VoxelStructure.State("minecraft:oak_log",Map.of("axis","x"));
        for (var axis : List.of(VoxelPaint.Axis.X,VoxelPaint.Axis.NEG_X)) {
            var sweep = new VoxelPaint(VoxelPaint.Mode.SWEEP,Material.WHITE,1,0,null,axis,List.of(target));
            int first = axis==VoxelPaint.Axis.X ? 0 : 3;
            assertNull(sweep.sample(box,0,0).at(first,0));
            assertEquals(target,sweep.sample(box,.2,0).at(first,0));
            assertNull(sweep.sample(box,.8,0).at(first,0));
            assertEquals(target,sweep.sample(box,.8,0).at(3-first,0));
            assertNull(sweep.sample(box,1,0).at(3-first,0));
        }
    }

    @Test void geometrySequenceSurvivesSplitSaveAndUndoWithoutGlobalPaint() {
        var red = new VoxelStructure.State("test:red",Map.of());
        var blue = new VoxelStructure.State("test:blue",Map.of());
        var cycle = new VoxelPaint(VoxelPaint.Mode.SEQUENCE,Material.WHITE,2,0,null,null,List.of(red,blue));
        var effects = new VoxelEffects(OFF,OFF,1,Morph.OFF,1,null,Map.of(Slot.FRONT,cycle));
        var gson = new Gson();
        clip.setEffects(gson.fromJson(gson.toJson(effects),VoxelEffects.class));
        var expected = VoxelPlacement.raster(clip,1.5f,true);
        assertEquals(8,expected.values().stream().filter(blue::equals).count());
        var model = new TimelineModel(new TimelineViewportState(),false);
        model.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("v",TrackType.VOXEL);
        model.addTrack(track);
        track.addClip(clip);
        var split = new SplitClipCommand(model,track,clip,1);
        split.execute();
        assertEquals(expected,VoxelPlacement.raster((VoxelClip)split.rightClip(),1.5f,true));
        assertTrue(VoxelPlacement.raster(clip,.5f,true).containsValue(red));
        split.undo();
        assertEquals(effects,clip.effects());
    }

    @Test void finiteLoopsDelayOnceAndRestoreAtExactBoundary() {
        var wave = new VoxelPaint(VoxelPaint.Mode.SEQUENCE,Material.BLUE,2,0,List.of(Material.RED,Material.BLUE),
                null,null,new VoxelPaint.Timing(2,.5f,2,15,VoxelPaint.Easing.LINEAR));
        assertNull(wave.sample(box,.49,1).at(0,0));
        assertEquals(Material.RED,wave.sample(box,.5,1).at(0,0));
        assertEquals(Material.BLUE,wave.sample(box,1,1).at(0,0));
        assertEquals(Material.RED,wave.sample(box,1.5,1).at(0,0));
        assertEquals(Material.BLUE,wave.sample(box,2.49,1).at(0,0));
        assertNull(wave.sample(box,2.5,1).at(0,0));
        for (double t : new double[]{.25,.5,1,2.49,2.5,10})
            assertEquals(wave.sample(box,t,1),wave.shifted(.25).sample(box,t-.25,1));
    }

    @Test void singleDirectionHoldsFinalStateAndRespectsCurves() {
        for (var ease : VoxelPaint.Easing.values()) {
            var paint = new VoxelPaint(VoxelPaint.Mode.SCAN,Material.BLUE,1,0,null,null,null,
                    new VoxelPaint.Timing(1,0,2,15,ease));
            assertEquals(ease.apply(.25),paint.sample(box,.25,1).progress());
            assertNull(paint.sample(box,1,1).at(0,0));
            assertEquals(Material.BLUE,paint.sample(box,2,1).at(3,0));
            assertEquals(Material.BLUE,paint.sample(box,100,1).at(3,0));
        }
        assertThrows(IllegalArgumentException.class,()->new VoxelPaint.Timing(Float.NaN,0,0,15,VoxelPaint.Easing.IN));
        assertThrows(IllegalArgumentException.class,()->new VoxelPaint.Timing(1,0,-1,15,VoxelPaint.Easing.IN));
    }

    @Test void sweepWidthAndPresetsRoundTrip(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var wide = new VoxelPaint(VoxelPaint.Mode.SWEEP,Material.BLUE,1,0,null,null,null,
                new VoxelPaint.Timing(1,0,0,100,VoxelPaint.Easing.LINEAR));
        assertEquals(Material.BLUE,wide.sample(box,.5,1).at(0,0));
        assertNull(VoxelPaintPreset.GOLD_SWEEP.paint().sample(box,1,1).at(0,0));
        var path = dir.resolve("presets.json");
        var library = new VoxelPresetLibrary(path);
        for (var preset : VoxelPaintPreset.values()) {
            var value = new VoxelEffects(OFF,OFF,1,Morph.OFF,1,wide,Map.of(Slot.EDGE,preset.paint()));
            library.save(preset.name(),value);
        }
        assertEquals(library.entries(),new VoxelPresetLibrary(path).entries());
    }

    @Test void inactiveLayersSkipDynamicRenderingButStillMaskGlobalPaint() {
        var delayed = new VoxelPaint(VoxelPaint.Mode.SEQUENCE,Material.RED,2,0,List.of(Material.RED,Material.WHITE),
                null,null,new VoxelPaint.Timing(1,1,1,15,VoxelPaint.Easing.LINEAR));
        var local = new VoxelEffects(OFF,OFF,1,Morph.OFF,1,null,Map.of(Slot.FRONT,delayed));
        assertNull(local.paintAt(clip,.5f));
        assertEquals(Material.RED,local.paintAt(clip,1).at(0,1));
        assertNull(local.paintAt(clip,3));
        var combined = new VoxelEffects(OFF,OFF,1,Morph.OFF,1,
                new VoxelPaint(VoxelPaint.Mode.SCAN,Material.BLUE,.25f,0),local.layerPaints());
        for (float time : new float[]{.5f,3}) {
            var frame = combined.paintAt(clip,time);
            assertNull(frame.at(0,1));
            assertEquals(Material.BLUE,frame.at(0,0));
        }
        assertEquals(Material.RED,combined.paintAt(clip,1).at(0,1));
    }
}
