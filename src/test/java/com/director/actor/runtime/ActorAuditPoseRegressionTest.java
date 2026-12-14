package com.director.actor.runtime;

import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.entity.*;
import org.joml.*;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ActorAuditPoseRegressionTest {
    @Test void repeatedPartialGripsAlwaysUseThePlacedAnimation() {
        var frame = new ActorGazeFrame();
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        frame.capture(pose);
        var grip = new com.director.actor.prop.ActorGripSettings(true, .4f, -.25f, 0, 0, .25f, 0, 0, 0, -1, -1);
        var attachment = new com.director.actor.prop.ActorPropTimelineSampler.Attachment(
                "stone", 0, .15f, .35f, 0, 0, 0, 1, "FIXED", grip);
        var expected = ActorHandGripConstraint.apply(pose, new Vector3f(), new Vector3f(), new Vector3f(1), true, attachment);
        for (int i = 0; i < 10; i++) {
            frame.markProcessed();
            assertTrue(frame.needsRestore());
            var next = ActorHandGripConstraint.apply(frame.restore(), new Vector3f(), new Vector3f(), new Vector3f(1), true, attachment);
            assertFalse(frame.needsRestore());
            assertEquals(expected.localTransform("right_arm").rotation(), next.localTransform("right_arm").rotation());
        }
        frame.markProcessed();
        frame.capture(null);
        assertFalse(frame.needsRestore());
    }

    @Test void historicalGazeUsesCustomAxesEvenForAPlayerWithCustomModel() {
        var actor = new com.director.actor.Actor("Custom", com.director.actor.ActorType.PLAYER);
        assertTrue(ActorWorldPoseEvaluator.usesLivingGazeAxes(actor));
        actor.setCustomModelId("test:custom");
        assertFalse(ActorWorldPoseEvaluator.usesLivingGazeAxes(actor));
    }

    @Test void modelReplacementInvalidatesPausedAppearanceEvenWhenModelIdStaysTheSame() {
        var library=com.director.actor.model.CustomModelLibrary.getInstance();
        var actor=new com.director.actor.Actor("Custom",com.director.actor.ActorType.CUSTOM);
        actor.setCustomModelId("test:audit-model");
        try {
            library.register(new com.director.actor.model.CustomModelDefinition(actor.getCustomModelId(),"First",HumanoidRig.DEFINITION.id(),java.util.List.of()));
            int first=ActorRuntimeController.appearanceStamp(actor);
            library.register(new com.director.actor.model.CustomModelDefinition(actor.getCustomModelId(),"Replacement",HumanoidRig.DEFINITION.id(),java.util.List.of()));
            assertNotEquals(first,ActorRuntimeController.appearanceStamp(actor));
        } finally { library.remove(actor.getCustomModelId()); }
    }
    @Test void clearedGazeDoesNotReuseThePreviousActorsPose() {
        var frame = new ActorGazeFrame();
        assertFalse(frame.hasPose());
        frame.capture(new RigPose(ArticulatedPlayerRig.DEFINITION));
        assertTrue(frame.hasPose());
        assertNotSame(frame.pose(), frame.pose());
        frame.capture(null);
        assertFalse(frame.hasPose());
        assertNull(frame.solve(new Vector3f(), new Vector3f(), new Vector3f(1), true, true, new Vector3f(), 1));
    }

    @Test void pausedGazeUsesFrozenAnimationForEveryTargetAndWeight() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION); var frame = new ActorGazeFrame(); frame.capture(pose);
        var at = new Vector3f(); var rotation = new Vector3f(20,10,30); var scale = new Vector3f(1);
        var target = new Vector3f(4,3,-5);
        var first = frame.solve(at,rotation,scale,true,true,target,.5f);
        pose.setLocalTransform("head",pose.localTransform("head").withRotation(new Quaternionf().rotateX(1)));
        for (int i=0;i<20;i++) assertTrue(first.pose().localTransform("head").toMatrix().equals(
                frame.solve(at,rotation,scale,true,true,target,.5f).pose().localTransform("head").toMatrix(),1e-6f));
        assertTrue(new RigPose(ArticulatedPlayerRig.DEFINITION).localTransform("head").toMatrix().equals(
                frame.solve(at,rotation,scale,true,true,null,.5f).pose().localTransform("head").toMatrix(),1e-6f));
    }
    @Test void rootTiltMovesEveryWorldBoneAndMatchesLivingModelBasis() {
        var position=new Vector3f(2,3,4); var pose=new RigPose(ArticulatedPlayerRig.DEFINITION);
        var upright=ActorWorldPoseEvaluator.resolve(pose,new Vector3f(),0,new Vector3f(1),true);
        var tilted=ActorWorldPoseEvaluator.resolve(pose,position,new Vector3f(25,15,45),new Vector3f(1),true);
        var root=ActorRootTransform.basis(position,25,15,45);
        for(int i=0;i<pose.rig().boneCount();i++) assertTrue(new Matrix4f(root).mul(upright.transform(i)).equals(tilted.transform(i),1e-5f));
        var modelBasis=new Matrix4f().rotateY((float)java.lang.Math.PI).scale(-1,-1,1);
        var rendered=new Matrix4f(modelBasis).rotate(ActorRootTransform.modelTilt(15,45));
        var expected=ActorRootTransform.basis(new Vector3f(),0,15,45).mul(modelBasis);
        assertTrue(rendered.equals(expected,1e-6f));
    }
    @Test void cachedVisibilityChangesImmediatelyWhenAssetDurationChanges() {
        var library=AnimationAssetLibrary.getInstance(); var asset=new AnimationAsset("test:audit-cache","Cache",ArticulatedPlayerRig.DEFINITION,1,AnimationLoopMode.ONCE);
        library.register(asset);
        try {
            var track=new ActorTrack(); var spawn=new EntitySpawnClip("Spawn",0,3); spawn.setBoneAnimationId(asset.id());track.addClip(spawn);
            spawn.getBoneAnimation().addEvent(new AnimationEvent(.5f,new EntityActionEvent(EntityActionClip.ActionType.SET_VISIBILITY,Map.of("visible",false)),AnimationEvent.Timing.ANIMATION));
            var cache=new ActorTrackSampleCache(track,new EntityClipSampler(track));
            assertEquals(0,cache.sampleClips(.75f,0,true).visibility);
            asset.setDuration(2); assertEquals(1,cache.sampleClips(.75f,0,true).visibility);
        } finally { library.remove(asset.id()); }
    }
    @Test void largeFiniteClockAndMalformedRootInputsStayFinite() {
        var asset=new AnimationAsset("test:large-clock","Large",HumanoidRig.DEFINITION,Float.MAX_VALUE,AnimationLoopMode.PING_PONG);
        assertTrue(Float.isFinite(asset.normalizeScaledTime(Float.MAX_VALUE,4,AnimationLoopMode.PING_PONG)));
        var key=new EntityClipKeyframe(0);key.setPosition(Float.POSITIVE_INFINITY,0,0);key.setScale(1,Float.NaN,1);
        assertEquals(new Vector3f(),key.getPosition());assertEquals(new Vector3f(1),key.getScale());
        assertThrows(IllegalArgumentException.class,()->new EntitySpawnClip("Bad",0,Float.NaN));
    }
}
