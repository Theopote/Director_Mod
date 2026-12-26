package com.director.actor.runtime;
import com.director.timeline.playback.entity.EntitySample;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.BiFunction;
import static org.junit.jupiter.api.Assertions.*;
class ActorRelationTimeResolverTest {
    UUID a=UUID.randomUUID(),b=UUID.randomUUID(),c=UUID.randomUUID();
    EntitySample base(float x,float yaw) { var s=new EntitySample(); s.position.set(x,0,0); s.rotation.x=yaw; return s; }
    EntitySample follower(UUID target) { var s=base(10,0); s.relationEnabled=true; s.relationType="FOLLOW"; s.relationTargetActorId=target; s.relationDistance=2; s.relationMaintainLookAt=false; return s; }
    @Test void relationDefaultsToThirtyDegreesAndValidatesSpeed() {
        var dto = new com.director.timeline.persistence.TimelineModelPersistence.EntityClipDTO();
        dto.clipType = "ACTOR_RELATION";
        dto.name = "circle";
        dto.startTime = 0;
        dto.endTime = 5;
        dto.relationType = "CIRCLE_AROUND";
        var loaded = (com.director.timeline.model.entity.ActorRelationClip)
                com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(dto);
        assertEquals(30, loaded.getAngularSpeed());
        assertEquals(30, new com.director.timeline.model.entity.ActorRelationClip("new",0,5).getAngularSpeed());
        assertThrows(IllegalArgumentException.class, () -> loaded.setAngularSpeed(3601));
    }

    @Test void negativeAndStationaryCircleHaveBoundedHeading() {
        var sample = follower(b);
        sample.relationType = "CIRCLE_AROUND";
        sample.relationAngularSpeed = -90;
        sample.relationLocalTime = 1001;
        ActorRelationTimeResolver.resolveInto(a,sample,1001,(id,t)->base(0,0));
        assertTrue(sample.rotation.x >= 0 && sample.rotation.x < 360);
        sample.relationAngularSpeed = 0;
        sample.rotation.x = 25;
        ActorRelationTimeResolver.resolveInto(a,sample,0,(id,t)->base(0,0));
        assertEquals(25,sample.rotation.x);
    }
    @Test void invalidSpeedReportsSpecificParameter() {
        var sample = follower(b);
        sample.relationAngularSpeed = Float.NaN;
        var messages = new ArrayList<String>();
        ActorRelationTimeResolver.resolveInto(a,sample,0,(id,t)->base(0,0),
                (id,t,value,requested)->requested,(id,message)->messages.add(message));
        assertEquals(1,messages.size());
        assertTrue(messages.getFirst().contains("angularSpeed=NaN"));
    }

