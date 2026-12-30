package com.director.ui.actor.pose;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActorAnimationAssetEditingTest {
    @Test void independentCopyRebindsExplicitManualTargetInsteadOfLaterOverlappingAction() {
        var registry=new com.director.actor.ActorRegistry();com.director.actor.ActorRegistryManager.setRegistry(registry);
        try {
            var actor=registry.createActor("A",com.director.actor.ActorType.PLAYER);
            var track=new TimelineTrack("Actor",TrackType.ACTOR);var payload=track.getOrCreateActorTrackPayload();
            payload.setActorRef(com.director.actor.ActorRef.of(actor));model.addTrack(track);model.setCurrentTime(3);
            var manual=ActorAnimationAssetEditing.createForActor(model,library,"test:manual-target","Manual",10,actor.getActorId());
            var later=ActorAnimationAssetEditing.createForActor(model,library,"test:later-target","Later",8,actor.getActorId());
            var spawn=new com.director.timeline.model.entity.EntitySpawnClip("Spawn",0,10);spawn.setBoneAnimationId(manual.id());
            payload.addClip(spawn);track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn,0));
            var action=new com.director.timeline.model.entity.EntityAnimationClip("Later",2,10);action.setAnimationId(later.id());
            payload.addClip(action);track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(action,0));
            model.setSelectedClip(spawn.getTimelineClip());
            var target=ActorAnimationAssetPanel.activeClip(model,track);
            assertSame(spawn.getBoneAnimation(),target);
            var copy=ActorAnimationAssetEditing.makeIndependent(model,library,track,target,"test:manual-copy","Copy");
            assertEquals(copy.id(),spawn.getBoneAnimationId());assertEquals(later.id(),action.getAnimationId());
            assertTrue(history.undo());assertEquals(manual.id(),spawn.getBoneAnimationId());assertFalse(library.contains(copy.id()));
            assertTrue(history.redo());assertEquals(copy.id(),spawn.getBoneAnimationId());
            model.setSelectedClip(action.getTimelineClip());assertSame(action,ActorAnimationAssetPanel.activeClip(model,track));
        } finally {com.director.actor.ActorRegistryManager.setRegistry(null);}
    }
    private final AnimationAssetLibrary library = new AnimationAssetLibrary();
    private final TimelineModel model = new TimelineModel(new TimelineViewportState());
    private final TimelineCommandHistory history = new TimelineCommandHistory();

    ActorAnimationAssetEditingTest() { TimelineCommandBridge.bind(history); }
    @AfterEach void cleanup() { TimelineCommandBridge.bind(null); }

    @Test void dragCreatesOneTimedMotionAndUndoesBothRepresentations() {
        var registry=new com.director.actor.ActorRegistry();
        com.director.actor.ActorRegistryManager.setRegistry(registry);
        try {
            var actor=registry.createActor("A",com.director.actor.ActorType.PLAYER);
            var track=new TimelineTrack("Actor",TrackType.ACTOR);
            var payload=track.getOrCreateActorTrackPayload();
            payload.setActorRef(com.director.actor.ActorRef.of(actor));
            model.addTrack(track);
            var spawn=new com.director.timeline.model.entity.EntitySpawnClip("spawn",0,10);
            payload.addClip(spawn);
            track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn,0));
            var drop=ActorMotionDrop.capture(model,"wave",2);
            assertEquals(3+drop.duration()/2,drop.previewEnd(model,track,3),.0001);
            assertThrows(IllegalArgumentException.class,()->drop.previewEnd(model,track,9.99f));
            assertEquals(1,track.getClips().size());
            assertEquals(1,payload.getClips().size());
            drop.apply(model,track,3);
            assertThrows(IllegalArgumentException.class,()->drop.previewEnd(model,track,3));
            assertEquals(2,track.getClips().size());
            var motion=payload.getClips().stream().filter(com.director.timeline.model.entity.EntityAnimationClip.class::isInstance)
                    .map(com.director.timeline.model.entity.EntityAnimationClip.class::cast).findFirst().orElseThrow();
            assertEquals(2f,motion.getSpeed());
            assertEquals(3+drop.duration()/2,motion.getEndTime(),.0001);
            assertTrue(history.undo());
            assertEquals(1,track.getClips().size());
            assertEquals(1,payload.getClips().size());
            assertTrue(history.redo());
            assertEquals(2,payload.getClips().size());
        } finally { com.director.actor.ActorRegistryManager.setRegistry(null); }
    }

    @Test void purposeChangesAreUndoableAndCopiesRetainPurpose() {
        var asset=ActorAnimationAssetEditing.create(model,library,"test:purpose","Cycle",2);
        ActorAnimationAssetEditing.setPurpose(model,library,asset.id(),com.director.actor.animation.AnimationData.Purpose.LOCOMOTION);
        assertEquals(com.director.actor.animation.AnimationData.Purpose.LOCOMOTION,asset.purpose());
        assertTrue(history.undo());assertEquals(com.director.actor.animation.AnimationData.Purpose.PERFORMANCE,asset.purpose());
        assertTrue(history.redo());
        var copy=ActorAnimationAssetEditing.duplicate(model,library,asset.id(),"test:purpose-copy","Copy");
        assertEquals(asset.purpose(),copy.purpose());
    }

    @Test void referencedActionCannotBeReclassifiedAsAPose() {
        var asset = ActorAnimationAssetEditing.create(model, library, "test:referenced-action", "Action", 2);
        var track = new TimelineTrack("Actor", TrackType.ACTOR);
        var clip = new com.director.timeline.model.entity.EntityAnimationClip("Action", 0, 2);
        clip.setAnimationId(asset.id());
        track.getOrCreateActorTrackPayload().addClip(clip);
        model.addTrack(track);
        var pose = com.director.actor.animation.AnimationData.Purpose.STATIC_POSE;
        assertThrows(IllegalArgumentException.class, () -> ActorAnimationAssetEditing.setPurpose(model, library, asset.id(), pose));
        assertEquals(com.director.actor.animation.AnimationData.Purpose.PERFORMANCE, asset.purpose());
        assertEquals(asset.id(), clip.getAnimationId());
    }

    @Test void applyingPresetReusesSpawnAndPreservesManualKeysThroughUndo() {
        var registry = new com.director.actor.ActorRegistry();
        com.director.actor.ActorRegistryManager.setRegistry(registry);
        try {
            var actor = registry.createActor("P", com.director.actor.ActorType.PLAYER);
            var track = new TimelineTrack("Actor", TrackType.ACTOR); model.addTrack(track);
            var payload = track.getOrCreateActorTrackPayload(); payload.setActorRef(com.director.actor.ActorRef.of(actor));
            var spawn = new com.director.timeline.model.entity.EntitySpawnClip("Spawn", 0, 5);
            spawn.setBoneAnimationId("manual:keys"); payload.addClip(spawn);
            var wrapper = new com.director.timeline.model.entity.EntityTimelineClip(spawn, 0); track.addClip(wrapper);
            var asset = ActorAnimationAssetEditing.createForActor(model, library, "project:preset", "Preset", 2, actor.getActorId());
            ActorAnimationAssetEditing.applyPreset(model, library, asset.id(), track);
            assertEquals(asset.id(), spawn.getPreset().animationId());
            assertEquals("manual:keys", spawn.getBoneAnimationId());
            assertEquals(1, payload.getClips().size()); assertEquals(java.util.List.of(wrapper), track.getClips());
            assertTrue(history.undo()); assertNull(spawn.getPreset());
            assertTrue(history.redo()); assertEquals(asset.id(), spawn.getPreset().animationId());
            track.setLocked(true);
            assertThrows(IllegalArgumentException.class, () -> ActorAnimationAssetEditing.applyPreset(model, library, asset.id(), track));
            assertEquals(1, payload.getClips().size());
        } finally { com.director.actor.ActorRegistryManager.setRegistry(null); }
    }

    @Test void independentPresetChangesOnlyLowerReferenceAndUndoRedoKeepSharedSource() {
        var registry=new com.director.actor.ActorRegistry();com.director.actor.ActorRegistryManager.setRegistry(registry);
        var actor=registry.createActor("A",com.director.actor.ActorType.PLAYER);
        var track=new TimelineTrack("Actor",TrackType.ACTOR);var payload=track.getOrCreateActorTrackPayload();
        payload.setActorRef(com.director.actor.ActorRef.of(actor));model.addTrack(track);
        var source=ActorAnimationAssetEditing.create(model,library,"project:shared-preset","Shared",3);
        source.getOrCreateBoneTrack("head").scale().put(1,new Vector3f(2),InterpolationMode.LINEAR);
        var spawn=new com.director.timeline.model.entity.EntitySpawnClip("Actor",0,3);spawn.setBoneAnimationId("test:manual");
        var binding=new com.director.timeline.model.entity.ActorPresetBinding(source.id(),true,1.5f,
                com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT);
        spawn.setPreset(binding);payload.addClip(spawn);track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn,0));
        var other=new com.director.timeline.model.entity.EntitySpawnClip("Other",4,7);other.setPreset(binding);payload.addClip(other);
        var copy=ActorAnimationAssetEditing.makePresetIndependent(model,library,track,spawn,"project:preset-copy","Copy");
        assertEquals(copy.id(),spawn.getPreset().animationId());assertEquals(binding,other.getPreset());
        assertEquals(binding.blend(),spawn.getPreset().blend());assertEquals(1.5f,spawn.getPreset().speed());
        assertEquals("test:manual",spawn.getBoneAnimationId());assertEquals(1,track.getClips().size());
        copy.getOrCreateBoneTrack("head").scale().put(1,new Vector3f(3),InterpolationMode.LINEAR);
        assertEquals(2,source.sample(1).localTransform("head").scale().x);
        assertThrows(IllegalArgumentException.class,()->ActorAnimationAssetEditing.delete(model,library,source.id()));
        assertTrue(history.undo());assertEquals(binding,spawn.getPreset());assertFalse(library.contains(copy.id()));
        assertTrue(history.redo());assertEquals(copy.id(),spawn.getPreset().animationId());
        com.director.actor.ActorRegistryManager.setRegistry(null);
    }

    @Test void embeddedIndependenceRebindsOnlyOwnerAndUndoRedoPreserveVisibleWrapper() {
        var registry=new com.director.actor.ActorRegistry();com.director.actor.ActorRegistryManager.setRegistry(registry);
        var actor=registry.createActor("A",com.director.actor.ActorType.PLAYER);
        var track=new TimelineTrack("Actor",TrackType.ACTOR);var payload=track.getOrCreateActorTrackPayload();
        payload.setActorRef(com.director.actor.ActorRef.of(actor));model.addTrack(track);
        var source=ActorAnimationAssetEditing.create(model,library,"project:shared","Shared",3);
        source.getOrCreateBoneTrack("head").scale().put(1,new Vector3f(2),InterpolationMode.LINEAR);
        var spawn=new com.director.timeline.model.entity.EntitySpawnClip("Actor",0,3);spawn.setBoneAnimationId(source.id());
        spawn.setPreset(new com.director.timeline.model.entity.ActorPresetBinding(source.id(),false,1,
                com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT));
        payload.addClip(spawn);var wrapper=new com.director.timeline.model.entity.EntityTimelineClip(spawn,0);track.addClip(wrapper);
        var child=spawn.getBoneAnimation();var childWrapper=child.getTimelineClip();
        child.setLoop(true); child.setSpeed(1.7f);
        child.addEvent(new com.director.timeline.model.entity.AnimationEvent(.3f,
                new com.director.timeline.playback.entity.EntityActionEvent(
                        com.director.timeline.model.entity.EntityActionClip.ActionType.PLAY_SOUND,
                        java.util.Map.of("soundId","minecraft:block.note_block.hat"))));
        var copy=ActorAnimationAssetEditing.makeIndependent(model,library,track,child,"project:copy","Copy");
        assertEquals(copy.id(),spawn.getBoneAnimationId());assertSame(child,spawn.getBoneAnimation());
        assertSame(childWrapper,spawn.getBoneAnimation().getTimelineClip());assertSame(wrapper,spawn.getTimelineClip());
        assertEquals(source.id(),spawn.getPreset().animationId());assertEquals(1,track.getClips().size());
        copy.getOrCreateBoneTrack("head").scale().put(1,new Vector3f(3),InterpolationMode.LINEAR);
        assertEquals(2,source.sample(1).localTransform("head").scale().x);
        assertThrows(IllegalArgumentException.class,()->ActorAnimationAssetEditing.delete(model,library,source.id()));
        assertTrue(history.undo());assertEquals(source.id(),spawn.getBoneAnimationId());assertFalse(library.contains(copy.id()));
        assertTrue(history.redo());assertEquals(copy.id(),spawn.getBoneAnimationId());assertSame(child,spawn.getBoneAnimation());
        assertEquals(1, child.getEvents().size()); assertTrue(child.isLoop()); assertEquals(1.7f, child.getSpeed());
        com.director.actor.ActorRegistryManager.setRegistry(null);
    }

    @Test void duplicateIsIndependentAndCannotOverwriteOriginal() {
        var original = ActorAnimationAssetEditing.create(model, library, "project:a", "A", 3f);
        original.getOrCreateBoneTrack(HumanoidRig.HEAD).scale().put(1f, new Vector3f(2f), InterpolationMode.SMOOTH);
        original.addMarker(new AnimationMarker(1f, "accent"));
        assertThrows(IllegalArgumentException.class, () ->
                ActorAnimationAssetEditing.duplicate(model, library, original.id(), original.id(), "replacement"));
        assertSame(original, library.find(original.id()).orElseThrow());
        var copy = ActorAnimationAssetEditing.duplicate(model, library, original.id(), "project:b", "B");
        copy.getOrCreateBoneTrack(HumanoidRig.HEAD).scale().put(1f, new Vector3f(3f), InterpolationMode.STEP);
        assertEquals(2f, original.getOrCreateBoneTrack(HumanoidRig.HEAD).scale().findAt(1f).orElseThrow().value().x);
        assertEquals(original.markers(), copy.markers());
        assertTrue(history.undo());
        assertFalse(library.contains(copy.id()));
        assertTrue(history.redo());
        assertSame(copy, library.find(copy.id()).orElseThrow());
    }

    @Test void referencedAssetsAreProtectedAndAttachmentUndoUpdatesBothRepresentations() {
        var asset = ActorAnimationAssetEditing.create(model, library, "project:a", "A", 3f);
        var track = new TimelineTrack("Actor", TrackType.ACTOR);
        var payload = track.getOrCreateActorTrackPayload();
        var registry = new com.director.actor.ActorRegistry();
        com.director.actor.ActorRegistryManager.setRegistry(registry);
        var actor = registry.createActor("Player", com.director.actor.ActorType.PLAYER);
        payload.setActorRef(com.director.actor.ActorRef.of(actor));
        model.addTrack(track);
        ActorAnimationAssetEditing.attach(model, library, asset.id(), track);
        payload.getClips().getFirst().setMuted(true);
        assertEquals(1, ActorAnimationAssetEditing.referenceCount(model, asset.id()));
        assertThrows(IllegalArgumentException.class, () -> ActorAnimationAssetEditing.delete(model, library, asset.id()));
        ActorAnimationAssetEditing.rename(model, library, asset.id(), "Renamed");
        assertEquals(1, ActorAnimationAssetEditing.referenceCount(model, asset.id()));
        assertTrue(history.undo());
        assertEquals("A", asset.name());
        assertTrue(history.undo());
        assertTrue(payload.getClips().isEmpty());
        assertTrue(track.getClips().isEmpty());
        ActorAnimationAssetEditing.delete(model, library, asset.id());
        assertFalse(library.contains(asset.id()));
        assertTrue(history.undo());
        assertSame(asset, library.find(asset.id()).orElseThrow());
    }
}
