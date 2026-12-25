package com.director.actor.runtime;

import com.director.actor.rig.skeleton.*;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Pure head constraint; uses the rendered head basis, including rotated/scaled ancestors. */
public final class ActorGazeConstraint {
    private ActorGazeConstraint() {}
    public static boolean apply(RigPose pose,RigWorldPose world,Vector3f target,boolean playerModelAxes,float strength) {
        return apply(pose,world,target,playerModelAxes,strength,ActorGazeSettings.DEFAULT);
    }
    public static boolean apply(RigPose pose,RigWorldPose world,Vector3f target,boolean playerModelAxes,float strength,ActorGazeSettings settings) {
        if(pose==null || world==null || target==null || !target.isFinite() || !Float.isFinite(strength) || strength<=0) return false;
        int head=pose.rig().findBoneIndex(HumanoidRig.HEAD);
        if(head<0) return false;
        var current=pose.localTransform(head);
        // Remove head rotation/scale but retain the exact rendered pivot and ancestor basis.
        var local=new Matrix4f().rotation(current.rotation()).scale(current.scale());
        if(Math.abs(local.determinant())<1e-10f) return false;
        var basis=world.transform(head).mul(local.invert());
        if(!basis.isFinite() || Math.abs(basis.determinant())<1e-10f) return false;
        var eye=ActorWorldPoseEvaluator.eyePosition(pose,world,playerModelAxes);
        if(eye==null) return false;
        var direction=new Vector3f(target).sub(eye);
        if(direction.lengthSquared()<1e-4f) return false;
        basis.invert().transformDirection(direction);
        if(!direction.isFinite() || direction.lengthSquared()<1e-10f) return false;
        direction.normalize();
        float yaw=(float)java.lang.Math.atan2(playerModelAxes?-direction.x:direction.x,playerModelAxes?-direction.z:direction.z);
        float pitch=(float)java.lang.Math.asin(java.lang.Math.clamp(playerModelAxes?direction.y:-direction.y,-1f,1f));
        if(settings.limited()) {
            yaw=java.lang.Math.clamp(yaw,-(float)java.lang.Math.toRadians(settings.maxYaw()),(float)java.lang.Math.toRadians(settings.maxYaw()));
            pitch=java.lang.Math.clamp(pitch,-(float)java.lang.Math.toRadians(settings.maxPitch()),(float)java.lang.Math.toRadians(settings.maxPitch()));
        }
        var desired=new Quaternionf().rotationYXZ(yaw,pitch,0);
        var rotation=current.rotation().slerp(desired,java.lang.Math.clamp(strength,0,1));
        pose.setLocalTransform(head,current.withRotation(rotation),RigPose.ROTATION);
        return true;
    }

    /** Body contribution is solved first; head is then solved against its updated ancestor basis. */
    static boolean applyBody(RigPose pose,RigWorldPose world,Vector3f target,boolean axes,float strength,ActorGazeSettings settings) {
        int body=pose.rig().findBoneIndex(HumanoidRig.BODY);
        if(body<0 || target==null || !target.isFinite() || settings.bodyShare()<=0 || !Float.isFinite(strength) || strength<=0) return false;
        var current=pose.localTransform(body);
        var local=new Matrix4f().rotation(current.rotation()).scale(current.scale());
        if(Math.abs(local.determinant())<1e-10f) return false;
        var basis=world.transform(body).mul(local.invert());
        if(!basis.isFinite() || Math.abs(basis.determinant())<1e-10f) return false;
        var origin=world.transform(body).getTranslation(new Vector3f());
        var direction=basis.invert().transformDirection(new Vector3f(target).sub(origin));
        if(!direction.isFinite() || direction.lengthSquared()<1e-8f) return false;
        float yaw=(float)java.lang.Math.atan2(axes?-direction.x:direction.x,axes?-direction.z:direction.z);
        float angle=java.lang.Math.clamp(yaw*settings.bodyShare(),-(float)java.lang.Math.PI/4,(float)java.lang.Math.PI/4);
        float blend=java.lang.Math.clamp(strength,0,1);
        // Near-zero assist is not "applied" — avoid false bodyApplied diagnostics.
        if(java.lang.Math.abs(angle)*blend<1e-5f) return false;
        // ACT-A-05: apply yaw as a local delta on the authored body rotation.
        // Slerping toward a pure-Y quaternion would wipe existing Pitch/Roll.
        var desired=new Quaternionf(current.rotation()).rotateLocalY(angle);
        var blended=current.rotation().slerp(desired,blend);
        if(1f-java.lang.Math.abs(blended.dot(current.rotation()))<1e-7f) return false;
        pose.setLocalTransform(body,current.withRotation(blended),RigPose.ROTATION);
        return true;
    }
}