    @Test void targetIsSampledAtExplicitTimeAndRewindRecomputes() {
        for(float time:new float[]{5,1,5}) { var s=follower(b); ActorRelationTimeResolver.resolveInto(a,s,time,(id,t)->base(t,0)); assertEquals(new Vector3f(time,0,-2),s.position); }
    }
    @Test void nestedRelationsResolveWithoutPreviewOrder() {
        var s=follower(b); ActorRelationTimeResolver.resolveInto(a,s,3,(id,t)->id.equals(b)?follower(c):base(t,0));
        assertEquals(new Vector3f(3,0,-4),s.position);
    }
    @Test void targetYawAndOffsetsAreApplied() {
        var s=follower(b); s.relationType="RELATIVE_POSITION"; s.relationAngle=90; s.relationHeightOffset=3;
        ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->base(4,0)); assertTrue(s.position.distance(new Vector3f(2,3,0))<.0001f);
    }
    @Test void circleUsesClipTimeAndSignedAngularSpeed() {
        for (float time : new float[]{0, 1, 2, 1}) {
            var sample = follower(b);
            sample.relationType = "CIRCLE_AROUND";
            sample.relationAngularSpeed = 90;
            sample.relationLocalTime = time;
            ActorRelationTimeResolver.resolveInto(a, sample, time, (id,t) -> base(0,0));
            double angle = Math.toRadians(time * 90);
            assertEquals(-Math.sin(angle)*2, sample.position.x, .0001);
            assertEquals(Math.cos(angle)*2, sample.position.z, .0001);
            assertEquals((time*90+90)%360, sample.rotation.x, .0001);
        }
    }
    @Test void faceToFaceFacesTheTarget() {
        var sample = follower(b);
        sample.relationType = "FACE_TO_FACE";
        ActorRelationTimeResolver.resolveInto(a,sample,0,(id,t)->base(0,0));
        assertEquals(new Vector3f(0,0,2), sample.position);
        assertEquals(180,sample.rotation.x);
    }
    @Test void followAlignsBodyWithTargetHeading() {
        var s=follower(b);
        s.rotation.set(0,15,20);
        ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->base(4,90));
        assertEquals(new Vector3f(90,15,20), s.rotation);
    }
    @Test void cyclesFallbackWithoutPartialSourceWrites() {
        var s=follower(b); ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->id.equals(b)?follower(a):follower(b));
        assertEquals(new Vector3f(10,0,0),s.position);
        s=follower(a); ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->follower(a)); assertEquals(new Vector3f(10,0,0),s.position);
    }
    @Test void missingAndInactiveTargetsPreserveTrackPosition() {
        var s=follower(b); ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->null); assertEquals(10,s.position.x);
        var target=base(4,0); target.active=false; ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->target); assertEquals(10,s.position.x);
    }
    @Test void unknownRelationReportsDiagnosticWithoutMovingActor() {
        var messages = new ArrayList<String>();
        var sample = follower(b);
        sample.relationType = "UNKNOWN_RELATION";
        ActorRelationTimeResolver.resolveInto(a, sample, 1, (id, time) -> base(4, 0),
                (id, time, value, requested) -> requested,
                (id, message) -> messages.add(message));
        assertEquals(10, sample.position.x);
        assertEquals(1, messages.size());
    }
    @Test void mirrorAndPassObjectPlaceActorFacingTarget() {
        var mirror = follower(b);
        mirror.relationType = "MIRROR";
        ActorRelationTimeResolver.resolveInto(a, mirror, 1, (id, t) -> base(4, 0));
        assertEquals(new Vector3f(4, 0, 2), mirror.position);
        assertEquals(180f, mirror.rotation.x, 1e-4f);

        var pass = follower(b);
        pass.relationType = "PASS_OBJECT";
        ActorRelationTimeResolver.resolveInto(a, pass, 1, (id, t) -> base(4, 0));
        assertEquals(new Vector3f(4, 0, 2), pass.position);
        assertEquals(180f, pass.rotation.x, 1e-4f);
    }
    @Test void circleAroundComputesOrbitalLinearSpeedForStationaryTarget() {
        var sample = follower(b);
        sample.relationType = "CIRCLE_AROUND";
        sample.relationDistance = 2.0f;
        sample.relationAngularSpeed = 90.0f; // pi/2 rad/s * 2m = pi m/s
        sample.relationLocalTime = 1.0f;
        ActorRelationTimeResolver.resolveInto(a, sample, 1, (id, t) -> base(0, 0));
        assertEquals((float) Math.PI, sample.speed, 1e-3f);
    }
    @Test void mirrorPoseSwapsLeftAndRightLimbsAndPropHands() {
        var rig = com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION;
        var source = new com.director.actor.rig.skeleton.RigPose(rig);
        var raised = new org.joml.Quaternionf().rotateX(-1.0f).rotateZ(0.3f);
        source.setLocalTransform(com.director.actor.rig.skeleton.HumanoidRig.RIGHT_ARM,
                source.localTransform(com.director.actor.rig.skeleton.HumanoidRig.RIGHT_ARM).withRotation(raised));
        var mirrored = ActorRelationPoseMirror.mirrorPose(source, rig);
        assertNotNull(mirrored);
        var leftArmRot = mirrored.localTransform(com.director.actor.rig.skeleton.HumanoidRig.LEFT_ARM).rotation();
        var expected = ActorRelationPoseMirror.mirrorAcrossX(raised);
        assertEquals(expected.x, leftArmRot.x, 1e-4f);
        assertEquals(expected.y, leftArmRot.y, 1e-4f);
        assertEquals(expected.z, leftArmRot.z, 1e-4f);
        assertEquals(expected.w, leftArmRot.w, 1e-4f);
    }
    @Test void circleAroundWithMaintainLookAtFacesInwardAndRespectsFacingOffsetAndLookPart() {
        var sample = follower(b);
        sample.relationType = "CIRCLE_AROUND";
        sample.relationAngle = 90f;
        sample.relationAngularSpeed = 0f;
        sample.relationMaintainLookAt = true;
        sample.relationFacingOffset = 15f;
        sample.relationLookAtHeightFactor = com.director.timeline.model.entity.ActorRelationClip.LookAtPart.CHEST.eyeHeightFactor();
        var target = base(0, 0);
        target.standingEyeHeight = 1.6f;
        ActorRelationTimeResolver.resolveInto(a, sample, 0, (id, t) -> target);
        // Position at angle=90° -> inward facing is 270°, plus 15° offset -> 285°.
        assertEquals(285f, sample.rotation.x, 1e-4f);
        assertEquals(1.6f * 0.65f, sample.lookAtPoint.y, 1e-4f);
    }
    @Test void mirrorReflectsTargetYawAcrossMirrorPlane() {
        var sample = follower(b);
        sample.relationType = "MIRROR";
        sample.relationAngle = 30f; // plane normal at yaw + 30°
        ActorRelationTimeResolver.resolveInto(a, sample, 0, (id, t) -> base(0, 10f));
        // planeYaw = 40°, reflected = 2*40 + 180 - 10 = 250°
        assertEquals(250f, sample.rotation.x, 1e-4f);
    }
    @Test void nativeHumanoidMobsUseWorldForwardGazeAxesWhilePlayerUsesLivingAxes() {
        assertTrue(ActorWorldPoseEvaluator.usesLivingGazeAxes(com.director.actor.ActorType.PLAYER));
        assertTrue(ActorWorldPoseEvaluator.usesLivingGazeAxes(com.director.actor.ActorType.VILLAGER));
        assertTrue(ActorWorldPoseEvaluator.usesLivingGazeAxes(com.director.actor.ActorType.COW));
        assertFalse(ActorWorldPoseEvaluator.usesLivingGazeAxes(com.director.actor.ActorType.ZOMBIE));
        assertFalse(ActorWorldPoseEvaluator.usesLivingGazeAxes(com.director.actor.ActorType.SKELETON));
        assertFalse(ActorWorldPoseEvaluator.usesLivingGazeAxes(com.director.actor.ActorType.CUSTOM));
    }
    @Test void movingRelationsAutoPromoteIdleToWalkOrRunUnlessActionExplicit() {
        var movingTarget = base(0, 0);
        movingTarget.speed = 2.0f;

        var follow = follower(b);
        follow.action = com.director.actor.action.ActorActionType.IDLE;
        follow.actionExplicit = false;
        ActorRelationTimeResolver.resolveInto(a, follow, 1, (id, t) -> movingTarget);
        assertEquals(com.director.actor.action.ActorActionType.WALK, follow.action);

        var orbit = follower(b);
        orbit.relationType = "CIRCLE_AROUND";
        orbit.relationDistance = 2.0f;
        orbit.relationAngularSpeed = 90f; // orbital linear speed = pi (~3.14 m/s -> WALK)
        orbit.action = com.director.actor.action.ActorActionType.IDLE;
        orbit.actionExplicit = false;
        ActorRelationTimeResolver.resolveInto(a, orbit, 1, (id, t) -> base(0, 0));
        assertEquals(com.director.actor.action.ActorActionType.WALK, orbit.action);

        // Explicit director action (e.g. DANCE / SIT) is preserved.
        var explicit = follower(b);
        explicit.action = com.director.actor.action.ActorActionType.DANCE;
        explicit.actionExplicit = true;
        ActorRelationTimeResolver.resolveInto(a, explicit, 1, (id, t) -> movingTarget);
        assertEquals(com.director.actor.action.ActorActionType.DANCE, explicit.action);
    }
    @Test void maintainGazeWritesWorldPointWithoutRewritingRootRotation() {
        var s=follower(b); s.relationMaintainLookAt=true; ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->base(0,0));
        assertEquals("WORLD_POINT",s.lookAtMode); assertEquals(new Vector3f(0,1.62f,0),s.lookAtPoint);
        assertEquals(0,s.rotation.x);assertEquals(0,s.rotation.y);
    }
    @Test void maintainGazeUsesStandingEyeHeightAndScale() {
        var s=follower(b); s.relationMaintainLookAt=true;
        var target=base(0,0); target.position.y=4; target.scale.y=2; target.standingEyeHeight=1.3f;
        ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->target);
        assertEquals(0f,s.lookAtPoint.x,1e-4f);
        assertEquals(6.6f,s.lookAtPoint.y,1e-4f);
        assertEquals(0f,s.lookAtPoint.z,1e-4f);
    }
    @Test void relativeOffsetIsWorldAlignedButBodyMatchesTarget() {
        var sample = follower(b);
        sample.relationType = "RELATIVE_POSITION";
        sample.relationAngle = 90;
        ActorRelationTimeResolver.resolveInto(a,sample,0,(id,t)->base(4,125));
        assertTrue(sample.position.distance(new Vector3f(2,0,0)) < .0001f);
        assertEquals(125,sample.rotation.x);
    }
    @Test void relativePositionDoesNotForceLookAt() {
        var s=follower(b); s.relationMaintainLookAt=true; s.relationType="RELATIVE_POSITION";
        ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->base(0,0)); assertFalse(s.lookAtEnabled);
    }
    @Test void nonFiniteRelationValuesCannotPoisonPosition() {
        var s=follower(b); s.relationDistance=Float.NaN; ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->base(0,0)); assertTrue(s.position.isFinite()); assertEquals(10,s.position.x);
    }
    @Test void placementConstraintIsAppliedInsideTargetChain() {
        var s=follower(b);
        ActorRelationTimeResolver.resolveInto(a,s,3,(id,t)->id.equals(b)?follower(c):base(3,0),
                (id,t,value,requested)->new Vector3f(requested.x,1,requested.z));
        assertEquals(new Vector3f(3,1,-4),s.position);
    }
    @Test void unsafePlacementHidesSourceAndPreventsFloatingPreview() {
        var s=follower(b); ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->base(0,0),(id,t,value,requested)->null);
        assertEquals(0,s.visibility); assertEquals(0,s.speed); assertEquals(10,s.position.x);
    }
    @Test void legacyCycleReportsReasonWithoutChangingSourcePosition() {
        var messages=new ArrayList<String>(); var s=follower(a);
        ActorRelationTimeResolver.resolveInto(a,s,1,(id,t)->follower(a),(id,t,value,requested)->requested,
                (id,message)->messages.add(message));
        assertEquals(1,messages.size()); assertEquals(10,s.position.x);
    }
    @Test void worldLookYawWrapsAcrossPlusMinus180() {
        var s=base(0,170); s.lookAtEnabled=true; s.lookAtMode="WORLD_POINT"; s.lookAtStrength=.5f;
        // target yaw -170° ⇒ atan2(z,x)-90 = -170 ⇒ atan2 = -80°.
        double a=Math.toRadians(-80);
        s.lookAtPoint.set((float)Math.cos(a)*10,0,(float)Math.sin(a)*10);
        float yaw=ActorRelationTimeResolver.worldLookYaw(s);
        // Short arc 20° * 0.5 → 180°, not the unwrapped 0° through ±180.
        assertEquals(180f,yaw,1f);
        assertNotEquals(0f,yaw,5f);
    }
}
