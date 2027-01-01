package com.director.ui.actor.pose;

import com.director.actor.rig.skeleton.*;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationLoopMode;
import java.util.IdentityHashMap;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.entity.ActorEventSources.Occurrence;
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

    private final java.util.List<ActorRehearsalFrame.Cue> schedule=new java.util.ArrayList<>();
    private final java.util.List<ActorRehearsalFrame.Cue> shakes=new java.util.ArrayList<>();
    private float sampledCursor;
    final CameraSample camera(CameraSample base) {
        if (shakes.isEmpty()) return base;
        var active=new java.util.LinkedHashMap<TimelineTrack,Occurrence>();
        for (var cue:shakes) {
            float age=sampledCursor-cue.time();
            float duration=cue.action().params().get("duration") instanceof Number n ? n.floatValue() : .35f;
            if (age<0 || age>duration || cue.track().isMuted()) continue;
            var old=active.get(cue.track());
            if (old==null || old.time()<=cue.time())
                active.put(cue.track(),new Occurrence("preview",cue.time(),cue.action()));
        }
        return ActorCameraShakeSampler.apply(base,sampledCursor,active.values());
    }
    private double previous=-1;
    private double elapsed() {
        return position+Math.max(0L,clock.getAsLong()-epoch)*1e-9;
    }

    private final java.util.Map<TimelineTrack,com.director.actor.prop.ActorPropTimelineSampler.Preview> props=
            new IdentityHashMap<>();

    final void excludeReplacedProps(TimelineTrack track,ActorRehearsalFrame.Layer layer) {
        if (!layer.excluded().isEmpty())
            props.computeIfAbsent(track,key->new com.director.actor.prop.ActorPropTimelineSampler.Preview())
                    .exclude(layer.excluded());
    }

    ActorRehearsalFrame.Layer historicalLayer(TimelineTrack track,float time) { return null; }

    final void schedule(TimelineTrack track,AnimationAsset motion,float offset,float speed,float start) {
        for (var marker:motion.markers()) {
            var action=marker.resolvedAction();
            if (action==null) continue;
            switch (action.type()) {
                case ATTACH_PROP, DETACH_PROP, SWITCH_PROP, THROW_PROP ->
                    props.computeIfAbsent(track,key->new com.director.actor.prop.ActorPropTimelineSampler.Preview())
                            .add(start+marker.time()/speed,action);
                case CAMERA_SHAKE ->
                    shakes.add(new ActorRehearsalFrame.Cue(track,offset+marker.time()/speed,action));
                case PLAY_SOUND, SPAWN_PARTICLE ->
                    schedule.add(new ActorRehearsalFrame.Cue(track,offset+marker.time()/speed,action));
                default -> { }
            }
        }
        schedule.sort(java.util.Comparator.comparingDouble(ActorRehearsalFrame.Cue::time));
    }

    final ActorRehearsalFrame staged(float time,java.util.Map<TimelineTrack,ActorRehearsalFrame.Layer> layers) {
        if (paused || schedule.isEmpty()) return new ActorRehearsalFrame(time,layers,java.util.List.of(),props,this::historicalLayer);
        double now=sampleElapsed;
        double length=duration(), base=Math.floor(now/length)*length;
        var due=new java.util.ArrayList<ActorRehearsalFrame.Cue>();
        // Retain at most one cycle after a stall. Process the old tail before the new head.
        double from=Math.max(previous,now-length);
        for (double cycle : new double[]{base-length,base}) {
            if (cycle<0 || cycle+length<=from) continue;
            for (var cue:schedule) {
                double at=cycle+cue.time();
                if (at>from && at<=now && layers.containsKey(cue.track())) due.add(cue);
            }
        }
        previous=now;
        return new ActorRehearsalFrame(time,layers,java.util.List.copyOf(due),props,this::historicalLayer);
    }

    private double sampleElapsed;
    final float sampleSeconds() {
        if (paused) sampledCursor=position;
        else {
            sampleElapsed=elapsed();
            sampledCursor=(float)(sampleElapsed%duration());
        }
        return sampledCursor;
    }

    float seconds() {
        if (paused) return position;
        return (float)((position+Math.max(0L,clock.getAsLong()-epoch)*1e-9)%duration());
    }
    void restart() {
        seek(0,false);
        previous=-1;
    }

    void seek(float value,boolean pause) {
        if (!Float.isFinite(value)) return;
        float next=Math.clamp(value,0,duration());
        if (!pause) held.clear();
        previous=!pause && next==0 && !paused ? -1 : next;
        position=next;
        epoch=clock.getAsLong();
        paused=pause;
    }

    record Draft(RigDefinition rig,RigPose authoredPose,PoseBlendSettings settings,float envelope)
            implements ActorAnimationDraftView {
        Draft(RigDefinition rig,RigPose authoredPose) { this(rig,authoredPose,PoseBlendSettings.DEFAULT,1); }
    }

}
