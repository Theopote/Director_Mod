package com.director.ui.actor.pose;

import com.director.actor.rig.skeleton.*;
import com.director.actor.runtime.*;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.model.*;
import com.director.timeline.playback.TimelineSamplingContext;

import java.util.function.LongSupplier;

abstract class RehearsalSession {
    final TimelineModel model;
    final float playhead;
    final long revision,context;
    private final LongSupplier clock;
    private long epoch;
    private float position;
    boolean paused;

    RehearsalSession(TimelineModel model,LongSupplier clock) {
        ActorMotionDrop.requireEditable(model);
        this.model=model;
        this.clock=clock;
        playhead=model.getCurrentTime();
        revision=model.getEditRevision();
        context=model.getActorEditContextRevision();
        epoch=clock.getAsLong();
    }

    abstract float duration();
    abstract ActorRehearsalFrame sample(ActorTimelineSource source);

    boolean valid(ActorTimelineSource source) {
        return source==model && TimelineSamplingContext.current().isPreview()
                && !model.isPlaying() && !model.isScrubbing() && model.getCurrentTime()==playhead
                && model.getEditRevision()==revision && model.getActorEditContextRevision()==context;
    }

    float seconds() {
        if (paused) return position;
        return (float)((position+Math.max(0L,clock.getAsLong()-epoch)*1e-9)%duration());
    }
    void seek(float value,boolean pause) {
        if (!Float.isFinite(value)) return;
        position=Math.clamp(value,0,duration());
        epoch=clock.getAsLong();
        paused=pause;
    }

    record Draft(RigDefinition rig,RigPose authoredPose,PoseBlendSettings settings,float envelope)
            implements ActorAnimationDraftView {
        Draft(RigDefinition rig,RigPose authoredPose) { this(rig,authoredPose,PoseBlendSettings.DEFAULT,1); }
    }

}
