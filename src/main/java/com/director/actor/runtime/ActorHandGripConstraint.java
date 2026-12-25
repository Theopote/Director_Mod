package com.director.actor.runtime;

import com.director.actor.prop.*;
import com.director.actor.rig.skeleton.*;
import org.joml.*;

/** Bounded deterministic arm solve against the exact rendered bend geometry. */
public final class ActorHandGripConstraint {
    private ActorHandGripConstraint() {}

    /** Outcome of a grip solve — used for diagnostics without a second pose evaluation. */
    public record ApplyResult(RigPose pose, boolean applied, float weight, String reason) {
        public static ApplyResult unchanged(RigPose pose, String reason) {
            return new ApplyResult(pose, false, 0f, reason);
        }
    }

    public static RigPose apply(RigPose input,Vector3f position,Vector3f rotation,Vector3f scale,boolean player,
                                ActorPropTimelineSampler.Attachment attachment) {
        return applyWithStatus(input, position, rotation, scale, player, attachment).pose();
    }

    public static ApplyResult applyWithStatus(RigPose input, Vector3f position, Vector3f rotation, Vector3f scale,
                                              boolean player, ActorPropTimelineSampler.Attachment attachment) {
        if (input == null || attachment == null) return ApplyResult.unchanged(input, "missing_input");
        var settings = attachment.grip();
        if (settings == null || !settings.enabled() || settings.weight() <= 0)
            return ApplyResult.unchanged(input, "disabled");
        if (!HumanoidTopology.matches(input.rig()))
            return ApplyResult.unchanged(input, "unsupported_rig");
        var world = ActorWorldPoseEvaluator.resolve(input, position, rotation, scale, player);
        var socket = ActorPropSocketResolver.gripSocket(world, player,
                new Vector3f(attachment.x(), attachment.y(), attachment.z()),
                new Vector3f(attachment.rx(), attachment.ry(), attachment.rz())).orElse(null);
        if (socket == null) return ApplyResult.unchanged(input, "invalid_target");
        var result = input.copy();
        var pole = ActorRootTransform.basis(new Vector3f(), rotation.x, rotation.y, rotation.z)
                .transformDirection(settings.pole()).normalize();
        boolean right = solve(result, position, rotation, scale, player, HumanoidRig.RIGHT_ARM,
                ArticulatedPlayerRig.RIGHT_FOREARM,
                socket.transformPosition(settings.right().mul(attachment.scale())), pole, settings.weight());
        boolean left = solve(result, position, rotation, scale, player, HumanoidRig.LEFT_ARM,
                ArticulatedPlayerRig.LEFT_FOREARM,
                socket.transformPosition(settings.left().mul(attachment.scale())), pole, settings.weight());
        float w = java.lang.Math.clamp(settings.weight(), 0f, 1f);
        if (!right && !left) {
            // Distinguish "already at target" from "solver could not improve a bad pose".
            boolean near = handNearTarget(input, position, rotation, scale, player, attachment, settings);
            return near ? new ApplyResult(input, true, w, "already_satisfied")
                    : ApplyResult.unchanged(input, "solve_no_improve");
        }
        return new ApplyResult(result, true, w,
                right && left ? "applied" : (right ? "partial_right" : "partial_left"));
    }

