package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.animation.asset.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class ActorCrowdTest {
    final ActorRegistry actors=new ActorRegistry();
    final TimelineModel model=new TimelineModel(new TimelineViewportState());
    final AnimationAssetLibrary library=new AnimationAssetLibrary();
    final TimelineCommandHistory history=new TimelineCommandHistory();
    final ActorGroup group=actors.createGroup("Extras");
    final List<TimelineTrack> tracks=new ArrayList<>();
    int failAt=-1;
    int count;

    @BeforeEach void setup() {
        ActorRegistryManager.setRegistry(actors);
        TimelineCommandBridge.bind(history);
        for (int i=0;i<6;i++) {
            var actor=actors.createActor("Actor"+i,ActorType.PLAYER);
            group.addActor(actor.getActorId());
            var track=new TimelineTrack(actor.getName(),TrackType.ACTOR) {
                @Override public boolean addClip(TimelineClip clip) {
                    if (clip instanceof EntityTimelineClip w && w.getEntityClip() instanceof EntityAnimationClip
                            && ++count==failAt) return false;
                    return super.addClip(clip);
                }
            };
            var payload=track.getOrCreateActorTrackPayload();
            payload.setActorRef(ActorRef.of(actor));
            model.addTrack(track);
            tracks.add(track);
            var spawn=new EntitySpawnClip("Spawn",0,60);
            payload.addClip(spawn);
            track.addClip(new EntityTimelineClip(spawn,0));
        }
    }

    @AfterEach void close() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
    }

    private ActorCrowd.Settings settings(int seed) {
        return new ActorCrowd.Settings(ActorCrowd.Scene.PARTY,seed,2,.35f,1.25f,2,true);
    }

    private void empty() {
        assertTrue(library.all().isEmpty());
        for (var track:tracks) {
            assertEquals(1,track.getClips().size());
            assertEquals(1,track.getActorTrackPayload().getClipCount());
        }
    }

    @Test void assignmentIsStableAcrossOrderingSelectionAndMembership() {
        var plan=ActorCrowd.plan(ActorCrowd.tracks(model,group),3,settings(41));
        model.addItemsToSelection(tracks.reversed(),true);
        model.selectItem(tracks.getFirst().getClips().getFirst(),true);
        assertEquals(plan,ActorCrowd.plan(ActorCrowd.tracks(model,null),3,settings(41)));
        assertNotEquals(plan,ActorCrowd.plan(tracks,3,settings(42)));
        var subset=ActorCrowd.plan(tracks.subList(1,6),3,settings(41));
        assertTrue(plan.containsAll(subset));
        for (var p:plan) {
            assertTrue(p.start()>=3 && p.start()<=5);
            assertTrue(p.recipe().amplitude()>=.65f && p.recipe().amplitude()<=1.35f);
        }
        empty();
    }

    @Test void synchronizedCastHasMatchingTimesAndEditableAssets() {
        for (var scene:ActorCrowd.Scene.values()) {
            var parts=ActorCrowd.plan(tracks,2,new ActorCrowd.Settings(scene,7,0,0,2,3,false));
            ActorCrowd.insert(model,library,parts,Enum::name);
            assertEquals(6,library.all().size());
            var batches=new HashSet<UUID>();
            for (var part:parts) {
                assertEquals(parts.getFirst().recipe(),part.recipe());
                assertEquals(2,part.start());
                var clip=(EntityAnimationClip)part.payload().getClips().getLast();
                batches.add(clip.getGroupBatchId());
                var motion=library.find(clip.getAnimationId()).orElseThrow();
                assertEquals(part.recipe(),AnimationAssetPersistence.copy(motion).recipe());
                assertEquals(2+motion.duration()/2,clip.getEndTime());
                assertEquals(part.end(),clip.getEndTime());
            }
            assertEquals(1,batches.size());
            assertFalse(batches.contains(null));
            assertTrue(history.undo());
            empty();
            assertTrue(history.redo());
            assertEquals(6,library.all().size());
            assertTrue(history.undo());
        }
    }

    @Test void focusExcludesLeadAndFollowsEachStaggeredInterval() {
        var lead=tracks.getFirst().getActorTrackPayload();
        var gaze=new ActorCrowd.Gaze(lead.getActorId(),.6f);
        var plan=ActorCrowd.plan(gaze.excludeTarget(tracks),3,settings(32));
        assertEquals(5,plan.size());
        ActorCrowd.insert(model,library,plan,Enum::name,gaze);
        assertEquals(1,lead.getClipCount());
        for (var part:plan) {
            var look=part.payload().findLookAtClipAt(part.start()+.1f);
            assertEquals(EntityLookAtClip.TargetMode.ENTITY_UUID,look.getMode());
            assertEquals(lead.getActorId(),look.getTargetEntityUuid());
            assertEquals(.6f,look.getStrength());
            assertEquals(part.start(),look.getStartTime());
            assertEquals(part.end(),look.getEndTime());
        }
        assertTrue(history.undo());
        empty();
        assertTrue(history.redo());
        assertEquals(5,library.all().size());
    }

    @Test void targetExitAndOwnedGazeBlockTheBatch() {
        var lead=tracks.getFirst().getActorTrackPayload();
        var gaze=new ActorCrowd.Gaze(lead.getActorId(),1);
        var plan=ActorCrowd.plan(gaze.excludeTarget(tracks),3,settings(42));
        lead.findSpawnClipAt(1).setTimeRange(0,4);
        assertThrows(IllegalArgumentException.class,()->ActorCrowd.insert(model,library,plan,Enum::name,gaze));
        empty();
        var camera=new ActorCrowd.Gaze(null,.8f);
        var spawn=plan.getLast().payload().findSpawnClipAt(1);
        var existing=EntityLookAtClip.authored("Existing",2,20);
        spawn.addLookTarget(existing);
        assertThrows(IllegalArgumentException.class,()->ActorCrowd.insert(model,library,plan,Enum::name,camera));
        empty();
        spawn.removeLookTarget(existing);
        ActorCrowd.insert(model,library,plan,Enum::name,camera);
        for (var part:plan) assertEquals(EntityLookAtClip.TargetMode.CAMERA,
                part.payload().findLookAtClipAt(part.start()+.1f).getMode());
        assertTrue(history.undo());
        empty();
    }

    @Test void failedLastWriteRollsBackEveryAssetAndWrapper() {
        failAt=6;
        var plan=ActorCrowd.plan(tracks,3,settings(7));
        assertThrows(RuntimeException.class,()->ActorCrowd.insert(model,library,plan,Enum::name));
        assertEquals(6,count);
        empty();
    }

    @Test void staleBindingsLockedTracksAndUnscheduledMembersFailBeforeWriting() {
        var plan=ActorCrowd.plan(tracks,3,settings(7));
        tracks.getLast().setLocked(true);
        assertThrows(IllegalArgumentException.class,()->ActorCrowd.insert(model,library,plan,Enum::name));
        tracks.getLast().setLocked(false);
        tracks.getLast().getActorTrackPayload().setActorRef(tracks.getFirst().getActorTrackPayload().getActorRef());
        assertThrows(IllegalArgumentException.class,()->ActorCrowd.insert(model,library,plan,Enum::name));
        assertThrows(IllegalArgumentException.class,()->ActorCrowd.tracks(model,group));
        assertThrows(IllegalArgumentException.class,()->ActorCrowd.plan(tracks,3,settings(7)));
        empty();
    }
}
