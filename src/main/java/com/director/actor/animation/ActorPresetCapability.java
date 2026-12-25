package com.director.actor.animation;

import com.director.actor.ActorType;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.actor.rig.skeleton.PoseScope;
import com.director.actor.rig.skeleton.QuadrupedRig;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Read-only inventory mirroring production registration — not a second configuration authority.
 * Defaults here must match {@link com.director.timeline.model.entity.ActorPresetBinding#select}
 * and authored bone sets in {@link BuiltInAnimations}.
 */
public record ActorPresetCapability(
        String id,
        String displayName,
        ActorPresetCategory category,
        Status status,
        Set<ActorType> actorTypes,
        String skeletonTopology,
        DefaultBodyPart defaultBodyPart,
        PoseLayer.BlendMode defaultBlend,
        boolean defaultLoop,
        ClockDrive clockDrive,
        Set<String> authoredBones
) {
    public enum Status { COMPLETE, PARTIAL, UNSUPPORTED }
    public enum DefaultBodyPart { FULL, UPPER, LOWER, HEAD, CUSTOM }
    public enum ClockDrive { TIME, DISTANCE }

    public static List<ActorPresetCapability> inventory() {
        return AnimationLibrary.getInstance().getAllAnimations().stream()
                .map(ActorPresetCapability::from)
                .filter(c -> c.status() != Status.UNSUPPORTED)
                .toList();
    }

    public static ActorPresetCapability from(AnimationData data) {
        String id = data.getId();
        var category = ActorPresetCategory.of(id, data.purpose(), false);
        boolean staticPose = data.purpose() == AnimationData.Purpose.STATIC_POSE;
        boolean quadruped = "graze".equals(id) || "roar".equals(id);
        // STATIC_POSE: usable in pose gallery, not as Spawn action presets → PARTIAL for spawn workflow.
        Status status = staticPose || quadruped ? Status.PARTIAL : Status.COMPLETE;
        DefaultBodyPart body = inferBodyPart(data.controlledBones());
        // Align with ActorPresetBinding.select: PERFORMANCE on humanoid gets UPPER when supported.
        if (data.purpose() == AnimationData.Purpose.PERFORMANCE && body == DefaultBodyPart.FULL
                && !quadruped && data.controlledBones() != null
                && data.controlledBones().stream().noneMatch(PoseScope::isLeg)) {
            body = DefaultBodyPart.UPPER;
        }
        ClockDrive clock = data.purpose() == AnimationData.Purpose.LOCOMOTION
                ? ClockDrive.DISTANCE : ClockDrive.TIME;
        boolean loop = data.purpose() != null && data.purpose().defaultLoop();
        Set<ActorType> types;
        String topology;
        if (quadruped) {
            types = EnumSet.of(ActorType.COW, ActorType.SHEEP, ActorType.CUSTOM);
            topology = QuadrupedRig.DEFINITION.id();
        } else {
            types = EnumSet.of(ActorType.PLAYER, ActorType.VILLAGER, ActorType.ZOMBIE, ActorType.SKELETON);
            topology = HumanoidRig.DEFINITION.id();
        }
        return new ActorPresetCapability(
                id,
                data.getName(),
                category,
                status,
                types,
                topology,
                body,
                PoseLayer.BlendMode.OVERRIDE,
                loop,
                clock,
                Set.copyOf(data.controlledBones())
        );
    }

    static DefaultBodyPart inferBodyPart(Set<String> bones) {
        if (bones == null || bones.isEmpty()) return DefaultBodyPart.FULL;
        boolean anyLeg = bones.stream().anyMatch(PoseScope::isLeg);
        boolean anyArm = bones.stream().anyMatch(b ->
                HumanoidRig.LEFT_ARM.equals(b) || HumanoidRig.RIGHT_ARM.equals(b)
                        || "left_forearm".equals(b) || "right_forearm".equals(b)
                        || "left_front_leg".equals(b) || "right_front_leg".equals(b));
        boolean headOnly = bones.size() == 1 && (HumanoidRig.HEAD.equals(bones.iterator().next())
                || "head".equals(bones.iterator().next()));
        if (headOnly) return DefaultBodyPart.HEAD;
        if (!anyLeg && bones.size() == 1 && bones.contains(HumanoidRig.RIGHT_ARM))
            return DefaultBodyPart.CUSTOM;
        if (!anyLeg && (anyArm || bones.contains(HumanoidRig.BODY) || bones.contains(HumanoidRig.HEAD)))
            return DefaultBodyPart.UPPER;
        if (anyLeg && !anyArm && !bones.contains(HumanoidRig.HEAD))
            return DefaultBodyPart.LOWER;
        if (anyLeg && anyArm) return DefaultBodyPart.FULL;
        return DefaultBodyPart.CUSTOM;
    }

    public boolean exposedInSpawnPicker() {
        return status != Status.UNSUPPORTED
                && !ActorPresetCategory.STATIC_POSE_IDS.contains(id.toLowerCase(Locale.ROOT));
    }
}
