package com.director.ui.actor.pose;

import com.director.actor.animation.AnimationData;
import com.director.timeline.model.entity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ActorAssetShelfTest {
    @Test void persistentFavoritesAndRecentOrder(@TempDir Path dir) {
        var path=dir.resolve("prefs.json");
        var shelf=new ActorAssetShelf(path);
        var a=new ActorAnimationCatalog.Entry("a","A","rig",AnimationData.Purpose.PERFORMANCE,ActorAnimationCatalog.Source.PROJECT,true);
        var b=new ActorAnimationCatalog.Entry("b","B","rig",AnimationData.Purpose.PERFORMANCE,ActorAnimationCatalog.Source.PROJECT,true);
        assertTrue(shelf.toggle("a"));
        shelf.used("b"); shelf.used("a"); shelf.used("b");
        var loaded=new ActorAssetShelf(path);
        assertEquals(List.of(a),loaded.filter(List.of(a,b),1));
        assertEquals(List.of(b,a),loaded.filter(List.of(a,b),2));
        assertEquals(List.of(a),loaded.filter(List.of(a),2));
    }

    @Test void insertionChecksWholeInterval() {
        var track=new ActorTrack("test");
        assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.validateRange(track,1,2));
        track.addClip(new EntitySpawnClip("spawn",1,5));
        ActorMotionDrop.validateRange(track,1,5);
        assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.validateRange(track,4,6));
        var action=new EntityAnimationClip("clip",2,3);
        action.setAnimationId("wave");
        track.addClip(action);
        ActorMotionDrop.validateRange(track,1,2);
        assertThrows(IllegalArgumentException.class,()->ActorMotionDrop.validateRange(track,1,4));
    }
}
