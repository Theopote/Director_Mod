package com.director.ui.properties.adapters;

import com.director.core.voxel.*;
import com.director.timeline.model.*;
import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VoxelPresetTest {
    @Test void presetsKeepTransitionAndSeedAndSerializeAsOrdinaryEffects() {
        var base = new VoxelEffects(VoxelEffects.OFF,VoxelEffects.OFF,-123,VoxelEffects.Morph.ARC,.75f);
        var gson = new Gson();
        for (var preset : VoxelPreset.values()) {
            var value = preset.apply(base);
            assertTrue(preset.matches(value));
            assertTrue(value.entrance().distance()>0);
            assertTrue(value.exit().distance()>0);
            assertEquals(-123,value.seed());
            assertEquals(VoxelEffects.Morph.ARC,value.morph());
            assertEquals(.75f,value.seconds());
            assertEquals(value,gson.fromJson(gson.toJson(value),VoxelEffects.class));
            assertEquals(base,VoxelPreset.CLEAR.apply(value));
        }
    }

    @Test void pasteIsIndependentUndoableAndLeavesGraphicUntouched() {
        var model = new TimelineModel(new TimelineViewportState(),false);
        model.setSuppressPersistenceWrites(true);
        var pose = new VoxelGraphic.Pose(0,0,0,0,1);
        var graphic = VoxelGraphic.create("Title",12,1,VoxelGraphic.Material.WHITE,pose,pose);
        var clip = new VoxelClip("custom",0,4,graphic);
        var source = clip.snapshot();
        var previous = clip.effects();
        source.setEffects(VoxelPreset.ASSEMBLE.apply(previous));
        var snapshot = source.effects();
        var edit = VoxelPropertyAdapter.animationChange(model,clip,snapshot,"paste");
        source.setEffects(VoxelEffects.NONE);
        edit.execute();
        assertEquals(snapshot,clip.effects());
        assertNull(VoxelPropertyAdapter.animationChange(model,clip,snapshot,"paste"));
        edit.undo();
        assertSame(previous,clip.effects());
        edit.execute();
        assertSame(snapshot,clip.effects());
        assertSame(graphic,clip.graphic());
        assertEquals("custom",clip.getLabel());
    }
}
