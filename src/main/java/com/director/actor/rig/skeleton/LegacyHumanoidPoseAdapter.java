package com.director.actor.rig.skeleton;

import com.director.actor.rig.Pose;
import org.joml.Quaternionf;

import java.util.Objects;
import java.util.Set;

/** Bridges the fixed-field legacy Pose into the standard indexed humanoid rig. */
public final class LegacyHumanoidPoseAdapter {
    private LegacyHumanoidPoseAdapter() {}

    public static RigPose convert(Pose source) {
        return convert(source, HumanoidRig.DEFINITION);
    }

    /** Same field mapping, but targeting any humanoid-topology rig (e.g. a custom-proportioned one). */
    public static RigPose convert(Pose source, RigDefinition rig) {
        return convert(source, rig, null);
    }

    /** Animation layers own rotation only. Full-pose callers retain the original channel contract. */
    public static RigPose rotations(Pose source, RigDefinition rig, Set<String> controlledBones) {
        return convert(source, rig, Objects.requireNonNull(controlledBones));
    }

    private static RigPose convert(Pose source, RigDefinition rig, Set<String> controlledBones) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(rig, "rig");
        RigPose result = new RigPose(rig);
        rotate(result, controlledBones, HumanoidRig.BODY, source.bodyPitch, source.bodyYaw, source.bodyRoll);
        rotate(result, controlledBones, HumanoidRig.HEAD, source.headPitch, source.headYaw, 0f);
        rotate(result, controlledBones, HumanoidRig.LEFT_ARM, source.leftArmPitch, source.leftArmYaw, source.leftArmRoll);
        rotate(result, controlledBones, HumanoidRig.RIGHT_ARM, source.rightArmPitch, source.rightArmYaw, source.rightArmRoll);
        rotate(result, controlledBones, HumanoidRig.LEFT_LEG, source.leftLegPitch, 0f, 0f);
        rotate(result, controlledBones, HumanoidRig.RIGHT_LEG, source.rightLegPitch, 0f, 0f);
        return result;
    }

    private static void rotate(RigPose target, Set<String> bones, String boneId, float pitch, float yaw, float roll) {
        if (bones != null && !bones.contains(boneId)) return;
        int index = target.rig().findBoneIndex(boneId);
        if (index < 0) return;
        BoneTransform rest = target.localTransform(index);
        Quaternionf rotation = new Quaternionf().rotateXYZ(pitch, yaw, roll);
        target.setLocalTransform(index, rest.withRotation(rotation), bones == null ? RigPose.ALL_CHANNELS : RigPose.ROTATION);
    }
}
