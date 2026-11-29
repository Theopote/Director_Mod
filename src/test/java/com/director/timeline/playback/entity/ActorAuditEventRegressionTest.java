package com.director.timeline.playback.entity;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.prop.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.google.gson.Gson;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ActorAuditEventRegressionTest {
    private final String id = "test:actor-audit-events";
    private AnimationAsset asset;
    @BeforeEach void setup() {
        asset = new AnimationAsset(id,"Audit",ArticulatedPlayerRig.DEFINITION,1,AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getInstance().register(asset);
    }
    @AfterEach void cleanup() { AnimationAssetLibrary.getInstance().remove(id); }
    private AnimationEvent event(float phase, EntityActionClip.ActionType type, Map<String,Object> params) {
        return new AnimationEvent(phase,new EntityActionEvent(type,params),AnimationEvent.Timing.ANIMATION);
    }
    private EntitySpawnClip spawn(ActorTrack track) {
        var spawn = new EntitySpawnClip("Spawn",0,10); spawn.setBoneAnimationId(id); track.addClip(spawn); return spawn;
    }
    @Test void embeddedReferenceRoundTripPreservesIdentityClockAndNestedEventParameters() {
        var track = new ActorTrack(); var spawn = spawn(track); var child = spawn.getBoneAnimation();
        child.setSpeed(1.6f); child.setLoop(true);
        child.addEvent(event(.25f,EntityActionClip.ActionType.PLAY_SOUND,
                Map.of("soundId","minecraft:block.note_block.hat","metadata",Map.of("values",List.of(1d,2d)))));
        child.addEvent(new AnimationEvent(.5f,new EntityActionEvent(EntityActionClip.ActionType.SET_VISIBILITY,Map.of("visible",false))));
        var gson = new Gson();
        var dto = gson.fromJson(gson.toJson(TimelineModelPersistence.entityClipToDTO(spawn)),TimelineModelPersistence.EntityClipDTO.class);
        var restored = (EntitySpawnClip)TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(child.getId(),restored.getBoneAnimation().getId());
        assertEquals(child.getEvents(),restored.getBoneAnimation().getEvents());
        assertEquals(1.6f,restored.getBoneAnimation().getSpeed()); assertTrue(restored.getBoneAnimation().isLoop());
        dto.spawnBoneAnimation = null;
        assertNotNull(((EntitySpawnClip)TimelineModelPersistence.entityClipFromDTO(dto)).getBoneAnimation());
    }
    @Test void malformedEmbeddedClockDoesNotDiscardItsSpawnOrLegacyBinding() {
        var spawn=new EntitySpawnClip("Spawn",0,10);spawn.setPosition(2,3,4);spawn.setBoneAnimationId(id);
        var dto=TimelineModelPersistence.entityClipToDTO(spawn);dto.spawnBoneAnimation.endTime=Float.NaN;
        var restored=(EntitySpawnClip)TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(spawn.getPosition(),restored.getPosition());assertEquals(id,restored.getBoneAnimationId());
    }
    @Test void childMutationsInvalidateOwningTrackAndPausedVisibility() {
        var track = new ActorTrack(); var spawn = spawn(track); var child = spawn.getBoneAnimation();
        long before = track.samplingRevision();
        child.addEvent(event(.5f,EntityActionClip.ActionType.SET_VISIBILITY,Map.of("visible",false)));
        assertTrue(track.samplingRevision()>before);
        var sampler = new EntityClipSampler(track); assertEquals(0,sampler.sampleSnapshot(.75f).visibility);
        child.clearEvents(); assertEquals(1,sampler.sampleSnapshot(.75f).visibility);
        track.removeClip(spawn.getId()); before = track.samplingRevision();
        child.setSpeed(2); assertEquals(before,track.samplingRevision());
    }
    @Test void playbackCrossesAnimationTailAndWholeShortClipExactlyOnce() {
        var track = new ActorTrack(); spawn(track).setBoneAnimationId(null);
        var animation = new EntityAnimationClip("Tail",1,2); animation.setAnimationId(id);
        animation.addEvent(new AnimationEvent(.9f,new EntityActionEvent(EntityActionClip.ActionType.PLAY_SOUND,Map.of("soundId","hat"))));
        track.addClip(animation); var sampler = new EntityClipSampler(track);
        sampler.sampleAt(1.8f); assertEquals(1,sampler.sampleAt(2.1f).actionEvents.size());
        assertTrue(sampler.sampleAt(2.1f).actionEvents.isEmpty());
        sampler.sampleAt(.5f); assertEquals(1,sampler.sampleAt(2.5f).actionEvents.size());
    }
    @Test void propsUseEmbeddedEventsAndObserveAssetClockEditsAtSameTime() {
        var track = new ActorTrack(); var child = spawn(track).getBoneAnimation();
        child.addEvent(event(.5f,EntityActionClip.ActionType.ATTACH_PROP,Map.of("slot","MAIN_HAND","propId","stone")));
        var before = ActorPropTimelineSampler.sample(track,.75f,t->Vec3d.ZERO);
        assertEquals("stone",before.held().get(ActorPropSlot.MAIN_HAND).propId());
        asset.setDuration(2);
        assertTrue(ActorPropTimelineSampler.sample(track,.75f,t->Vec3d.ZERO).held().isEmpty());
        assertFalse(ActorPropTimelineSampler.sample(track,1.1f,t->Vec3d.ZERO).held().isEmpty());
        child.addEvent(event(.75f,EntityActionClip.ActionType.THROW_PROP,
                Map.of("slot","MAIN_HAND","targetX",3,"targetY",0,"targetZ",0,"flightTime",2)));
        assertEquals(1,ActorPropTimelineSampler.sample(track,1.6f,t->Vec3d.ZERO).flights().size());
        assertTrue(ActorPropTimelineSampler.sample(track,1.1f,t->Vec3d.ZERO).flights().isEmpty());
    }
    @Test void disabledBindingsAndRemovedLifecyclesCannotProduceSceneEvents() {
        var track = new ActorTrack(); track.setActorRef(new com.director.actor.ActorRef(UUID.randomUUID()));
        var child = spawn(track).getBoneAnimation();
        child.addEvent(new AnimationEvent(.5f,new EntityActionEvent(EntityActionClip.ActionType.PLAY_SOUND,Map.of("soundId","hat"))));
        var remove = new EntityDespawnClip("Remove",1,2); remove.setMode(EntityDespawnClip.DespawnMode.REMOVE); track.addClip(remove);
        assertTrue(ActorEventSources.collect(track,0,10,t->true,false,true).isEmpty());
        track.removeClip(remove.getId()); assertEquals(1,ActorEventSources.collect(track,0,10,t->true,false,true).size());
        track.setEnabled(false); assertTrue(ActorEventSources.collect(track,0,10,t->true,false,true).isEmpty());
    }
    @Test void intervalActionsOutsideScenePresenceAreNotDispatched() {
        var track=new ActorTrack();track.setActorRef(new com.director.actor.ActorRef(UUID.randomUUID()));
        track.addClip(new EntitySpawnClip("Spawn",0,1));
        var action=new EntityActionClip("Sound",2,3);action.setActionType(EntityActionClip.ActionType.PLAY_SOUND);track.addClip(action);
        assertTrue(new EntityClipSampler(track).sampleAt(2.5f).actionEvents.isEmpty());
    }
}
