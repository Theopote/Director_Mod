package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.ActorPerformance.Step;
import com.director.actor.animation.SequenceMotion;
import com.director.actor.animation.asset.*;
import com.director.actor.animation.pack.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.ActorEventSources;
import com.director.timeline.playback.entity.EntityActionEvent;
import com.director.actor.rig.skeleton.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SequenceMotionTest {
    @Test void effectsKeepTheirTimingAcrossTemplateAndPack(@TempDir Path root) throws Exception {
        var original=source();
        original.addMarker(new AnimationMarker(.25f,"Step",new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1)));
        original.addMarker(AnimationMarker.event(.5f,"Dust",new EntityActionEvent(
                EntityActionClip.ActionType.SPAWN_PARTICLE,java.util.Map.of("count",3))));
        original.addMarker(AnimationMarker.event(.75f,"Impact",new EntityActionEvent(
                EntityActionClip.ActionType.CAMERA_SHAKE,java.util.Map.of("duration",.4))));
        var step=new Step("embedded",2,1,0,.25f,SequenceMotion.capture(original));
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,2,true,0,0,0,List.of(step));
        var template=SequenceTemplate.decode(new SequenceTemplate(recipe,1).encode());
        var asset=template.recipe().bake("test:effects","Effects",HumanoidRig.DEFINITION);
        var file=root.resolve("effects.dirpack");
        AnimationPackIO.exportPack(file,"effects","Effects","A","1","","",List.of(),List.of(asset));
        var imported=new AnimationAssetLibrary();
        AnimationPackIO.importPack(file,imported,AnimationPackIO.ConflictPolicy.RENAME);
        var restored=imported.find(asset.id()).orElseThrow();
        assertEquals(6,restored.markers().size());
        var library=AnimationAssetLibrary.getInstance();
        assertTrue(library.addIfAbsent(restored));
        try {
            var track=new ActorTrack("Effects");
            var clip=new EntityAnimationClip("Effects",1,3);
            clip.setAnimationId(restored.id());
            clip.setLoop(false);
            track.addClip(clip);
            var events=ActorEventSources.collect(track,0,4,type->true,true);
            assertEquals(6,events.size());
            for (int i=0;i<6;i++) {
                assertEquals(1+i/3+(1+i%3)*.125f,events.get(i).time(),.0001f);
                assertEquals(original.markers().get(i%3).resolvedAction().type(),events.get(i).action().type());
            }
        } finally { library.remove(restored.id()); }
    }

    @Test void regenerationPreservesEditedRemovedAndAddedEventsAcrossClocks() {
        var input=source();
        var sound=new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1);
        input.addMarker(new AnimationMarker(.25f,"Removed",sound));
        input.addMarker(new AnimationMarker(.5f,"Moved",sound));
        input.addMarker(AnimationMarker.event(.75f,"Dust",new EntityActionEvent(
                EntityActionClip.ActionType.SPAWN_PARTICLE,java.util.Map.of("count",3))));
        var snapshot=SequenceMotion.capture(input);
        var old=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(new Step("embedded",1,1,0,.25f,snapshot)))
                .withClock(List.of(new ActorPerformance.RateChange(.5f,2)));
        var asset=old.bake("project:old","Old",HumanoidRig.DEFINITION);
        asset.setMarkers(List.of(asset.markers().getLast(),
                new AnimationMarker(old.mapped(1),"Moved",new AnimationMarker.Sound(sound.soundId(),.3f,1)),
                new AnimationMarker(old.mapped(1.5f),"Added",sound)));
        var restored=AnimationAssetPersistence.fromJsonObject(AnimationAssetPersistence.toJsonObject(asset));
        var next=new ActorPerformance.Recipe(ActorPerformance.GREETING,.6f,2,true,0,0,0,
                List.of(new Step("embedded",2,1,0,.25f,snapshot)))
                .withClock(List.of(new ActorPerformance.RateChange(.25f,.5f)));
        var baked=next.bake("project:next","New",asset.rig());
        PerformanceEventEdits.preserve(restored,baked);
        assertEquals(List.of("Dust","Moved","Added","Removed","Moved","Dust"),
                baked.markers().stream().map(AnimationMarker::name).toList());
        assertEquals(next.mapped(.5f),baked.markers().get(1).time(),.0001f);
        assertEquals(.3f,baked.markers().get(1).sound().volume(),.0001f);
        assertEquals(next.mapped(.75f),baked.markers().get(2).time(),.0001f);
        assertEquals(3,restored.markers().size());
        baked.addMarker(new AnimationMarker(next.mapped(1.75f),"Last",sound));
        var reduced=old.bake("project:short","Short",asset.rig());
        PerformanceEventEdits.preserve(baked,reduced);
        assertEquals(List.of("Dust","Moved","Added","Last"),reduced.markers().stream().map(AnimationMarker::name).toList());
        assertEquals(old.mapped(1.5f),reduced.markers().getLast().time(),.0001f);
    }

    @Test void identifiedStepsSurviveReorderSourceRenameAndPackRoundTrip(@TempDir Path dir) throws Exception {
        var original=source();
        var sound=new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1);
        var first=new AnimationMarker(.25f,"A",sound).identified(java.util.UUID.randomUUID());
        var second=new AnimationMarker(.75f,"B",sound).identified(java.util.UUID.randomUUID());
        original.setMarkers(List.of(first,second));
        var a=new Step(SequenceMotion.capture(original)).independentCopy();
        var b=a.independentCopy();
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(a,b));
        var edited=recipe.bake("project:before","Before",original.rig());
        var markers=List.copyOf(edited.markers());
        var changed=new AnimationMarker(second.time(),"Override",sound).identified(markers.get(1).eventId());
        edited.setMarkers(List.of(changed,markers.get(2),markers.get(3)));
        var file=dir.resolve("events.dirpack");
        AnimationPackIO.exportPack(file,"events","Events","A","1","","",List.of(),List.of(edited));
        var library=new AnimationAssetLibrary();
        AnimationPackIO.importPack(file,library,AnimationPackIO.ConflictPolicy.RENAME);
        var restored=library.find(edited.id()).orElseThrow();
        assertEquals(edited.markers(),restored.markers());
        assertEquals(recipe,restored.recipe());
        original.setMarkers(List.of(new AnimationMarker(.1f,"Renamed",sound).identified(second.eventId()),
                new AnimationMarker(1,"A2",sound).identified(first.eventId())));
        var updated=new Step("embedded",1,1,0,.25f,SequenceMotion.capture(original),null,a.stepId());
        var next=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(b,updated));
        var encoded=SequenceTemplate.decode(new SequenceTemplate(next,1).encode());
        var result=encoded.recipe().bake("project:after","After",original.rig());
        var review=PerformanceEventEdits.review(restored,result.recipe());
        var rows=review.rows();
        assertEquals(1,rows.stream().filter(r->r.kind()==PerformanceEventEdits.Kind.OVERRIDE).count());
        assertEquals(1,rows.stream().filter(r->r.kind()==PerformanceEventEdits.Kind.SUPPRESSED).count());
        assertEquals(2,rows.stream().filter(r->r.kind()==PerformanceEventEdits.Kind.MOVE).count());
        int suppressed=rows.indexOf(rows.stream().filter(r->r.kind()==PerformanceEventEdits.Kind.SUPPRESSED).findFirst().orElseThrow());
        int override=rows.indexOf(rows.stream().filter(r->r.kind()==PerformanceEventEdits.Kind.OVERRIDE).findFirst().orElseThrow());
        assertEquals(List.of("A","B","Override","A2"),review.resolve(java.util.Set.of(suppressed))
                .stream().map(AnimationMarker::name).toList());
        assertEquals(List.of("A","B","Renamed"),review.resolve(java.util.Set.of(override))
                .stream().map(AnimationMarker::name).toList());
        assertEquals(result.markers(),review.resolve(java.util.Set.of(suppressed,override)));
        assertEquals(3,restored.markers().size());
        PerformanceEventEdits.preserve(restored,result);
        assertEquals(List.of("A","B","Override"),result.markers().stream().map(AnimationMarker::name).toList());
        assertEquals(markers.get(2).eventId(),result.markers().getFirst().eventId());
        assertEquals(changed.eventId(),result.markers().getLast().eventId());
        assertEquals(2+b.transition()+.1f,result.markers().getLast().time(),.0001f);
        assertThrows(IllegalArgumentException.class,()->original.setMarkers(List.of(first,first)));
        assertThrows(IllegalArgumentException.class,()->new ActorPerformance.Recipe(
                ActorPerformance.GREETING,1,1,false,0,0,0,List.of(a,a)));
    }

    @Test void legacySameNamedMotionsMatchBySourceContentAndNotListOrder() {
        var input=source();
        var sound=new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1);
        input.addMarker(new AnimationMarker(.25f,"Cue",sound));
        var a=new Step(SequenceMotion.capture(input));
        input.setMarkers(List.of(new AnimationMarker(.75f,"Cue",sound)));
        var b=new Step(SequenceMotion.capture(input));
        var before=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(a,b))
                .bake("project:before","Before",input.rig());
        before.setMarkers(List.of(before.markers().getLast()));
        var after=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(b,a))
                .bake("project:after","After",input.rig());
        PerformanceEventEdits.preserve(before,after);
        assertEquals(1,after.markers().size());
        assertEquals(.75f,after.markers().getFirst().time(),.0001f);
    }

    @Test void reviewDistinguishesReplacementRemovalAndNewSourceEvents() {
        var input=source();
        var sound=new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1);
        var id=java.util.UUID.randomUUID();
        input.addMarker(new AnimationMarker(.2f,"Original",sound).identified(id));
        input.addMarker(new AnimationMarker(.3f,"Removed",sound).identified(java.util.UUID.randomUUID()));
        var step=new Step(SequenceMotion.capture(input)).independentCopy();
        var old=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(step))
                .bake("project:before","Before",input.rig());
        input.setMarkers(List.of(new AnimationMarker(.2f,"Replacement",sound).identified(id),
                new AnimationMarker(.4f,"Added",sound).identified(java.util.UUID.randomUUID())));
        var updated=new Step("embedded",1,1,0,.25f,SequenceMotion.capture(input),null,step.stepId());
        var next=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(updated));
        var review=PerformanceEventEdits.review(old,next);
        assertEquals(List.of(PerformanceEventEdits.Kind.REPLACE,PerformanceEventEdits.Kind.REMOVE,
                PerformanceEventEdits.Kind.ADD),review.rows().stream().map(PerformanceEventEdits.Row::kind).toList());
        var baked=next.bake("project:after","After",input.rig());
        assertEquals(baked.markers(),review.resolve(java.util.Set.of()));
        old.setMarkers(List.of());
        assertThrows(IllegalArgumentException.class,()->review.apply(old,baked,java.util.Set.of()));
    }

    private AnimationAsset source() {
        return new AnimationAsset("project:hand","Hand",HumanoidRig.DEFINITION,2,AnimationLoopMode.ONCE);
    }

    @Test void embeddedMotionKeepsTimingEaseAndIndependenceAcrossPack(@TempDir Path root) throws Exception {
        var original=source();
        var track=original.getOrCreateBoneTrack("right_arm").rotation();
        var ease=new BezierEase(.1f,.5f,.6f,1);
        track.put(.2f,new Quaternionf().rotationX(-.3f),InterpolationMode.BEZIER,ease);
        track.put(1.6f,new Quaternionf().rotationX(-1.5f),InterpolationMode.STEP);
        track.put(2,new Quaternionf().rotationX(-1f),InterpolationMode.LINEAR);
        var snapshot=SequenceMotion.capture(original);
        var step=new Step("embedded",2,1,.5f,.25f,snapshot);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,true,0,0,.2f,List.of(step,new Step("nod")));
        var asset=recipe.bake("project:composed","Combined",ArticulatedPlayerRig.DEFINITION);
        assertEquals(2.85f,asset.duration(),.0001f);
        for (float t:new float[]{0,.2f,.4f,.6f,.9f,1,1.3f,1.5f})
            assertEquals(original.sample(Math.min(t*2,2)).localTransform("right_arm").rotation().angle(),
                    asset.sample(t).localTransform("left_arm").rotation().angle(),.0001f);
        track.put(2,new Quaternionf(),InterpolationMode.LINEAR);
        var file=root.resolve("composed.dirpack");
        AnimationPackIO.exportPack(file,"test:combined","Combined","Creator","1","","",List.of(),List.of(asset),List.of());
        var library=new AnimationAssetLibrary();
        AnimationPackIO.importPack(file,library,AnimationPackIO.ConflictPolicy.RENAME);
        assertFalse(library.contains(original.id()));
        var loaded=library.find(asset.id()).orElseThrow().recipe();
        assertEquals(recipe,loaded);
        var rebuilt=loaded.bake("project:rebuilt","Again",HumanoidRig.DEFINITION);
        assertEquals(1,rebuilt.sample(1.3f).localTransform("left_arm").rotation().angle(),.001f);
        assertEquals(ease,rebuilt.findBoneTrack("left_arm").orElseThrow().rotation().keyframes().get(1).ease());
    }

    @Test void fullBodyLinksPreserveSparseChannelsAndTimedProps(@TempDir Path root) throws Exception {
        var rig=ArticulatedPlayerRig.DEFINITION;
        var original=new AnimationAsset("test:full","Full",rig,2,AnimationLoopMode.ONCE);
        var rootTrack=original.getOrCreateBoneTrack("root").translation();
        rootTrack.put(0,new Vector3f(),InterpolationMode.LINEAR);
        rootTrack.put(2,new Vector3f(2,0,0),InterpolationMode.LINEAR);
        original.getOrCreateBoneTrack("right_shin").scale().put(0,new Vector3f(2,1,1),InterpolationMode.LINEAR);
        original.getOrCreateBoneTrack("right_forearm").rotation().put(0,new Quaternionf().rotateY(.6f),InterpolationMode.LINEAR);
        original.addMarker(AnimationMarker.event(.5f,"Axe",new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                java.util.Map.of("slot","MAIN_HAND","propId","iron_axe","offsetX",.25f))));
        AnimationPackIO.exportPack(root.resolve("body.dirpack"),"body","Body","A","1","","",List.of(),List.of(original));
        var store=GlobalAnimationPackStore.forDirectory(root);
        store.syncInto(new AnimationAssetLibrary());
        var base=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,2,true,0,.25f,.25f,
                List.of(new Step("wave",2,1,.25f,.2f)));
        var template=new PerformanceTemplate("Test",new SequenceTemplate(base,1).encode());
        var linked=store.linkStep(template,0,0,"body",original.id());
        var sequence=SequenceTemplate.decode(store.resolveTemplate(linked).orElseThrow().code());
        var recipe=sequence.recipe().withClock(List.of(new ActorPerformance.RateChange(.75f,2)));
        assertThrows(IllegalArgumentException.class,()->recipe.bake("test:no","No",HumanoidRig.DEFINITION));
        var motion=recipe.bake("test:full_composed","Full",rig);
        var sampled=motion.sample(.75f);
        assertEquals(-1f,sampled.localTransform("root").translation().x,.0001f);
        assertEquals(2f,sampled.localTransform("left_shin").scale().x,.0001f);
        assertEquals(RigPose.SCALE,sampled.authoredChannels(rig.requireBoneIndex("left_shin")));
        assertEquals(RigPose.TRANSLATION,sampled.authoredChannels(rig.requireBoneIndex("root")));
        assertTrue(sampled.localTransform("left_forearm").rotation().y<0);
        assertEquals(2,motion.markers().size());
        assertEquals(.5f,motion.markers().getFirst().time(),.0001f);
        assertEquals(recipe.mapped(2.25f),motion.markers().getLast().time(),.0001f);
        var action=motion.markers().getFirst().action();
        assertEquals("OFF_HAND",action.params().get("slot"));
        assertEquals(-.25,action.params().get("offsetX"));
        var restored=AnimationAssetPersistence.fromJsonObject(AnimationAssetPersistence.toJsonObject(motion));
        assertEquals(recipe,restored.recipe());
        var library=AnimationAssetLibrary.getInstance();
        assertTrue(library.addIfAbsent(restored));
        try {
            var track=new ActorTrack("Full");
            var clip=new EntityAnimationClip("Full",1,1+restored.duration()/2);
            clip.setAnimationId(restored.id());
            clip.setSpeed(2);
            clip.setLoop(false);
            track.addClip(clip);
            var events=ActorEventSources.collect(track,0,10,type->true,true);
            assertEquals(2,events.size());
            assertEquals(1.25f,events.getFirst().time(),.0001f);
            assertEquals("OFF_HAND",events.getFirst().action().params().get("slot"));
            clip.addEvent(new AnimationEvent(.5f/restored.duration(),events.getFirst().action(),AnimationEvent.Timing.ANIMATION));
            assertEquals(2,ActorEventSources.collect(track,0,10,type->true,true).size());
            var preview=new com.director.actor.prop.ActorPropTimelineSampler.Preview();
            preview.exclude(java.util.Set.of(clip));
            assertTrue(com.director.actor.prop.ActorPropTimelineSampler.heldAt(track,1.5f,false,preview).isEmpty());
            assertFalse(com.director.actor.prop.ActorPropTimelineSampler.heldAt(track,1.5f).isEmpty());
            clip.setMuted(true);
            assertTrue(ActorEventSources.collect(track,0,10,type->true,true).isEmpty());
        } finally { library.remove(restored.id()); }
    }

    @Test void vectorOnlyAndPropOnlyStepsKeepTheirOwnChannelsAndReturnToRest() {
        var translated=source();
        translated.getOrCreateBoneTrack("root").translation().put(0,new Vector3f(2,0,0),InterpolationMode.STEP);
        var prop=source();
        prop.addMarker(AnimationMarker.event(0,"Drop",new EntityActionEvent(EntityActionClip.ActionType.DETACH_PROP,
                java.util.Map.of("slot","MAIN_HAND"))));
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,.5f,1,false,0,0,0,List.of(
                new Step(SequenceMotion.capture(translated)),new Step(SequenceMotion.capture(prop))));
        var sequence=new SequenceTemplate(recipe,1);
        assertEquals(sequence,SequenceTemplate.decode(sequence.encode()));
        var result=recipe.bake("test:mixed","Mixed",HumanoidRig.DEFINITION);
        assertEquals(1,result.sample(1).localTransform("root").translation().x,.0001f);
        assertEquals(0,result.sample(3).localTransform("root").translation().x,.0001f);
        assertEquals(recipe.cueTime(1,0),result.markers().getFirst().time());
        assertTrue(result.findBoneTrack("root").orElseThrow().rotation().isEmpty());
        prop.addMarker(new AnimationMarker(1,"unsupported"));
        assertThrows(IllegalArgumentException.class,()->SequenceMotion.capture(prop));
    }

    @Test void acceptsLegAndMixedChannelsButRejectsEmptyMotion() {
        var asset=source();
        assertThrows(IllegalArgumentException.class,()->SequenceMotion.capture(asset));
        asset.getOrCreateBoneTrack("left_leg").rotation().put(0,new Quaternionf(),InterpolationMode.LINEAR);
        assertTrue(SequenceMotion.capture(asset).channels().containsKey("left_leg"));
        var mixed=source();
        mixed.getOrCreateBoneTrack("head").rotation().put(0,new Quaternionf(),InterpolationMode.LINEAR);
        mixed.getOrCreateBoneTrack("head").translation().put(0,new Vector3f(),InterpolationMode.LINEAR);
        assertTrue(SequenceMotion.capture(mixed).extras().translations().containsKey("head"));
        assertThrows(IllegalArgumentException.class,()->new Step("embedded"));
    }

    @Test void oneDragIsOneUndoAndAnEditClearsRedo() {
        var history=new SequenceHistory();
        var first=new SequenceHistory.State(List.of(new Step("wave")),0);
        var mid=new SequenceHistory.State(List.of(new Step("wave",2,1,0,.2f)),0);
        var last=new SequenceHistory.State(List.of(new Step("wave",3,1,0,.2f)),0);
        history.record(first,mid.steps(),true);
        history.record(mid,last.steps(),true);
        history.record(last,last.steps(),false);
        assertEquals(first,history.restore(last,true));
        assertFalse(history.canUndo());
        assertEquals(last,history.restore(first,false));
        history.restore(last,true);
        history.record(first,mid.steps(),false);
        assertFalse(history.canRedo());
        history.reset();
        assertFalse(history.canUndo());
    }
}
