package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.animation.ActorPerformance;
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
}
