package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.path.*;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.*;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CrowdStageTest {
    private final Vec3d center=new Vec3d(2401.123,64,-1792.79);
    private final ActorGroundTerrain terrain=new ActorGroundTerrain(new ActorGroundTerrain.CollisionWorld() {
        public boolean loaded(Box bounds) { return true; }
        public Iterable<Box> collisions(Box bounds) {
            return bounds.minY<63.5 ? List.of(new Box(-5000,63,-5000,5000,63.5,5000)) : List.of();
        }
    },new ActorCollisionDimensions(.6,1.8));

    @Test void layoutsAreRepeatableSeparatedAndGrounded() {
        for (var shape:CrowdStage.Shape.values()) {
            var layout=new CrowdStage.Layout(shape,32,2,3,15,30);
            var result=CrowdStage.preview(layout,center,37,2,terrain,List.of());
            assertEquals(result,CrowdStage.preview(layout,center,37,2,terrain,List.of()));
            assertEquals(32,result.spots().size());
            for (var p:result.spots()) {
                assertEquals(63.5,p.y());
                assertTrue(Math.hypot(p.x()-center.x,p.z()-center.z)>=3);
                for (var q:result.spots()) if (p!=q)
                    assertTrue(Math.hypot(p.x()-q.x(),p.z()-q.z())>=2);
            }
        }
    }

    @Test void rejectedOccupancyAndNoFloorCannotProducePartialGroups() {
        var layout=new CrowdStage.Layout(CrowdStage.Shape.RING,6,2,3,0,10);
        var p=CrowdStage.preview(layout,center,0,0,terrain,List.of()).spots().getFirst();
        assertThrows(IllegalArgumentException.class,()->CrowdStage.preview(layout,center,0,0,terrain,
                List.of(new Vec3d(p.x(),p.y(),p.z()))));
        assertThrows(IllegalArgumentException.class,()->CrowdStage.preview(layout,center.add(0,20,0),0,0,terrain,List.of()));
    }

    @Test void failedLastTrackRollsBackActorsAndGroup() {
        var model=new TimelineModel(new TimelineViewportState()) {
            @Override public void addTrack(TimelineTrack track) {
                super.addTrack(track);
                if (getAllTracks().size()==4) throw new IllegalStateException("simulated listener failure");
            }
        };
        var registry=new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        TimelineCommandBridge.bind(new TimelineCommandHistory());
        try {
            var layout=new CrowdStage.Layout(CrowdStage.Shape.GRID,4,2,3,0,20);
            var plan=CrowdStage.preview(layout,center,0,3,terrain,List.of());
            assertThrows(RuntimeException.class,()->CrowdStage.create(model,registry,plan,"Extras"));
            assertEquals(0,registry.groupSize());
            assertTrue(registry.isEmpty());
            assertTrue(model.getAllTracks().isEmpty());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void creationUndoAndRedoPreserveBindingsAndPreparedSpawnRanges() {
        var history=new TimelineCommandHistory();
        var model=new TimelineModel(new TimelineViewportState());
        var registry=new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        TimelineCommandBridge.bind(history);
        try {
            var layout=new CrowdStage.Layout(CrowdStage.Shape.GRID,5,2,3,0,20);
            var plan=CrowdStage.preview(layout,center,0,3,terrain,List.of());
            var group=CrowdStage.create(model,registry,plan,"Extras");
            var ids=group.getActorIds();
            var tracks=ActorCrowd.tracks(model,group);
            assertEquals(5,tracks.size());
            for (int i=0;i<tracks.size();i++) {
                var spawn=tracks.get(i).getActorTrackPayload().findSpawnClipAt(4);
                assertEquals(3,spawn.getStartTime());
                assertEquals(23,spawn.getEndTime());
                assertEquals(plan.spots().get(i).x(),spawn.getPosition().x);
            }
            assertTrue(history.undo());
            assertTrue(model.getAllTracks().isEmpty());
            assertTrue(registry.isEmpty());
            assertEquals(0,registry.groupSize());
            assertTrue(history.redo());
            assertEquals(ids,group.getActorIds());
            assertEquals(tracks,ActorCrowd.tracks(model,group));
            assertEquals(5,registry.size());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }
}
