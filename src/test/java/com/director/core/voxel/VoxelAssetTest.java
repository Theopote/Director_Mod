package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.TimelineCommand.Result;
import com.director.ui.voxel.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static com.director.core.voxel.VoxelAsset.Kind.*;

class VoxelAssetTest {
    private final VoxelGraphic.Pose p=new VoxelGraphic.Pose(5,2,3,10,.5f);
    private final VoxelGraphic.Pose q=new VoxelGraphic.Pose(9,6,8,25,2);
    private final TimelineModel model=new TimelineModel(new TimelineViewportState(),false);
    private final VoxelClip clip=new VoxelClip("A",7,11,VoxelGraphic.create("A",12,2,VoxelGraphic.Material.CYAN,p,q));

    VoxelAssetTest() {
        model.setSuppressPersistenceWrites(true);
        var key=new VoxelKeyframe(8,q);
        key.setInterpolation(TimelineInterpolation.STEP);
        clip.addKeyframe(key);
        clip.setEffects(VoxelPreset.TITLE.apply(clip.effects()));
    }

    private VoxelAsset linked() {
        var asset=VoxelAsset.capture(clip,ANIMATION,"A");
        model.setVoxelAssets(List.of(asset));
        clip.bindAsset(asset.id());
        var track=new TimelineTrack("V",TrackType.VOXEL);
        assertTrue(track.addClip(clip));
        model.addTrack(track);
        return asset;
    }

    @Test void relativeAnimationMovesKeysAndKeepsIndependentIds() {
        var a=VoxelAsset.capture(clip,ANIMATION,"Template");
        var c=a.instantiate(13,q,false);
        assertEquals(17,c.getEndTime());
        assertEquals(13,c.sample(14).x());
        assertEquals(10,c.sample(14).y());
        assertEquals(13,c.sample(14).z());
        assertEquals(14,c.getClipKeyframes().getFirst().getTime());
        assertEquals(TimelineInterpolation.STEP,c.getClipKeyframes().getFirst().getInterpolation());
        assertNotEquals(clip.getClipKeyframes().getFirst().getId(),c.getClipKeyframes().getFirst().getId());
        assertEquals(clip.effects(),c.effects());
        assertNull(c.sourceAsset());
        var flat=VoxelAsset.capture(clip,GRAPHIC,"Static").instantiate(3,p,false);
        assertTrue(flat.getClipKeyframes().isEmpty());
        assertEquals(p,flat.graphic().to());
        assertEquals(VoxelEffects.NONE,flat.effects());
    }

