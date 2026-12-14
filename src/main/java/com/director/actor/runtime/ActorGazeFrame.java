package com.director.actor.runtime;

import com.director.actor.rig.skeleton.RigPose;
import org.joml.Vector3f;

/** Owns the pre-gaze pose; repeated paused solves never feed their output into their input. */
final class ActorGazeFrame {
    private RigPose animation;
    void capture(RigPose pose) { animation = pose == null ? null : pose.copy(); }
    boolean hasPose() { return animation != null; }
    RigPose pose() { return animation == null ? null : animation.copy(); }
    ActorWorldPoseEvaluator.Result solve(Vector3f position, Vector3f rotation, Vector3f scale,
                                         boolean player, boolean livingAxes, Vector3f target, float strength) {
        return solve(position,rotation,scale,player,livingAxes,target,strength,ActorGazeSettings.DEFAULT);
    }
    ActorWorldPoseEvaluator.Result solve(Vector3f position, Vector3f rotation, Vector3f scale,
                                         boolean player, boolean livingAxes, Vector3f target, float strength,ActorGazeSettings settings) {
        if (animation == null) return null;
        return ActorWorldPoseEvaluator.evaluate(animation,position,rotation,scale,player,livingAxes,target,strength,settings);
    }
}
