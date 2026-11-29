package com.director.actor.runtime;

/** Per-shot joint limits. Disabled defaults preserve existing projects. Angles are degrees. */
public record ActorGazeSettings(boolean limited, float maxYaw, float maxPitch, float bodyShare) {
    public static final ActorGazeSettings DEFAULT=new ActorGazeSettings(false,80,60,0);
    public ActorGazeSettings {
        if (!Float.isFinite(maxYaw) || maxYaw<=0 || maxYaw>180 || !Float.isFinite(maxPitch)
                || maxPitch<=0 || maxPitch>90 || !Float.isFinite(bodyShare) || bodyShare<0 || bodyShare>1)
            throw new IllegalArgumentException("Invalid gaze limits");
    }
}
