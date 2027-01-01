package com.director.ui.actor.pose;

import com.director.actor.rig.skeleton.*;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationLoopMode;
import java.util.IdentityHashMap;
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
    private final boolean eagerCopy;
    private long epoch;
    private float position;
    boolean paused;
    // A session has a fixed cast. Reuse one slot per asset while the slider moves.
    private static final class HeldPose {
        long revision;
        float time;
        RigPose pose;
    }
    private final IdentityHashMap<AnimationAsset,HeldPose> held=new IdentityHashMap<>();

    final RigPose sampleMotion(AnimationAsset asset,float elapsed,float speed) {
        var metrics=ActorPerformanceMetrics.get();
        if (!paused) {
            if (metrics.isEnabled()) metrics.rehearsalSamples.incrementAndGet();
            return asset.sampleScaled(elapsed,speed,AnimationLoopMode.ONCE);
        }
        float time=asset.normalizeScaledTime(elapsed,speed,AnimationLoopMode.ONCE);
        var entry=held.get(asset);
        if (entry==null) {
            entry=new HeldPose();
            held.put(asset,entry);
        }
        if (entry.pose==null || entry.revision!=asset.revision() || entry.time!=time) {
            entry.pose=asset.sample(time,AnimationLoopMode.ONCE);
            entry.revision=asset.revision();
            entry.time=time;
            if (metrics.isEnabled()) metrics.rehearsalSamples.incrementAndGet();
        } else if (metrics.isEnabled()) {
            metrics.rehearsalHits.incrementAndGet();
        }
        // Avoid cloning three buffers for every actor at each intermediate slider position.
        return eagerCopy ? entry.pose.copy() : entry.pose.copyOnWrite();
    }

    RehearsalSession(TimelineModel model,LongSupplier clock) {
        this(model,clock,false);
    }

    RehearsalSession(TimelineModel model,LongSupplier clock,boolean eagerCopy) {
        ActorMotionDrop.requireEditable(model);
        this.eagerCopy=eagerCopy;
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
        float next=Math.clamp(value,0,duration());
        if (!pause) held.clear();
        position=next;
        epoch=clock.getAsLong();
        paused=pause;
    }

    record Draft(RigDefinition rig,RigPose authoredPose,PoseBlendSettings settings,float envelope)
            implements ActorAnimationDraftView {
        Draft(RigDefinition rig,RigPose authoredPose) { this(rig,authoredPose,PoseBlendSettings.DEFAULT,1); }
    }

}
