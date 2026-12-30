package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.ActorPerformance.Step;
import com.director.actor.animation.SequenceMotion;
import com.director.actor.animation.asset.*;
import com.director.actor.animation.pack.AnimationPackIO;
import com.director.actor.rig.skeleton.*;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SequenceMotionTest {
    private AnimationAsset source() {
        return new AnimationAsset("project:hand","Hand",HumanoidRig.DEFINITION,2,AnimationLoopMode.ONCE);
    }

    @Test void embeddedMotionKeepsTimingEaseAndIndependenceAcrossPack(@TempDir Path root) throws Exception {
        var original=source();
        var track=original.getOrCreateBoneTrack("right_arm").rotation();
        var ease=new BezierEase(.1f,.5f,.6f,1);
        track.put(.2f,new Quaternionf().rotationX(-.3f),InterpolationMode.BEZIER,ease);
        track.put(1.6f,new Quaternionf().rotationX(-1.5f),InterpolationMode.STEP);
        track.put(2,new Quaternionf().rotationX(-1f),InterpolationMode.LINEAR);
        var snapshot=SequenceMotion.capture(original);
        var step=new Step("embedded",2,1,.5f,.25f,snapshot);
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,1,true,0,0,.2f,List.of(step,new Step("nod")));
        var asset=recipe.bake("project:composed","Combined",ArticulatedPlayerRig.DEFINITION);
        assertEquals(2.85f,asset.duration(),.0001f);
        for (float t:new float[]{0,.2f,.4f,.6f,.9f,1,1.3f,1.5f})
            assertEquals(original.sample(Math.min(t*2,2)).localTransform("right_arm").rotation().angle(),
                    asset.sample(t).localTransform("left_arm").rotation().angle(),.0001f);
        track.put(2,new Quaternionf(),InterpolationMode.LINEAR);
        var file=root.resolve("composed.dirpack");
        AnimationPackIO.exportPack(file,"test:combined","Combined","Creator","1","","",List.of(),List.of(asset),List.of());
        var library=new AnimationAssetLibrary();
        AnimationPackIO.importPack(file,library,AnimationPackIO.ConflictPolicy.RENAME);
        assertFalse(library.contains(original.id()));
        var loaded=library.find(asset.id()).orElseThrow().recipe();
        assertEquals(recipe,loaded);
        var rebuilt=loaded.bake("project:rebuilt","Again",HumanoidRig.DEFINITION);
        assertEquals(1,rebuilt.sample(1.3f).localTransform("left_arm").rotation().angle(),.001f);
        assertEquals(ease,rebuilt.findBoneTrack("left_arm").orElseThrow().rotation().keyframes().get(1).ease());
    }

    @Test void rejectsUnsupportedChannelsInsteadOfDroppingThem() {
        var asset=source();
        assertThrows(IllegalArgumentException.class,()->SequenceMotion.capture(asset));
        asset.getOrCreateBoneTrack("left_leg").rotation().put(0,new Quaternionf(),InterpolationMode.LINEAR);
        assertThrows(IllegalArgumentException.class,()->SequenceMotion.capture(asset));
        var mixed=source();
        mixed.getOrCreateBoneTrack("head").rotation().put(0,new Quaternionf(),InterpolationMode.LINEAR);
        mixed.getOrCreateBoneTrack("head").translation().put(0,new Vector3f(),InterpolationMode.LINEAR);
        assertThrows(IllegalArgumentException.class,()->SequenceMotion.capture(mixed));
        assertThrows(IllegalArgumentException.class,()->new Step("embedded"));
    }

    @Test void oneDragIsOneUndoAndAnEditClearsRedo() {
        var history=new SequenceHistory();
        var first=new SequenceHistory.State(List.of(new Step("wave")),0);
        var mid=new SequenceHistory.State(List.of(new Step("wave",2,1,0,.2f)),0);
        var last=new SequenceHistory.State(List.of(new Step("wave",3,1,0,.2f)),0);
        history.record(first,mid.steps(),true);
        history.record(mid,last.steps(),true);
        history.record(last,last.steps(),false);
        assertEquals(first,history.restore(last,true));
        assertFalse(history.canUndo());
        assertEquals(last,history.restore(first,false));
        history.restore(last,true);
        history.record(first,mid.steps(),false);
        assertFalse(history.canRedo());
        history.reset();
        assertFalse(history.canUndo());
    }
}
