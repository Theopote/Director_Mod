package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance;
import com.director.actor.animation.ActorPerformance.Step;
import com.director.actor.animation.SequenceMotion;
import com.director.actor.animation.asset.InterpolationMode;
import com.director.actor.rig.skeleton.HumanoidRig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static com.director.ui.actor.pose.SequenceStrip.Part.*;
import static org.junit.jupiter.api.Assertions.*;

class SequenceStripTest {
    private final Step wave=new Step("wave",2,.75f,.3f,.25f);
    private final Step wait=Step.pause(.75f,.4f);
    private final List<Step> steps=List.of(wave,wait,new Step("nod"));

    @Test void oneCycleMatchesRecipeAndOmitsTrailingBlend() {
        var spans=SequenceStrip.layout(steps);
        assertEquals(List.of(MOTION,HOLD,BLEND,WAIT,BLEND,MOTION),
                spans.stream().map(SequenceStrip.Span::part).toList());
        for (int i=1;i<spans.size();i++) assertEquals(spans.get(i-1).end(),spans.get(i).start());
        var recipe=new ActorPerformance.Recipe(ActorPerformance.GREETING,1,3,true,42,.35f,.15f,steps);
        assertEquals((spans.getLast().end()+.5f)*3,recipe.duration(),.0001f);
        var baked=recipe.bake("project:strip","Strip",HumanoidRig.DEFINITION);
        var first=SequenceStrip.range(steps,0,.35f);
        assertEquals(.35f,first.start());
        assertEquals(1.25f,first.end(),.00001f);
        assertTrue(baked.sample(first.end()).localTransform("left_arm").rotation().angle()>.5f);
        var pause=SequenceStrip.range(steps,1,.35f);
        assertEquals(1.5f,pause.start(),.00001f);
        assertEquals(2.25f,pause.end(),.00001f);
        assertEquals(0,baked.sample(pause.start()).localTransform("left_arm").rotation().angle(),.001);
        var last=SequenceStrip.range(steps,2,.35f);
        assertEquals(2.65f,last.start(),.00001f);
        assertEquals(3.55f,last.end(),.00001f);
    }

    @Test void draggingChangesOnlyTargetedParameterAndHonorsBounds() {
        var longer=SequenceStrip.resize(wave,MOTION,.6f);
        assertEquals(1f,longer.speed(),.0001f);
        assertEquals(wave.amplitude(),longer.amplitude());
        assertEquals(wave.hold(),longer.hold());
        assertEquals(wave.transition(),longer.transition());
        assertEquals(4f,SequenceStrip.resize(wave,MOTION,-10).speed());
        assertEquals(.25f,SequenceStrip.resize(wave,MOTION,100).speed());
        assertEquals(0,SequenceStrip.resize(wave,HOLD,-1).hold());
        assertEquals(.05f,SequenceStrip.resize(wait,WAIT,-1).hold());
        assertEquals(10,SequenceStrip.resize(wait,WAIT,20).hold());
        assertEquals(.05f,SequenceStrip.resize(wait,BLEND,-5).transition());
        assertEquals(2,SequenceStrip.resize(wave,BLEND,5).transition());
        assertSame(wave,SequenceStrip.resize(wave,MOTION,Float.NaN));
    }

    @Test void resizingEmbeddedMotionPreservesSnapshotAndUndo() {
        var key=new SequenceMotion.Key(0,0,0,0,1,InterpolationMode.LINEAR,null);
        var clip=new SequenceMotion("Pose",2,Map.of("head",List.of(key)));
        var step=new Step(clip);
        var longer=SequenceStrip.resize(step,MOTION,2);
        assertSame(clip,longer.embedded());
        assertEquals(4,longer.duration());
        var history=new SequenceHistory();
        var before=new SequenceHistory.State(List.of(step),0);
        history.record(before,List.of(longer),true);
        var end=new SequenceHistory.State(List.of(longer),0);
        history.record(end,end.steps(),false);
        assertEquals(before,history.restore(end,true));
        assertEquals(end,history.restore(before,false));
    }

    @Test void fastLoopMatchesScrubbingAndPausingBetweenThumbnailTicks() {
        float speed=3, length=.25f/speed, offset=2;
        for (int cycle=0;cycle<100;cycle++) {
            double elapsed=(cycle+.5)*length;
            float playing=ActorPackPreview.sampleTime(elapsed,speed,offset,length,false,0);
            assertEquals(offset+.125f,playing,1e-6f);
            assertEquals(playing,ActorPackPreview.sampleTime(elapsed,speed,offset,length,true,length/2));
        }
    }

    @Test void shortStepPlaybackLoopsInsideTheOriginalBakedRange() {
        float offset=2.65f, speed=4, length=.05f;
        assertTrue(ActorPackPreview.sampleTime(.1,speed,offset,length,false,0)>offset);
        for (int i=0;i<240;i++) {
            float t=ActorPackPreview.sampleTime(i/60d,speed,offset,length,false,0);
            assertTrue(t>=offset && t<=offset+length*speed);
        }
        assertEquals(offset+length*speed,ActorPackPreview.sampleTime(10,speed,offset,length,true,length));
    }
}
