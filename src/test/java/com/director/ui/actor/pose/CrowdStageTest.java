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

    @Test void tallActorsCannotUseLowCeilingSlots() {
        var layout=new CrowdStage.Layout(CrowdStage.Shape.GRID,2,2,3,42,20);
        var tall=new CrowdWardrobe.Look(ActorType.PLAYER,null,1.2f,null);
        var shortOne=new CrowdWardrobe.Look(ActorType.PLAYER,null,.9f,null);
        ActorGroundTerrain.CollisionWorld ceiling=new ActorGroundTerrain.CollisionWorld() {
            public boolean loaded(Box box) { return true; }
            public Iterable<Box> collisions(Box box) { return List.of(new Box(-5000,63,-5000,5000,64,5000)); }
            public boolean blocked(Box box) { return box.maxY>66; }
        };
        java.util.function.Function<CrowdWardrobe.Look,ActorGroundTerrain> ground=look->
                new ActorGroundTerrain(ceiling,new ActorCollisionDimensions(.6*look.scale(),1.8*look.scale()));
        assertThrows(IllegalArgumentException.class,()->CrowdStage.preview(layout,center,0,0,
                List.of(shortOne,tall),ground,List.of()));
        assertEquals(2,CrowdStage.preview(layout,center,0,0,List.of(shortOne,shortOne),ground,List.of()).spots().size());
    }

    @Test void wardrobeTemplateReshufflesWithoutLeakingSkinPaths() {
        var style=new CrowdWardrobe(CrowdWardrobe.Cast.MIXED,true,.15f,CrowdWardrobe.Gear.WORK,12);
        var pool=List.of(new CrowdWardrobe.Skin("skins/a.png",Actor.PlayerModel.WIDE),
                new CrowdWardrobe.Skin("skins/b.png",Actor.PlayerModel.SLIM));
        var looks=style.assign(12,pool);
        assertEquals(looks,CrowdWardrobe.decode(style.encode()).assign(12,pool));
        assertFalse(style.encode().contains("skins"));
        assertEquals(3,looks.stream().map(CrowdWardrobe.Look::type).distinct().count());
        assertEquals(4,looks.stream().map(CrowdWardrobe.Look::prop).distinct().count());
        assertEquals(2,looks.stream().map(CrowdWardrobe.Look::skin).filter(java.util.Objects::nonNull).distinct().count());
        for (var look:looks) {
            assertEquals(look.type()==ActorType.PLAYER,look.skin()!=null);
            assertTrue(look.scale()>=.85f && look.scale()<=1.15f);
        }
        assertThrows(IllegalArgumentException.class,()->style.assign(6,List.of()));
        assertThrows(IllegalArgumentException.class,()->CrowdWardrobe.decode(style.encode().replace("0.15","NaN")));
    }

    @Test void gearSkinAndScaleSurvivePersistenceAndUndo() {
        var model=new TimelineModel(new TimelineViewportState());
        var history=new TimelineCommandHistory();
        var registry=new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        TimelineCommandBridge.bind(history);
        try {
            var source=registry.createActor("Source",ActorType.PLAYER);
            source.setSkinFileName("skins/actor.png");
            source.setPlayerModel(Actor.PlayerModel.SLIM);
            var style=new CrowdWardrobe(CrowdWardrobe.Cast.MIXED,true,.15f,CrowdWardrobe.Gear.GUARD,55);
            var looks=style.assign(6,CrowdWardrobe.pool(registry));
            var layout=new CrowdStage.Layout(CrowdStage.Shape.RING,6,2,3,0,20);
            var plan=CrowdStage.preview(layout,center,0,3,looks,look->terrain,List.of());
            var group=CrowdStage.create(model,registry,plan,"Extras");
            var saved=com.director.actor.persistence.ActorRegistryPersistence.copy(registry);
            var tracks=ActorCrowd.tracks(model,group);
            for (int i=0;i<tracks.size();i++) {
                var look=looks.get(i);
                var payload=tracks.get(i).getActorTrackPayload();
                var actor=saved.getActor(payload.getActorId()).orElseThrow();
                assertEquals(look.type(),actor.getType());
                if (look.skin()!=null) {
                    assertEquals(look.skin().path(),actor.getSkinFileName());
                    assertEquals(look.skin().model(),actor.getPlayerModel());
                }
                var restored=new com.director.timeline.model.entity.ActorTrack();
                for (var c:payload.getClips()) restored.addClip(com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(
                        com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(c)));
                assertEquals(look.scale(),restored.findSpawnClipAt(5).getScale().y,.0001);
                var held=com.director.actor.prop.ActorPropTimelineSampler.heldAt(restored,5);
                assertEquals(look.prop(),held.get(com.director.actor.prop.ActorPropSlot.MAIN_HAND).propId());
            }
            assertTrue(history.undo());
            assertEquals(1,registry.size());
            assertTrue(history.redo());
            assertEquals(tracks,ActorCrowd.tracks(model,group));
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void scenesReproducePreviewAndUndoAllAssetsAndTracks() {
        var registry=new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        var library=com.director.actor.animation.asset.AnimationAssetLibrary.getInstance();
        var previous=library.all();
        var model=new TimelineModel(new TimelineViewportState());
        var history=new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        try {
            for (var theme:CrowdScene.Theme.values()) {
                var layout=new CrowdStage.Layout(theme.shape,6,2,3,42,20);
                var wardrobe=new CrowdWardrobe(CrowdWardrobe.Cast.MIXED,false,.1f,theme.gear,12);
                var plan=CrowdStage.preview(layout,center,0,3,wardrobe.assign(6,List.of()),look->terrain,List.of());
                var scene=new CrowdScene(theme,CrowdScene.Focus.CENTER,78,1.25f,1,2);
                var template=new CrowdScene.Template(scene,layout,wardrobe);
                assertEquals(template,CrowdScene.Template.decode(template.encode()));
                assertThrows(IllegalArgumentException.class,()->CrowdScene.Template.decode(template.encode().replace("1.25","NaN")));
                assertThrows(IllegalArgumentException.class,()->CrowdScene.Template.decode(template.encode().replace("crowd:1","crowd:2")));
                var cues=scene.schedule(plan);
                assertEquals(cues,scene.schedule(plan));
                var group=CrowdStage.create(model,registry,plan,"Extras",scene,null);
                var tracks=ActorCrowd.tracks(model,group);
                assertEquals(6,tracks.size());
                assertEquals(previous.size()+6,library.all().size());
                for (int i=0;i<tracks.size();i++) {
                    var payload=tracks.get(i).getActorTrackPayload();
                    var clip=payload.getClips().stream()
                            .filter(com.director.timeline.model.entity.EntityAnimationClip.class::isInstance)
                            .map(com.director.timeline.model.entity.EntityAnimationClip.class::cast).findFirst().orElseThrow();
                    var asset=library.find(clip.getAnimationId()).orElseThrow();
                    assertEquals(cues.get(i).recipe(),asset.recipe());
                    assertEquals(cues.get(i).start(),clip.getStartTime());
                    assertEquals(cues.get(i).end(),clip.getEndTime());
                    assertEquals(asset.duration()/1.25f,clip.getLength(),.0001);
                    var look=payload.findLookAtClipAt(clip.getStartTime()+.1f);
                    assertEquals(clip.getGroupBatchId(),look.getGroupBatchId());
                    assertEquals(com.director.timeline.model.entity.EntityLookAtClip.TargetMode.WORLD_POINT,look.getMode());
                }
                assertTrue(history.undo());
                assertEquals(previous,library.all());
                assertTrue(registry.isEmpty());
                assertTrue(model.getAllTracks().isEmpty());
                assertTrue(history.redo());
                assertEquals(tracks,ActorCrowd.tracks(model,group));
                assertTrue(history.undo());
            }
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }

    @Test void shortSpawnDoesNotTruncateScene() {
        var layout=new CrowdStage.Layout(CrowdStage.Shape.GRID,3,2,3,42,1);
        var plan=CrowdStage.preview(layout,center,0,3,terrain,List.of());
        var scene=new CrowdScene(CrowdScene.Theme.MARKET,CrowdScene.Focus.NONE,7,1,0,2);
        assertThrows(IllegalArgumentException.class,()->scene.schedule(plan));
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
            var library=com.director.actor.animation.asset.AnimationAssetLibrary.getInstance();
            var before=library.all();
            var scene=new CrowdScene(CrowdScene.Theme.WORK,CrowdScene.Focus.CAMERA,10,1,0,2);
            assertThrows(IllegalStateException.class,()->CrowdStage.create(model,registry,plan,"Extras",scene,null));
            assertEquals(before,library.all());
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

    @Test void portableSceneReplansRoutesAndCommitsAsOneCommand() {
        var registry=new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        var library=com.director.actor.animation.asset.AnimationAssetLibrary.getInstance();
        var previous=library.all();
        var model=new TimelineModel(new TimelineViewportState());
        var history=new TimelineCommandHistory();
        TimelineCommandBridge.bind(history);
        try {
            var layout=new CrowdStage.Layout(CrowdStage.Shape.RING,4,2,4,42,30);
            var scene=new CrowdScene(CrowdScene.Theme.AUDIENCE,CrowdScene.Focus.CENTER,78,1,0,1,
                    new CrowdScene.Travel(3,4,.25f,true,4));
            var plan=CrowdStage.preview(layout,center,0,3,terrain,List.of());
            var shifted=CrowdStage.preview(layout,center.add(30,0,0),0,3,terrain,List.of());
            var moves=CrowdSceneTravel.plan(scene,plan,look->terrain,List.of());
            assertTrue(CrowdSceneTravel.same(moves,CrowdSceneTravel.plan(scene,plan,look->terrain,List.of())));
            assertFalse(CrowdSceneTravel.same(moves,CrowdSceneTravel.plan(scene,shifted,look->terrain,List.of())));
            assertTrue(scene.schedule(plan).stream().allMatch(c->c.start()==6));
            var group=CrowdStage.create(model,registry,plan,"Extras",scene,null,moves);
            var tracks=ActorCrowd.tracks(model,group);
            for (int i=0;i<tracks.size();i++) {
                var sampler=new com.director.timeline.playback.entity.EntityClipSampler(tracks.get(i).getActorTrackPayload());
                assertEquals(moves.get(i).getFromPos(),sampler.sampleSnapshot(6).position);
                assertEquals(sampler.sampleSnapshot(3).position,sampler.sampleSnapshot(32).position);
                assertTrue(sampler.sampleSnapshot(4.5f).speed>0);
            }
            assertTrue(history.undo());
            assertTrue(registry.isEmpty());
            assertTrue(model.getAllTracks().isEmpty());
            assertEquals(previous,library.all());
            assertTrue(history.redo());
            assertTrue(history.undo());
        } finally {
            TimelineCommandBridge.bind(null);
            ActorRegistryManager.setRegistry(null);
        }
    }
}
