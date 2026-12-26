package com.director.actor.runtime;

import com.director.actor.rig.skeleton.ArticulatedPlayerRig;
import com.director.actor.rig.skeleton.BoneTransform;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.HumanoidTopology;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.actor.rig.skeleton.RigPose;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Mirrors a humanoid/articulated actor's {@link RigPose} across the sagittal (YZ) plane
 * for the {@code MIRROR} actor relation (e.g. target raises right arm → mirrored actor raises left arm).
 */
public final class ActorRelationPoseMirror {
    private ActorRelationPoseMirror() {}

    /**
     * Copies mirrored bone rotations (and mirrored non-root local translations) from {@code source}
     * into a new {@link RigPose} matching {@code destinationRig}.
     *
     * @return mirrored pose, or {@code null} if either rig is not a compatible humanoid topology.
     */
    public static RigPose mirrorPose(RigPose source, RigDefinition destinationRig) {
        if (source == null || destinationRig == null) return null;
        RigDefinition sourceRig = source.rig();
        if (!HumanoidTopology.matches(sourceRig) || !HumanoidTopology.matches(destinationRig)) {
            return null;
        }
        RigPose result = new RigPose(destinationRig);
        result.setLimbBendMode(source.limbBendMode());
        for (int targetIdx = 0; targetIdx < destinationRig.boneCount(); targetIdx++) {
            String targetId = destinationRig.bone(targetIdx).id();
            if (HumanoidRig.ROOT.equals(targetId)) continue;
            String oppositeId = oppositeBoneId(targetId);
            int sourceIdx = sourceRig.findBoneIndex(oppositeId);
            if (sourceIdx < 0) continue;

            BoneTransform srcLocal = source.localTransform(sourceIdx);
            BoneTransform srcRest = sourceRig.bone(sourceIdx).restLocal();
            BoneTransform dstRest = destinationRig.bone(targetIdx).restLocal();

            Quaternionf mirroredRot = mirrorAcrossX(srcLocal.rotation());
            Vector3f deltaT = new Vector3f(srcLocal.translation()).sub(srcRest.translation());
            deltaT.x = -deltaT.x;
            Vector3f mirroredT = new Vector3f(dstRest.translation()).add(deltaT);

            int channels = source.authoredChannels(sourceIdx);
            if (channels == 0) {
                channels = RigPose.ROTATION;
            }
            result.setLocalTransform(targetIdx,
                    new BoneTransform(mirroredT, mirroredRot, new Vector3f(srcLocal.scale())),
                    channels);
        }
        return result;
    }

    public static Quaternionf mirrorAcrossX(Quaternionf q) {
        if (q == null || !q.isFinite() || q.lengthSquared() <= 1e-12f) {
            return new Quaternionf();
        }
        return new Quaternionf(q.x, -q.y, -q.z, q.w).normalize();
    }

    public static String oppositeBoneId(String id) {
        if (id == null) return "";
        if (ArticulatedPlayerRig.PROP_MAIN_HAND.equals(id)) return ArticulatedPlayerRig.PROP_OFF_HAND;
        if (ArticulatedPlayerRig.PROP_OFF_HAND.equals(id)) return ArticulatedPlayerRig.PROP_MAIN_HAND;
        if (id.startsWith("left_")) return "right_" + id.substring(5);
        if (id.startsWith("right_")) return "left_" + id.substring(6);
        return id;
    }
}
