package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PerformanceCardsTest {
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

    @Test void responsiveGridBounds() {
        assertEquals(1,PerformanceCards.columns(60,8,112,6));
        assertEquals(2,PerformanceCards.columns(232,8,112,6));
        assertEquals(4,PerformanceCards.columns(900,8,112,6));
        assertEquals(2,PerformanceCards.columns(900,8,112,2));
    }
}
