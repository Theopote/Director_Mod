package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class ActorDuetTest {
    final ActorRegistry actors=new ActorRegistry();
    final TimelineModel model=new TimelineModel(new TimelineViewportState());
    final TimelineCommandHistory history=new TimelineCommandHistory();
    final TimelineTrack first=new TimelineTrack("A",TrackType.ACTOR);
    boolean rejectGaze;
    final TimelineTrack second=new TimelineTrack("B",TrackType.ACTOR) {
        @Override public boolean addClip(TimelineClip clip) {
            if (rejectGaze && clip instanceof EntityTimelineClip w && w.getEntityClip() instanceof EntityLookAtClip)
                return false;
            return super.addClip(clip);
        }
    };

    @BeforeEach void setup() {
        ActorRegistryManager.setRegistry(actors);
        TimelineCommandBridge.bind(history);
        for (var track:java.util.List.of(first,second)) {
            var p=track.getOrCreateActorTrackPayload();
            p.setActorRef(ActorRef.of(actors.createActor(track.getName(),ActorType.PLAYER)));
            model.addTrack(track);
            var spawn=new EntitySpawnClip("Spawn",0,12);
            p.addClip(spawn);
            track.addClip(new EntityTimelineClip(spawn,0));
        }
    }

    @AfterEach void close() {
        TimelineCommandBridge.bind(null);
        ActorRegistryManager.setRegistry(null);
    }

    private void counts(int n) {
        for (var track:java.util.List.of(first,second)) {
            assertEquals(n,track.getClips().size());
            assertEquals(n,track.getActorTrackPayload().getClips().size());
        }
    }

    @Test void dialogueUsesSharedClockAndPersistsReciprocalTargets() {
        var plan=ActorDuet.plan(ActorDuet.Scene.TALK,2,2,.25f,true,true);
        assertEquals(2+3.8f/2+.75f,plan.end(),.0001);
        assertEquals(java.util.List.of(true,false,false,true),plan.cues().stream().map(ActorDuet.Cue::second).toList());
        ActorDuet.insert(model,first,second,plan);
        counts(4);
        var a=first.getActorTrackPayload();
        var b=second.getActorTrackPayload();
        var look=a.findLookAtClipAt(3);
        assertEquals(b.getActorId(),look.getTargetEntityUuid());
        assertEquals(a.getActorId(),b.findLookAtClipAt(3).getTargetEntityUuid());
        var copy=(EntityLookAtClip)TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(look));
        assertEquals(b.getActorId(),copy.getTargetEntityUuid());
        assertNotNull(copy.getGroupBatchId());
        for (var p:java.util.List.of(a,b)) for (var c:p.getClips())
            if (!(c instanceof EntitySpawnClip)) assertEquals(copy.getGroupBatchId(),c.getGroupBatchId());
        assertTrue(history.undo());
        counts(1);
        assertTrue(history.redo());
        counts(4);
    }

    @Test void lateFailureRollsBackBothTracks() {
        rejectGaze=true;
        var plan=ActorDuet.plan(ActorDuet.Scene.HELLO,1,1,0,false,true);
        assertThrows(RuntimeException.class,()->ActorDuet.insert(model,first,second,plan));
        counts(1);
    }

    @Test void existingGazeCanBeKept() {
        var spawn=second.getActorTrackPayload().findSpawnClipAt(1);
        var original=EntityLookAtClip.authored("Camera",1,4);
        spawn.addLookTarget(original);
        var plan=ActorDuet.plan(ActorDuet.Scene.GOODBYE,1,1,.1f,false,true);
        assertThrows(IllegalArgumentException.class,()->ActorDuet.insert(model,first,second,plan));
        counts(1);
        ActorDuet.insert(model,first,second,ActorDuet.plan(ActorDuet.Scene.GOODBYE,1,1,.1f,false,false));
        counts(3);
        assertSame(original,second.getActorTrackPayload().findLookAtClipAt(2));
    }

    private ActorDuetBatch selected() {
        var plan=ActorDuet.plan(ActorDuet.Scene.HELLO,1,1,.1f,false,true);
        ActorDuet.insert(model,first,second,plan);
        model.selectItem(first.getActorTrackPayload().findLookAtClipAt(2).getTimelineClip(),false);
        return ActorDuetBatch.selected(model,first);
    }

    @Test void movePreservesHandTimingAndIgnoresOnlyOwnClips() {
        var batch=selected();
        batch.select(model);
        assertEquals(6,model.getSelectedItems().size());
        var cue=batch.motions().get(1);
        float original=cue.getStartTime()+.04f;
        cue.setTimeRange(original,cue.getEndTime());
        batch.move(model,1.5f);
        assertEquals(original+.5f,cue.getStartTime(),.0001);
        assertEquals(1.5f,batch.looks().getFirst().getStartTime(),.0001);
        assertTrue(history.undo());
        assertEquals(original,cue.getStartTime());
        assertTrue(history.redo());
        var obstacle=new EntityAnimationClip("Busy",7,9);
        obstacle.setAnimationId("nod");
        second.getActorTrackPayload().addClip(obstacle);
        assertThrows(IllegalArgumentException.class,()->batch.move(model,4));
        assertEquals(1.5f,batch.start(),.0001);
        assertEquals(6,model.getSelectedItems().size());
    }

    private TimelineTrack third(boolean reject) {
        var track=new TimelineTrack("C",TrackType.ACTOR) {
            @Override public boolean addMovedClip(TimelineClip clip) {
                if (reject && clip instanceof EntityTimelineClip w && w.getEntityClip() instanceof EntityLookAtClip) return false;
                return super.addMovedClip(clip);
            }
        };
        var p=track.getOrCreateActorTrackPayload();
        p.setActorRef(ActorRef.of(actors.createActor("C",ActorType.PLAYER)));
        model.addTrack(track);
        var spawn=new EntitySpawnClip("Spawn",0,12);
        p.addClip(spawn);
        track.addClip(new EntityTimelineClip(spawn,0));
        return track;
    }

    @Test void swapPartnerAndRetimingUndoAsOneEdit() {
        var group=selected();
        var next=third(false);
        var plan=ActorDuet.plan(ActorDuet.Scene.TALK,1,2,.3f,true,true);
        group.motions().getFirst().setName("Manual");
        group.rearrange(model,next,plan);
        var edited=ActorDuetBatch.selected(model,first);
        assertSame(next,edited.second());
        assertTrue(edited.swapped());
        assertEquals(ActorDuet.Scene.TALK,edited.scene());
        assertEquals("Manual",edited.motions().get(1).getName());
        assertEquals(1,second.getClips().size());
        assertEquals(next.getActorTrackPayload().getActorId(),first.getActorTrackPayload().findLookAtClipAt(2).getTargetEntityUuid());
        assertEquals(first.getActorTrackPayload().getActorId(),next.getActorTrackPayload().findLookAtClipAt(2).getTargetEntityUuid());
        assertEquals(plan.end(),edited.motions().getLast().getEndTime());
        assertTrue(history.undo());
        counts(4);
        assertEquals(1,next.getClips().size());
        assertEquals(group,ActorDuetBatch.selected(model,first));
        assertTrue(history.redo());
        assertEquals(edited,ActorDuetBatch.selected(model,first));
    }

    @Test void failedPartnerTransferRestoresBothTracksAndGaze() {
        var group=selected();
        group.select(model);
        var next=third(true);
        var plan=ActorDuet.plan(ActorDuet.Scene.TALK,1,2,.3f,true,true);
        assertThrows(RuntimeException.class,()->group.rearrange(model,next,plan));
        counts(4);
        assertEquals(1,next.getClips().size());
        assertEquals(1,next.getActorTrackPayload().getClips().size());
        assertEquals(group,ActorDuetBatch.selected(model,first));
        assertEquals(6,model.getSelectedItems().size());
    }

    @Test void recipesArePortableAndRejectMalformedInput() {
        var recipe=new ActorDuet.Recipe(ActorDuet.Scene.TALK,1.25f,.45f,true,false);
        assertEquals(recipe,ActorDuet.Recipe.decode(recipe.encode()));
        for (String invalid:java.util.List.of("","director:duet:1|TALK|NaN|0|A|0",
                "director:duet:2|HELLO|1|0|B|1","director:duet:1|HELLO|1|0|C|0","x".repeat(161)))
            assertThrows(IllegalArgumentException.class,()->ActorDuet.Recipe.decode(invalid));
    }

    @Test void invalidPartnerNeverWritesFirstTrack() {
        var plan=ActorDuet.plan(ActorDuet.Scene.HELLO,3,1,0,false,true);
        assertThrows(IllegalArgumentException.class,()->ActorDuet.insert(model,first,first,plan));
        second.setLocked(true);
        assertThrows(IllegalArgumentException.class,()->ActorDuet.insert(model,first,second,plan));
        second.setLocked(false);
        second.getActorTrackPayload().addClip(new EntityDespawnClip("Exit",1,2));
        assertThrows(IllegalArgumentException.class,()->ActorDuet.insert(model,first,second,plan));
        assertEquals(1,first.getClips().size());
    }

    @Test void oldAndNewConversationsRemainEditable() {
        ActorDuet.insert(model,first,second,ActorDuet.plan(ActorDuet.Scene.TALK,1,1,.1f,false,true));
        model.selectItem(first.getActorTrackPayload().findLookAtClipAt(2).getTimelineClip(),false);
        var batch=ActorDuetBatch.selected(model,first);
        assertEquals("explain",batch.motions().get(0).getAnimationId());
        assertEquals("listen",batch.motions().get(1).getAnimationId());
        batch.motions().get(0).setAnimationId("point");
        batch.motions().get(1).setAnimationId("nod");
        assertEquals(ActorDuet.Scene.TALK,ActorDuetBatch.selected(model,first).scene());
    }
}
