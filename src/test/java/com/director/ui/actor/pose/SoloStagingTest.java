package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.prop.ActorPropSlot;
import com.director.actor.prop.ActorPropTimelineSampler;
import com.director.timeline.playback.entity.EntityActionEvent;
import com.director.timeline.model.entity.EntityActionClip.ActionType;
import java.util.Map;
import com.director.actor.animation.ActorPerformance;
import com.director.actor.path.ActorGroundTerrain;
import com.director.actor.path.ActorCollisionDimensions;
import net.minecraft.util.math.Box;
import com.director.actor.animation.ActorPerformance.Step;
import com.director.actor.animation.ActorPerformance.Destination;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.actor.animation.pack.AnimationPackIO;
import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import org.joml.Vector3f;
import java.util.List;
import static com.director.ui.actor.pose.SoloStaging.Timing.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class SoloStagingTest {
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


    final AnimationAssetLibrary library=new AnimationAssetLibrary();
    final AnimationAsset motion=ActorPerformance.GREETING.bake("project:greet","Greet",ArticulatedPlayerRig.DEFINITION,1,1);
    private ActorRouteClip route(float start,float end) {
        var route=new ActorRouteClip("Route",start,end);
        route.setWaypoints(List.of(new Vector3f(),new Vector3f(8,0,0)));
        add(first,route);
        return route;
    }

    private void add(TimelineTrack track,EntityClip clip) {
        track.getActorTrackPayload().addClip(clip);
        assertTrue(track.addClip(new EntityTimelineClip(clip,0)));
    }

    @Test void failedBatchUndoAndRedoLeaveAllAssetsAndHistoryIntact(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var firstMotion=ActorPerformance.GREETING.bake("demo:first","First",ArticulatedPlayerRig.DEFINITION,1,1);
        var lastMotion=ActorPerformance.GREETING.bake("demo:last","Last",ArticulatedPlayerRig.DEFINITION,1,1);
        var file=root.resolve("batch.dirpack");
        AnimationPackIO.exportPack(file,"demo:test","Batch","Director","1","","",List.of(),List.of(firstMotion,lastMotion));
        ActorAnimationAssetEditing.importPack(model,library,file);
        var originals=library.all();
        var clip=new EntityAnimationClip("External",0,1);
        clip.setAnimationId(firstMotion.id());
        clip.setMuted(true);
        first.getActorTrackPayload().addClip(clip);
        long revision=library.revision();
        assertThrows(IllegalArgumentException.class,history::undo);
        assertEquals(originals,library.all());
        assertEquals(revision,library.revision());
        clip.setAnimationId("other");
        assertTrue(history.undo());
        assertTrue(library.all().isEmpty());
        library.register(lastMotion);
        revision=library.revision();
        assertThrows(IllegalArgumentException.class,history::redo);
        assertEquals(List.of(lastMotion),library.all());
        assertEquals(revision,library.revision());
        library.remove(lastMotion.id());
        assertTrue(history.redo());
        assertEquals(originals,library.all());
    }

    @Test void reviewedImportUndoOnlyRemovesNewMotions(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var original=ActorPerformance.GREETING.bake("demo:hello","Original",ArticulatedPlayerRig.DEFINITION,1,1);
        var extra=ActorPerformance.GREETING.bake("demo:extra","Extra",ArticulatedPlayerRig.DEFINITION,1,1);
        var file=root.resolve("review.dirpack");
        AnimationPackIO.exportPack(file,"demo:review","Review","Director","1","","",List.of(),List.of(original,extra),List.of());
        var inspected=AnimationPackIO.inspectPack(file);
        library.register(original);
        var report=ActorAnimationAssetEditing.importReviewed(model,library,inspected,AnimationPackIO.ConflictPolicy.SKIP);
        assertEquals(List.of(original.id()),report.skippedIds());
        assertEquals(List.of(extra.id()),report.importedIds());
        assertTrue(history.undo());
        assertEquals(List.of(original),library.all());
        assertTrue(history.redo());
        assertSame(original,library.find(original.id()).orElseThrow());
        assertTrue(library.contains(extra.id()));
        assertThrows(IllegalArgumentException.class,()->ActorAnimationAssetEditing.importReviewed(
                model,library,inspected,AnimationPackIO.ConflictPolicy.OVERWRITE));
    }

    @Test void ensembleIsPortableAndUndoableAsOneBatch(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var source=EnsemblePanel.example(k->k);
        var file=root.resolve("ensemble.dirpack");
        var template=new com.director.actor.animation.pack.PerformanceTemplate("Scene",source.encode());
        AnimationPackIO.exportPack(file,"demo:ensemble","Scene","Director","1.0.0","","",List.of(),List.of(),List.of(template));
        var pack=AnimationPackIO.importPack(file,library,AnimationPackIO.ConflictPolicy.RENAME);
        var copy=com.director.actor.animation.pack.EnsembleTemplate.decode(pack.manifest().templates().getFirst().code());
        assertEquals(source,copy);
        EnsemblePanel.insert(model,library,copy,List.of(first,second),1);
        var batch=inserted().getGroupBatchId();
        assertNotNull(batch);
        String id=inserted().getAnimationId();
        for (var track:List.of(first,second)) {
            var clips=track.getActorTrackPayload().getClips().stream().filter(c->batch.equals(c.getGroupBatchId())).toList();
            assertEquals(2,clips.size());
            for (var c:clips) assertEquals(track==first?1f:2f,c.getStartTime());
            var look=(EntityLookAtClip)clips.stream().filter(EntityLookAtClip.class::isInstance).findFirst().orElseThrow();
            assertEquals((track==first?second:first).getActorTrackPayload().getActorId(),look.getTargetEntityUuid());
        }
        assertTrue(history.undo());
        assertFalse(library.contains(id));
        assertEquals(1,first.getClips().size());
        assertEquals(1,second.getClips().size());
        assertTrue(history.redo());
        assertEquals(batch,inserted().getGroupBatchId());
    }

    @Test void ensembleRehearsalSharesClockWithoutWritingAndKeepsWalkEndpoint() {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(Step.move(new Destination(true,2,0,0,true),1,.2f),new Step("nod")));
        var template=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("Walk",recipe,1,0,1),
                new EnsembleTemplate.Role("Reply",recipe,1.5f,4,0)));
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Custom(template,List.of(first,second)),()->0L);
        assertEquals(template.roles().getLast().end(),session.duration(),.001f);
        session.seek(.5f,true);
        var early=session.sample(model);
        assertNotNull(early.pose(first));
        assertNull(early.pose(second));
        assertEquals(1,early.layers().get(first).looks().size());
        session.seek(4.3f,true);
        var late=session.sample(model);
        assertNotNull(late.pose(second));
        assertNull(late.pose(first));
        var sampler=new EntityClipSampler(first.getActorTrackPayload());
        assertEquals(2,late.sample(first,sampler,late.time()).position.x,.001f);
        assertEquals(0,sampler.sampleSnapshot(late.time()).position.x,.001f);
        assertEquals(1,first.getClips().size());
        assertEquals(1,second.getClips().size());
        assertFalse(history.undo());
    }

    @Test void ensembleDraftUsesRoleOrderAndEarliestCueAndRejectsIncompleteGroups() {
        var recipe=EnsemblePanel.example(k->k).roles().getFirst().recipe();
        var template=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("A",recipe,1,3,1),
                new EnsembleTemplate.Role("B",recipe,2,1,0)));
        EnsemblePanel.insert(model,library,template,List.of(second,first),0);
        model.selectItem(inserted().getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        assertEquals(List.of(second,first),draft.tracks());
        assertEquals(2,draft.template().roles().getFirst().delay());
        assertEquals(0,draft.template().roles().getLast().delay());
        assertEquals(1,draft.template().roles().getFirst().gaze());
        assertEquals(2,draft.template().roles().getLast().speed());
        inserted().setMuted(true);
        assertThrows(IllegalArgumentException.class,()->EnsembleDraft.selected(model,library));
        assertEquals(0,EnsemblePanel.draggedDelay(1,-5));
        assertEquals(60,EnsemblePanel.draggedDelay(58,5));
        assertEquals(1.23f,EnsemblePanel.draggedDelay(1,.234f));
    }

    @Test void batchRestoresOnlySelectedRoleAndRejectsStaleCastBeforeChangingEitherAsset() {
        var input=new AnimationAsset("project:input","Input",motion.rig(),1,AnimationLoopMode.ONCE);
        input.addMarker(new AnimationMarker(.25f,"Cue",new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1)));
        var step=new Step(com.director.actor.animation.SequenceMotion.capture(input)).independentCopy();
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(step));
        var original=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("A",recipe,1,0,-1),
                new EnsembleTemplate.Role("B",recipe,1,0,-1)));
        var tracks=List.of(first,second);
        EnsemblePanel.insert(model,library,original,tracks,1);
        model.selectItem(inserted().getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        var lead=draft.motions().get(first);
        var partner=draft.motions().get(second);
        var a=library.find(lead.getAnimationId()).orElseThrow();
        var b=library.find(partner.getAnimationId()).orElseThrow();
        a.setMarkers(List.of());
        b.setMarkers(List.of());
        var left=new EventReviewPanel();
        var right=new EventReviewPanel();
        left.prepare(lead,a,recipe);
        right.prepare(partner,b,recipe);
        left.selectAll(true);
        right.selectAll(true);
        right.selectAll(false);
        var stale=new PerformanceEventEdits.Batch(Map.of(lead,left.selection(),partner,right.selection()));
        b.setMarkers(List.of());
        assertThrows(IllegalArgumentException.class,()->new EnsembleUpdate(draft,library,stale).apply(model,original,tracks));
        assertSame(a,library.find(a.id()).orElseThrow());
        assertTrue(a.markers().isEmpty());
        right.prepare(partner,b,recipe);
        var choices=new PerformanceEventEdits.Batch(Map.of(lead,left.selection(),partner,right.selection()));
        assertTrue(choices.restoring());
        new EnsembleUpdate(draft,library,choices).apply(model,original,tracks);
        assertEquals(1,library.find(a.id()).orElseThrow().markers().size());
        assertSame(b,library.find(b.id()).orElseThrow());
        assertTrue(b.markers().isEmpty());
        assertTrue(history.undo());
        assertSame(a,library.find(a.id()).orElseThrow());
        assertTrue(history.redo());
        assertEquals(1,library.find(a.id()).orElseThrow().markers().size());
    }

    @Test void updateRehearsesAtOriginalStartAndRestoresAssetsAndGazeOnUndo() {
        var original=EnsemblePanel.example(k->k);
        var tracks=List.of(first,second);
        EnsemblePanel.insert(model,library,original,tracks,1);
        var clip=inserted();
        var asset=library.find(clip.getAnimationId()).orElseThrow();
        asset.addMarker(AnimationMarker.event(0,"Take",new EntityActionEvent(ActionType.ATTACH_PROP,
                Map.of("slot","MAIN_HAND","propId","iron_axe"))));
        model.selectItem(clip.getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        var edit=new EnsembleUpdate(draft,library);
        var b=original.roles().getLast();
        var next=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("New",b.recipe(),2,.5f,-1),b));
        var preview=new EnsembleRehearsal(model,new EnsembleRehearsal.Custom(next,tracks,edit),()->0L);
        preview.seek(.1f,true);
        var frame=preview.sample(model);
        assertEquals(1.1f,frame.time(),.001f);
        assertTrue(frame.layers().get(first).excluded().contains(clip));
        assertNull(frame.pose(first));
        preview.seek(.6f,true);
        var later=preview.sample(model);
        assertNotNull(later.props().get(first));
        assertTrue(ActorPropTimelineSampler.heldAt(first.getActorTrackPayload(),later.time(),false,
                later.props().get(first)).containsKey(ActorPropSlot.MAIN_HAND));
        assertSame(asset,library.find(clip.getAnimationId()).orElseThrow());
        edit.apply(model,next,tracks);
        assertSame(clip,inserted());
        assertEquals(1.5f,clip.getStartTime());
        assertEquals(2,clip.getSpeed());
        assertEquals("New",library.find(clip.getAnimationId()).orElseThrow().name());
        assertEquals(asset.markers(),library.find(clip.getAnimationId()).orElseThrow().markers());
        assertFalse(first.getActorTrackPayload().getClips().contains(draft.looks().get(first)));
        assertThrows(IllegalArgumentException.class,()->edit.apply(model,next,tracks));
        assertTrue(history.undo());
        assertSame(asset,library.find(clip.getAnimationId()).orElseThrow());
        assertEquals(draft,EnsembleDraft.selected(model,library));
        assertTrue(history.redo());
        assertEquals(1.5f,clip.getStartTime());
    }

    @Test void ensemblePathUpdateIgnoresOldEndpointAndProtectsHandEditedPath() {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(Step.move(new Destination(true,2,0,0,true),1,.2f),new Step("nod")));
        var b=EnsemblePanel.example(k->k).roles().getLast();
        var tracks=List.of(first,second);
        var original=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("Walk",recipe,1,0,-1),b));
        EnsemblePanel.insert(model,library,original,tracks,0);
        model.selectItem(inserted().getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        var old=draft.paths().get(first).getFirst();
        var edit=new EnsembleUpdate(draft,library);
        var next=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("Walk",recipe,1,4,1),b));
        edit.apply(model,next,tracks);
        var changed=EnsembleDraft.selected(model,library);
        assertEquals(2,changed.paths().get(first).getFirst().getWaypoints().getLast().x,.001f);
        assertNotNull(changed.looks().get(first));
        assertTrue(history.undo());
        assertSame(old,EnsembleDraft.selected(model,library).paths().get(first).getFirst());
        old.setWaypoint(1,3,0,0);
        assertThrows(IllegalArgumentException.class,()->edit.apply(model,next,tracks));
        assertEquals(0,inserted().getStartTime());
        assertEquals(3,old.getWaypoints().getLast().x);
    }

    @Test void updateRollsBackEarlierRolesWhenLastTrackRejectsNewLook() {
        var example=EnsemblePanel.example(k->k);
        var a=example.roles().getFirst();
        var b=example.roles().getLast();
        var tracks=List.of(first,second);
        var original=new EnsembleTemplate(List.of(a,new EnsembleTemplate.Role("Silent",b.recipe(),1,1,-1)));
        EnsemblePanel.insert(model,library,original,tracks,1);
        var asset=library.find(inserted().getAnimationId()).orElseThrow();
        model.selectItem(inserted().getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        var next=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("Changed",b.recipe(),2,2,1),b));
        rejectGaze=true;
        assertThrows(RuntimeException.class,()->new EnsembleUpdate(draft,library).apply(model,next,tracks));
        assertSame(asset,library.find(inserted().getAnimationId()).orElseThrow());
        assertEquals(draft,EnsembleDraft.selected(model,library));
        assertEquals(1,inserted().getStartTime());
        assertTrue(history.undo());
        assertEquals(1,first.getClips().size());
        assertEquals(1,second.getClips().size());
    }

    @Test void formationRotatesRelativeWalkAndKeepsEndpointInPreviewAndTimeline() {
        var tracks=List.of(first,second);
        var spawn=first.getActorTrackPayload().findSpawnClipAt(0);
        spawn.setPosition(10,64,20);
        spawn.setYawDeg(90);
        var walk=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(Step.move(new Destination(true,2,0,0,true),1,.2f),new Step("nod")));
        var layout=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.LINE,3,0,false);
        var template=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("Lead",walk,1,5,-1),
                new EnsembleTemplate.Role("Follow",walk,1,1,-1)),layout);
        assertEquals(template,EnsembleTemplate.decode(template.encode()));
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Custom(template,tracks),()->0L);
        var sampler=new EntityClipSampler(second.getActorTrackPayload());
        float[] times={.5f,1.5f,4};
        float[] expected={23,24,25};
        for (int i=0;i<times.length;i++) {
            session.seek(times[i],true);
            var sample=session.sample(model).sample(second,sampler,times[i]);
            assertEquals(expected[i],sample.position.z,.01f);
            assertEquals(10,sample.position.x,.01f);
            assertEquals(64,sample.position.y,.01f);
        }
        EnsemblePanel.insert(model,library,template,tracks,0);
        for (int i=0;i<times.length;i++) assertEquals(expected[i],sampler.sampleSnapshot(times[i]).position.z,.01f);
        model.selectItem(inserted().getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        assertEquals(template,draft.template());
        var mark=draft.marks().get(second);
        var copy=(EntityTransformClip)TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(mark));
        assertEquals(mark.getEnsemblePosition(),copy.getEnsemblePosition());
        EnsembleFormation.verify(copy);
        var update=new EnsembleUpdate(draft,library);
        var next=new EnsembleTemplate(template.roles(),new EnsembleTemplate.Formation(EnsembleTemplate.Shape.COLUMN,4,0,true));
        update.apply(model,next,tracks);
        assertEquals(14,sampler.sampleSnapshot(.5f).position.x,.01f);
        assertEquals(22,sampler.sampleSnapshot(4).position.z,.01f);
        assertTrue(history.undo());
        assertEquals(25,sampler.sampleSnapshot(4).position.z,.01f);
        assertTrue(history.redo());
        assertTrue(history.undo());
        mark.setToPos(1,2,3);
        assertThrows(IllegalArgumentException.class,()->update.apply(model,next,tracks));
    }

    @Test void ringUsesFirstActorAsAnchorAndBlocksConflictingPaths() {
        var tracks=List.of(first,second);
        var template=new EnsembleTemplate(EnsemblePanel.example(k->k).roles(),
                new EnsembleTemplate.Formation(EnsembleTemplate.Shape.RING,4,90,true));
        var marks=EnsembleFormation.build(template,tracks,0,null);
        assertEquals(-4,marks.get(second).getFromPos().x,.001f);
        heading(90,marks.get(first).getFromRot().x);
        heading(-90,marks.get(second).getFromRot().x);
        route(0,1);
        assertThrows(IllegalArgumentException.class,()->EnsemblePanel.insert(model,library,template,tracks,0));
        assertEquals(1,second.getClips().size());
    }

    @Test void customLayoutPreservesLocalFacingAndRotatedDragAcrossReload() {
        var ring=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.RING,3,90,true);
        var slots=EnsembleLayoutEditor.convert(ring,2);
        var layout=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.CUSTOM,3,90,false,slots,null);
        for (int i=0;i<2;i++) assertEquals(EnsembleFormation.slot(ring,2,i,90),EnsembleFormation.slot(layout,2,i,90));
        assertEquals(3,EnsembleLayoutEditor.freeSlot(slots,3).x());
        var moved=EnsembleLayoutEditor.move(slots.getLast(),2,1,90);
        assertEquals(1,moved.x(),.001f);
        assertEquals(1,moved.z(),.001f);
        var adjusted=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.CUSTOM,3,90,false,
                List.of(slots.getFirst(),new EnsembleTemplate.Offset(moved.x(),moved.z(),45)),null);
        var template=new EnsembleTemplate(EnsemblePanel.example(k->k).roles(),adjusted);
        assertEquals(template,EnsembleTemplate.decode(template.encode()));
        EnsemblePanel.insert(model,library,template,List.of(first,second),0);
        model.selectItem(inserted().getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        assertEquals(template,draft.template());
        var mark=draft.marks().get(second);
        heading(135,mark.getFromRot().x);
        assertEquals(-1,mark.getFromPos().x,.001f);
        assertEquals(1,mark.getFromPos().z,.001f);
        assertThrows(IllegalArgumentException.class,()->new EnsembleTemplate.Offset(Float.NaN,0,0));
    }

    @Test void groundedMarksUseLocalFloorAndRejectInsufficientHeadroom() {
        var shape=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.LINE,2,0,false,null,true);
        var template=new EnsembleTemplate(EnsemblePanel.example(k->k).roles(),shape);
        assertEquals(template,EnsembleTemplate.decode(template.encode()));
        var blocks=List.of(new Box(-2,-1,-2,5,0,2),new Box(1,0,-1,3,1,1),new Box(1,2.9,-1,3,3,1));
        var world=new ActorGroundTerrain.CollisionWorld() {
            public boolean loaded(Box box) { return true; }
            public Iterable<Box> collisions(Box box) { return blocks.stream().filter(box::intersects).toList(); }
        };
        var tracks=List.of(first,second);
        var marks=EnsembleFormation.build(template,tracks,0,null,
                (track,scale)->new ActorGroundTerrain(world,new ActorCollisionDimensions(.6,1.8)));
        assertEquals(0,marks.get(first).getFromPos().y);
        assertEquals(1,marks.get(second).getFromPos().y);
        assertThrows(IllegalArgumentException.class,()->EnsembleFormation.build(template,tracks,0,null,
                (track,scale)->new ActorGroundTerrain(world,new ActorCollisionDimensions(.6,2))));
    }

    @Test void crossingPathsAreCheckedDuringTravelAndWhileWaiting() {
        var template=new EnsembleTemplate(EnsemblePanel.example(k->k).roles(),
                new EnsembleTemplate.Formation(EnsembleTemplate.Shape.LINE,2,0,false));
        var marks=EnsembleFormation.build(template,List.of(first,second),0,null);
        var size=new ActorCollisionDimensions(.6,1.8);
        var a=new Vector3f();
        var b=new Vector3f(2,0,0);
        var walk=new SequenceRoutes.Segment(a,b,0,1,true,0,0,List.of(a,b),2);
        var reverse=new SequenceRoutes.Segment(b,a,0,1,true,0,0,List.of(b,a),2);
        var moving=EnsembleGround.path(marks.get(first),List.of(walk),size);
        var other=EnsembleGround.path(marks.get(second),List.of(reverse),size);
        var stationary=EnsembleGround.path(marks.get(second),List.of(),size);
        assertThrows(IllegalArgumentException.class,()->EnsembleGround.checkCast(List.of(moving,other)));
        assertThrows(IllegalArgumentException.class,()->EnsembleGround.checkCast(List.of(moving,stationary)));
        EnsembleGround.checkCast(List.of(EnsembleGround.path(marks.get(first),List.of(),size),stationary));
    }

    @Test void overlayReportsFirstContactAndSuggestsDelayWithoutWriting() {
        var walk=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(Step.move(new Destination(true,4,0,0,true),2,.2f),new Step("nod")));
        var cross=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(Step.move(new Destination(true,0,0,4,true),2,.2f),new Step("nod")));
        var layout=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.CUSTOM,2,0,false,
                List.of(new EnsembleTemplate.Offset(0,0,0),new EnsembleTemplate.Offset(2,-2,90)),null);
        var template=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("A",walk,1,0,-1),
                new EnsembleTemplate.Role("B",cross,1,0,-1)),layout);
        var tracks=List.of(first,second);
        var cues=EnsembleUpdate.inspect(model,template,tracks,2,null);
        var size=new ActorCollisionDimensions(.6,1.8);
        var cast=cues.stream().map(c->EnsembleGround.path(c.mark(),c.paths(),size)).toList();
        var hits=EnsembleAvoidance.conflicts(cast);
        assertEquals(1,hits.size());
        assertEquals(2.6875f,hits.getFirst().contact().time(),.001f);
        var lines=EnsemblePreview.geometry(cues,hits);
        assertEquals(5,lines.size());
        assertTrue(lines.getFirst().mark());
        assertTrue(lines.getLast().blocked());
        assertEquals(1.6875,lines.getLast().points().getFirst().x,.001);
        assertEquals(-.3125,lines.getLast().points().getFirst().z,.001);
        var fix=EnsembleAvoidance.suggest(template,cast,0);
        assertNotNull(fix);
        assertEquals(.75f,fix.seconds());
        var adjusted=EnsembleUpdate.inspect(model,fix.template(),tracks,2,null);
        EnsembleGround.checkCast(adjusted.stream().map(c->EnsembleGround.path(c.mark(),c.paths(),size)).toList());
        assertEquals(0,template.roles().getLast().delay());
        assertEquals(1,first.getClips().size());
        assertEquals(1,second.getClips().size());
        assertFalse(history.undo());
    }

    @Test void stationaryConflictSuggestsARealLocalOffsetUnderRotation() {
        var layout=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.CUSTOM,2,90,false,
                List.of(new EnsembleTemplate.Offset(0,0,0),new EnsembleTemplate.Offset(0,0,90)),null);
        var template=new EnsembleTemplate(EnsemblePanel.example(k->k).roles(),layout);
        var tracks=List.of(first,second);
        var marks=EnsembleFormation.build(template,tracks,0,null);
        var size=new ActorCollisionDimensions(.6,1.8);
        var cast=tracks.stream().map(t->EnsembleGround.path(marks.get(t),List.of(),size)).toList();
        var fix=EnsembleAvoidance.suggest(template,cast,90);
        assertEquals(0,fix.seconds());
        assertEquals(1,fix.dx());
        var alternative=EnsembleAvoidance.suggest(template,cast,90,candidate->!candidate.equals(fix.template()));
        assertNotNull(alternative);
        assertNotEquals(fix.template(),alternative.template());
        assertNull(EnsembleAvoidance.suggest(template,cast,90,candidate->false));
        var moved=EnsembleFormation.build(fix.template(),tracks,0,null);
        assertEquals(1,moved.get(second).getFromPos().z,.001f);
        var after=tracks.stream().map(t->EnsembleGround.path(moved.get(t),List.of(),size)).toList();
        assertNull(EnsembleAvoidance.suggest(fix.template(),after,90));
    }

    private EnsembleTemplate.Role walkingRole(String name,float dx,float dz) {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(Step.move(new Destination(true,dx,0,dz,true),2,.2f),new Step("nod")));
        return new EnsembleTemplate.Role(name,recipe,1,0,-1);
    }

    private List<CrowdTraffic.Reservation> reservations(EnsembleTemplate template,List<TimelineTrack> tracks) {
        return EnsembleUpdate.inspect(model,template,tracks,0,null).stream()
                .map(c->EnsembleGround.path(c.mark(),c.paths(),new ActorCollisionDimensions(.6,1.8))).toList();
    }

    @Test void fillBindingsReservesManualChoicesAndSkipsUnavailableTracks() {
        var slots=new java.util.UUID[]{null,first.getId(),null};
        var duplicate=new TimelineTrack("copy",TrackType.ACTOR);
        duplicate.getOrCreateActorTrackPayload().setActorRef(first.getActorTrackPayload().getActorRef());
        var tracks=List.of(first,duplicate,second);
        second.setLocked(true);
        EnsemblePanel.fillBindings(tracks,slots,3);
        assertNull(slots[0]);
        assertEquals(first.getId(),slots[1]);
        second.setLocked(false);
        second.setMuted(true);
        EnsemblePanel.fillBindings(tracks,slots,3);
        assertNull(slots[0]);
        second.setMuted(false);
        EnsemblePanel.fillBindings(tracks,slots,3);
        assertEquals(second.getId(),slots[0]);
        assertNull(slots[2]);
        EnsemblePanel.fillBindings(tracks,slots,3);
        assertEquals(first.getId(),slots[1]);
        assertNull(slots[2]);
    }

    @Test void linkedWalkUsesSegmentClockAndRejectsMidMoveBreaks() {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(
                new Step("nod"),Step.move(new Destination(true,2,0,0,true,.4f),1,.2f),new Step("wave")));
        var leader=new EnsembleTemplate.Role("A",recipe,1,0,-1);
        var last=new EnsembleTemplate.Point(1,1,1,1,.5f);
        var link=new EnsembleTemplate.Link(0,0,0,0,0,0,new EnsembleTemplate.Point(1,0,1,0,0),List.of(last));
        var target=new EnsembleTemplate.Role("B",recipe,1,0,-1,link);
        var role=new EnsembleTemplate(List.of(leader,target)).roles().getLast();
        var payload=first.getActorTrackPayload();
        var plan=SoloStaging.plan(payload,0,role.recipe().duration(),role.speed(),PLAYHEAD);
        var route=SequenceRoutes.build(payload,plan,role.recipe()).getFirst();
        assertEquals(recipe.cueTime(1,0),route.start(),.001f);
        assertEquals(1.5f,route.end()-route.start(),.001f);
        assertEquals(.6f,route.clip(1).getEntryTurnSeconds(),.001f);
        assertEquals(recipe.cueTime(1,1)+.5f,role.recipe().cueTime(1,1),.001f);
        var invalid=link.replacePoints(List.of(link.first(),new EnsembleTemplate.Point(1,.5f,1,.5f,0),last));
        assertThrows(IllegalArgumentException.class,()->new EnsembleTemplate(List.of(leader,target.linked(invalid))));
    }

    @Test void twoPointSpeedAndCuesSurviveUpdateAndUndo() {
        verifyLinkedTiming("challenge");
    }

    @Test void linkedTimingSurvivesAssetRoundTripAndUndo() {
        verifyLinkedTiming("reunion");
    }

    private void verifyLinkedTiming(String story) {
        var template=EnsembleTemplate.decode(new StoryLibrary(k->k).stories().stream()
                .filter(s->s.key().equals(story)).findFirst().orElseThrow().code());
        var tracks=List.of(first,second);
        EnsemblePanel.insert(model,library,template,tracks,0);
        model.selectItem(inserted().getTimelineClip(),false);
        var draft=EnsembleDraft.selected(model,library);
        var asset=library.find(draft.motions().get(second).getAnimationId()).orElseThrow();
        var json=com.director.actor.animation.asset.AnimationAssetPersistence.toJsonObject(asset);
        var restored=com.director.actor.animation.asset.AnimationAssetPersistence.fromJsonObject(json);
        assertEquals(template.roles().getLast().link(),restored.ensembleLink());
        var a=template.roles().getFirst();
        var faster=new EnsembleTemplate.Role(a.name(),a.recipe(),1.25f,0,a.gaze());
        var edited=new EnsembleTemplate(List.of(faster,template.roles().getLast()),template.formation());
        new EnsembleUpdate(draft,library).apply(model,edited,tracks);
        var updated=EnsembleDraft.resolve(model,library,draft.batch());
        assertEquals(edited,updated.template());
        assertTrue(updated.template().roles().getLast().delay()<template.roles().getLast().delay());
        assertTrue(history.undo());
        assertEquals(template,EnsembleDraft.resolve(model,library,draft.batch()).template());
    }

    @Test void everyFeaturedEnsembleCanRehearseInsertAndUndoOnEmptyTracks() {
        var tracks=new java.util.ArrayList<>(List.of(first,second));
        for (var name:List.of("C","D")) {
            var track=new TimelineTrack(name,TrackType.ACTOR);
            track.getOrCreateActorTrackPayload().setActorRef(ActorRef.of(actors.createActor(name,ActorType.PLAYER)));
            model.addTrack(track);
            add(track,new EntitySpawnClip("Spawn",0,12));
            tracks.add(track);
        }
        int checked=0;
        for (var story:new StoryLibrary(k->k).stories()) {
            if (!story.code().startsWith(EnsembleTemplate.PREFIX)) continue;
            var template=EnsembleTemplate.decode(story.code());
            var cast=List.copyOf(tracks.subList(0,template.roles().size()));
            EnsembleGround.checkCast(reservations(template,cast));
            var preview=new EnsembleRehearsal(model,new EnsembleRehearsal.Custom(template,cast),()->0L);
            for (int i=0;i<cast.size();i++) {
                preview.seek(template.roles().get(i).delay()+.1f,true);
                assertNotNull(preview.sample(model).pose(cast.get(i)));
            }
            EnsemblePanel.insert(model,library,template,cast,0);
            model.selectItem(inserted().getTimelineClip(),false);
            assertEquals(template,EnsembleDraft.selected(model,library).template());
            assertTrue(history.undo());
            for (var track:cast) assertEquals(1,track.getClips().size());
            checked++;
        }
        assertEquals(5,checked);
    }

    @Test void independentCrossingsAreSolvedTogether() {
        var tracks=new java.util.ArrayList<>(List.of(first,second));
        for (var name:List.of("C","D")) {
            var track=new TimelineTrack(name,TrackType.ACTOR);
            track.getOrCreateActorTrackPayload().setActorRef(ActorRef.of(actors.createActor(name,ActorType.PLAYER)));
            model.addTrack(track);
            add(track,new EntitySpawnClip("Spawn",0,12));
            tracks.add(track);
        }
        var formation=new EnsembleTemplate.Formation(EnsembleTemplate.Shape.CUSTOM,2,0,false,List.of(
                new EnsembleTemplate.Offset(0,0,0),new EnsembleTemplate.Offset(2,-2,0),
                new EnsembleTemplate.Offset(10,0,0),new EnsembleTemplate.Offset(12,-2,0)),null);
        var template=new EnsembleTemplate(List.of(walkingRole("A",4,0),walkingRole("B",0,4),
                walkingRole("C",4,0),walkingRole("D",0,4)),formation);
        var paths=reservations(template,tracks);
        assertEquals(2,EnsembleAvoidance.conflicts(paths).size());
        var fix=EnsembleAvoidance.suggest(template,paths,0);
        assertEquals(2,fix.changes().size());
        assertEquals(formation,fix.template().formation());
        EnsembleGround.checkCast(reservations(fix.template(),tracks));
        assertFalse(history.undo());
    }

    @Test void fixedTimingDetourSurvivesTemplateAndTimelineRoundTrip(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var tracks=List.of(first,second);
        var template=new EnsembleTemplate(List.of(walkingRole("A",4,0),walkingRole("B",-4,0)),
                new EnsembleTemplate.Formation(EnsembleTemplate.Shape.LINE,4,0,false));
        var fix=EnsembleAvoidance.options(template,reservations(template,tracks),0,true).getFirst();
        var file=root.resolve("detour.dirpack");
        var item=new com.director.actor.animation.pack.PerformanceTemplate("Pass",fix.template().encode());
        AnimationPackIO.exportPack(file,"demo:detour","Detour","Director","1.0.0","","",List.of(),List.of(),List.of(item));
        var pack=AnimationPackIO.importPack(file,library,AnimationPackIO.ConflictPolicy.RENAME);
        var copy=EnsembleTemplate.decode(pack.manifest().templates().getFirst().code());
        assertEquals(fix.template(),copy);
        assertEquals(template.formation(),copy.formation());
        assertEquals(0,copy.roles().getLast().delay());
        assertEquals(template.roles().getLast().end(),copy.roles().getLast().end());
        EnsembleGround.checkCast(reservations(copy,tracks));
        var preview=new EnsembleRehearsal(model,new EnsembleRehearsal.Custom(copy,tracks),()->0L);
        preview.seek(1,true);
        var sampler=new EntityClipSampler(second.getActorTrackPayload());
        var halfway=preview.sample(model).sample(second,sampler,1).position;
        assertTrue(Math.abs(halfway.z)>.6f);
        EnsemblePanel.insert(model,library,copy,tracks,0);
        model.selectItem(inserted().getTimelineClip(),false);
        assertEquals(copy,EnsembleDraft.selected(model,library).template());
        assertEquals(halfway,sampler.sampleSnapshot(1).position);
        assertEquals(0,sampler.sampleSnapshot(2).position.x,.001f);
        assertTrue(history.undo());
    }

    @Test void repeatedBendKeepsEndpointsAndUsesFinalTangentForNextTurn() {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,2,false,0,0,0,List.of(
                Step.move(new Destination(true,4,0,0,true),2,.2f),new Step("nod")));
        var template=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("Walk",recipe,1,0,-1),
                walkingRole("B",2,0)));
        var candidate=EnsembleAvoidance.blocked(template,0,1).getFirst().template();
        var moved=candidate.roles().getFirst().recipe();
        var payload=first.getActorTrackPayload();
        var routes=SequenceRoutes.build(payload,SoloStaging.plan(payload,0,moved.duration(),1,PLAYHEAD),moved);
        assertEquals(2,routes.size());
        assertEquals(1,routes.getFirst().points().get(1).z);
        assertEquals(1,routes.getLast().points().get(1).z);
        assertEquals(8,routes.getLast().to().x);
        heading((float)Math.toDegrees(Math.atan2(-2,-1)),routes.getLast().entryYaw());
        assertEquals(recipe.duration(),moved.duration());
        assertThrows(IllegalArgumentException.class,()->new Destination(true,2,0,0,true,.2f,true,9f));
        assertThrows(IllegalArgumentException.class,()->SequenceRoutes.polyline(new Vector3f(),new Vector3f(0,1,0),1));
    }

    @Test void multiPointSearchNavigatesAlternatingWallsAndKeepsControlsPortable() {
        var blocks=List.of(new Box(-1,-1,-3,10,0,3),new Box(2,0,-4,3,4,.75),new Box(5,0,-.75,6,4,4));
        var terrain=new ActorGroundTerrain(new ActorGroundTerrain.CollisionWorld() {
            public boolean loaded(Box bounds) { return true; }
            public Iterable<Box> collisions(Box bounds) { return blocks.stream().filter(bounds::intersects).toList(); }
        },new ActorCollisionDimensions(.6,1.8));
        var ground=new SequenceTerrain(terrain);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,
                List.of(Step.move(new Destination(true,8,0,0,true,.3f,true),3,.2f),new Step("nod")));
        var payload=first.getActorTrackPayload();
        var plan=SoloStaging.plan(payload,0,recipe.duration(),1,PLAYHEAD);
        var blocked=assertThrows(SequenceTerrain.Blocked.class,()->SequenceRoutes.build(payload,plan,recipe,ground));
        var search=new SequenceDetour(blocked,terrain,recipe);
        int passes=0;
        while (!search.advance(terrain)) assertTrue(++passes<1000);
        var via=search.controls();
        assertTrue(via.stream().anyMatch(p->p.side()>1));
        assertTrue(via.stream().anyMatch(p->p.side()< -1));
        var next=SequenceDetour.replace(recipe,search.move,d->d.withVia(via));
        var actual=SequenceRoutes.build(payload,plan,next,ground).getFirst();
        assertEquals(8,actual.to().x);
        assertEquals(3,actual.end());
        var template=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("A",next,1,0,-1),walkingRole("B",0,1)));
        assertEquals(template,EnsembleTemplate.decode(template.encode()));
        var d=next.sequence().getFirst().destination();
        var rotated=SequenceRoutes.polyline(new Vector3f(10,0,0),new Vector3f(10,0,8),d);
        assertEquals(10-via.getFirst().side(),rotated.get(1).x,.001f);
        assertEquals(8*via.getFirst().fraction(),rotated.get(1).z,.001f);
        assertEquals(via,SoloSequenceEditor.atPoint(next.sequence().getFirst(),new net.minecraft.util.math.Vec3d(4,0,0)).destination().via());
        assertEquals(1,first.getClips().size());
    }

    @Test void unreachableDetourTerminatesWithoutChangingTheTimeline() {
        var blocks=List.of(new Box(-8,-1,-8,12,0,8),new Box(1,0,-12,2,5,12));
        var terrain=new ActorGroundTerrain(new ActorGroundTerrain.CollisionWorld() {
            public boolean loaded(Box bounds) { return true; }
            public Iterable<Box> collisions(Box bounds) { return blocks.stream().filter(bounds::intersects).toList(); }
        },new ActorCollisionDimensions(.6,1.8));
        var recipe=groundWalk();
        var payload=first.getActorTrackPayload();
        var plan=SoloStaging.plan(payload,0,recipe.duration(),1,PLAYHEAD);
        var failure=assertThrows(SequenceTerrain.Blocked.class,
                ()->SequenceRoutes.build(payload,plan,recipe,new SequenceTerrain(terrain)));
        var task=new SequenceDetour(failure,terrain,recipe);
        int passes=0;
        while (!task.advance(terrain)) assertTrue(++passes<7000);
        assertThrows(IllegalArgumentException.class,task::controls);
        assertEquals(1,first.getClips().size());
        assertFalse(history.undo());
    }

    @Test void routeControlsRejectInvalidGeometryAndCanReset() {
        var d=new Destination(true,5,0,0,true);
        var mid=RoutePointEditor.between(List.of(),0);
        assertEquals(.5f,mid.fraction());
        assertEquals(.25f,RoutePointEditor.between(List.of(mid),0).fraction());
        assertEquals(.75f,RoutePointEditor.between(List.of(mid),1).fraction());
        assertEquals(d,d.withVia(List.of(mid)).withVia(List.of()));
        assertThrows(IllegalArgumentException.class,()->d.withVia(java.util.Collections.nCopies(33,mid)));
        assertThrows(IllegalArgumentException.class,()->new ActorPerformance.Via(Float.NaN,0));
        assertThrows(IllegalArgumentException.class,()->SequenceRoutes.polyline(new Vector3f(),new Vector3f(5,0,0),
                d.withVia(List.of(mid,mid))));
    }

    @Test void blockedGroundStepCanDetourAroundSolidWall() {
        var ground=terrain(1.8,new Box(-2,63,-10,8,64,10),new Box(1.5,64,-.5,2.5,68,.5));
        var blocked=assertThrows(SequenceTerrain.Blocked.class,()->projectWalk(ground));
        var template=new EnsembleTemplate(List.of(new EnsembleTemplate.Role("Walk",groundWalk(),1,0,-1),
                walkingRole("B",2,0)));
        var track=first.getActorTrackPayload();
        for (var fix:EnsembleAvoidance.blocked(template,0,blocked.completed.size())) {
            var recipe=fix.template().roles().getFirst().recipe();
            try {
                var routes=SequenceRoutes.build(track,SoloStaging.plan(track,1,recipe.duration(),1,PLAYHEAD),recipe,ground);
                assertEquals(4,routes.getFirst().to().x,.001);
                assertEquals(0,routes.getFirst().to().z,.001);
                assertTrue(routes.getFirst().points().stream().anyMatch(p->Math.abs(p.z)>.8));
                assertEquals(3,routes.getFirst().end());
                return;
            } catch (SequenceTerrain.Blocked ignored) { }
        }
        fail("Expected an open route around the wall");
    }

    @Test void ensembleRejectsDuplicatesAndRollsBackLateFailure() {
        var template=EnsemblePanel.example(k->k);
        assertThrows(IllegalArgumentException.class,()->EnsemblePanel.insert(model,library,template,List.of(first,first),0));
        rejectGaze=true;
        assertThrows(RuntimeException.class,()->EnsemblePanel.insert(model,library,template,List.of(first,second),0));
        for (var track:List.of(first,second)) {
            assertEquals(1,track.getClips().size());
            assertEquals(1,track.getActorTrackPayload().getClips().size());
        }
        assertFalse(history.undo());
    }

    private EntityAnimationClip inserted() {
        return first.getActorTrackPayload().getClips().stream().filter(EntityAnimationClip.class::isInstance)
                .map(EntityAnimationClip.class::cast).findFirst().orElseThrow();
    }

    @Test void fitRoutePreservesRouteAndUndoRestoresBothLists() {
        var route=route(1,5);
        var payload=first.getActorTrackPayload();
        ActorMotionDrop.stage(model,first,2,library,motion,2,null,FIT_ROUTE,new ActorCrowd.Gaze(null,.65f));
        var clip=inserted();
        assertEquals(1,clip.getStartTime());
        assertEquals(5,clip.getEndTime());
        assertEquals(motion.duration()/4,clip.getSpeed());
        var gaze=payload.findLookAtClipAt(2);
        assertEquals(EntityLookAtClip.TargetMode.CAMERA,gaze.getMode());
        assertEquals(.65f,gaze.getStrength());
        assertNotNull(clip.getGroupBatchId());
        assertEquals(clip.getGroupBatchId(),gaze.getGroupBatchId());
        var copy=TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(gaze));
        assertEquals(clip.getGroupBatchId(),copy.getGroupBatchId());
        assertTrue(history.undo());
        assertFalse(library.contains(motion.id()));
        assertEquals(2,first.getClips().size());
        assertEquals(2,payload.getClips().size());
        assertSame(route,payload.findRouteClipAt(2));
        assertTrue(history.redo());
        assertSame(gaze,payload.findLookAtClipAt(2));
        assertEquals(4,first.getClips().size());
        assertEquals(1,route.getStartTime());
        assertEquals(5,route.getEndTime());
    }

    @Test void afterRouteAndUpdatePreserveActorGaze() {
        route(1,4);
        var id=second.getActorTrackPayload().getActorId();
        ActorMotionDrop.stage(model,first,2,library,motion,1,null,AFTER_ROUTE,new ActorCrowd.Gaze(id,.8f));
        var clip=inserted();
        assertEquals(4,clip.getStartTime());
        var gaze=first.getActorTrackPayload().findLookAtClipAt(5);
        assertEquals(id,gaze.getTargetEntityUuid());
        var replacement=ActorPerformance.WATCH.bake("project:watch","Watch",motion.rig(),1,1);
        ActorMotionDrop.savePerformance(model,first,4,library,replacement,2,clip);
        assertEquals(4+replacement.duration()/2,gaze.getTimelineClip().getEndTime(),.0001f);
        assertEquals(clip.getEndTime(),gaze.getEndTime());
        assertTrue(history.undo());
        assertEquals(4+motion.duration(),gaze.getEndTime(),.0001f);
        assertEquals(clip.getEndTime(),gaze.getEndTime());
        assertTrue(history.redo());
        assertEquals(clip.getEndTime(),gaze.getEndTime());
        assertEquals(id,gaze.getTargetEntityUuid());
    }

    @Test void rejectingGazeRollsBackAssetAndClips() {
        rejectGaze=true;
        assertThrows(RuntimeException.class,()->ActorMotionDrop.stage(model,second,1,library,motion,1,null,
                PLAYHEAD,new ActorCrowd.Gaze(null,1)));
        assertFalse(library.contains(motion.id()));
        assertEquals(1,second.getClips().size());
        assertEquals(1,second.getActorTrackPayload().getClips().size());
    }

    @Test void targetMustStayPresentAndGazeMustBeFree() {
        var target=second.getActorTrackPayload();
        target.findSpawnClipAt(1).setTimeRange(0,2);
        assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.stage(model,first,1,library,motion,1,null,
                PLAYHEAD,new ActorCrowd.Gaze(target.getActorId(),1)));
        var original=EntityLookAtClip.authored("Existing",1,5);
        add(first,original);
        assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.stage(model,first,1,library,motion,1,null,
                PLAYHEAD,new ActorCrowd.Gaze(null,1)));
        assertFalse(library.contains(motion.id()));
        ActorMotionDrop.insertPerformance(model,first,1,library,motion,1);
        assertSame(original,first.getActorTrackPayload().findLookAtClipAt(2));
        assertNull(inserted().getGroupBatchId());
    }

    @Test void invalidOrOverlappingRoutesDoNotFallbackToPlayhead() {
        var payload=first.getActorTrackPayload();
        assertThrows(IllegalArgumentException.class,()->SoloStaging.plan(payload,1,1,1,AFTER_ROUTE));
        route(1,6);
        assertThrows(IllegalArgumentException.class,()->SoloStaging.plan(payload,2,.1f,1,FIT_ROUTE));
        var plan=SoloStaging.plan(payload,2,2,1,FIT_ROUTE);
        route(4,7);
        assertThrows(IllegalArgumentException.class,()->plan.validate(payload));
        assertThrows(IllegalArgumentException.class,()->SoloStaging.plan(payload,2,2,1,FIT_ROUTE));
    }

    private AnimationAsset walk() {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(
                Step.move(new Destination(true,4,0,0,true),2,.2f),
                new Step("wave"),
                Step.move(new Destination(false,14,64,7,false),2,.2f)));
        return recipe.bake("project:walk","Walk",motion.rig());
    }

    @Test void walksFromSpawnStopsToWaveThenDepartsAndUndoesTogether() {
        var payload=first.getActorTrackPayload();
        payload.findSpawnClipAt(0).setPosition(10,64,3);
        var asset=walk();
        ActorMotionDrop.stage(model,first,1,library,asset,2,null,PLAYHEAD,new ActorCrowd.Gaze(null,1),true);
        var sampler=new EntityClipSampler(payload);
        var a=payload.findRouteClipAt(1.5f);
        assertEquals(1,a.getStartTime());
        assertEquals(2,a.getEndTime());
        assertEquals(12,sampler.sampleSnapshot(1.5f).position.x,.001f);
        assertNull(payload.findLookAtClipAt(1.5f));
        var look=payload.findLookAtClipAt(2.5f);
        assertEquals(2,look.getStartTime());
        assertEquals(2.8f,look.getEndTime(),.0001f);
        assertEquals(14,sampler.sampleSnapshot(2.5f).position.x,.001f);
        assertEquals(5,sampler.sampleSnapshot(3.3f).position.z,.001f);
        assertNull(payload.findLookAtClipAt(3.3f));
        assertFalse(payload.findRouteClipAt(3.3f).isAlignRotationToRoute());
        assertEquals(7,sampler.sampleSnapshot(4).position.z,.001f);
        assertEquals(inserted().getGroupBatchId(),look.getGroupBatchId());
        assertEquals(inserted().getGroupBatchId(),a.getGroupBatchId());
        assertEquals(5,first.getClips().size());
        assertTrue(history.undo());
        assertEquals(1,first.getClips().size());
        assertEquals(1,payload.getClips().size());
        assertFalse(library.contains(asset.id()));
        assertTrue(history.redo());
        assertEquals(5,payload.getClips().size());
    }

    @Test void routeConflictAndInvalidDestinationsLeaveNoPartialEdits() {
        var payload=first.getActorTrackPayload();
        payload.findSpawnClipAt(0).setPosition(10,64,3);
        route(2,3);
        assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.insertPerformance(model,first,1,library,walk(),1));
        assertFalse(library.contains("project:walk"));
        assertEquals(2,payload.getClips().size());
        assertThrows(IllegalArgumentException.class,()->new Destination(true,Float.NaN,0,0,true));
        var bad=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(
                Step.move(new Destination(true,100,0,0,true),1,.2f),new Step("nod")));
        assertThrows(IllegalArgumentException.class,()->SequenceRoutes.build(payload,
                SoloStaging.plan(payload,4,bad.duration(),1,PLAYHEAD),bad));
    }

    @Test void portableWalkRestoresRelativeOffsetsAndClock(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws Exception {
        var file=root.resolve("movement.dirpack");
        var asset=walk();
        AnimationPackIO.exportPack(file,"test:walk","Walk","Author","1","","",List.of(),List.of(asset),List.of());
        AnimationPackIO.importPack(file,library,AnimationPackIO.ConflictPolicy.RENAME);
        var loaded=library.find(asset.id()).orElseThrow().recipe();
        assertEquals(asset.recipe(),loaded);
        assertEquals(asset.duration(),loaded.duration());
        assertTrue(loaded.hasMoves());
        assertTrue(loaded.sequence().getFirst().destination().relative());
        assertFalse(loaded.sequence().getLast().destination().relative());
    }

    @Test void draggingSavedWalkCreatesRoutesWithoutOwningTheSource() {
        var global=AnimationAssetLibrary.getInstance();
        var asset=walk();
        assertTrue(global.addIfAbsent(asset));
        try {
            first.getActorTrackPayload().findSpawnClipAt(0).setPosition(10,64,3);
            var drop=ActorMotionDrop.capture(model,asset.id(),1);
            assertEquals(1+asset.duration(),drop.previewEnd(model,first,1));
            assertEquals(1,first.getClips().size());
            drop.apply(model,first,1);
            assertEquals(4,first.getClips().size());
            assertNotNull(first.getActorTrackPayload().findRouteClipAt(2));
            assertTrue(history.undo());
            assertEquals(1,first.getClips().size());
            assertSame(asset,global.find(asset.id()).orElseThrow());
            assertTrue(history.redo());
            assertEquals(4,first.getClips().size());
        } finally { global.remove(asset.id()); }
    }

    @Test void pickedWorldPointPreservesTimingAndCannotConfirmTwice() {
        var picker=com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance();
        picker.cancel();
        var old=Step.move(new Destination(true,1,2,3,true,.6f),1.5f,.4f);
        var result=new java.util.concurrent.atomic.AtomicReference<>(old);
        try {
            var point=new net.minecraft.util.math.Vec3d(2.25,64,9.5);
            assertTrue(picker.beginDraftPick("step",()->false,p->result.set(SoloSequenceEditor.atPoint(old,p))));
            assertFalse(picker.confirmPoint(point));
            assertSame(old,result.get());
            assertFalse(picker.isPicking());
            assertTrue(picker.beginDraftPick("step",()->true,p->result.set(SoloSequenceEditor.atPoint(old,p))));
            assertTrue(picker.confirmPoint(point));
            assertFalse(picker.confirmPoint(point));
            assertEquals(Step.move(new Destination(false,2.25f,64,9.5f,true,.6f),1.5f,.4f),result.get());
        } finally { picker.cancel(); }
    }

    private static void heading(float expected,float actual) {
        assertEquals(0,Math.IEEEremainder(actual-expected,360),.001);
    }

    @Test void repeatedTurnsFollowTheirOwnClockSegmentAndGlobalSpeedOnSeek() {
        var payload=first.getActorTrackPayload();
        payload.findSpawnClipAt(0).setYawDeg(0);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,2,false,0,.5f,0,List.of(
                Step.move(new Destination(true,2,0,0,true,1),2,.2f),new Step("wave")))
                .withClock(List.of(new ActorPerformance.RateChange(.5f,1.5f),
                        new ActorPerformance.RateChange(2.5f,.5f)));
        var asset=recipe.bake("project:linked_turn","Turn",motion.rig());
        ActorMotionDrop.insertPerformance(model,first,1,library,asset,2);
        var routes=payload.getClips().stream().filter(ActorRouteClip.class::isInstance)
                .map(ActorRouteClip.class::cast).sorted(java.util.Comparator.comparing(ActorRouteClip::getStartTime)).toList();
        assertEquals(2,routes.size());
        assertEquals(.75f,routes.getFirst().getEntryTurnSeconds(),.0001f);
        assertEquals(.25f,routes.getLast().getEntryTurnSeconds(),.0001f);
        var sampler=new EntityClipSampler(payload);
        heading(-90,sampler.sampleSnapshot(2).rotation.x);
        heading(-45,sampler.sampleSnapshot(1.625f).rotation.x);
    }

    @Test void entryTurnUsesPreviousHeadingAndScaledLocalTimeOnSeek() {
        var payload=first.getActorTrackPayload();
        payload.findSpawnClipAt(0).setYawDeg(0);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(
                Step.move(new Destination(true,4,0,0,true,1),2,.2f),
                Step.move(new Destination(true,0,0,4,true,1),2,.2f),new Step("wave")));
        var asset=recipe.bake("project:turn","Turn",motion.rig());
        ActorMotionDrop.insertPerformance(model,first,1,library,asset,2);
        var sampler=new EntityClipSampler(payload);
        heading(0,sampler.sampleSnapshot(1).rotation.x);
        heading(-45,sampler.sampleSnapshot(1.25f).rotation.x);
        heading(-90,sampler.sampleSnapshot(1.5f).rotation.x);
        heading(-90,sampler.sampleSnapshot(2.1f).rotation.x);
        heading(-45,sampler.sampleSnapshot(2.35f).rotation.x);
        heading(0,sampler.sampleSnapshot(2.7f).rotation.x);
        heading(-45,sampler.sampleSnapshot(1.25f).rotation.x);
        var route=payload.findRouteClipAt(2.35f);
        var copy=(ActorRouteClip)TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(route));
        assertEquals(.5f,copy.getEntryTurnSeconds());
        heading(-90,copy.getEntryYaw());
    }

    @Test void turnWrapsAcrossSouthAndZeroIsInstant() {
        var payload=first.getActorTrackPayload();
        var route=route(1,3);
        route.setWaypoints(List.of(new Vector3f(),new Vector3f(1,0,-1)));
        route.setEntryTurn(135,1);
        var sampler=new EntityClipSampler(payload);
        heading(180,sampler.sampleSnapshot(1.5f).rotation.x);
        heading(-135,sampler.sampleSnapshot(2).rotation.x);
        route.setEntryTurn(135,0);
        heading(-135,sampler.sampleSnapshot(1).rotation.x);
    }

    private SequenceTerrain terrain(double height, Box... blocks) {
        var world=new ActorGroundTerrain.CollisionWorld() {
            public boolean loaded(Box bounds) { return true; }
            public Iterable<Box> collisions(Box bounds) {
                return java.util.Arrays.stream(blocks).filter(bounds::intersects).toList();
            }
        };
        return new SequenceTerrain(new ActorGroundTerrain(world,new ActorCollisionDimensions(.6,height)));
    }

    private ActorPerformance.Recipe groundWalk() {
        return new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(
                Step.move(new Destination(true,4,99,0,true,.4f,true),2,.2f),new Step("wave"),
                Step.move(new Destination(true,0,0,2,true),1,.2f)));
    }

    private List<SequenceRoutes.Segment> projectWalk(SequenceTerrain ground) {
        var track=first.getActorTrackPayload();
        track.findSpawnClipAt(0).setPosition(0,64,0);
        var recipe=groundWalk();
        return SequenceRoutes.build(track,SoloStaging.plan(track,1,recipe.duration(),1,PLAYHEAD),recipe,ground);
    }

    @Test void halfSlabChangesBakedHeightAndNextOriginWithoutChangingTiming() {
        var routes=projectWalk(terrain(1.8,new Box(-2,63,-2,8,64,4),new Box(2,64,-2,8,64.5,4)));
        var step=routes.getFirst();
        assertEquals(2,routes.size());
        assertTrue(step.points().size()>2);
        assertEquals(64,step.from().y);
        assertEquals(64.5f,step.to().y);
        assertEquals(step.to(),routes.getLast().from());
        assertEquals(64.5f,routes.getLast().to().y);
        assertEquals(3,step.end());
        var route=step.clip(1);
        var copy=(ActorRouteClip)TimelineModelPersistence.entityClipFromDTO(TimelineModelPersistence.entityClipToDTO(route));
        assertEquals(step.points(),copy.getWaypoints());
        assertEquals(.4f,copy.getEntryTurnSeconds());
        assertEquals(1,first.getClips().size());
    }

    @Test void blockedWalkShowsOnlyReachablePrefixAndFailureLine() {
        var blocked=assertThrows(SequenceTerrain.Blocked.class,
                ()->projectWalk(terrain(1.8,new Box(-2,63,-2,2,64,4))));
        assertTrue(blocked.reachable.getLast().x<2.4f);
        assertTrue(blocked.completed.isEmpty());
        try {
            SequenceRoutePreview.show(model,blocked.completed,blocked);
            var lines=SequenceRoutePreview.lines(model);
            assertTrue(lines.getLast().blocked());
            assertEquals(4,lines.getLast().points().getLast().x);
            assertTrue(SequenceRoutePreview.lines(new TimelineModel(new TimelineViewportState())).isEmpty());
        } finally { SequenceRoutePreview.clear(); }
        assertTrue(SequenceRoutePreview.lines(model).isEmpty());
        assertEquals(1,first.getClips().size());
    }

    @Test void ceilingChecksDependOnActorHeightAndNoFloorBlocksStart() {
        var floor=new Box(-2,63,-2,8,64,4);
        var roof=new Box(2,65.5,-2,8,67,4);
        assertThrows(SequenceTerrain.Blocked.class,()->projectWalk(terrain(1.8,floor,roof)));
        assertEquals(2,projectWalk(terrain(1.3,floor,roof)).size());
        assertThrows(SequenceTerrain.Blocked.class,()->projectWalk(terrain(1.8)));
    }

    @Test void groundSettingSurvivesPickingAndPackRoundTrip(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws Exception {
        var recipe=groundWalk();
        var picked=SoloSequenceEditor.atPoint(recipe.sequence().getFirst(),new net.minecraft.util.math.Vec3d(4,68,0));
        assertTrue(picked.destination().ground());
        var asset=recipe.bake("project:ground","Ground",motion.rig());
        var file=root.resolve("ground.dirpack");
        AnimationPackIO.exportPack(file,"test:ground","Ground","Author","1","","",List.of(),List.of(asset),List.of());
        AnimationPackIO.importPack(file,library,AnimationPackIO.ConflictPolicy.RENAME);
        assertEquals(recipe,library.find(asset.id()).orElseThrow().recipe());
    }

    @Test void rehearsalMatchesCommittedWalkWithoutTouchingThePlayheadOrHistory() {
        var payload=first.getActorTrackPayload();
        payload.findSpawnClipAt(0).setPosition(10,64,3);
        model.setCurrentTime(1);
        long revision=model.getEditRevision();
        long sampling=payload.samplingRevision();
        var clock=new java.util.concurrent.atomic.AtomicLong();
        var asset=walk();
        var gaze=new ActorCrowd.Gaze(second.getActorTrackPayload().getActorId(),.8f);
        var session=new SoloRehearsal(model,payload.getActorId(),asset,2,PLAYHEAD,gaze,true,clock::get);
        var sampler=new EntityClipSampler(payload);
        var frames=new java.util.ArrayList<com.director.timeline.playback.entity.EntitySample>();
        float[] times={0,.25f,.95f,1.2f,1.5f,2.2f,2.75f};
        for (float seconds:times) {
            session.seek(seconds,true);
            var frame=session.sample(model);
            assertNotNull(frame);
            var sample=frame.sample(first,sampler,frame.time());
            assertTrue(sample.actionOccurrences.isEmpty());
            frames.add(sample);
            assertEquals(asset.sample(seconds*2).localTransform("right_arm").rotation(),
                    frame.pose(first).authoredPose().localTransform("right_arm").rotation());
        }
        assertEquals(1,model.getCurrentTime());
        assertEquals(revision,model.getEditRevision());
        assertEquals(sampling,payload.samplingRevision());
        assertEquals(1,first.getClips().size());
        assertEquals(1,payload.getClips().size());
        assertTrue(library.all().isEmpty());
        assertFalse(history.undo());
        assertNull(sampler.sampleSnapshot(1.5f).routeClip);
        assertFalse(sampler.sampleSnapshot(2.5f).lookAtEnabled);
        ActorMotionDrop.stage(model,first,1,library,asset,2,null,PLAYHEAD,gaze,true);
        assertNull(session.sample(model));
        for (int i=0;i<times.length;i++) {
            var real=sampler.sampleSnapshot(1+times[i]);
            var preview=frames.get(i);
            assertEquals(real.position,preview.position);
            assertEquals(real.rotation,preview.rotation);
            assertEquals(real.speed,preview.speed);
            assertEquals(real.lookAtEnabled,preview.lookAtEnabled);
            assertEquals(real.lookAtEntityUuid,preview.lookAtEntityUuid);
            assertEquals(real.lookAtStrength,preview.lookAtStrength,.0001f);
        }
    }

    @Test void heldPoseIsIsolatedAndRefreshesOnEditSeekAndResume() {
        var session=new SoloRehearsal(model,first.getActorTrackPayload().getActorId(),
                motion,1,PLAYHEAD,null,false,()->0);
        session.seek(.25f,true);
        var pose=session.sample(model).pose(first).authoredPose();
        var original=pose.localTransform("right_arm");
        pose.setLocalTransform("right_arm",com.director.actor.rig.skeleton.BoneTransform.identity());
        assertSame(original,session.sample(model).pose(first).authoredPose().localTransform("right_arm"));
        motion.getOrCreateBoneTrack("right_arm").rotation().put(.25f,new org.joml.Quaternionf().rotationX(.7f),com.director.actor.animation.asset.InterpolationMode.LINEAR);
        var edited=session.sample(model).pose(first).authoredPose().localTransform("right_arm");
        assertNotSame(original,edited);
        assertEquals(motion.sample(.25f).localTransform("right_arm").rotation(),edited.rotation());
        session.seek(.5f,true);
        assertNotSame(edited,session.sample(model).pose(first).authoredPose().localTransform("right_arm"));
        session.seek(.25f,false);
        assertNotSame(edited,session.sample(model).pose(first).authoredPose().localTransform("right_arm"));
    }

    @Test void seekingAndReturningKeepsOlderFramesIndependent() {
        var session=new SoloRehearsal(model,first.getActorTrackPayload().getActorId(),
                motion,1,PLAYHEAD,null,false,()->0);
        session.seek(.25f,true);
        var saved=session.sample(model).pose(first).authoredPose();
        var initial=saved.localTransform("right_arm");
        for (float at:new float[]{.6f,.1f,.9f,.25f}) {
            session.seek(at,true);
            var next=session.sample(model).pose(first).authoredPose();
            assertEquals(motion.sample(at).localTransform("right_arm").rotation(),
                    next.localTransform("right_arm").rotation());
            next.setLocalTransform("right_arm",com.director.actor.rig.skeleton.BoneTransform.identity());
            assertSame(initial,saved.localTransform("right_arm"));
        }
    }

    @Test void restoringSourceEventsIsAtomicUndoableAndRejectsStaleChoices() {
        var input=new AnimationAsset("project:input","Input",motion.rig(),1,AnimationLoopMode.ONCE);
        var sound=new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1);
        input.addMarker(new AnimationMarker(.25f,"Cue",sound));
        var step=new Step(com.director.actor.animation.SequenceMotion.capture(input)).independentCopy();
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,false,0,0,0,List.of(step));
        var asset=recipe.bake("project:recover","Recover",motion.rig());
        var expected=List.copyOf(asset.markers());
        asset.setMarkers(List.of());
        var lib=new AnimationAssetLibrary();
        assertTrue(lib.addIfAbsent(asset));
        var review=PerformanceEventEdits.review(asset,recipe);
        var choice=new PerformanceEventEdits.Selection(review,java.util.Set.of(0));
        ActorAnimationAssetEditing.restoreEvents(model,lib,asset,choice);
        assertEquals(expected,asset.markers());
        assertThrows(IllegalArgumentException.class,()->ActorAnimationAssetEditing.restoreEvents(model,lib,asset,choice));
        assertTrue(history.undo());
        assertTrue(asset.markers().isEmpty());
        assertTrue(history.redo());
        assertEquals(expected,asset.markers());

        asset.setMarkers(List.of());
        ActorMotionDrop.stage(model,first,1,library,asset,1,null,PLAYHEAD,null);
        var clip=inserted();
        var replacement=recipe.bake("project:restored","Restored",asset.rig());
        var staged=new PerformanceEventEdits.Selection(PerformanceEventEdits.review(asset,recipe),java.util.Set.of(0));
        ActorMotionDrop.updateReviewed(model,first,library,replacement,1,clip,staged);
        assertTrue(asset.markers().isEmpty());
        assertEquals(expected,library.find(clip.getAnimationId()).orElseThrow().markers());
        assertTrue(history.undo());
        assertSame(asset,library.find(clip.getAnimationId()).orElseThrow());
        assertFalse(library.contains(replacement.id()));
        assertTrue(history.redo());
        assertSame(replacement,library.find(clip.getAnimationId()).orElseThrow());
    }

    @Test void assetEventEditsRetimingCopyAndUndoFeedOrdinaryClips() {
        var library=AnimationAssetLibrary.getInstance();
        var asset=new AnimationAsset("project:event_strip","Strip",motion.rig(),2,AnimationLoopMode.ONCE);
        assertTrue(library.addIfAbsent(asset));
        try {
            var track=new ActorTrack("Test");
            var clip=new EntityAnimationClip("Test",1,2);
            clip.setAnimationId(asset.id());
            clip.setSpeed(2);
            clip.setLoop(false);
            track.addClip(clip);
            var sound=new AnimationMarker.Sound("minecraft:entity.player.levelup",.6f,1);
            var marker=new AnimationMarker(.5f,"Step",sound);
            ActorAnimationAssetEditing.changeMarker(model,library,asset,-1,marker);
            var moved=new AnimationMarker(AssetEventEditor.moved(.5f,50,200,2),"Step",sound);
            ActorAnimationAssetEditing.changeMarker(model,library,asset,0,moved);
            assertEquals(1.5f,com.director.timeline.playback.entity.ActorEventSources.collect(
                    track,0,3,type->true,true).getFirst().time(),.0001f);
            assertTrue(history.undo());
            assertEquals(List.of(marker),asset.markers());
            assertTrue(history.redo());
            assertEquals(List.of(moved),asset.markers());
            ActorAnimationAssetEditing.changeMarker(model,library,asset,-1,marker);
            assertEquals(List.of(marker,moved),asset.markers());
            ActorAnimationAssetEditing.changeMarker(model,library,asset,0,null);
            assertEquals(List.of(moved),asset.markers());
            assertEquals(0,AssetEventEditor.moved(.5f,-500,200,2));
            assertEquals(2,AssetEventEditor.moved(.5f,500,200,2));
            assertThrows(IllegalArgumentException.class,()->ActorAnimationAssetEditing.changeMarker(
                    model,library,asset,0,new AnimationMarker(3,"Late",sound)));
            assertEquals(List.of(moved),asset.markers());
            clip.addEvent(new AnimationEvent(.5f,sound.action(),AnimationEvent.Timing.ANIMATION));
            assertEquals(1,com.director.timeline.playback.entity.ActorEventSources.collect(track,0,3,type->true,true).size());
        } finally { library.remove(asset.id()); }
    }

    @Test void rehearsalPropsRebuildOnSeekWithoutChangingProjectReplay() {
        var payload=first.getActorTrackPayload();
        long revision=payload.samplingRevision();
        motion.addMarker(AnimationMarker.event(.1f,"Take",new EntityActionEvent(ActionType.ATTACH_PROP,
                Map.of("slot","MAIN_HAND","propId","iron_axe"))));
        motion.addMarker(AnimationMarker.event(.2f,"Swap",new EntityActionEvent(ActionType.SWITCH_PROP,
                Map.of("oldSlot","MAIN_HAND","newSlot","OFF_HAND","newPropId","iron_axe"))));
        motion.addMarker(AnimationMarker.event(.3f,"Throw",new EntityActionEvent(ActionType.THROW_PROP,
                Map.of("slot","OFF_HAND","targetX",8,"targetY",0,"targetZ",0,"flightTime",.5f))));
        var session=new SoloRehearsal(model,payload.getActorId(),motion,1,PLAYHEAD,null,false,()->0L);
        session.seek(.55f,true);
        var frame=session.sample(model);
        var preview=frame.props().get(first);
        assertNotNull(preview);
        assertNull(frame.props().get(second));
        ActorPropTimelineSampler.LaunchTransform launch=(time,slot,attachment)->{
            assertEquals(.3f,time,.0001f);
            assertEquals(ActorPropSlot.OFF_HAND,slot);
            assertNotSame(frame.pose(first),frame.layerAt(first,time).pose());
            return new org.joml.Matrix4f();
        };
        var shot=ActorPropTimelineSampler.sampleTransforms(payload,frame.time(),launch,(at,r)->fail(r.toString()),preview);
        assertTrue(shot.held().isEmpty());
        assertEquals(4,shot.flights().getFirst().position().x,.0001);
        assertTrue(ActorPropTimelineSampler.heldAt(payload,.25f,true,preview).containsKey(ActorPropSlot.OFF_HAND));
        session.seek(.15f,true);
        var earlier=session.sample(model);
        assertTrue(ActorPropTimelineSampler.heldAt(payload,earlier.time(),false,preview).containsKey(ActorPropSlot.MAIN_HAND));
        assertTrue(ActorPropTimelineSampler.heldAt(payload,.15f).isEmpty());
        assertTrue(ActorPropTimelineSampler.sampleTransforms(payload,.55f,launch).flights().isEmpty());
        session.restart();
        assertTrue(ActorPropTimelineSampler.heldAt(payload,session.sample(model).time(),false,preview).isEmpty());
        assertEquals(revision,payload.samplingRevision());
    }

    @Test void rehearsalShakeUsesPausedCursorAndCanSeekBack() {
        motion.addMarker(com.director.actor.animation.asset.AnimationMarker.event(.25f,"Shake",
                new com.director.timeline.playback.entity.EntityActionEvent(
                        com.director.timeline.model.entity.EntityActionClip.ActionType.CAMERA_SHAKE,java.util.Map.of())));
        var session=new SoloRehearsal(model,first.getActorTrackPayload().getActorId(),
                motion,1,PLAYHEAD,null,false,()->0L);
        var base=new com.director.timeline.playback.camera.CameraSample(
                net.minecraft.util.math.Vec3d.ZERO,10,-5,2,70,.1f,1000,false,10,2.8f);
        session.seek(.3f,true);
        assertTrue(session.sample(model).cues().isEmpty());
        var shaken=session.camera(base);
        assertNotEquals(base.pitch(),shaken.pitch());
        session.seek(.1f,true);
        session.sample(model);
        assertSame(base,session.camera(base));
        session.seek(.3f,true);
        session.sample(model);
        assertEquals(shaken.pitch(),session.camera(base).pitch());
    }

    @Test void rehearsalSoundsCrossOnceAndSeekIsSilent() {
        var clock=new java.util.concurrent.atomic.AtomicLong();
        var sound=new com.director.actor.animation.asset.AnimationMarker.Sound("minecraft:entity.player.levelup",1,1);
        for (float at:new float[]{0,.25f})
            motion.addMarker(new com.director.actor.animation.asset.AnimationMarker(at,"Cue",sound));
        var session=new SoloRehearsal(model,first.getActorTrackPayload().getActorId(),
                motion,1,PLAYHEAD,null,false,clock::get);
        assertEquals(1,session.sample(model).cues().size());
        assertTrue(session.sample(model).cues().isEmpty());
        clock.set(250_000_000L);
        assertEquals(1,session.sample(model).cues().size());
        session.seek(.25f,true);
        assertTrue(session.sample(model).cues().isEmpty());
        session.seek(.25f,false);
        assertTrue(session.sample(model).cues().isEmpty());
        session.seek(session.duration()-.1f,false);
        clock.addAndGet(150_000_000L);
        assertEquals(1,session.sample(model).cues().size());
        session.seek(0,true);
        session.restart();
        assertEquals(1,session.sample(model).cues().size());
    }

    @Test void rehearsalTransportIsIndependentAndExcludedFromExport() {
        var clock=new java.util.concurrent.atomic.AtomicLong();
        var session=new SoloRehearsal(model,first.getActorTrackPayload().getActorId(),
                motion,1,PLAYHEAD,null,false,clock::get);
        clock.set(500_000_000L);
        assertEquals(.5f,session.sample(model).time(),.0001f);
        session.seek(.25f,true);
        clock.set(8_000_000_000L);
        assertEquals(.25f,session.seconds());
        session.seek(0,false);
        clock.addAndGet((long)(session.duration()*1e9)+100_000_000L);
        assertEquals(.1f,session.seconds(),.0001f);
        var context=com.director.timeline.playback.TimelineSamplingContext.EXPORT_SEQUENCE;
        com.director.timeline.playback.TimelineSamplingContext.run(context,()->assertNull(session.sample(model)));
        assertNull(session.sample(new TimelineModel(new TimelineViewportState())));
        model.setCurrentTime(.4f);
        assertNull(session.sample(model));
    }

    @Test void rehearsalMatchesRouteSpeedAndStopsOnPlayPause() {
        route(1,5);
        model.setCurrentTime(3);
        var session=new SoloRehearsal(model,first.getActorTrackPayload().getActorId(),
                motion,1,FIT_ROUTE,null,false,()->0);
        assertEquals(4,session.duration());
        session.seek(2,true);
        var frame=session.sample(model);
        assertEquals(3,frame.time());
        assertTrue(frame.layers().get(first).routes().isEmpty());
        assertEquals(motion.sample(motion.duration()/2).localTransform("right_arm").rotation(),
                frame.pose(first).authoredPose().localTransform("right_arm").rotation());
        model.setPlaying(true);
        model.setPlaying(false);
        assertNull(session.sample(model));
    }
}