    @Test void projectRoundTripRestoresAssetAndBinding() {
        var asset=linked();
        clip.setHidden(true);
        var json=TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(model,null));
        var restored=TimelineModelPersistence.decodeToStagingStrict(TimelineModelPersistence.fromJson(json));
        assertEquals(List.of(asset),restored.getVoxelAssets());
        assertEquals(1,VoxelEdits.linked(restored,asset.id()).size());
        var live=new TimelineModel(new TimelineViewportState(),false);
        live.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json),live,null);
        assertEquals(List.of(asset),live.getVoxelAssets());
        assertEquals(asset.id(),VoxelEdits.scene(live).getFirst().sourceAsset());
        assertTrue(VoxelEdits.scene(live).getFirst().hidden());
        assertTrue(clip.snapshot().hidden());
        assertEquals(asset.id(),clip.snapshot().sourceAsset());
        assertThrows(IllegalArgumentException.class,()->live.setVoxelAssets(List.of(asset,asset)));
    }

    @Test void deleteSourceUnlinksWithoutDeletingAndUndoReattaches() {
        var a=linked();
        var c=VoxelEdits.change(model,"delete",List.of(),List.of(clip),null,false);
        var shape=clip.graphic();
        assertEquals(Result.APPLIED,c.executeResult());
        assertNull(clip.sourceAsset());
        assertSame(shape,clip.graphic());
        assertTrue(model.getVoxelAssets().isEmpty());
        assertEquals(Result.APPLIED,c.undoResult());
        assertEquals(a.id(),clip.sourceAsset());
        assertEquals(List.of(a),model.getVoxelAssets());
        clip.getParentTrack().setLocked(true);
        assertThrows(IllegalArgumentException.class,()->VoxelEdits.change(model,"delete",List.of(),List.of(clip),null,false));
    }

    @Test void publishPreservesAnimationAndStylePreservesText() {
        var a=linked();
        var source=new VoxelClip("B",0,3,VoxelGraphic.create("B",10,1,VoxelGraphic.Material.RED,q,q));
        var next=VoxelAsset.capture(source,GRAPHIC,"B").metadata(a.id(),"B",true,"Group");
        var cmd=VoxelEdits.change(model,"edit",List.of(next),List.of(clip),next,true);
        var original=clip.graphic();
        cmd.execute();
        assertEquals("B",clip.graphic().text());
        assertEquals(p,clip.graphic().from());
        assertEquals(q,clip.graphic().to());
        assertEquals(q,clip.sample(8));
        assertEquals(a.effects(),clip.effects());
        cmd.undo();
        assertEquals(original,clip.graphic());
        var styled=VoxelAsset.capture(source,STYLE,"Style").applyTo(original);
        assertEquals("A",styled.text());
        assertEquals(VoxelGraphic.Material.RED,styled.material());
        assertEquals(1,styled.depth());
    }

    @Test void trackMenuUsesClickTimeAndFitsTheGapWithoutMovingNeighbours() {
        linked();
        var track=clip.getParentTrack();
        model.setCurrentTime(1);
        assertEquals(7,VoxelCreation.endAt(track,4.25f));
        assertEquals(6,VoxelCreation.endAt(track,1));
        assertEquals(16,VoxelCreation.endAt(track,11));
        assertTrue(Float.isNaN(VoxelCreation.endAt(track,6.99f)));
        assertTrue(Float.isNaN(VoxelCreation.endAt(track,7)));
        assertTrue(Float.isNaN(VoxelCreation.endAt(track,9)));
        assertEquals(1,model.getCurrentTime());
        assertEquals(7,clip.getStartTime());
        track.setLocked(true);
        assertTrue(Float.isNaN(VoxelCreation.endAt(track,2)));
    }

    @Test void placementRespectsOverlapsAndBatchDeleteIsReversible() {
        var asset=linked();
        var track=clip.getParentTrack();
        assertNull(VoxelCreation.insertion(model,track,asset.instantiate(8,p,false)));
        var other=asset.instantiate(12,p,false);
        var insert=VoxelCreation.insertion(model,null,other);
        assertEquals(Result.APPLIED,insert.executeResult());
        assertSame(track,other.getParentTrack());
        var remove=VoxelEdits.delete(model,"delete",List.of(clip,other));
        remove.execute();
        assertTrue(VoxelEdits.scene(model).isEmpty());
        remove.undo();
        assertEquals(List.of(clip,other),VoxelEdits.scene(model));
        assertSame(track,clip.getParentTrack());
    }

    @Test void localHistoryGuardsExternalEdits(@TempDir Path folder) throws Exception {
        var path=folder.resolve("sub/library.json");
        var file=new VoxelAssetFiles(path);
        var asset=linked();
        var cmd=VoxelEdits.local(file,List.of(asset),"save");
        assertEquals(Result.APPLIED,cmd.executeResult());
        assertEquals(List.of(asset),new VoxelAssetFiles(path).items());
        assertEquals(Result.APPLIED,cmd.undoResult());
        assertTrue(new VoxelAssetFiles(path).items().isEmpty());
        assertEquals(Result.APPLIED,cmd.executeResult());
        Files.writeString(path,"external");
        assertEquals(Result.REJECTED,cmd.undoResult());
        assertEquals("external",Files.readString(path));
    }

    @Test void hiddenInstanceLeavesNeighboursVisibleAndSuspendsMorph() {
        var a=linked();
        var next=a.instantiate(11,p,true);
        assertTrue(clip.getParentTrack().addClip(next));
        assertSame(next,VoxelMorph.adjacent(clip));
        var hide=VoxelEdits.visibility(model,"hide",List.of(next),true);
        hide.execute();
        assertTrue(next.hidden());
        assertFalse(clip.hidden());
        assertTrue(clip.getParentTrack().isVisible());
        assertNull(VoxelMorph.adjacent(clip));
        assertFalse(com.director.ui.properties.adapters.VoxelAnimationPreview.available(model,next));
        hide.undo();
        assertSame(next,VoxelMorph.adjacent(clip));
    }

    @Test void paletteIsAtomicAndRestoresBindings() {
        var a=linked();
        var blocks=List.of(new VoxelStructure.State("minecraft:stone",java.util.Map.of()));
        var other=a.instantiate(11,p,true);
        var track=new TimelineTrack("Other",TrackType.VOXEL);
        track.addClip(other);
        model.addTrack(track);
        track.setLocked(true);
        var batch=List.of(clip,other);
        assertThrows(IllegalArgumentException.class,()->VoxelEdits.palette(model,"palette",batch,blocks,null));
        assertNull(clip.graphic().palette());
        track.setLocked(false);
        var cmd=VoxelEdits.palette(model,"palette",batch,blocks,null);
        cmd.execute();
        assertEquals(blocks,other.graphic().palette());
        assertNull(clip.sourceAsset());
        assertSame(a.effects(),clip.effects());
        cmd.undo();
        assertEquals(a.id(),other.sourceAsset());
        assertEquals(a.id(),clip.sourceAsset());
        assertNull(clip.graphic().palette());
    }

    @Test void imageAndStructureSurvivePackWithoutExternalPaths(@TempDir Path folder) throws Exception {
        var image=new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0,0,0xff00ff00);
        var g=VoxelImage.Source.of(image).generate("pixel",2,2,true,VoxelImage.Mode.FLAT,1,1,65535,p,p,VoxelGraphic.Anchor.CENTER);
        var a=VoxelAsset.capture(new VoxelClip("pixel",0,1,g),GRAPHIC,"pixel");
        var structure=VoxelStructure.capture("tile",java.util.Map.of(net.minecraft.util.math.BlockPos.ORIGIN,
                new VoxelStructure.State("minecraft:stone",java.util.Map.of())));
        var b=VoxelAsset.capture(new VoxelClip("tile",0,1,structure),GRAPHIC,"tile");
        var path=folder.resolve("pack.json");
        new VoxelAssetFiles(path).save(List.of(a,b));
        var loaded=new VoxelAssetFiles(path).items();
        assertEquals(List.of(a,b),loaded);
        for (var item:loaded) assertEquals(1,item.instantiate(0,p,false).count());
        assertThrows(IllegalArgumentException.class,()->VoxelAsset.capture(new VoxelClip("tile",0,1,structure),STYLE,"bad"));
    }

    @Test void automaticTrackCreationIsUndoable() {
        var asset=linked();
        var other=asset.instantiate(7,q,false);
        var cmd=VoxelCreation.insertion(model,null,other);
        int count=model.getTracks().size();
        assertEquals(Result.APPLIED,cmd.executeResult());
        assertEquals(count+1,model.getTracks().size());
        assertNotSame(clip.getParentTrack(),other.getParentTrack());
        assertEquals(Result.APPLIED,cmd.undoResult());
        assertEquals(count,model.getTracks().size());
    }
}
