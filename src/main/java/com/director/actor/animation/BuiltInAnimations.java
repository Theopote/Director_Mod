package com.director.actor.animation;

import com.director.actor.action.ActorActionType;
import com.director.actor.rig.ActorRigProfile;
import com.director.actor.rig.HumanoidRigProfile;
import com.director.actor.rig.Pose;
import com.director.actor.rig.QuadrupedRigProfile;

import java.util.List;
import java.util.Set;
import com.director.actor.rig.skeleton.HumanoidRig;

/** Minimal built-in content that makes EntityAnimationClip usable without external loaders. */
final class BuiltInAnimations {
    private BuiltInAnimations() {}

    static void registerInto(AnimationLibrary library) {
        library.register(animation("idle", "Idle", 1f, AnimationData.Purpose.STATIC_POSE, AnimationData.POSE_BONES, pose(), pose()));
        library.register(animation("walk", "Walk", 1f, AnimationData.Purpose.LOCOMOTION, Set.of(HumanoidRig.LEFT_ARM, HumanoidRig.RIGHT_ARM, HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG),
            pose(), pose(0.65f, -0.65f, -0.65f, 0.65f), pose(),
            pose(-0.65f, 0.65f, 0.65f, -0.65f), pose()));

        var humanoid = new HumanoidRigProfile();
        var quadruped = new QuadrupedRigProfile();
        registerAction(library, humanoid, ActorActionType.RUN, "Run",
                (float) (2 * Math.PI) / humanoid.locomotionFrequency(ActorActionType.RUN, 1f),
                AnimationData.Purpose.LOCOMOTION, Set.of(HumanoidRig.BODY, HumanoidRig.LEFT_ARM,
                        HumanoidRig.RIGHT_ARM, HumanoidRig.LEFT_LEG, HumanoidRig.RIGHT_LEG));
        registerAction(library, humanoid, ActorActionType.DANCE, "Dance",
                (float) Math.PI, AnimationData.Purpose.PERFORMANCE, AnimationData.POSE_BONES);
        registerAction(library, humanoid, ActorActionType.CELEBRATE, "Celebrate",
                (float) Math.PI / 4f, AnimationData.Purpose.PERFORMANCE,
                Set.of(HumanoidRig.BODY, HumanoidRig.LEFT_ARM, HumanoidRig.RIGHT_ARM));
        registerAction(library, humanoid, ActorActionType.SIT, "Sit", 1f,
                AnimationData.Purpose.STATIC_POSE, AnimationData.POSE_BONES);
        registerAction(library, humanoid, ActorActionType.MEDITATE, "Meditate", 1f,
                AnimationData.Purpose.STATIC_POSE, AnimationData.POSE_BONES);
        Set<String> upperBody = Set.of(HumanoidRig.BODY, HumanoidRig.LEFT_ARM, HumanoidRig.RIGHT_ARM);
        registerAction(library, humanoid, ActorActionType.CARRY, "Carry", 1f,
                AnimationData.Purpose.PERFORMANCE, upperBody);
        registerAction(library, humanoid, ActorActionType.THROW_PREPARE, "Throw Prepare", 1f,
                AnimationData.Purpose.PERFORMANCE, upperBody);
        Set<String> headAndBody = Set.of(HumanoidRig.HEAD, HumanoidRig.BODY);
        registerAction(library, quadruped, ActorActionType.GRAZE, "Graze", 1f,
                AnimationData.Purpose.PERFORMANCE, headAndBody);
        registerAction(library, quadruped, ActorActionType.ROAR, "Roar", (float) Math.PI / 2f,
                AnimationData.Purpose.PERFORMANCE, headAndBody);

        Pose waveStart = pose();
        waveStart.rightArmPitch = -1.2f;
        Pose waveOut = waveStart.copy();
        waveOut.bodyRoll = 0.08f;
        Pose waveBack = waveStart.copy();
        waveBack.bodyRoll = -0.08f;
        library.register(animation("wave", "Wave", 1.2f, AnimationData.Purpose.PERFORMANCE, Set.of(HumanoidRig.BODY, HumanoidRig.RIGHT_ARM), waveStart, waveOut, waveBack, waveStart));

        Pose attackStart = pose();
        Pose attackHit = pose();
        attackHit.rightArmPitch = -1.7f;
        library.register(animation("attack", "Attack", 0.55f, AnimationData.Purpose.PERFORMANCE, Set.of(HumanoidRig.RIGHT_ARM), attackStart, attackHit, attackStart));

        Pose pointPose = pose();
        pointPose.rightArmPitch = -1.45f;
        pointPose.headPitch = -0.1f;
        library.register(animation("point", "Point", 1.0f, AnimationData.Purpose.PERFORMANCE,
                Set.of(HumanoidRig.HEAD, HumanoidRig.RIGHT_ARM), pose(), pointPose, pointPose, pose()));

        Pose nodDown = pose();
        nodDown.headPitch = 0.45f;
        Pose nodUp = pose();
        nodUp.headPitch = -0.15f;
        library.register(animation("nod", "Nod", 0.9f, AnimationData.Purpose.PERFORMANCE,
                Set.of(HumanoidRig.HEAD), pose(), nodDown, nodUp, nodDown, pose()));

        Pose shakeLeft = pose();
        shakeLeft.headYaw = 0.55f;
        Pose shakeRight = pose();
        shakeRight.headYaw = -0.55f;
        library.register(animation("shake_head", "Shake Head", 1.0f, AnimationData.Purpose.PERFORMANCE,
                Set.of(HumanoidRig.HEAD), pose(), shakeLeft, shakeRight, shakeLeft, pose()));

        Pose bowMid = pose();
        bowMid.bodyPitch = 0.65f;
        bowMid.headPitch = 0.35f;
        bowMid.leftArmPitch = 0.25f;
        bowMid.rightArmPitch = 0.25f;
        library.register(animation("bow", "Bow", 1.4f, AnimationData.Purpose.PERFORMANCE,
                Set.of(HumanoidRig.HEAD, HumanoidRig.BODY, HumanoidRig.LEFT_ARM, HumanoidRig.RIGHT_ARM),
                pose(), bowMid, bowMid, pose()));

        Pose jumpCrouch = pose();
        jumpCrouch.leftLegPitch = 0.35f;
        jumpCrouch.rightLegPitch = -0.35f;
        jumpCrouch.leftArmPitch = 0.45f;
        jumpCrouch.rightArmPitch = 0.45f;
        Pose jumpApex = pose();
        jumpApex.leftArmPitch = -2.2f;
        jumpApex.rightArmPitch = -2.2f;
        jumpApex.leftLegPitch = -0.3f;
        jumpApex.rightLegPitch = 0.3f;
        library.register(animation("jump", "Jump", 0.8f, AnimationData.Purpose.PERFORMANCE,
                AnimationData.POSE_BONES, pose(), jumpCrouch, jumpApex, pose()));

        Pose cheerUp = pose();
        cheerUp.leftArmPitch = -2.6f;
        cheerUp.rightArmPitch = -2.6f;
        cheerUp.headPitch = -0.25f;
        Pose cheerSway = cheerUp.copy();
        cheerSway.bodyRoll = 0.12f;
        Pose cheerSwayOther = cheerUp.copy();
        cheerSwayOther.bodyRoll = -0.12f;
        library.register(animation("cheer", "Cheer", 1.2f, AnimationData.Purpose.PERFORMANCE,
                Set.of(HumanoidRig.HEAD, HumanoidRig.BODY, HumanoidRig.LEFT_ARM, HumanoidRig.RIGHT_ARM),
                pose(), cheerSway, cheerSwayOther, cheerSway, pose()));

        PerformanceMotions.register(library);

        Pose holdItem = pose();
        holdItem.rightArmPitch = -0.65f;
        library.register(animation("hold_item_idle", "Hold Item Idle", 1.0f, AnimationData.Purpose.STATIC_POSE,
                Set.of(HumanoidRig.RIGHT_ARM), holdItem, holdItem));
    }

