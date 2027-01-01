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

    @Test void performancePackRetainsBakedRotationAndTiming(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws java.io.IOException {
        var file=dir.resolve("greeting.dirpack");
        var original=com.director.actor.animation.ActorPerformance.GREETING.bake("project:greeting","问候",
                com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION,1.25f,3);
        com.director.actor.animation.pack.AnimationPackIO.exportPack(file,"demo","Demo","Author","1",
                "","",java.util.List.of(),java.util.List.of(original));
        var inspected=com.director.actor.animation.pack.AnimationPackIO.inspectPack(file);
        assertTrue(inspected.warnings().isEmpty());
        var restored=inspected.assets().getFirst();
        assertEquals(original.duration(),restored.duration());
        assertEquals(original.purpose(),restored.purpose());
        assertEquals(original.recipe(),restored.recipe());
        for (float t=0;t<original.duration();t+=.17f)
            for (String bone:original.boneTracks().keySet())
                assertEquals(1,Math.abs(original.sample(t).localTransform(bone).rotation()
                        .dot(restored.sample(t).localTransform(bone).rotation())),.0001);
    }

    @Test void mirrorSeedAndFadesSurviveRegeneration() {
        var preset=com.director.actor.animation.ActorPerformance.FAREWELL;
        var recipe=new com.director.actor.animation.ActorPerformance.Recipe(preset,1,2,true,41,.5f,1);
        var motion=recipe.bake("demo:wave","Demo",HumanoidRig.DEFINITION);
        var saved=AnimationAssetPersistence.copy(motion);
        assertEquals(recipe,saved.recipe());
        var repeat=saved.recipe().bake("demo:copy","Demo",HumanoidRig.DEFINITION);
        assertEquals(2*(.5+1.2+.2+1.4+1),motion.duration(),.0001);
        float angle=motion.sample(.5f).localTransform("left_arm").rotation().angle();
        assertTrue(angle>0 && angle<1.2f);
        assertEquals(0,motion.sample(.5f).localTransform("right_arm").rotation().angle(),.001);
        assertEquals(angle,repeat.sample(.5f).localTransform("left_arm").rotation().angle());
        var instant=new com.director.actor.animation.ActorPerformance.Recipe(preset,1,2,false,0,0,0);
        assertEquals(1.2f,instant.bake("demo:instant","Instant",HumanoidRig.DEFINITION)
                .sample(0).localTransform("right_arm").rotation().angle(),.001);
    }

    @Test void performancesHaveFiniteEditableKeysAndReturnToRest() {
        for (var preset:com.director.actor.animation.ActorPerformance.values()) {
            var motion=preset.bake("local:test","Demo",HumanoidRig.DEFINITION,1,1);
            var twice=preset.bake("local:two","Demo",HumanoidRig.DEFINITION,.5f,2);
            assertEquals(motion.duration()*2,twice.duration(),.0001);
            assertEquals(motion.duration(),motion.latestAuthoredTime(),.0001);
            assertFalse(motion.boneTracks().containsKey("left_leg"));
            for (var bone:motion.boneTracks().keySet()) {
                assertEquals(0,motion.sample(motion.duration()).localTransform(bone).rotation().angle(),.001);
                assertTrue(motion.findBoneTrack(bone).orElseThrow().rotation().size()>3);
            }
        }
        var farewell=com.director.actor.animation.ActorPerformance.FAREWELL;
        var half=farewell.bake("local:half","Half",HumanoidRig.DEFINITION,.5f,1);
        assertEquals(.6f,half.sample(.2f).localTransform("right_arm").rotation().angle(),.001);
        assertThrows(IllegalArgumentException.class,()->farewell.bake("a","A",HumanoidRig.DEFINITION,Float.NaN,1));
        assertThrows(IllegalArgumentException.class,()->farewell.bake("a","A",HumanoidRig.DEFINITION,1,0));
    }

    @Test void performanceAndProjectAssetUndoTogether() {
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
            var motion=com.director.actor.animation.ActorPerformance.GREETING.bake("local:demo","Greet",
                    com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION,1,2);
            assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.insertPerformance(model,track,9,library,motion,2));
            assertFalse(library.contains(motion.id()));
            ActorMotionDrop.insertPerformance(model,track,1,library,motion,2);
            var clip=payload.getClips().stream().filter(c->c instanceof com.director.timeline.model.entity.EntityAnimationClip)
                    .map(com.director.timeline.model.entity.EntityAnimationClip.class::cast).findFirst().orElseThrow();
            assertEquals(2,clip.getSpeed());
            assertEquals(1+motion.duration()/2,clip.getEndTime(),.0001);
            assertTrue(library.contains(motion.id()));
            assertEquals(2,track.getClips().size());
            assertEquals(1,ActorAnimationAssetEditing.referenceCount(model,motion.id()));
            assertTrue(history.undo());
            assertFalse(library.contains(motion.id()));
            assertEquals(1,payload.getClips().size());
            assertTrue(history.redo());
            assertSame(motion,library.find(motion.id()).orElseThrow());
            assertEquals(2,track.getClips().size());
            motion.addMarker(new com.director.actor.animation.asset.AnimationMarker(motion.duration()/2,"Manual"));
            var changed=com.director.actor.animation.ActorPerformance.FAREWELL.bake("local:next","New",motion.rig(),1,1);
            assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.savePerformance(model,track,1,library,changed,.25f,clip));
            assertFalse(library.contains(changed.id()));
            assertEquals(motion.id(),clip.getAnimationId());
            ActorMotionDrop.savePerformance(model,track,1,library,changed,1,clip);
            assertTrue(library.contains(motion.id()));
            assertEquals(changed.id(),clip.getAnimationId());
            assertEquals(1+changed.duration(),clip.getTimelineClip().getEndTime(),.0001);
            assertEquals("Manual",changed.markers().getFirst().name());
            assertEquals(changed.duration()/2,changed.markers().getFirst().time(),.0001f);
            assertTrue(history.undo());
            assertFalse(library.contains(changed.id()));
            assertEquals(motion.id(),clip.getAnimationId());
            assertEquals(2,clip.getSpeed());
            assertTrue(history.redo());
            assertEquals(changed.id(),clip.getAnimationId());
        } finally { com.director.actor.ActorRegistryManager.setRegistry(null); }
    }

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

    @Test void savingCustomSequenceIsIndependentAndUndoable() {
        var recipe=new com.director.actor.animation.ActorPerformance.Recipe(
                com.director.actor.animation.ActorPerformance.GREETING,1,1,false,0,.2f,.2f,
                java.util.List.of(new com.director.actor.animation.ActorPerformance.Step("jab")));
        var asset=recipe.bake("project:sequence","Custom",HumanoidRig.DEFINITION);
        ActorAnimationAssetEditing.savePerformanceAsset(model,library,asset);
        assertSame(asset,library.find(asset.id()).orElseThrow());
        assertThrows(IllegalArgumentException.class,()->ActorAnimationAssetEditing.savePerformanceAsset(model,library,asset));
        assertTrue(history.undo());
        assertFalse(library.contains(asset.id()));
        assertTrue(history.redo());
        assertEquals(recipe,library.find(asset.id()).orElseThrow().recipe());
    }
}
