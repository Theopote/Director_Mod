package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PerformanceCardsTest {
    @Test void shortCardLoopsShowDistinctPosesWhileNormalCardsReuseFrames() {
        float length=.25f/3;
        for (int i=0;i<4;i++) {
            assertEquals(i*length/4,PerformanceCards.cardTime((100+(i+.5)/4)*length,length),1e-6f);
        }
        assertEquals(0f,PerformanceCards.cardTime(0,0));
        assertEquals(PerformanceCards.cardTime(.01,2),PerformanceCards.cardTime(.07,2));
        assertEquals(0f,PerformanceCards.cardTime(2,2));
    }

    private void checkFrames(PerformanceCards.Demo demo) {
        var tile=new PerformanceCards.Tile();
        tile.demo=demo;
        for (var cue:demo.cues()) {
            float t=(cue.start()+cue.end())/2;
            assertSame(cue,demo.active(cue.role(),t));
            assertNotNull(ActorMotionThumbnail.project(tile.sample(cue.role(),t)));
            assertNull(demo.active(cue.role(),cue.end()));
        }
        assertNotNull(tile.sample(0,demo.duration()));
    }

    @Test void soloUsesPlaybackSpeedAndRecipe() {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.FAREWELL,.5f,2,true,0,.2f,.2f);
        var demo=PerformanceCards.solo(recipe,2);
        assertEquals(recipe.duration()/2,demo.duration());
        assertEquals(recipe,demo.active(0,demo.cover()).recipe());
        checkFrames(demo);
    }

    @Test void swappedDialogueKeepsPausesAndRoles() {
        for (var scene:ActorDuet.Scene.values()) {
            var demo=PerformanceCards.duet(scene,2,.3f,true);
            var plan=ActorDuet.plan(scene,0,2,.3f,true,false);
            assertEquals(plan.end(),demo.duration());
            for (var cue:plan.cues()) {
                int role=cue.second()?1:0;
                assertEquals(cue.motion(),demo.active(role,cue.start()).builtin());
                assertNull(demo.active(1-role,cue.start()));
                assertNull(demo.active(role, cue.end()+.1f));
            }
            checkFrames(demo);
        }
    }

    @Test void crowdUsesActualActorIdsAndCapsCast() {
        var settings=new ActorCrowd.Settings(ActorCrowd.Scene.PARTY,42,2,.25f,1.25f,2,true);
        var ids=List.of(new UUID(1,1),new UUID(2,2),new UUID(3,3),new UUID(4,4));
        var demo=PerformanceCards.crowd(settings,ids);
        assertEquals(3,demo.roles());
        for (int i=0;i<3;i++) {
            var part=ActorCrowd.assignment(ids.get(i),settings);
            assertEquals(part.delay(),demo.cues().get(i).start());
            assertEquals(part.recipe(),demo.cues().get(i).recipe());
        }
        checkFrames(demo);
        checkFrames(PerformanceCards.crowd(settings,List.of()));
    }

    @Test void workWithToolsPreservesHandedness() {
        var scene=new CrowdScene(CrowdScene.Theme.WORK,CrowdScene.Focus.NONE,7,1.5f,.8f,2);
        var demo=PerformanceCards.scene(scene,8,false);
        var cues=scene.schedule(8,0,20,i->false);
        assertEquals(3,demo.roles());
        for (int i=0;i<3;i++) {
            assertEquals(cues.get(i).start(),demo.cues().get(i).start());
            assertEquals(cues.get(i).recipe(),demo.cues().get(i).recipe());
            assertFalse(demo.cues().get(i).recipe().mirror());
        }
        checkFrames(demo);
    }

    @Test void soloSearchSupportsDescriptionsAndUnderlyingActions() {
        java.util.function.Function<ActorPerformance,String> title=p->p==ActorPerformance.WAITING?"等人 · 看手腕、张望、叹气":p.name();
        assertEquals(List.of(ActorPerformance.WAITING),PerformanceCards.findSolo(" 看手腕 ",title));
        assertEquals(List.of(ActorPerformance.COUNTER),PerformanceCards.findSolo("JAB",title));
        assertTrue(PerformanceCards.findSolo("sigh",title).containsAll(
                List.of(ActorPerformance.WAITING,ActorPerformance.DISAPPOINTED)));
        assertTrue(PerformanceCards.findSolo("no_such_performance",title).isEmpty());
        assertEquals(List.of(ActorPerformance.values()),PerformanceCards.findSolo(" ",title));
    }

    @Test void everySoloCardCanBeProjectedOnTheJointedRig() {
        for (var preset:ActorPerformance.values()) {
            var recipe=new ActorPerformance.Recipe(preset,1.5f,2,true,314,.1f,.3f);
            var demo=PerformanceCards.solo(recipe,1.5f);
            checkFrames(demo);
            var tile=new PerformanceCards.Tile();
            tile.demo=demo;
            for (int i=0;i<40;i++) {
                var pose=tile.sample(0,demo.duration()*i/40);
                for (String bone:List.of("body","head","left_arm","right_arm")) {
                    assertEquals(1f,pose.localTransform(bone).rotation().lengthSquared(),.0001f,preset.name());
                }
                for (String leg:List.of("left_leg","right_leg"))
                    assertEquals(0,pose.localTransform(leg).rotation().angle(),.001f,preset.name());
            }
        }
    }

    @Test void responsiveGridBounds() {
        assertEquals(1,PerformanceCards.columns(60,8,112,6));
        assertEquals(2,PerformanceCards.columns(232,8,112,6));
        assertEquals(4,PerformanceCards.columns(900,8,112,6));
        assertEquals(2,PerformanceCards.columns(900,8,112,2));
    }

    @Test void festivalReservesClappingForEmptyHands() {
        var scene=new CrowdScene(CrowdScene.Theme.FESTIVITY,CrowdScene.Focus.NONE,42,1,0,1);
        assertTrue(PerformanceCards.scene(scene,3,true).cues().stream()
                .anyMatch(c->c.recipe().preset()==ActorPerformance.APPLAUSE));
        assertTrue(PerformanceCards.scene(scene,3,false).cues().stream()
                .noneMatch(c->c.recipe().preset()==ActorPerformance.APPLAUSE));
    }

    @Test void clapsCloseAndReopenThreeTimes() {
        var recipe=new ActorPerformance.Recipe(ActorPerformance.APPLAUSE,1,1,false,0,0,0);
        var tile=new PerformanceCards.Tile();
        tile.demo=PerformanceCards.solo(recipe,1);
        for (float t:new float[]{.4f,.8f,1.2f}) {
            var closed=tile.sample(0,t);
            var open=tile.sample(0,t-.2f);
            for (String bone:List.of("left_arm","right_arm")) {
                float side=bone.equals("left_arm")?1:-1;
                var hand=new org.joml.Vector3f(0,-.625f,0);
                float x=closed.localTransform(bone).rotation().transform(new org.joml.Vector3f(hand)).x;
                assertTrue(side*x<-.17f);
                assertTrue(side*open.localTransform(bone).rotation().transform(hand).x>0);
            }
        }
    }
}
