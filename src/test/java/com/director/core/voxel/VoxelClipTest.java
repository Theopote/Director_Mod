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

    @Test void projectRoundTrip() {
        var model = model();
        var track = new TimelineTrack("Graphics", TrackType.VOXEL);
        model.addTrack(track);
        var g = text("Director");
        assertTrue(track.addClip(new VoxelClip("Title", 2, 4, g)));
        var gson = new Gson();
        var restored = model();
        var json = gson.toJson(TimelineModelPersistence.toDTO(model, null));
        TimelineModelPersistence.fromDTO(gson.fromJson(json, TimelineModelPersistence.TimelineDTO.class), restored, null);
        var saved = restored.getTracks().stream().filter(t -> t.getType() == TrackType.VOXEL).findFirst().orElseThrow();
        assertEquals(g, assertInstanceOf(VoxelClip.class, saved.getClips().getFirst()).graphic());
    }
}
