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
    int trackReads;
    final TimelineModel model=new TimelineModel(new TimelineViewportState()) {
        @Override public List<TimelineTrack> getTracks() {
            trackReads++;
            return super.getTracks();
        }
    };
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

    @Test void browsingAssignmentsWrapsAndRestoresPlanWithoutInserting() {
        var first=ActorCrowd.plan(tracks,2,settings(9999));
        int next=ActorCrowd.shiftSeed(9999,1);
        assertEquals(0,next);
        assertEquals(9999,ActorCrowd.shiftSeed(next,-1));
        assertEquals(first,ActorCrowd.plan(tracks,2,settings(ActorCrowd.shiftSeed(next,-1))));
        assertEquals(first.stream().map(ActorCrowd.Part::end).max(Float::compare).orElseThrow(),
                ActorCrowd.lastEnd(first),.0001f);
        empty();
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

    private ActorCrowdBatch batch() {
        var clip=tracks.getFirst().getActorTrackPayload().getClips().stream()
                .filter(EntityAnimationClip.class::isInstance).findFirst().orElseThrow();
        model.selectItem(clip.getTimelineClip(),false);
        return ActorCrowdBatch.selected(model);
    }

    @Test void retimeAndRecastPreservesBatchAndRestoresEverythingOnUndo() {
        var original=ActorCrowd.plan(tracks,2,settings(43));
        var camera=new ActorCrowd.Gaze(null,.65f);
        ActorCrowd.insert(model,library,original,Enum::name,camera);
        var batch=batch();
        assertEquals(settings(43),batch.settings());
        var clip=batch.members().get(tracks.getFirst()).clip();
        var dto=com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(clip);
        var copy=(EntityAnimationClip)com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(batch.setup(),copy.getCrowdSetup());
        var assets=library.all();
        model.setCurrentTime(30);
        var plan=ActorCrowd.plan(batch.tracks(),2,settings(72));
        var preview=new EnsembleRehearsal(model,new EnsembleRehearsal.Crowd(plan,null,batch,library),()->0);
        assertEquals(2,preview.sample(model).time());
        for (var p:original) {
            preview.seek(p.start()-2+.01f,true);
            var frame=preview.sample(model);
            var sample=frame.sample(p.track(),new com.director.timeline.playback.entity.EntityClipSampler(p.payload()),frame.time());
            assertFalse(sample.lookAtEnabled);
            assertNull(sample.animationId);
        }
        assertEquals(assets,library.all());
        assertEquals(30,model.getCurrentTime());
        batch.apply(model,library,plan,null,Enum::name);
        assertNull(preview.sample(model));
        assertEquals(6,library.size());
        assertEquals(batch.id(),batch().id());
        assertEquals(settings(72),batch().settings());
        assertNull(batch().gaze());
        for (var p:plan) {
            var m=batch().members().get(p.track()).clip();
            assertEquals(p.start(),m.getStartTime());
            assertEquals(p.recipe(),library.find(m.getAnimationId()).orElseThrow().recipe());
        }
        assertTrue(history.undo());
        assertEquals(assets,library.all());
        assertEquals(camera,batch().gaze());
        assertEquals(settings(43),batch().settings());
        assertTrue(history.redo());
        assertNull(batch().gaze());
        batch().apply(model,library,original,camera,Enum::name);
        assertEquals(camera,batch().gaze());
        assertTrue(history.undo());
        assertNull(batch().gaze());
    }

    @Test void changedOrIncompleteCrowdCannotOverwriteIndividualWork() {
        var plan=ActorCrowd.plan(tracks,2,settings(7));
        ActorCrowd.insert(model,library,plan,Enum::name);
        var batch=batch();
        var motion=batch.members().get(tracks.getFirst()).clip();
        library.find(motion.getAnimationId()).orElseThrow().setRecipe(null);
        assertThrows(IllegalArgumentException.class,()->batch.apply(model,library,plan,null,Enum::name));
        tracks.getLast().getActorTrackPayload().removeClip(batch.members().get(tracks.getLast()).clip().getId());
        assertNull(batch());
        assertThrows(IllegalArgumentException.class,()->batch.check(model,plan,null));
    }

    @Test void reopenedAssetsAndSharedReferencesSurviveCrowdRecasting() {
        var oldPlan=ActorCrowd.plan(tracks,2,settings(7));
        ActorCrowd.insert(model,library,oldPlan,Enum::name);
        var batch=batch();
        for (var asset:library.all()) library.register(AnimationAssetPersistence.fromJsonObject(
                AnimationAssetPersistence.toJsonObject(asset)));
        var track=tracks.getFirst();
        var m=batch.members().get(track).clip();
        var original=library.find(m.getAnimationId()).orElseThrow();
        original.addMarker(new com.director.actor.animation.asset.AnimationMarker(original.duration()*.4f,"Manual cue"));
        var external=new EntityAnimationClip("External",40,41);
        external.setAnimationId(original.id());
        external.setSource(EntityAnimationClip.AnimationSource.CUSTOM);
        track.getActorTrackPayload().addClip(external);
        track.addClip(new EntityTimelineClip(external,0));
        var plan=ActorCrowd.plan(tracks,2,settings(9));
        var choices=new java.util.LinkedHashMap<EntityAnimationClip,PerformanceEventEdits.Selection>();
        for (var part:plan) {
            var clip=batch.members().get(part.track()).clip();
            var source=library.find(clip.getAnimationId()).orElseThrow();
            var review=PerformanceEventEdits.review(source,part.recipe());
            choices.put(clip,new PerformanceEventEdits.Selection(review,java.util.Set.of()));
        }
        var incomplete=new PerformanceEventEdits.Batch(java.util.Map.of(m,choices.get(m)));
        assertThrows(IllegalArgumentException.class,()->batch.apply(model,library,plan,null,Enum::name,null,incomplete));
        assertSame(original,library.find(m.getAnimationId()).orElseThrow());
        batch.apply(model,library,plan,null,Enum::name,null,new PerformanceEventEdits.Batch(choices));
        assertNotEquals(external.getAnimationId(),m.getAnimationId());
        assertSame(original,library.find(external.getAnimationId()).orElseThrow());
        var regenerated=library.find(m.getAnimationId()).orElseThrow();
        assertEquals("Manual cue",regenerated.markers().getFirst().name());
        assertEquals(1,original.markers().size());
        assertEquals(7,library.size());
        assertTrue(history.undo());
        assertEquals(6,library.size());
        assertEquals(external.getAnimationId(),m.getAnimationId());
    }

    private CrowdFormation layout(ActorCrowdBatch batch,List<ActorCrowd.Part> parts,boolean inward) {
        return layout(batch,parts,new EntityAnimationClip.Formation("RING",2,4,7,0,64,0,35,inward));
    }

    private CrowdFormation layout(ActorCrowdBatch batch,List<ActorCrowd.Part> parts,EntityAnimationClip.Formation settings) {
        var ground=new com.director.actor.path.ActorGroundTerrain(
                new com.director.actor.path.ActorGroundTerrain.CollisionWorld() {
            public boolean loaded(net.minecraft.util.math.Box box) { return true; }
            public Iterable<net.minecraft.util.math.Box> collisions(net.minecraft.util.math.Box box) {
                return box.minY<64 ? List.of(new net.minecraft.util.math.Box(-100,63,-100,100,64,100)):List.of();
            }
        },new com.director.actor.path.ActorCollisionDimensions(.6,1.8));
        return CrowdFormation.build(batch,parts,settings,
                look->ground,List.of());
    }

    @Test void formationAndCuesRehearseCommitAndUndoTogether() {
        var original=ActorCrowd.plan(tracks,2,settings(7));
        ActorCrowd.insert(model,library,original,Enum::name);
        var batch=batch();
        var parts=ActorCrowd.plan(tracks,2,settings(31));
        var layout=layout(batch,parts,false);
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Crowd(parts,null,batch,library,layout),()->0);
        var frame=session.sample(model);
        for (var track:tracks) {
            var sampler=new com.director.timeline.playback.entity.EntityClipSampler(track.getActorTrackPayload());
            var trial=frame.sample(track,sampler,2);
            assertEquals(layout.clips().get(track).getFromPos(),trial.position);
            assertEquals(35f,trial.rotation.x);
            assertEquals(0,sampler.sampleSnapshot(2).position.y);
        }
        batch.apply(model,library,parts,null,Enum::name,layout);
        assertEquals(layout.settings(),batch().setup().formation());
        for (var track:tracks) {
            var sampler=new com.director.timeline.playback.entity.EntityClipSampler(track.getActorTrackPayload());
            assertEquals(layout.clips().get(track).getFromPos(),sampler.sampleSnapshot(2).position);
            assertEquals(0,sampler.sampleSnapshot(1).position.y);
            assertEquals(0,sampler.sampleSnapshot(59).position.y);
        }
        var updated=layout(batch(),parts,true);
        batch().apply(model,library,parts,null,Enum::name,updated);
        assertTrue(batch().setup().formation().faceCenter());
        assertTrue(history.undo());
        assertEquals(layout.settings(),batch().setup().formation());
        assertTrue(history.undo());
        assertNull(batch().setup().formation());
        assertEquals(settings(7),batch().settings());
        assertTrue(history.redo());
        assertEquals(layout.settings(),batch().setup().formation());
        batch().apply(model,library,parts,null,Enum::name,null);
        assertNull(batch().setup().formation());
    }

    @Test void formationRejectsCompetingMovementBeforeMutatingAnyMember() {
        var parts=ActorCrowd.plan(tracks,2,settings(7));
        ActorCrowd.insert(model,library,parts,Enum::name);
        var batch=batch();
        var layout=layout(batch,parts,true);
        tracks.getLast().getActorTrackPayload().addClip(new EntityTransformClip("Manual",2,3));
        assertThrows(IllegalArgumentException.class,()->batch.apply(model,library,parts,null,Enum::name,layout));
        assertNull(batch().setup().formation());
        assertEquals(2,tracks.getFirst().getClips().size());
    }

    @Test void newCastWithPlacementIsOneUndoableCommand() {
        var parts=ActorCrowd.plan(tracks,2,settings(7));
        var layout=layout(null,parts,true);
        ActorCrowd.insert(model,library,parts,Enum::name,null,layout);
        var saved=batch();
        assertEquals(layout.settings(),saved.setup().formation());
        var member=saved.members().get(tracks.getFirst());
        var dto=com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(member.clip());
        var json=new com.google.gson.Gson();
        var reread=json.fromJson(json.toJson(dto),dto.getClass());
        var clip=(EntityAnimationClip)com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(reread);
        assertEquals(saved.setup(),clip.getCrowdSetup());
        var placement=member.placement();
        var transform=com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(placement);
        var copy=(EntityTransformClip)com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(
                json.fromJson(json.toJson(transform),transform.getClass()));
        assertEquals(placement.currentPosition(),copy.getCrowdPosition());
        assertTrue(history.undo());
        empty();
        assertTrue(history.redo());
        assertEquals(layout.settings(),batch().setup().formation());
        placement.setFromPos(10,64,10);
        placement.setToPos(10,64,10);
        assertThrows(IllegalArgumentException.class,()->batch().check(model,parts,null));
    }

    @Test void presentActorsNeedOnePassAndAbsentActorsStillGetFallbackTracks() {
        var counted=new AbstractList<TimelineTrack>() {
            int reads;
            public int size() { return tracks.size(); }
            public TimelineTrack get(int index) { reads++; return tracks.get(index); }
        };
        for (float time:new float[]{1,65}) {
            counted.reads=0;
            var owners=com.director.timeline.actor.ActorTrackOwnership.resolveOwnersAt(counted,time);
            assertEquals(tracks.size()*(time==1?1:2),counted.reads);
            for (var track:tracks) assertSame(track,owners.get(track.getActorTrackPayload().getActorId()));
        }
    }

    @Test void simultaneousCrowdResolvesOwnersOncePerFrameEvenAfterSeeking() {
        var parts=ActorCrowd.plan(tracks,0,new ActorCrowd.Settings(ActorCrowd.Scene.PARTY,12,0,0,1,2,true));
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Crowd(parts,null),()->0);
        float start=parts.stream().map(ActorCrowd.Part::start).max(Float::compare).orElseThrow();
        for (float offset:new float[]{.1f,.2f,.05f}) {
            session.seek(start+offset,true);
            trackReads=0;
            var frame=session.sample(model);
            assertNotNull(frame);
            assertEquals(1,trackReads);
            var repeated=session.sample(model);
            for (var track:tracks) {
                var first=frame.pose(track).authoredPose();
                var second=repeated.pose(track).authoredPose();
                int bone=first.authoredBones().nextSetBit(0);
                assertTrue(bone>=0);
                assertNotSame(first,second);
                assertSame(first.localTransform(bone),second.localTransform(bone));
            }
        }
    }

    @Test void movingFormationRehearsesBeforeAndAfterTheOriginalCues() {
        var parts=ActorCrowd.plan(tracks,5,settings(12));
        for (var p:parts) p.payload().findSpawnClipAt(5).setPosition(0,64,0);
        model.setCurrentTime(5);
        var settings=new EntityAnimationClip.Formation("RING",2,4,7,0,64,0,35,true,3,4,.25f);
        var layout=layout(null,parts,settings);
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Crowd(parts,null,null,library,layout),()->0);
        float end=parts.stream().map(ActorCrowd.Part::end).max(Float::compare).orElseThrow();
        assertEquals(end+4-2,session.duration(),.0001);
        var track=tracks.getFirst();
        var sampler=new com.director.timeline.playback.entity.EntityClipSampler(track.getActorTrackPayload());
        float[] times={2,3.5f,5,end,end+2,end+4};
        var frames=new ArrayList<com.director.timeline.playback.entity.EntitySample>();
        for (float time:times) {
            session.seek(time-2,true);
            var frame=session.sample(model);
            assertEquals(time,frame.time(),.0001);
            frames.add(frame.sample(track,sampler,frame.time()));
        }
        assertEquals(new org.joml.Vector3f(0,64,0),frames.getFirst().position);
        assertEquals(frames.getFirst().position,frames.getLast().position);
        assertTrue(frames.get(1).speed>0 && frames.get(4).speed>0);
        assertEquals(0,frames.get(2).speed,.0001);
        assertEquals(frames.get(2).position,frames.get(3).position);
        assertEquals(5,model.getCurrentTime());
        empty();
        ActorCrowd.insert(model,library,parts,Enum::name,null,layout);
        var batch=batch();
        batch.check(model,parts,null);
        for (int i=0;i<times.length;i++) {
            var saved=sampler.sampleSnapshot(times[i]);
            assertEquals(frames.get(i).position,saved.position);
            assertEquals(frames.get(i).rotation,saved.rotation);
            assertEquals(frames.get(i).speed,saved.speed);
        }
        var placement=batch.members().get(track).placement();
        var dto=com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(placement);
        var json=new com.google.gson.Gson();
        var copy=(EntityTransformClip)com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(
                json.fromJson(json.toJson(dto),dto.getClass()));
        assertEquals(placement.currentPosition(),copy.currentPosition());
        assertEquals(copy.getCrowdPosition(),copy.currentPosition());
        placement.getKeyframes().getFirst().setPosition(1,64,2);
        assertThrows(IllegalArgumentException.class,()->batch.check(model,parts,null));
        assertTrue(history.undo());
        empty();
    }

    @Test void invalidTransitNeverWritesAClip() {
        var parts=ActorCrowd.plan(tracks,2,settings(1));
        var tooEarly=new EntityAnimationClip.Formation("RING",2,4,7,0,64,0,35,true,3,0,0);
        assertThrows(IllegalArgumentException.class,()->layout(null,parts,tooEarly));
        var offGround=new EntityAnimationClip.Formation("RING",2,4,7,0,64,0,35,true,0,2,0);
        assertThrows(IllegalArgumentException.class,()->layout(null,parts,offGround));
        empty();
    }

    @Test void eitherLegCanBeDisabledWithoutMovingThePerformance() {
        var parts=ActorCrowd.plan(tracks,5,settings(12));
        for (var p:parts) p.payload().findSpawnClipAt(5).setPosition(0,64,0);
        float end=parts.stream().map(ActorCrowd.Part::end).max(Float::compare).orElseThrow();
        for (boolean entering:List.of(true,false)) {
            var config=new EntityAnimationClip.Formation("RING",2,4,7,0,64,0,35,true,entering?3:0,entering?0:3,.25f);
            var placement=layout(null,parts,config);
            ActorCrowd.insert(model,library,parts,Enum::name,null,placement);
            for (var p:parts) {
                var sampler=new com.director.timeline.playback.entity.EntityClipSampler(p.payload());
                var spot=placement.clips().get(p.track()).getFromPos();
                assertEquals(spot,sampler.sampleSnapshot(5).position);
                assertEquals(spot,sampler.sampleSnapshot(end).position);
                assertTrue(sampler.sampleSnapshot(entering?3.5f:end+1.5f).speed>0);
                assertEquals(0,sampler.sampleSnapshot(entering?end+1:4).position.x);
            }
            assertTrue(history.undo());
            empty();
        }
    }

    @Test void intelligentTransitUsesStableSlotsAndPersistsTheChoice() {
        var parts=ActorCrowd.plan(tracks,5,settings(12));
        var baseline=layout(null,parts,true);
        for (var p:parts) {
            var pos=baseline.clips().get(p.track()).getFromPos();
            p.payload().findSpawnClipAt(5).setPosition(pos.x*2,64,pos.z*2);
        }
        var config=new EntityAnimationClip.Formation("RING",2,4,7,0,64,0,35,true,3,4,.25f,true);
        var planned=layout(null,parts,config);
        ActorCrowd.insert(model,library,parts,Enum::name,null,planned);
        var batch=batch();
        assertTrue(batch.setup().formation().avoidance());
        var updated=layout(batch,parts,config);
        for (var track:tracks)
            assertEquals(planned.clips().get(track).currentPosition(),updated.clips().get(track).currentPosition());
        assertTrue(history.undo());
        empty();
    }
}
