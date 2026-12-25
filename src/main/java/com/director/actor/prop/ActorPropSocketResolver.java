package com.director.actor.prop;

import com.director.actor.rig.skeleton.*;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.util.Optional;

/** Humanoid sockets in bone-local block units. Both hands is a midpoint, not an IK constraint. */
public final class ActorPropSocketResolver {
    private ActorPropSocketResolver() {}
    /** Grip props are body-anchored so hand solving cannot move its own target. */
    public static Optional<Matrix4f> gripSocket(RigWorldPose world,boolean player,Vector3f offset,Vector3f rotationDegrees) {
        int body=world.rig().findBoneIndex(HumanoidRig.BODY);
        if(body<0 || !offset.isFinite() || !rotationDegrees.isFinite()) return Optional.empty();
        var socket=world.transform(body);
        if(player) socket.scale(1,-1,-1);
        socket.translate(offset).rotateXYZ((float)Math.toRadians(rotationDegrees.x),
                (float)Math.toRadians(rotationDegrees.y),(float)Math.toRadians(rotationDegrees.z));
        return socket.isFinite()?Optional.of(socket):Optional.empty();
    }
    public static Optional<Matrix4f> resolve(RigPose pose, Matrix4f actorWorld, ActorPropSlot slot,
                                            Vector3f offset, Vector3f rotationDegrees) {
        if (pose==null || actorWorld==null || slot==null || !actorWorld.isFinite()
                || offset==null || !offset.isFinite() || rotationDegrees==null || !rotationDegrees.isFinite()
                || !HumanoidTopology.matches(pose.rig())) return Optional.empty();
        return resolve(RigWorldPose.resolve(pose,actorWorld),false,slot,offset,rotationDegrees);
    }
    /** Rendered bones retain their native axes; offsets and prop orientation use editor axes. */
    public static Optional<Matrix4f> resolve(RigWorldPose world,boolean player,ActorPropSlot slot,
                                            Vector3f offset,Vector3f rotationDegrees) {
        if(world==null || slot==null || offset==null || !offset.isFinite() || rotationDegrees==null
                || !rotationDegrees.isFinite() || !HumanoidTopology.matches(world.rig())) return Optional.empty();

        Matrix4f socket;
        switch(slot) {
            case MAIN_HAND -> socket=hand(world,HumanoidRig.RIGHT_ARM,player);
            case OFF_HAND -> socket=hand(world,HumanoidRig.LEFT_ARM,player);
            case BOTH_HANDS -> {
                var right=hand(world,HumanoidRig.RIGHT_ARM,player).getTranslation(new Vector3f());
                var left=hand(world,HumanoidRig.LEFT_ARM,player).getTranslation(new Vector3f());
                socket=world.transform(world.rig().requireBoneIndex(HumanoidRig.BODY));
                socket.setTranslation(right.add(left).mul(.5f));
            }
            case HEAD -> socket=world.transform(world.rig().requireBoneIndex(HumanoidRig.HEAD)).translate(0,player?-.25f:.25f,0);
            // LivingEntity player path later scales Z by -1; non-player world axes need -Z for the back.
            case BACK -> socket=world.transform(world.rig().requireBoneIndex(HumanoidRig.BODY))
                    .translate(0,0,player?.2f:-.2f);
            default -> throw new IllegalArgumentException("Unknown prop slot");
        }
        if(player) socket.scale(1,-1,-1);
        socket.translate(offset).rotateXYZ((float)Math.toRadians(rotationDegrees.x),
                (float)Math.toRadians(rotationDegrees.y),(float)Math.toRadians(rotationDegrees.z));
        return socket.isFinite()?Optional.of(socket):Optional.empty();
    }
    private static Matrix4f hand(RigWorldPose pose,String bone,boolean player) {
        String propSocket=HumanoidRig.LEFT_ARM.equals(bone)?ArticulatedPlayerRig.PROP_OFF_HAND:ArticulatedPlayerRig.PROP_MAIN_HAND;
        int propIndex=pose.rig().findBoneIndex(propSocket);
        if(propIndex>=0) return pose.transform(propIndex);
        String joint=HumanoidRig.LEFT_ARM.equals(bone)?ArticulatedPlayerRig.LEFT_FOREARM:ArticulatedPlayerRig.RIGHT_FOREARM;
        int index=pose.rig().findBoneIndex(joint);
        if(index>=0) return pose.transform(index).translate(0,player?.375f:-.375f,0);
        return pose.transform(pose.rig().requireBoneIndex(bone)).translate(0,player?.625f:-.625f,0);
    }
}