    private static boolean handNearTarget(RigPose pose, Vector3f position, Vector3f rotation, Vector3f scale,
                                         boolean player, ActorPropTimelineSampler.Attachment attachment,
                                         ActorGripSettings settings) {
        var world = ActorWorldPoseEvaluator.resolve(pose, position, rotation, scale, player);
        var socket = ActorPropSocketResolver.gripSocket(world, player,
                new Vector3f(attachment.x(), attachment.y(), attachment.z()),
                new Vector3f(attachment.rx(), attachment.ry(), attachment.rz())).orElse(null);
        if (socket == null) return false;
        // World-space threshold scales with actor size so large/small actors don't false-fail.
        float scaleMag = java.lang.Math.max(scale.x, java.lang.Math.max(scale.y, scale.z));
        if (!Float.isFinite(scaleMag) || scaleMag <= 0f) scaleMag = 1f;
        float thr = 1e-4f * scaleMag * scaleMag;
        for (boolean main : new boolean[]{true, false}) {
            var target = socket.transformPosition((main ? settings.right() : settings.left()).mul(attachment.scale()));
            var slot = main ? ActorPropSlot.MAIN_HAND : ActorPropSlot.OFF_HAND;
            var hand = ActorPropSocketResolver.resolve(world, player, slot, new Vector3f(), new Vector3f())
                    .map(m -> m.getTranslation(new Vector3f())).orElse(null);
            if (hand == null || !target.isFinite() || hand.distanceSquared(target) > thr) return false;
        }
        return true;
    }
    /** @return true when the arm/forearm transforms were updated. */
    private static boolean solve(RigPose pose,Vector3f position,Vector3f rotation,Vector3f scale,boolean player,
                              String arm,String forearm,Vector3f target,Vector3f pole,float weight) {
        int shoulder=pose.rig().findBoneIndex(arm),elbow=pose.rig().findBoneIndex(forearm);
        if(shoulder<0 || elbow<0 || !target.isFinite()) return false;
        var upper=pose.localTransform(shoulder);var lower=pose.localTransform(elbow);
        var encoded=LimbBendTransform.angles(lower.rotation());
        float[] angles={0,0,0,encoded.x,encoded.y};
        var working=pose.copy();
        float initial=score(working,position,rotation,scale,player,arm,forearm,target,pole);
        float best=initial;
        // Coarse search escapes straight-arm singularities; later rounds polish the endpoint.
        for(int round=0;round<12;round++) {
            float step=.65f*(float)java.lang.Math.pow(.65,round/2);
            for(int axis=0;axis<5;axis++) {
                float original=angles[axis],chosen=original;
                for(int sign:new int[]{-1,1}) {
                    float limit=axis==3?(float)java.lang.Math.toRadians(160):axis==4?(float)java.lang.Math.PI/2:(float)java.lang.Math.PI;
                    angles[axis]=java.lang.Math.clamp(original+sign*step,-limit,limit);
                    write(working,shoulder,elbow,upper,lower,angles);
                    float error=score(working,position,rotation,scale,player,arm,forearm,target,pole);
                    if(error<best) {best=error;chosen=angles[axis];}
                }
                angles[axis]=chosen;write(working,shoulder,elbow,upper,lower,angles);
            }
        }
        if(best>=initial) return false;
        pose.setLocalTransform(shoulder,upper.withRotation(upper.rotation().slerp(working.localTransform(shoulder).rotation(),weight)),RigPose.ROTATION);
        pose.setLocalTransform(elbow,lower.withRotation(lower.rotation().slerp(working.localTransform(elbow).rotation(),weight)),RigPose.ROTATION);
        return true;
    }
    private static void write(RigPose pose,int shoulder,int elbow,BoneTransform upper,BoneTransform lower,float[] a) {
        pose.setLocalTransform(shoulder,upper.withRotation(upper.rotation().rotateXYZ(a[0],a[1],a[2])),RigPose.ROTATION);
        pose.setLocalTransform(elbow,lower.withRotation(LimbBendTransform.encodedRotation(a[3],a[4])),RigPose.ROTATION);
    }
    private static float score(RigPose pose,Vector3f position,Vector3f rotation,Vector3f scale,boolean player,
                                String arm,String forearm,Vector3f target,Vector3f pole) {
        var world=ActorWorldPoseEvaluator.resolve(pose,position,rotation,scale,player);
        var slot=HumanoidRig.RIGHT_ARM.equals(arm)?ActorPropSlot.MAIN_HAND:ActorPropSlot.OFF_HAND;
        var hand=ActorPropSocketResolver.resolve(world,player,slot,new Vector3f(),new Vector3f()).orElseThrow().getTranslation(new Vector3f());
        var shoulder=world.transform(pose.rig().requireBoneIndex(arm)).getTranslation(new Vector3f());
        var bend=world.transform(pose.rig().requireBoneIndex(forearm)).getTranslation(new Vector3f()).sub(shoulder);
        float penalty=bend.lengthSquared()<1e-8f?0:(1-bend.normalize().dot(pole))*.0001f;
        return hand.distanceSquared(target)+penalty;
    }
}
