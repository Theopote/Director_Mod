package com.director.ui.properties.adapters;

import com.director.core.voxel.*;
import com.director.timeline.model.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static com.director.core.voxel.VoxelEffects.*;
import static com.director.ui.properties.adapters.VoxelAnimationPreview.*;
import static org.junit.jupiter.api.Assertions.*;

class VoxelAnimationPreviewTest {
    private final VoxelGraphic.Pose pose = new VoxelGraphic.Pose(0,0,0,0,1);
    private final VoxelClip clip = make("A",0);
    private final VoxelClip next = make("B",3);
    private final VoxelEffects draft = new VoxelEffects(new Phase(Kind.FLY,2,10,false),
            new Phase(Kind.FALL,1,5,true),17,Morph.ARC,1);

    private VoxelClip make(String text,float start) {
        return new VoxelClip(text,start,start+3,VoxelGraphic.create(text,12,1,VoxelGraphic.Material.WHITE,pose,pose));
    }

    VoxelAnimationPreviewTest() {
        var track = new TimelineTrack("preview",TrackType.VOXEL);
        track.addClip(clip);
        track.addClip(next);
    }

    @AfterEach void clean() { clear(); clearGeometry(); }

    @Test void graphicChangesAndModeSwitchesDiscardObsoleteDrafts() {
        var original = clip.graphic();
        showGeometry(clip,next);
        assertSame(next,geometryFor(clip));
        clip.setGraphic(next.graphic());
        assertNull(geometryFor(clip));
        clip.setGraphic(original);
        assertNull(geometryFor(clip));
        showGeometry(clip,next);
        update(clip,draft,Mode.LIVE,0);
        assertNull(geometryFor(clip));
        clear();
        assertNull(geometryFor(clip));
        update(clip,draft,Mode.LIVE,0);
        clip.setGraphic(next.graphic());
        assertNull(forClip(clip));
        clip.setGraphic(original);
        assertNull(forClip(clip));
    }

    @Test void phaseLoopsAreIndependentOfPlayheadAndLinkedTransition() {
        update(clip,draft,Mode.ENTRANCE,100);
        update(clip,draft,Mode.ENTRANCE,200);
        var preview = forClip(clip);
        var sample = preview.frame(2.9f,2_500_000_100L);
        assertEquals(.25,sample.progress());
        assertFalse(sample.leaving());
        assertEquals(17,sample.seed());
        assertEquals(sample,preview.frame(0,500_000_100L));
        update(clip,draft,Mode.EXIT,500);
        assertEquals(0,forClip(clip).frame(0,500).progress());
        assertTrue(forClip(clip).frame(0,500).leaving());
        assertEquals(.5,forClip(clip).frame(0,1_500_000_500L).progress());
        assertSame(VoxelEffects.NONE,clip.effects());
        assertNull(forClip(next));
    }

    @Test void liveDraftUsesOwnTransitionAndDoesNotChangeCommittedAnimation() {
        var original = new VoxelEffects(OFF,draft.exit(),5,Morph.MOVE,1);
        clip.setEffects(original);
        var saved = VoxelMorph.sample(clip,2.5f);
        update(clip,draft,Mode.LIVE,0);
        assertNotNull(forClip(clip).frame(.5f,0));
        assertNull(forClip(clip).frame(2.5f,0));
        assertNotEquals(saved,VoxelMorph.sample(clip,2.5f,draft));
        var unlinked = new VoxelEffects(OFF,draft.exit(),17);
        assertNotNull(unlinked.frame(clip,2.5f));
        assertNull(VoxelMorph.sample(clip,2.5f,unlinked));
        assertSame(original,clip.snapshot().effects());
        clear();
        assertEquals(saved,VoxelMorph.sample(clip,2.5f));
        assertSame(original,clip.effects());
    }

    @Test void previewDoesNotSeekAndStopsDuringPlaybackOrOutsideClip() {
        var model = new TimelineModel(new TimelineViewportState(),false);
        model.setSuppressPersistenceWrites(true);
        model.addTrack(clip.getParentTrack());
        model.setCurrentTime(1);
        assertTrue(available(model,clip));
        update(clip,draft,Mode.EXIT,0);
        forClip(clip).frame(1,900_000_000L);
        assertEquals(1f,model.getCurrentTime());
        model.setPlaying(true);
        assertFalse(available(model,clip));
        model.setPlaying(false);
        model.setCurrentTime(3);
        assertFalse(available(model,clip));
        assertTrue(available(model,next));
    }

    @Test void panelClosureAndExternalEditsInvalidatePreview() {
        beginPanelPass();
        update(clip,draft,Mode.LIVE,0);
        endPanelPass();
        assertNotNull(forClip(clip));
        beginPanelPass();
        endPanelPass();
        assertNull(forClip(clip));
        update(clip,draft,Mode.EXIT,0);
        clip.setEffects(draft);
        assertNull(forClip(clip));
    }
}
