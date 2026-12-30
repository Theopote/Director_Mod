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

    @Test void rehearsalSamplesBothRolesLikeInsertedClipsWithoutWritingTracks() {
        var plan=ActorDuet.plan(ActorDuet.Scene.TALK,0,2,.25f,true,true);
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Duet(first,second,plan),()->0L);
        var samples=new java.util.ArrayList<com.director.timeline.playback.entity.EntitySample>();
        var tracks=java.util.List.of(first,second);
        for (var cue:plan.cues()) {
            session.seek(cue.start()+.01f,true);
            var frame=session.sample(model);
            for (var track:tracks) {
                var layer=frame.layers().get(track);
                assertEquals((track==first?second:first).getActorTrackPayload().getActorId(),
                        layer.looks().getFirst().getTargetEntityUuid());
                var sampler=new com.director.timeline.playback.entity.EntityClipSampler(track.getActorTrackPayload());
                var sample=frame.sample(track,sampler,frame.time());
                assertEquals(cue.second()==(track==second)?cue.motion().getId():null,sample.animationId);
                samples.add(sample);
                assertNull(sampler.sampleSnapshot(frame.time()).animationId);
            }
        }
        session.seek(plan.cues().getFirst().end(),true);
        var boundary=session.sample(model);
        assertEquals(plan.cues().getFirst().motion().getId(),boundary.sample(second,
                new com.director.timeline.playback.entity.EntityClipSampler(second.getActorTrackPayload()),boundary.time()).animationId);
        session.seek(plan.cues().getFirst().end()+.01f,true);
        var gap=session.sample(model);
        for (var track:tracks) assertNull(gap.sample(track,
                new com.director.timeline.playback.entity.EntityClipSampler(track.getActorTrackPayload()),gap.time()).animationId);
        counts(1);
        assertFalse(history.undo());
        ActorDuet.insert(model,first,second,plan);
        assertNull(session.sample(model));
        int index=0;
        for (var cue:plan.cues()) for (var track:tracks) {
            var saved=new com.director.timeline.playback.entity.EntityClipSampler(track.getActorTrackPayload())
                    .sampleSnapshot(cue.start()+.01f);
            var trial=samples.get(index++);
            assertEquals(saved.animationId,trial.animationId);
            assertEquals(saved.animationBlendEnvelope,trial.animationBlendEnvelope,.0001f);
            assertEquals(saved.animationLocalTime,trial.animationLocalTime,.0001f);
        }
    }

    @Test void crowdKeepsIndividualOffsetsAndStopsTogetherWhenOneTrackChanges() {
        var settings=new ActorCrowd.Settings(ActorCrowd.Scene.CHEER,42,1,.2f,1,1,true);
        var parts=ActorCrowd.plan(java.util.List.of(first,second),0,settings);
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Crowd(parts,null),()->0L);
        assertEquals(Math.max(parts.getFirst().end(),parts.getLast().end()),session.duration());
        for (var p:parts) {
            session.seek(p.start()+.02f,true);
            var frame=session.sample(model);
            for (var member:parts)
                assertEquals(frame.time()>=member.start() && frame.time()<=member.end(),frame.pose(member.track())!=null);
            var expected=p.recipe().bake("preview:expected",p.name(),p.rig());
            assertEquals(expected.sample((frame.time()-p.start())*p.speed()).localTransform("right_arm").rotation(),
                    frame.pose(p.track()).authoredPose().localTransform("right_arm").rotation());
        }
        counts(1);
        assertEquals(0,model.getCurrentTime());
        second.setLocked(true);
        assertNull(session.sample(model));
    }

    private com.director.timeline.playback.entity.EntitySample sample(
            com.director.actor.runtime.ActorRehearsalFrame frame, TimelineTrack track) {
        return frame.sample(track,new com.director.timeline.playback.entity.EntityClipSampler(
                track.getActorTrackPayload()),frame.time());
    }

    @Test void rearrangementRehearsalMasksOnlyTheOldBatchAndMatchesPartnerTransfer() {
        var batch=selected();
        var next=third(false);
        var plan=ActorDuet.plan(ActorDuet.Scene.TALK,1,2,.3f,true,true);
        var original=first.getActorTrackPayload().findLookAtClipAt(2);
        original.setStrength(.36f);
        original.setFadeIn(.02f);
        model.setCurrentTime(9);
        long revision=model.getEditRevision();
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Duet(first,next,plan,batch),()->0L);
        assertEquals(plan.end()-plan.start(),session.duration());
        session.seek(.12f,true);
        var frame=session.sample(model);
        assertEquals(1.12f,frame.time(),.0001f);
        assertNull(sample(frame,first).animationId);
        assertEquals(.36f,sample(frame,first).lookAtStrength,.001f);
        assertEquals(next.getActorTrackPayload().getActorId(),sample(frame,first).lookAtEntityUuid);
        assertFalse(sample(frame,second).lookAtEnabled);
        assertEquals(plan.cues().getFirst().motion().getId(),sample(frame,next).animationId);
        session.seek(batch.motions().get(1).getStartTime()-batch.start()+.01f,true);
        assertNull(sample(session.sample(model),second).animationId);
        counts(4);
        assertSame(original,first.getActorTrackPayload().findLookAtClipAt(2));
        assertEquals(second.getActorTrackPayload().getActorId(),original.getTargetEntityUuid());
        assertEquals(9,model.getCurrentTime());
        assertEquals(revision,model.getEditRevision());
        var preview=sample(frame,next);
        batch.rearrange(model,next,plan);
        assertNull(session.sample(model));
        var applied=new com.director.timeline.playback.entity.EntityClipSampler(next.getActorTrackPayload())
                .sampleSnapshot(frame.time());
        assertEquals(preview.animationId,applied.animationId);
        assertEquals(preview.animationBlendEnvelope,applied.animationBlendEnvelope,.0001f);
        assertTrue(history.undo());
        counts(4);
    }

    @Test void rearrangementRehearsalSharesEditGuardsAndCancelsOnOldPartnerLock() {
        var batch=selected();
        var next=third(false);
        var plan=ActorDuet.plan(ActorDuet.Scene.TALK,1,2,.3f,true,true);
        var cast=new EnsembleRehearsal.Duet(first,next,plan,batch);
        var session=new EnsembleRehearsal(model,cast,()->0L);
        second.setLocked(true);
        assertNull(session.sample(model));
        assertThrows(IllegalArgumentException.class,()->new EnsembleRehearsal(model,cast,()->0L));
        counts(4);
    }
}
