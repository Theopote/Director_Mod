package com.director.export.video;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.timeline.model.*;
import com.director.core.voxel.*;
import com.director.timeline.model.camera.CameraKeyframe;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExportTimelineSnapshotTest {
    @Test void exportIdentitySerializesAnimationAssetsWithoutReflectiveOwnerCycles() {
        var asset = new AnimationAsset("test:export-identity", "Identity", HumanoidRig.DEFINITION,
                1, AnimationLoopMode.ONCE);
        asset.getOrCreateBoneTrack("root").translation().put(0, new Vector3f(1, 0, 0), InterpolationMode.LINEAR);
        // Live assets form Runnable owner cycles; reflective Gson overflows (export identity root cause).
        assertThrows(StackOverflowError.class, () -> new Gson().toJson(asset));
        var json = assertDoesNotThrow(() -> AnimationAssetPersistence.toJsonObject(asset));
        assertEquals("test:export-identity", json.get("id").getAsString());
        var library = new AnimationAssetLibrary();
        library.register(asset);
        var animations = new JsonArray();
        for (var entry : library.all()) {
            animations.add(AnimationAssetPersistence.toJsonObject(entry));
        }
        assertEquals(1, animations.size());
        assertDoesNotThrow(() -> new Gson().toJson(animations));
    }

    @Test void voxelMorphAndRevealStayIdenticalWhenSeekingFrozenTimeline() {
        var source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("graphics",TrackType.VOXEL);
        source.addTrack(track);
        var pose = new VoxelGraphic.Pose(1,2,3,20,1);
        var text = VoxelGraphic.create("A",12,2,VoxelGraphic.Material.BLUE,pose,pose);
        var clip = new VoxelClip("title",0,4,text);
        var end = new VoxelClip("next",4,8,VoxelGraphic.create("B",12,1,VoxelGraphic.Material.RED,pose,pose));
        track.addClip(clip);
        track.addClip(end);
        clip.addKeyframe(new VoxelKeyframe(2,new VoxelGraphic.Pose(5,3,2,70,1)));
        clip.setEffects(new VoxelEffects(new VoxelEffects.Phase(VoxelEffects.Kind.DISSOLVE,1,0,false),
                VoxelEffects.OFF,124,VoxelEffects.Morph.ARC,1));
        var frozen = (VoxelClip)ExportTimelineSnapshot.copy(source).getTracks().getFirst().getClips().getFirst();
        var expected = VoxelMorph.sample(clip,3.5f);
        assertNotNull(expected);
        for (float time : new float[]{3.5f,.5f,2,3.1f,.25f}) {
            assertEquals(VoxelPlacement.raster(clip,time,false),VoxelPlacement.raster(frozen,time,false));
        }
        track.removeClip(end);
        clip.setEffects(VoxelEffects.NONE);
        assertEquals(expected,VoxelMorph.sample(frozen,3.5f));
        assertSame(VoxelMorph.sample(frozen,3.5f),VoxelMorph.sample(frozen,3.5f));
    }

    @Test void editingTracksClipsAndCameraKeysCannotChangeTheExportCopy() {
        var source = new TimelineModel(new TimelineViewportState(), false);
        source.setSuppressPersistenceWrites(true);
        var track = new TimelineTrack("blocks", TrackType.CONTAINER);
        var clip = new TimelineClip("block cue", 1, 3, 0);
        assertTrue(track.addClip(clip));
        source.addTrack(track);
        var camera = new TimelineTrack("camera", TrackType.CAMERA);
        var key = new CameraKeyframe("key", 0);
        camera.addAutomationKeyframe(key);
        source.addTrack(camera);

        var frozen = ExportTimelineSnapshot.copy(source);
        clip.setStartTime(2);
        key.setFov(100);
        track.setName("edited");
        source.removeTrack(camera);
        track.removeClip(clip);
        source.addTrack(new TimelineTrack("later", TrackType.CONTAINER));

        assertEquals("blocks", frozen.getTracks().getFirst().getName());
        assertEquals(1, frozen.getTracks().getFirst().getClips().size());
        assertEquals(1, frozen.getTracks().getFirst().getClips().getFirst().getStartTime());
        var frozenKey = (CameraKeyframe) frozen.getTracks().get(1).getAutomationKeyframes().getFirst();
        assertNotEquals(100, frozenKey.getFov());
        assertEquals("camera", frozen.getTracks().get(1).getName());
        assertFalse(frozen.isPlaying());
        assertTrue(frozen.isSuppressPersistenceWrites());
    }
}
