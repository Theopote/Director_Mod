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
}