    private static void registerAction(AnimationLibrary library, ActorRigProfile profile, ActorActionType action,
                                       String name, float duration, AnimationData.Purpose purpose, Set<String> bones) {
        Pose[] poses = new Pose[25];
        for (int i = 0; i < poses.length; i++) {
            poses[i] = profile.buildPose(action, 1f, duration * i / (poses.length - 1)).pose;
        }
        library.register(animation(action.name().toLowerCase(java.util.Locale.ROOT),
                name, duration, purpose, bones, poses));
    }

    static AnimationData animation(String id, String name, float duration, AnimationData.Purpose purpose, Set<String> bones, Pose... poses) {
        java.util.ArrayList<AnimationKeyframe> frames = new java.util.ArrayList<>();
        for (int i = 0; i < poses.length; i++) {
            float time = poses.length == 1 ? 0f : duration * i / (poses.length - 1f);
            frames.add(new AnimationKeyframe(time, poses[i]));
        }
        return new AnimationData(id, name, duration, List.copyOf(frames), AnimationData.AnimationSource.BUILT_IN, bones, purpose);
    }

    private static Pose pose() { return new Pose(); }

    private static Pose pose(float leftArm, float rightArm, float leftLeg, float rightLeg) {
        Pose pose = new Pose();
        pose.leftArmPitch = leftArm;
        pose.rightArmPitch = rightArm;
        pose.leftLegPitch = leftLeg;
        pose.rightLegPitch = rightLeg;
        return pose;
    }
}
