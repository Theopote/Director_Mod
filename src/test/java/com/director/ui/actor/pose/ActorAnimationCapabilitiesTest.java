package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.animation.asset.*;
import com.director.actor.model.*;
import com.director.actor.prop.*;
import com.director.actor.rig.skeleton.*;
import com.director.actor.runtime.*;
import com.director.export.video.ActorEffectExportDiagnostics;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.*;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.entity.*;
import com.director.ui.timeline.commands.ResizeClipCommand;
import net.minecraft.util.math.Vec3d;
import org.joml.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ActorAnimationCapabilitiesTest {
    TimelineModel model;TimelineTrack owner;ActorTrack track;EntitySpawnClip spawn;Actor actor;
    @BeforeEach void setup() {
        var registry=new ActorRegistry();ActorRegistryManager.setRegistry(registry);actor=registry.createActor("Actor",ActorType.PLAYER);
        model=new TimelineModel(new TimelineViewportState());model.setSuppressPersistenceWrites(true);
        owner=new TimelineTrack("Actor",TrackType.ACTOR);track=owner.getOrCreateActorTrackPayload();track.setActorRef(ActorRef.of(actor));model.addTrack(owner);
        spawn=new EntitySpawnClip("Spawn",0,4);track.addClip(spawn);owner.addClip(new EntityTimelineClip(spawn,0));
        spawn.setBoneAnimationId("test:capabilities");
    }
    @AfterEach void cleanup() {ActorRegistryManager.setRegistry(null);}
    @Test void trimCommandPreservesEventsOwnedIntervalsRootKeysAndUndoRedo() {
        var event=new AnimationEvent(.75f,new EntityActionEvent(EntityActionClip.ActionType.CAMERA_SHAKE,Map.of()));
        spawn.getBoneAnimation().addEvent(event);
        var look=new EntityLookAtClip("Look",1,3);spawn.addLookTarget(look);
        var key=new EntityClipKeyframe(2);key.setRotation(20,0,0);spawn.addKeyframe(key);
        var command=new ResizeClipCommand(model,spawn.getTimelineClip(),0,4,1,4);
        command.execute();assertEquals(1,spawn.getSourceOffset());assertEquals(1,look.getStartTime());assertEquals(2.5f,key.getTime(),1e-4f);
        assertEquals(2,new EntityClipSampler(track).sampleSnapshot(2).animationLocalTime);
        assertEquals(List.of(3f),AnimationEventClock.times(track,spawn.getBoneAnimation(),event,1,4));
        command.undo();assertEquals(0,spawn.getSourceOffset());assertEquals(0,spawn.getStartTime());assertEquals(1,look.getStartTime());assertEquals(2f,key.getTime(),1e-4f);
        command.execute();assertEquals(1,spawn.getSourceOffset());assertEquals(1,spawn.getStartTime());assertEquals(1,look.getStartTime());assertEquals(2.5f,key.getTime(),1e-4f);
        spawn.setTimeRange(3,6);assertEquals(1,spawn.getSourceOffset());assertEquals(2,spawn.sourceTime(4));
        assertEquals(3,look.getStartTime());
    }
    @Test void trimKeepsAnimationPhaseAndClipMarkerInTheirVisibleWindow() {
        var animation=new EntityAnimationClip("Animation",0,4);animation.setAnimationId("test:clip");animation.setLoop(false);
        var event=new AnimationEvent(.25f,new EntityActionEvent(EntityActionClip.ActionType.CAMERA_SHAKE,Map.of()));animation.addEvent(event);
        animation.trimTimeRange(2,4);
        assertTrue(AnimationEventClock.times(null,animation,event,0,4).isEmpty());
        animation.trimTimeRange(1,4);assertEquals(List.of(1f),AnimationEventClock.times(null,animation,event,0,4));
    }
    @Test void cameraShakeMatchesPreviewExportAndOutOfOrderSampling() {
        spawn.getBoneAnimation().addEvent(new AnimationEvent(.25f,new EntityActionEvent(EntityActionClip.ActionType.CAMERA_SHAKE,Map.of("duration",1f))));
        var at=ActorCameraShakeSampler.sample(model,CameraSample.EMPTY,1.1f);assertNotEquals(CameraSample.EMPTY,at);
        ActorCameraShakeSampler.sample(model,CameraSample.EMPTY,3);
        try(var ignored=TimelineSamplingContext.open(TimelineSamplingContext.EXPORT)) {
            assertEquals(at,ActorCameraShakeSampler.sample(model,CameraSample.EMPTY,1.1f));
            assertSame(CameraSample.EMPTY,ActorCameraShakeSampler.sample(model,CameraSample.EMPTY,3));
        }
        owner.setMuted(true);assertSame(CameraSample.EMPTY,ActorCameraShakeSampler.sample(model,CameraSample.EMPTY,1.1f));
    }
    @Test void exportExplicitlyDiagnosesParticlesAndHonorsMutedEvents() {
        var event=new AnimationEvent(.5f,new EntityActionEvent(EntityActionClip.ActionType.SPAWN_PARTICLE,Map.of()));spawn.getBoneAnimation().addEvent(event);
        assertThrows(IllegalStateException.class,()->ActorEffectExportDiagnostics.requireSupported(model,0,4));
        var settings=new com.director.export.video.VideoExportSettings();settings.format=com.director.export.video.VideoExportSettings.FORMAT_PNG_STILL;
        settings.stillTime=0;assertDoesNotThrow(()->ActorEffectExportDiagnostics.requireSupported(model,settings));
        settings.stillTime=3;assertThrows(IllegalStateException.class,()->ActorEffectExportDiagnostics.requireSupported(model,settings));
        spawn.setBoneAnimationMuted(true);assertDoesNotThrow(()->ActorEffectExportDiagnostics.requireSupported(model,0,4));
    }
    @Test void modelPickingUsesBoneGeometryOutsideHostAndHandlesScaleRotation() {
        var pose=new RigPose(HumanoidRig.DEFINITION);
        var model=new CustomModelDefinition("test:model","Model",pose.rig().id(),List.of(new BoneCuboid("head",new Vector3f(2,0,0),new Vector3f(1),"minecraft:stone")));
        var world=RigWorldPose.resolve(pose,new Matrix4f().translate(3,2,1).rotateY(.5f).scale(2,.8f,1));
        var matrix=world.transform(pose.rig().requireBoneIndex("head"));
        var a=matrix.transformPosition(new Vector3f(2.5f,.5f,-3));var b=matrix.transformPosition(new Vector3f(2.5f,.5f,3));
        var hit=ActorModelPicking.raycast(model,world,new Vec3d(a.x,a.y,a.z),new Vec3d(b.x,b.y,b.z)).orElseThrow();
        var local=matrix.invert().transformPosition(new Vector3f((float)hit.x,(float)hit.y,(float)hit.z));
        assertEquals(2.5f,local.x,1e-5f);assertEquals(.5f,local.y,1e-5f);assertEquals(0,local.z,1e-5f);
    }
    @Test void gazeLimitsAndBodyShareAreDeterministicAndPersisted() {
        var settings=new ActorGazeSettings(true,30,25,.5f);
        var pose=new RigPose(HumanoidRig.DEFINITION);var target=new Vector3f(10,5,0);
        var result=ActorWorldPoseEvaluator.evaluate(pose,new Vector3f(),new Vector3f(),new Vector3f(1),false,false,target,1,settings);
        var head=result.pose().localTransform("head").rotation().getEulerAnglesYXZ(new Vector3f());
        assertTrue(java.lang.Math.abs(head.y)<=java.lang.Math.toRadians(30)+1e-5);
        assertTrue(java.lang.Math.abs(head.x)<=java.lang.Math.toRadians(25)+1e-5);
        assertNotEquals(new Quaternionf(),result.pose().localTransform("body").rotation());
        assertEquals(result.pose().localTransform("head").rotation(),ActorWorldPoseEvaluator.evaluate(pose,new Vector3f(),new Vector3f(),new Vector3f(1),false,false,target,1,settings).pose().localTransform("head").rotation());
        var look=new EntityLookAtClip("Look",0,4);look.setGazeSettings(settings);
        var restored=(EntityLookAtClip)TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(look));
        assertEquals(settings,restored.getGazeSettings());
        assertThrows(IllegalArgumentException.class,()->new ActorGazeSettings(true,Float.NaN,20,0));
    }
    @Test void gripMovesBothHandsTowardFixedTargetsAndHonorsZeroWeight() {
        var pose=new RigPose(ArticulatedPlayerRig.DEFINITION);
        var grip=new ActorGripSettings(true,1,-.25f,0,0,.25f,0,0,0,-1,-1);
        var attachment=new ActorPropTimelineSampler.Attachment("stone",0,.15f,.35f,0,0,0,1,"FIXED",grip);
        for(boolean player:new boolean[]{false,true}) {
            var world=ActorWorldPoseEvaluator.resolve(pose,new Vector3f(),new Vector3f(),new Vector3f(1),player);
            var socket=ActorPropSocketResolver.gripSocket(world,player,new Vector3f(0,.15f,.35f),new Vector3f()).orElseThrow();
            var before=handError(world,player,socket,grip);
            var solved=ActorHandGripConstraint.apply(pose,new Vector3f(),new Vector3f(),new Vector3f(1),player,attachment);
            var after=handError(ActorWorldPoseEvaluator.resolve(solved,new Vector3f(),new Vector3f(),new Vector3f(1),player),player,socket,grip);
            assertTrue(after<before*.2f,"Both hands should converge; before="+before+" after="+after+" player="+player);
            assertEquals(solved.localTransform("right_arm").rotation(),ActorHandGripConstraint.apply(pose,new Vector3f(),new Vector3f(),new Vector3f(1),player,attachment).localTransform("right_arm").rotation());
        }
        var zero=new ActorGripSettings(true,0,-.25f,0,0,.25f,0,0,0,-1,-1);
        assertSame(pose,ActorHandGripConstraint.apply(pose,new Vector3f(),new Vector3f(),new Vector3f(1),false,new ActorPropTimelineSampler.Attachment("stone",0,0,0,0,0,0,1,"FIXED",zero)));
    }
    private float handError(RigWorldPose world,boolean player,Matrix4f prop,ActorGripSettings grip) {
        var right=ActorPropSocketResolver.resolve(world,player,ActorPropSlot.MAIN_HAND,new Vector3f(),new Vector3f()).orElseThrow().getTranslation(new Vector3f());
        var left=ActorPropSocketResolver.resolve(world,player,ActorPropSlot.OFF_HAND,new Vector3f(),new Vector3f()).orElseThrow().getTranslation(new Vector3f());
        return right.distanceSquared(prop.transformPosition(grip.right()))+left.distanceSquared(prop.transformPosition(grip.left()));
    }
    @Test void nestedEventParametersAreImmutableAndDefensivelyCopied() {
        var inner=new LinkedHashMap<String,Object>();inner.put("values",new ArrayList<>(List.of(1,2)));
        var action=new EntityActionEvent(EntityActionClip.ActionType.PLAY_SOUND,Map.of("metadata",inner));
        inner.put("values",List.of(8));
        var captured=(Map<?,?>)action.params().get("metadata");assertEquals(List.of(1,2),captured.get("values"));
        assertThrows(UnsupportedOperationException.class,()->captured.clear());
        assertThrows(UnsupportedOperationException.class,()->((List<?>)captured.get("values")).clear());
    }
    @Test void historicalGripLookupDuringFlightDoesNotRewindCurrentHeldProps() {
        var animation=spawn.getBoneAnimation();
        animation.addEvent(new AnimationEvent(0,new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("slot","MAIN_HAND","propId","stone"))));
        animation.addEvent(new AnimationEvent(.25f,new EntityActionEvent(EntityActionClip.ActionType.THROW_PROP,
                Map.of("slot","MAIN_HAND","targetX",2,"targetY",1,"targetZ",0,"flightTime",3))));
        animation.addEvent(new AnimationEvent(.5f,new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,
                Map.of("slot","OFF_HAND","propId","stone"))));
        var snapshot=ActorPropTimelineSampler.sampleTransforms(track,2.5f,(time,slot,attachment)->{
            var historical=ActorPropTimelineSampler.historicalHeldAt(track,java.lang.Math.nextDown(time));
            assertTrue(historical.containsKey(ActorPropSlot.MAIN_HAND));assertFalse(historical.containsKey(ActorPropSlot.OFF_HAND));
            return new Matrix4f();
        });
        assertEquals(1,snapshot.flights().size());assertEquals(Set.of(ActorPropSlot.OFF_HAND),snapshot.held().keySet());
        assertEquals(snapshot.held(),ActorPropTimelineSampler.heldAt(track,2.5f));
    }
}
