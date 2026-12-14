package com.director.actor.animation;

import com.director.actor.rig.AnimationPoseResult;
import com.director.actor.rig.PoseMask;

/** Absolute-time sampling for built-in and registered Pose animations. */
public final class AnimationDataSampler {
    private AnimationDataSampler() {}

    /** Adapt fixed-field actions to the shared compositor without inventing TRS channels. */
    public static com.director.actor.rig.skeleton.RigPose sampleRig(String id,
            com.director.actor.rig.skeleton.RigDefinition rig, float time, boolean loop, float speed) {
        if (id == null || id.isBlank() || !com.director.actor.rig.ActorRigCompatibility.acceptsBuiltin(rig, id)) return null;
        var data = AnimationLibrary.getInstance().get(id).orElse(null);
        if (data == null) return null;
        double localTime = normalizeTime(time * playbackRate(speed), data.getDuration(), loop);
        return com.director.actor.rig.skeleton.LegacyHumanoidPoseAdapter.rotations(
                data.sampleAt((float) localTime), rig, data.controlledBones());
    }

    public static AnimationPoseResult sample(String id, float localTime, boolean loop, float speed) {
        if (id == null || id.isBlank()) return null;
        var data = AnimationLibrary.getInstance().get(id).orElse(null);
        if (data == null) return null;
        return sample(data, localTime, loop, speed);
    }

    private static AnimationPoseResult sample(AnimationData data, float localTime, boolean loop, float speed) {
        return sampleAt(data, normalizeTime((double) localTime * playbackRate(speed), data.getDuration(), loop));
    }

    static double playbackRate(float speed) {
        return Float.isFinite(speed) ? Math.max(.01d, speed) : 1d;
    }

    static double normalizeTime(double time, float duration, boolean loop) {
        if (!Double.isFinite(time) || time <= 0 || !Float.isFinite(duration) || duration <= 0) return 0;
        return loop ? time % duration : Math.min(time, duration);
    }

    static AnimationPoseResult sampleAt(AnimationData data, double time) {
        // sampleAt already returns independent poses for interpolated and boundary samples.
        return new AnimationPoseResult(data.sampleAt((float) time), PoseMask.forBones(data.controlledBones()));
    }
}
