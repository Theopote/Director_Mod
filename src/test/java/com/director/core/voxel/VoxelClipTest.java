package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VoxelClipTest {
    private final VoxelGraphic.Pose a = new VoxelGraphic.Pose(0, 1, 2, 0, .125f);
    private final VoxelGraphic.Pose b = new VoxelGraphic.Pose(4, 3, 0, 360, 1);
    private VoxelGraphic text(String value) {
        return VoxelGraphic.create(value, 12, 2, VoxelGraphic.Material.CYAN, a, b);
    }
    private TimelineModel model() {
        var model = new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    @Test void bitmapUsesTopRowFirstAndExtrudes() {
        var g = text("T");
        var clip = new VoxelClip("T", 1, 3, g);
        var bits = g.cells();
        assertTrue(bits.get(0, g.width()).cardinality() > bits.get(11*g.width(), 12*g.width()).cardinality());
        assertEquals(bits.cardinality()*2, clip.count());
        bits.clear();
        assertTrue(clip.count() > 0);
        assertEquals(a, clip.sample(0));
        assertEquals(b, clip.sample(3));
        assertEquals(180, clip.sample(2).yaw());
        assertEquals(2, clip.sample(2).x());
    }

    @Test void invalidOrOversizeInputRejected() {
        assertThrows(IllegalArgumentException.class, () -> text("  "));
        assertThrows(IllegalArgumentException.class, () -> text("x".repeat(65)));
        assertThrows(IllegalArgumentException.class, () -> VoxelGraphic.create("W", 64, 16, VoxelGraphic.Material.RED, a, b));
        assertThrows(IllegalArgumentException.class, () -> new VoxelGraphic("T",1,4,"/w==",1,VoxelGraphic.Material.RED,a,b));
        assertThrows(IllegalArgumentException.class, () -> new VoxelGraphic.Pose(Double.NaN,1,2,0,1));
    }

    @Test void historyAndTrackBoundaries() {
        var model = model();
        var track = new TimelineTrack("Graphics", TrackType.VOXEL);
        model.addTrack(track);
        var clip = new VoxelClip("Director", 1, 3, text("Director"));
        assertFalse(new TimelineTrack("Blocks", TrackType.CONTAINER).canAddClip(clip));
        assertFalse(track.canAddClip(new TimelineClip("x",1,2,0)));
        assertTrue(track.addClip(clip));
        var snapshot = clip.snapshot();
        var copy = clip.duplicateShallow();
        var edit = new StateChangeCommand(model, "edit", () -> clip.restoreStateFrom(snapshot),
                () -> clip.setGraphic(text("A")));
        edit.execute();
        assertFalse(clip.hasSameStateAs(snapshot));
        assertEquals("Director", copy.graphic().text());
        edit.undo();
        assertTrue(clip.hasSameStateAs(snapshot));
    }

    @Test void splitPreservesMotionAndUndoRedo() {
        var model = model();
        var track = new TimelineTrack("Graphics", TrackType.VOXEL);
        model.addTrack(track);
        var clip = new VoxelClip("Director", 1, 5, text("Director"));
        var add = new com.director.ui.timeline.commands.InsertClipCommand(model, track, clip, ignored -> {});
        add.execute();
        assertTrue(track.getClips().contains(clip));
        add.undo();
        assertTrue(track.getClips().isEmpty());
        add.execute();
        var original = clip.snapshot();
        var split = new com.director.ui.timeline.commands.SplitClipCommand(model, track, clip, 2);
        for (int i = 0; i < 2; i++) {
            split.execute();
            var right = assertInstanceOf(VoxelClip.class, split.rightClip());
            assertEquals(original.sample(1.5f), clip.sample(1.5f));
            assertEquals(clip.sample(2), right.sample(2));
            assertEquals(original.sample(4), right.sample(4));
            split.undo();
            assertTrue(clip.hasSameStateAs(original));
        }
    }

    @Test void legacyGraphicAndAnchorOffsets() {
        var gson = new Gson();
        var json = gson.toJsonTree(text("T")).getAsJsonObject();
        json.remove("anchor");
        for (String name : new String[]{"from","to"}) {
            json.getAsJsonObject(name).remove("pitch");
            json.getAsJsonObject(name).remove("roll");
        }
        var legacy = gson.fromJson(json, VoxelGraphic.class);
        assertEquals(text("T"), legacy);
        assertEquals(0, legacy.offsetY());
        assertEquals(-6, legacy.withAnchor(VoxelGraphic.Anchor.CENTER).offsetY());
        assertEquals(-12, legacy.withAnchor(VoxelGraphic.Anchor.TOP).offsetY());
        assertEquals(0, legacy.withAnchor(VoxelGraphic.Anchor.LEFT).offsetX());
        assertEquals(-legacy.width(), legacy.withAnchor(VoxelGraphic.Anchor.RIGHT).offsetX());
    }

    @Test void outgoingModesAndCopy() {
        var clip = new VoxelClip("T", 0, 6, text("T"));
        var first = new VoxelKeyframe(1, a);
        var next = new VoxelKeyframe(5, new VoxelGraphic.Pose(4,3,0,360,1,90,-90));
        clip.addKeyframe(next);
        clip.addKeyframe(first);
        assertEquals(1, clip.sample(2).x());
        assertEquals(45, clip.sample(3).pitch());
        assertEquals(-45, clip.sample(3).roll());
        first.setInterpolation(TimelineInterpolation.SMOOTH);
        assertEquals(.625, clip.sample(2).x());
        assertFalse(com.director.ui.timeline.commands.SplitClipCommand.canSplit(clip, 2));
        first.setInterpolation(TimelineInterpolation.STEP);
        assertEquals(a, clip.sample(4.9f));
        assertEquals(next.value(), clip.sample(5));
        var copy = clip.duplicateShallow();
        first.setValue(b);
        assertEquals(a, copy.sample(2));
        assertEquals(b, clip.sample(2));
    }

    @Test void editingSurvivesDeleteUndo() {
        var model = model();
        var track = new TimelineTrack("Graphics", TrackType.VOXEL);
        model.addTrack(track);
        var clip = new VoxelClip("T", 0, 4, text("T"));
        track.addClip(clip);
        var add = new com.director.ui.timeline.commands.AddKeyframeCommand(model, clip, 2);
        var middle = clip.sample(2);
        add.execute();
        var key = (VoxelKeyframe)clip.findKeyframeAt(2,0);
        var edit = new com.director.ui.timeline.commands.EditVoxelKeyCommand(model,clip,key,b,TimelineInterpolation.STEP);
        edit.execute();
        var remove = new com.director.ui.timeline.commands.RemoveClipKeyframeCommand(model,track,clip,key);
        remove.execute();
        assertEquals(middle, clip.sample(2));
        remove.undo();
        assertEquals(b, clip.sample(2));
        edit.undo();
        assertEquals(middle, clip.sample(2));
        add.undo();
        assertTrue(clip.getClipKeyframes().isEmpty());
        add.execute();
        edit.execute();
        assertEquals(b, clip.sample(2));
    }

    @Test void projectRoundTrip() {
        var model = model();
        var track = new TimelineTrack("Graphics", TrackType.VOXEL);
        model.addTrack(track);
        var g = text("Director").withAnchor(VoxelGraphic.Anchor.TOP);
        var clip = new VoxelClip("Title", 2, 4, g);
        assertTrue(track.addClip(clip));
        var key = new VoxelKeyframe(3, new VoxelGraphic.Pose(1,2,3,45,2,30,15));
        key.setInterpolation(TimelineInterpolation.SMOOTH);
        clip.addKeyframe(key);
        var gson = new Gson();
        var restored = model();
        var json = gson.toJson(TimelineModelPersistence.toDTO(model, null));
        TimelineModelPersistence.fromDTO(gson.fromJson(json, TimelineModelPersistence.TimelineDTO.class), restored, null);
        var saved = restored.getTracks().stream().filter(t -> t.getType() == TrackType.VOXEL).findFirst().orElseThrow();
        var loaded = assertInstanceOf(VoxelClip.class, saved.getClips().getFirst());
        assertEquals(g, loaded.graphic());
        assertEquals(clip.sample(3), loaded.sample(3));
        assertEquals(clip.sample(3.25f), loaded.sample(3.25f));
    }
}
