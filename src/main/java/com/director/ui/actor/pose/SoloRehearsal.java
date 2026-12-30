package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.rig.skeleton.*;
import com.director.actor.runtime.*;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.actor.ActorTrackOwnership;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.timeline.playback.TimelineSamplingContext;
import imgui.ImGui;
import net.minecraft.client.resource.language.I18n;

import java.util.*;
import java.util.function.LongSupplier;

/** Session-local draft; the actor pass reads the clock without advancing the timeline. */
public final class SoloRehearsal {
    private static SoloRehearsal active;
    private static boolean drawn;
    private final TimelineModel model;
    private final TimelineTrack track;
    private final UUID actor;
    private final AnimationAsset motion;
    private final SoloStaging.Plan plan;
    private final SoloStaging.Timing timing;
    private final ActorCrowd.Gaze gaze;
    private final boolean atStops;
    private final List<ActorRouteClip> routes;
    private final List<EntityLookAtClip> looks;
    private final LongSupplier clock;
    private final long revision,context,trackRevision;
    private final float playhead;
    private long epoch;
    private float position;
    private boolean paused;

    SoloRehearsal(TimelineModel model,UUID actor,AnimationAsset motion,float rate,
                  SoloStaging.Timing timing,ActorCrowd.Gaze gaze,boolean atStops,LongSupplier clock) {
        ActorMotionDrop.requireEditable(model);
        this.model=model;
        this.actor=actor;
        this.motion=motion;
        this.gaze=gaze;
        this.atStops=atStops;
        this.clock=clock;
        this.timing=timing;
        track=ActorAnimationAssetEditing.resolveActorTrack(model,actor);
        var payload=track.getActorTrackPayload();
        playhead=model.getCurrentTime();
        plan=SoloStaging.plan(payload,playhead,motion.duration(),rate,timing);
        ActorMotionDrop.validateTrack(model,track,payload,actor,plan.start(),plan.end(),null);
        var segments=SequenceRoutes.build(payload,plan,motion.recipe());
        var clips=new ArrayList<ActorRouteClip>();
        for (int i=0;i<segments.size();i++) clips.add(segments.get(i).clip(i+1));
        routes=List.copyOf(clips);
        if (gaze==null) looks=List.of();
        else {
            var part=new ActorCrowd.Part(track,payload,actor,motion.name(),motion.rig(),motion.recipe(),
                    plan.start(),plan.end(),plan.speed());
            var windows=SequenceRoutes.gazeWindows(part,segments,atStops);
            gaze.validateTarget(model,windows);
            windows.forEach(gaze::checkMember);
            looks=windows.stream().map(gaze::create).toList();
        }
        revision=model.getEditRevision();
        context=model.getActorEditContextRevision();
        trackRevision=payload.samplingRevision();
        epoch=clock.getAsLong();
    }

    float duration() { return plan.end()-plan.start(); }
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

    private record Draft(RigDefinition rig,RigPose authoredPose) implements ActorAnimationDraftView {
        public PoseBlendSettings settings() { return PoseBlendSettings.DEFAULT; }
        public float envelope() { return 1; }
    }

    ActorRehearsalFrame sample(ActorTimelineSource source) {
        if (source!=model || !TimelineSamplingContext.current().isPreview()
                || model.isPlaying() || model.isScrubbing() || model.getCurrentTime()!=playhead
                || model.getEditRevision()!=revision || model.getActorEditContextRevision()!=context
                || track.isLocked() || track.isMuted() || track.getActorTrackPayload()==null
                || !track.getActorTrackPayload().isEnabled() || !actor.equals(track.getActorTrackPayload().getActorId())
                || track.getActorTrackPayload().samplingRevision()!=trackRevision) return null;
        var bound=ActorRegistryManager.getInstance().getActor(actor).orElse(null);
        if (bound==null || !ActorRigCompatibility.acceptsForPlayback(bound,motion.rig())) return null;
        float cursor=seconds();
        float time=Math.min(plan.start()+cursor,plan.end());
        if (ActorTrackOwnership.resolveOwnerTrack(model.getTracks(),actor,time)!=track) return null;
        var pose=motion.sampleScaled(cursor,plan.speed(),AnimationLoopMode.ONCE);
        return new ActorRehearsalFrame(track,time,routes,looks,new Draft(motion.rig(),pose));
    }

    public static ActorRehearsalFrame frame(ActorTimelineSource source) {
        if (active==null) return null;
        var result=active.sample(source);
        if (result==null) stop();
        return result;
    }

    public static void stop() { active=null; }
    public static void beginPass() { drawn=false; }
    public static void endPass() { if (!drawn) stop(); }

    private static String label(String key) { return I18n.translate("gui.director.actor.assets."+key); }

    static boolean draw(TimelineModel model,UUID actor,AnimationAsset asset,float speed,SoloStagingPanel staging,
                        boolean readOnly) {
        drawn=true;
        if (active!=null && (readOnly || !staging.valid() || active.model!=model || !active.actor.equals(actor)
                || active.motion!=asset || !Objects.equals(active.gaze,staging.gaze())
                || active.atStops!=staging.atStops() || active.plan.speed()!=speed
                || active.timing!=staging.timing() || active.playhead!=model.getCurrentTime()
                || active.revision!=model.getEditRevision() || active.track.getActorTrackPayload()==null
                || active.trackRevision!=active.track.getActorTrackPayload().samplingRevision())) stop();
        if (active==null) {
            ImGui.beginDisabled(readOnly || !staging.valid());
            boolean start=ImGui.button(label("rehearse"),-1,0);
            ImGui.endDisabled();
            if (start) {
                ActorAnimationTryOnSession.getInstance().stop();
                active=new SoloRehearsal(model,actor,asset,speed,staging.timing(),staging.gaze(),
                        staging.atStops(),System::nanoTime);
            }
        }
        if (active==null) return false;
        var session=active;
        if (ImGui.button(label(session.paused?"sequence_play":"sequence_pause")+"##scene"))
            session.seek(session.seconds(),!session.paused);
        ImGui.sameLine();
        if (ImGui.button(label("rehearse_restart"))) session.seek(0,false);
        ImGui.sameLine();
        if (ImGui.button(label("rehearse_stop"))) { stop(); return false; }
        float[] cursor={session.seconds()};
        ImGui.setNextItemWidth(-1);
        if (ImGui.sliderFloat("##sceneCursor",cursor,0,session.duration(),"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp))
            session.seek(cursor[0],true);
        ImGui.textWrapped(label("rehearse_hint"));
        return true;
    }
}
