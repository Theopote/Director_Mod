package com.director.actor.animation;

import com.director.actor.ActorType;
import com.director.actor.rig.skeleton.HumanoidRig;
import com.director.actor.rig.skeleton.PoseLayer;
import com.director.actor.rig.skeleton.PoseScope;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Inventory row for a built-in or known preset — used by D.2 catalog UI and reports.
 * Does not mutate libraries; reflects current registration state.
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

    /** Snapshot of currently registered built-ins that are safe to list in spawn pickers. */
    public static List<ActorPresetCapability> inventory() {
        var lib = AnimationLibrary.getInstance();
        return lib.getAllAnimations().stream()
                .map(ActorPresetCapability::from)
                .filter(c -> c.status() != Status.UNSUPPORTED)
                .toList();
    }

    public static ActorPresetCapability from(AnimationData data) {
        String id = data.getId();
        var category = ActorPresetCategory.of(id, data.purpose(), false);
        boolean staticPose = data.purpose() == AnimationData.Purpose.STATIC_POSE;
        Status status = staticPose ? Status.PARTIAL : Status.COMPLETE;
        // Static poses stay in gallery; spawn preset picker filters them via purpose.
        DefaultBodyPart body = inferBodyPart(data.controlledBones());
        ClockDrive clock = data.purpose() == AnimationData.Purpose.LOCOMOTION
                ? ClockDrive.DISTANCE : ClockDrive.TIME;
        boolean loop = data.purpose() != null && data.purpose().defaultLoop();
        Set<ActorType> types = EnumSet.of(ActorType.PLAYER);
        if ("graze".equals(id) || "roar".equals(id)) {
            types = EnumSet.of(ActorType.CUSTOM);
            status = Status.PARTIAL;
        }
        return new ActorPresetCapability(
                id,
                data.getName(),
                category,
                status,
                types,
                HumanoidRig.DEFINITION.id(),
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
                        || "left_forearm".equals(b) || "right_forearm".equals(b));
        boolean headOnly = bones.size() == 1 && HumanoidRig.HEAD.equals(bones.iterator().next());
        if (headOnly) return DefaultBodyPart.HEAD;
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
