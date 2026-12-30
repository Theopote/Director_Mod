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

    @Test void dragUpdatesBothEndpointsWithoutChangingSavedPose() {
        var end = new VoxelGraphic.Pose(6,0,0,20,3);
        var values = new VoxelGraphic.Pose[2];
        PoseSink sink = (a,z,keys) -> { values[0]=a; values[1]=z; };
        showGeometry(clip,next,pose,end,sink);
        var drag = beginDraftDrag(clip,1.5f);
        var moved = new VoxelGraphic.Pose(5,1,0,15,4,10,20);
        assertTrue(drag.apply(moved));
        assertEquals(new VoxelGraphic.Pose(2,1,0,5,2,10,20),values[0]);
        assertEquals(new VoxelGraphic.Pose(8,1,0,25,6,10,20),values[1]);
        showGeometry(clip,next,values[0],values[1],sink);
        assertTrue(drag.apply(moved));
        assertFalse(drag.apply(new VoxelGraphic.Pose(0,0,0,0,64)));
        assertEquals(moved,renderPose(clip,1.5f,true));
        assertEquals(pose,renderPose(clip,1.5f,false));
        drag.cancel();
        assertEquals(pose,values[0]);
        assertEquals(end,values[1]);
        clearGeometry();
        showGeometry(clip,next,pose,end,sink);
        assertFalse(drag.apply(moved));
    }

    @Test void invalidOrKeyedPreviewCannotStartAnOrdinaryDrag() {
        beginPanelPass();
        markLive(clip);
        endPanelPass();
        assertFalse(canTransform(clip));
        showGeometry(clip,next,pose,pose,(a,z,keys) -> fail("Unexpected draft write"));
        assertTrue(canTransform(clip));
        var drag = beginDraftDrag(clip,1);
        clip.addKeyframe(new VoxelKeyframe(1,pose));
        assertFalse(drag.apply(pose));
        assertFalse(canTransform(clip));
        assertNull(beginDraftDrag(clip,1));
        beginPanelPass();
        endPanelPass();
        assertTrue(canTransform(clip));
    }

    @Test void keyedDragPreservesTimingInterpolationAndSavedValues() {
        var mid = new VoxelGraphic.Pose(8,0,0,25,2);
        var key = new VoxelKeyframe(1,mid);
        var tail = new VoxelKeyframe(2,new VoxelGraphic.Pose(10,0,0,5,4));
        clip.addKeyframe(key);
        clip.addKeyframe(tail);
        VoxelKeyDraft[] saved = new VoxelKeyDraft[1];
        for (var mode : TimelineInterpolation.values()) {
            key.setInterpolation(mode);
            clearGeometry();
            showGeometry(clip,next,pose,pose,(a,z,k) -> saved[0]=k);
            var drag = beginDraftDrag(clip,1);
            var moved = new VoxelGraphic.Pose(11,0,0,35,4);
            assertTrue(drag.apply(moved));
            assertEquals(moved,renderPose(clip,1,true));
            assertEquals(mid,renderPose(clip,1,false));
            assertEquals(clip.sample(1.25f).x()+3,renderPose(clip,1.25f,true).x(),1e-6);
            assertEquals(8,renderPose(clip,2,true).scale());
            assertFalse(drag.apply(new VoxelGraphic.Pose(0,0,0,0,40)));
            assertEquals(moved,renderPose(clip,1,true));
            var change = saved[0];
            drag.cancel();
            assertEquals(mid,renderPose(clip,1,true));
            change.install(clip,true);
            assertEquals(moved,key.value());
            assertEquals(mode,key.getInterpolation());
            assertEquals(1,key.getTime());
            assertFalse(change.matches(clip));
            change.install(clip,false);
            assertTrue(change.matches(clip));
            assertEquals(mid,key.value());
        }
    }

    @Test void filtersShowEachCardOnceAndWrapInNarrowPanels() {
        var pages=VoxelPropertyAdapter.Page.values();
        assertEquals(6,pages.length);
        for (var filter:pages) {
            long visible=java.util.Arrays.stream(pages).filter(filter::includes).count();
            assertEquals(filter==VoxelPropertyAdapter.Page.ALL ? 5 : 1,visible);
            assertFalse(filter.includes(VoxelPropertyAdapter.Page.ALL));
        }
        assertTrue(VoxelPropertyAdapter.Page.ALL.showGeometry(false));
        assertEquals(6,VoxelPropertyAdapter.columns(320,8,40,6));
        assertEquals(3,VoxelPropertyAdapter.columns(250,8,40,6));
        assertEquals(2,VoxelPropertyAdapter.columns(110,8,40,6));
        assertEquals(1,VoxelPropertyAdapter.columns(30,8,40,6));
    }

    @Test void imageFieldResetMatchesInitialImportSizing() {
        assertEquals(48,VoxelNumericFields.imageSize(320,180));
        assertEquals(27,VoxelNumericFields.imageSize(180,320));
        assertEquals(1,VoxelNumericFields.imageSize(1,4096));
        assertEquals(12,VoxelNumericFields.imageSize(12,16));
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

    @Test void materialPreviewLoopsClipTimeWithoutMovingOrMutatingTheClip() {
        var paint = new VoxelPaint(VoxelPaint.Mode.FLASH,VoxelGraphic.Material.BLUE,2,0);
        var effects = new VoxelEffects(draft.entrance(),draft.exit(),1,Morph.MOVE,1,paint);
        update(next,effects,Mode.PAINT,100);
        update(next,effects,Mode.PAINT,200);
        var preview = forClip(next);
        assertNull(preview.frame(3.1f,1_500_000_100L));
        assertNull(preview.paint(4.5f,100));
        assertEquals(VoxelGraphic.Material.BLUE,preview.paint(3,1_500_000_100L).at(0,0));
        assertEquals(preview.paint(3,1_500_000_100L),preview.paint(5,4_500_000_100L));
        assertNull(preview.paint(4.5f,3_000_000_100L));
        assertSame(VoxelEffects.NONE,next.effects());
    }

    @Test void placementWarnsOnlyWhenFaceMaterialsWouldBeLost() {
        var g = clip.graphic();
        assertFalse(VoxelPlacementDialog.usesFaceMaterials(clip));
        var finish = new VoxelGraphic.Finish(VoxelGraphic.Material.RED,VoxelGraphic.Material.BLUE,g.material());
        var faces = g.edit(g.text(),g.style(),3,g.material(),finish,pose,pose,g.anchor());
        clip.setGraphic(faces);
        assertTrue(VoxelPlacementDialog.usesFaceMaterials(clip));
        clip.setGraphic(faces.withLayers(new VoxelLayers(java.util.Map.of(),VoxelLayers.Axis.Y)));
        assertFalse(VoxelPlacementDialog.usesFaceMaterials(clip));
    }

    @Test void navigatingPagesKeepsGeometryLiveUntilStopped() {
        var box = VoxelGeometry.defaults(VoxelGeometry.Kind.BOX)
                .generate("Box",VoxelGraphic.Material.WHITE,pose,pose,VoxelGraphic.Anchor.CENTER);
        var source = new VoxelClip("box",0,3,box);
        var draftBox = source.snapshot();
        for (var page : VoxelPropertyAdapter.Page.values()) {
            assertTrue(page.available(box));
            beginPanelPass();
            if (page.showGeometry(true)) showGeometry(source,draftBox);
            endPanelPass();
            assertSame(draftBox,geometryFor(source));
        }
        assertFalse(VoxelPropertyAdapter.Page.PLACEMENT.showGeometry(false));
        beginPanelPass();
        endPanelPass();
        assertNull(geometryFor(source));
    }

    @Test void capturedBlocksOmitOnlyMaterialEditing() {
        var captured = VoxelStructure.capture("capture",java.util.Map.of(
                net.minecraft.util.math.BlockPos.ORIGIN,new VoxelStructure.State("minecraft:stone",java.util.Map.of())));
        for (var page : VoxelPropertyAdapter.Page.values()) {
            assertEquals(page!=VoxelPropertyAdapter.Page.MATERIAL,page.available(captured));
            assertTrue(page.available(clip.graphic()));
        }
    }

    @Test void panelRefreshKeepsTheOriginalLoopClockAndAppliedEffects() {
        for (var page : VoxelPropertyAdapter.Page.values()) {
            beginPanelPass();
            update(clip,draft,Mode.ENTRANCE,100L+page.ordinal()*1000L);
            endPanelPass();
            assertEquals(100L,forClip(clip).started());
            assertSame(VoxelEffects.NONE,clip.effects());
        }
    }

    @Test void comparisonFitsBothLabelsAndSamplesBeforeUsingTwoColumns() {
        assertTrue(VoxelPropertyAdapter.stackComparison(220,60,8,64));
        assertTrue(VoxelPropertyAdapter.stackComparison(220,112,8,8));
        assertFalse(VoxelPropertyAdapter.stackComparison(264,60,8,64));
        assertFalse(VoxelPropertyAdapter.stackComparison(220,60,8,8));
    }

    @Test void typingWaitsForLastEditAndManualRefreshConsumesPendingWork() {
        var refresh=new VoxelPropertyAdapter.TextRefresh();
        assertFalse(refresh.due(0,false,false));
        assertFalse(refresh.due(0,true,false));
        assertFalse(refresh.due(150_000_000,true,false));
        assertFalse(refresh.due(329_999_999,false,false));
        assertTrue(refresh.due(330_000_000,false,false));
        assertFalse(refresh.due(400_000_000,false,false));
        assertTrue(refresh.due(410_000_000,true,true));
        assertFalse(refresh.due(800_000_000,false,false));
        assertFalse(refresh.due(810_000_000,true,false));
        refresh.reset();
        assertFalse(refresh.due(1_000_000_000,false,false));
    }

    @Test void identicalRefreshKeepsPreviewAndEditedDraftKeepsLoopTime() {
        beginPanelPass();
        update(clip,draft,Mode.ENTRANCE,100);
        var first=forClip(clip);
        endPanelPass();
        beginPanelPass();
        update(clip,draft,Mode.ENTRANCE,200);
        endPanelPass();
        assertSame(first,forClip(clip));
        update(clip,VoxelEffects.NONE,Mode.ENTRANCE,300);
        assertSame(VoxelEffects.NONE,forClip(clip).draft());
        assertEquals(100,forClip(clip).started());
    }

    @Test void textDraftUsesItsOwnMaskDepthAndMaterialWithoutChangingOwner() {
        var saved=clip.graphic();
        var red=new VoxelStructure.State("minecraft:red_concrete",java.util.Map.of());
        var blue=new VoxelStructure.State("minecraft:blue_concrete",java.util.Map.of());
        var graphic=VoxelGraphic.create("WWW",16,3,VoxelGraphic.Material.WHITE,pose,pose)
                .withPalette(java.util.List.of(red,blue))
                .withLayers(new VoxelLayers(java.util.Map.of(),VoxelLayers.Axis.Z));
        var draftClip=new VoxelClip("preview",0,1,graphic);
        assertTrue(VoxelPropertyAdapter.supportsWorldPreview(graphic));
        assertTrue(graphic.width()>saved.width());
        beginPanelPass();
        showGeometry(clip,draftClip);
        endPanelPass();
        var displayed=renderSource(clip,true);
        assertSame(draftClip,displayed);
        int count=0;
        for (int i=displayed.nextCell(0);i>=0;i=displayed.nextCell(i+1)) {
            assertEquals(3,displayed.layers(i));
            assertEquals(red,displayed.layerMaterial(i,0));
            assertEquals(blue,displayed.layerMaterial(i,2));
            count+=displayed.layers(i);
        }
        assertEquals(graphic.cells().cardinality()*3,count);
        assertSame(clip,renderSource(clip,false));
        assertSame(next,renderSource(next,true));
        assertSame(saved,clip.graphic());
        beginPanelPass();
        endPanelPass();
        assertSame(clip,renderSource(clip,true));
    }

    @Test void visibleDraftCanShrinkAndBeReplacedWithoutStaleCells() {
        var large=make("ABCD",0);
        var small=make("I",0);
        showGeometry(clip,large);
        assertSame(large,renderSource(clip,true));
        showGeometry(clip,small);
        assertSame(small,renderSource(clip,true));
        assertTrue(small.count()<large.count());
        update(clip,draft,Mode.LIVE,0);
        assertSame(clip,renderSource(clip,true));
        assertFalse(VoxelPropertyAdapter.supportsWorldPreview(VoxelStructure.capture("capture",
                java.util.Map.of(net.minecraft.util.math.BlockPos.ORIGIN,
                        new VoxelStructure.State("minecraft:stone",java.util.Map.of())))));
    }

    @Test void imageWorldPreviewSharesColumnsAndKeepsAppliedImageForExport() {
        var bytes=java.nio.ByteBuffer.allocate(12).putInt(0xff000000).putInt(0x40404040).putInt(0xffffffff).array();
        var source=new VoxelImage.Source(3,1,java.util.Base64.getEncoder().encodeToString(bytes));
        var saved=source.generate("image",3,1,false,VoxelImage.Mode.FLAT,1,1,65535,pose,pose,VoxelGraphic.Anchor.CENTER);
        var owner=new VoxelClip("image",0,3,saved);
        assertTrue(VoxelPropertyAdapter.supportsWorldPreview(saved));
        var dark=new VoxelStructure.State("minecraft:black_concrete",java.util.Map.of());
        var light=new VoxelStructure.State("minecraft:white_concrete",java.util.Map.of());
        var colors=java.util.List.of(new VoxelImage.Swatch(dark,0),new VoxelImage.Swatch(light,0xffffff));
        for (var mode:VoxelImage.Mode.values()) {
            var graphic=source.generate("image",3,1,false,mode,4,128,65535,pose,pose,
                    VoxelGraphic.Anchor.BOTTOM,colors,true);
            beginPanelPass();
            showGeometry(owner,new VoxelClip("draft",0,1,graphic));
            endPanelPass();
            var view=renderSource(owner,true);
            assertSame(graphic,view.graphic());
            assertFalse(view.occupied(1));
            assertEquals(0,view.layers(1));
            assertEquals(mode==VoxelImage.Mode.EXTRUDE ? 4 : 1,view.layers(0));
            assertEquals(mode==VoxelImage.Mode.FLAT ? 1 : 4,view.layers(2));
            assertEquals(dark,view.pixel(0));
            assertEquals(light,view.pixel(2));
            assertEquals(java.util.Arrays.stream(graphic.image().usage()).sum(),view.count());
            var placed=VoxelPlacement.raster(view,0,true);
            assertEquals(view.layers(0),java.util.Collections.frequency(placed.values(),dark));
            assertEquals(view.layers(2),java.util.Collections.frequency(placed.values(),light));
            assertSame(saved,renderSource(owner,false).graphic());
            assertTrue(owner.occupied(1));
        }
        clearGeometry();
        assertSame(owner,renderSource(owner,true));
    }

    @Test void imagePreviewResizeAndRecolorRefreshAllCells() {
        var src=new VoxelImage.Source(1,1,"/////w==");
        var base=src.generate("square",1,1,true,VoxelImage.Mode.FLAT,1,0,1,pose,pose,VoxelGraphic.Anchor.CENTER);
        var owner=new VoxelClip("square",0,3,base);
        var a=new VoxelStructure.State("minecraft:stone",java.util.Map.of());
        var b=new VoxelStructure.State("minecraft:bricks",java.util.Map.of());
        var palette=java.util.List.of(new VoxelImage.Swatch(a,0),new VoxelImage.Swatch(b,0xffffff));
        for (boolean reverse:new boolean[]{false,true}) {
            var graphic=src.generate("square",5,2,false,VoxelImage.Mode.EXTRUDE,3,0,1,pose,pose,
                    VoxelGraphic.Anchor.CENTER,palette,false,new VoxelPattern(VoxelLayers.Axis.X,reverse,0,8));
            showGeometry(owner,new VoxelClip("draft",0,1,graphic));
            var view=renderSource(owner,true);
            assertEquals(30,view.count());
            assertEquals(reverse ? b : a,view.pixel(0));
            assertEquals(reverse ? a : b,view.pixel(9));
        }
        beginPanelPass();
        endPanelPass();
        assertEquals(1,renderSource(owner,true).count());
    }

    @Test void transformDraftUsesOwnerTimelineAndPreservesKeysAndAppliedPose() {
        var from=new VoxelGraphic.Pose(100,70,8,90,2,25,-10);
        var to=new VoxelGraphic.Pose(220,92,20,270,4,45,10);
        var middle=new VoxelGraphic.Pose(120,72,10,120,3,15,5);
        var key=new VoxelKeyframe(4,middle);
        next.addKeyframe(key);
        var original=next.graphic();
        var displayed=new VoxelClip("preview",0,1,original.withAnchor(VoxelGraphic.Anchor.TOP));
        for (var mode:java.util.List.of(TimelineInterpolation.LINEAR,TimelineInterpolation.SMOOTH,TimelineInterpolation.STEP)) {
            key.setInterpolation(mode);
            beginPanelPass();
            showGeometry(next,displayed,from,to);
            endPanelPass();
            assertEquals(from,renderPose(next,3,true));
            assertEquals(from.interpolate(middle,.5),renderPose(next,3.5f,true));
            assertEquals(middle,renderPose(next,4,true));
            double factor=mode==TimelineInterpolation.STEP ? 0 : mode==TimelineInterpolation.SMOOTH ? .15625 : .25;
            assertEquals(middle.interpolate(to,factor),renderPose(next,4.5f,true));
            assertEquals(next.sample(4.5f),renderPose(next,4.5f,false));
            assertSame(original,next.graphic());
            assertSame(displayed,renderSource(next,true));
            assertEquals(clip.sample(1),renderPose(clip,1,true));
        }
        clearGeometry();
        assertEquals(next.sample(3),renderPose(next,3,true));
    }

    @Test void updatingOnlyTransformsDoesNotReplaceGeometryOrLeakPastReset() {
        var first=new VoxelGraphic.Pose(1,2,3,45,2);
        var second=new VoxelGraphic.Pose(9,8,7,80,3);
        showGeometry(clip,next,first,first);
        assertEquals(first,renderPose(clip,1,true));
        showGeometry(clip,next,second,second);
        assertSame(next,renderSource(clip,true));
        assertEquals(second,renderPose(clip,1,true));
        update(clip,draft,Mode.LIVE,0);
        assertSame(clip,renderSource(clip,true));
        assertEquals(clip.sample(1),renderPose(clip,1,true));
        assertTrue(VoxelPropertyAdapter.Page.TRANSFORM.showGeometry(false));
    }
}
