package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.animation.asset.*;
import com.director.actor.prop.*;
import com.director.actor.rig.*;
import com.director.actor.rig.skeleton.*;
import com.director.actor.runtime.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.*;
import net.minecraft.util.math.Vec3d;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ActorDeepReviewRegressionTest {
    TimelineCommandHistory history; Actor actor; TimelineModel model; TimelineTrack owner; ActorTrack track; EntitySpawnClip spawn;
    final AnimationAssetLibrary library=AnimationAssetLibrary.getInstance();
    final List<String> ids=new ArrayList<>();
    @BeforeEach void setup() {
        var registry=new ActorRegistry();ActorRegistryManager.setRegistry(registry);
        actor=registry.createActor("Probe",ActorType.PLAYER);
        model=new TimelineModel(new TimelineViewportState());model.setSuppressPersistenceWrites(true);
        owner=new TimelineTrack("Probe",TrackType.ACTOR);track=owner.getOrCreateActorTrackPayload();
        track.setActorRef(ActorRef.of(actor));model.addTrack(owner);
        spawn=new EntitySpawnClip("Spawn",0,4);track.addClip(spawn);
        var wrapper=new EntityTimelineClip(spawn,0);owner.addClip(wrapper);model.selectItem(wrapper,false);model.setCurrentTime(1);
        history=new TimelineCommandHistory();TimelineCommandBridge.bind(history);
    }
    @AfterEach void cleanup() {ids.forEach(library::remove);TimelineCommandBridge.bind(null);ActorRegistryManager.setRegistry(null);}
    AnimationAsset asset(String name,float duration) {
        String id="probe:deep-"+name;ids.add(id);
        var asset=new AnimationAsset(id,name,ArticulatedPlayerRig.DEFINITION,duration,AnimationLoopMode.ONCE);library.register(asset);return asset;
    }
    @Test void firstHeadKeyDoesNotBakeGazeTwice() {
        var rig=ArticulatedPlayerRig.DEFINITION;var base=ActorRouteGait.settle(ActorRouteGait.sample(new EntityClipSampler(track).sampleSnapshot(1),actor.getRigProfile(),new ActorRuntime()).pose,new EntityClipSampler(track).sampleSnapshot(1),actor.getRigProfile());var sample=new EntityClipSampler(track).sampleSnapshot(1);
        var before=ActorPoseEvaluator.evaluate(ActorType.PLAYER,actor.getRigProfile(),rig,base,sample,null,null,LimbBendMode.SMOOTH).pose();
        var target=new Vector3f(4,3,-5);var origin=new Vector3f();var scale=new Vector3f(1);
        var visible=ActorWorldPoseEvaluator.evaluate(before,origin,0,scale,true,target,.5f).pose();
        assertTrue(ActorEmbeddedAnimation.firstKey(model,owner,"head",RigPose.ROTATION,InterpolationMode.LINEAR,visible));
        ids.add(spawn.getBoneAnimationId());
        var context=ActorAnimationEditContext.capture(model,owner,spawn.getBoneAnimation());assertNotNull(context);
        var authored=context.asset().sample(context.assetTime());
        var current=new EntityClipSampler(track).sampleSnapshot(1);
        var composed=ActorPoseEvaluator.evaluate(ActorType.PLAYER,actor.getRigProfile(),rig,base,current,null,
                new ActorPoseEvaluator.Layer(authored,spawn.getBlendSettings(),1),LimbBendMode.SMOOTH).pose();
        var after=ActorWorldPoseEvaluator.evaluate(composed,origin,0,scale,true,target,.5f).pose();
        float dot=java.lang.Math.abs(visible.localTransform("head").rotation().dot(after.localTransform("head").rotation()));
        assertTrue(dot>.99999f,"Writing the first key must preserve the constrained preview");
    }
    @Test void extendingSpawnAuthorsAtNewTimeWithUndoableDuration() {
        assertTrue(ActorEmbeddedAnimation.firstKey(model,owner,"head",2,InterpolationMode.LINEAR));ids.add(spawn.getBoneAnimationId());
        spawn.setTimeRange(0,10);model.setCurrentTime(8);
        var context=ActorAnimationEditContext.capture(model,owner,spawn.getBoneAnimation());assertTrue(context.isCurrent());
        var pose=context.asset().sample(context.assetTime());pose.setLocalTransform("head",pose.localTransform("head").withRotation(new Quaternionf().rotateY(.8f)));
        assertTrue(ActorAnimationAuthoringService.keyPose(context,pose,List.of("head"),InterpolationMode.LINEAR,2));
        assertEquals(8,context.assetTime());assertEquals(8,context.asset().duration());
        assertTrue(context.asset().findBoneTrack("head").orElseThrow().rotation().findAt(8).isPresent());
        assertTrue(history.undo());assertEquals(4,context.asset().duration());assertTrue(history.redo());assertEquals(8,context.asset().duration());
    }
    @Test void leftTrimPreservesBoneSourceTimeAndPersistence() {
        var asset=asset("trim",4);asset.getOrCreateBoneTrack("head").rotation().put(0,new Quaternionf(),InterpolationMode.LINEAR);
        asset.getOrCreateBoneTrack("head").rotation().put(4,new Quaternionf().rotateY(1),InterpolationMode.LINEAR);
        spawn.setBoneAnimationId(asset.id());
        var sampler=new EntityClipSampler(track);var old=sampler.sampleSnapshot(2);
        spawn.trimTimeRange(1,4);var trimmed=sampler.sampleSnapshot(2);
        assertEquals(2,old.animationLocalTime);assertEquals(2,trimmed.animationLocalTime);
        var restored=(EntitySpawnClip)TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(spawn));assertEquals(1,restored.getSourceOffset());assertEquals(1,restored.getBoneAnimation().getSourceOffset());
    }
    @Test void eventParametersAreDetachedAndReplacementInvalidatesPropCache() {
        var asset=asset("mutable",4);spawn.setBoneAnimationId(asset.id());
        var params=new LinkedHashMap<String,Object>(Map.of("slot","MAIN_HAND","propId","stone"));
        var event=new AnimationEvent(.25f,new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,params));
        spawn.getBoneAnimation().addEvent(event);
        assertEquals("stone",ActorPropTimelineSampler.sample(track,2,t->Vec3d.ZERO).held().get(ActorPropSlot.MAIN_HAND).propId());
        long revision=track.samplingRevision();params.put("propId","dirt");
        assertThrows(UnsupportedOperationException.class,()->event.getAction().params().put("propId","dirt"));
        var cached=ActorPropTimelineSampler.sample(track,2,t->Vec3d.ZERO);
        assertEquals(revision,track.samplingRevision());assertEquals("stone",cached.held().get(ActorPropSlot.MAIN_HAND).propId());
        event.setAction(new EntityActionEvent(EntityActionClip.ActionType.ATTACH_PROP,params));
        assertTrue(track.samplingRevision()>revision);
        assertEquals("dirt",ActorPropTimelineSampler.sample(track,2,t->Vec3d.ZERO).held().get(ActorPropSlot.MAIN_HAND).propId());
    }
    @Test void clearingAndRebindingMatchesPersistence() {
        spawn.setBoneAnimationId("probe:old");spawn.getBoneAnimation().addEvent(new AnimationEvent(.5f,
                new EntityActionEvent(EntityActionClip.ActionType.PLAY_SOUND,Map.of("soundId","hat"))));
        spawn.setBoneAnimationId(null);
        var restored=(EntitySpawnClip)TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(spawn));
        spawn.setBoneAnimationId("probe:new");restored.setBoneAnimationId("probe:new");
        assertTrue(spawn.getBoneAnimation().getEvents().isEmpty());assertTrue(restored.getBoneAnimation().getEvents().isEmpty());
    }

    @Test void muteAndUndoChangeTheRuntimeFrameFingerprint() throws Exception {
        var runtime=ActorRuntimeController.getInstance();runtime.bind(model,ActorRegistryManager.getInstance());
        try {
            var fingerprint=ActorRuntimeController.class.getDeclaredMethod("appearanceFingerprint");fingerprint.setAccessible(true);
            int before=(int)fingerprint.invoke(runtime);
            var command=new ToggleTrackMuteCommand(model,owner);command.execute();
            assertTrue(owner.isMuted());assertNotEquals(before,fingerprint.invoke(runtime));
            command.undo();assertEquals(before,fingerprint.invoke(runtime));
        } finally {runtime.bind(null,null);}
    }
    @Test void unrelatedTrackAdditionPreservesConsumedMarkerCursor() throws Exception {
        spawn.setBoneAnimationId("probe:structural");
        spawn.getBoneAnimation().addEvent(new AnimationEvent(.25f,new EntityActionEvent(EntityActionClip.ActionType.CAMERA_SHAKE,Map.of())));
        var runtime=ActorRuntimeController.getInstance();
        try {
            runtime.bind(model,ActorRegistryManager.getInstance());
            var field=ActorRuntimeController.class.getDeclaredField("runtimes");field.setAccessible(true);
            var map=(Map<?,?>)field.get(runtime);var first=map.get(owner);
            var sf=first.getClass().getDeclaredField("sampler");sf.setAccessible(true);
            var original=(EntityClipSampler)sf.get(first);
            original.sampleAt(0);assertEquals(1,original.sampleAt(3).actionEvents.size());
            assertTrue(original.sampleAt(3).actionEvents.isEmpty());
            var camera=new TimelineTrack("Unrelated",TrackType.CAMERA);model.addTrack(camera);
            var replacement=(EntityClipSampler)sf.get(map.get(owner));
            assertSame(original,replacement);
            assertTrue(replacement.sampleAt(3).actionEvents.isEmpty());
            model.moveTrack(0,1);assertSame(original,sf.get(map.get(owner)));
            model.removeTrack(camera);assertSame(original,sf.get(map.get(owner)));
            assertTrue(original.sampleAt(3).actionEvents.isEmpty());
        } finally {runtime.bind(null,null);}
    }
    @Test void lateMarkerKeepsOccurrenceTimeAndDoesNotRestartExpiredShake() {
        spawn.setBoneAnimationId("probe:shake");
        spawn.getBoneAnimation().addEvent(new AnimationEvent(.25f,new EntityActionEvent(EntityActionClip.ActionType.CAMERA_SHAKE,Map.of("duration",.35f))));
        var sampler=new EntityClipSampler(track);sampler.sampleAt(0);
        var sample=sampler.sampleAt(3);var events=sample.actionEvents;assertEquals(1,events.size());
        var effects=ActorAnimationEventEffects.getInstance();effects.reset();
        try {
            var time=sample.actionOccurrences.getFirst().time();assertSame(events.getFirst(),sample.actionOccurrences.getFirst().action());
            assertEquals(1,time);effects.dispatch(null,events.get(0),time,actor.getActorId());
            var base=com.director.timeline.playback.camera.CameraSample.EMPTY;
            assertEquals(base,effects.decorate(base,3.1f));
            try(var scope=com.director.timeline.playback.TimelineSamplingContext.open(com.director.timeline.playback.TimelineSamplingContext.EXPORT)) {
                assertSame(base,effects.decorate(base,3.1f));
            }
        } finally {effects.reset();}
    }
}
