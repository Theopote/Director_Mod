package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.actor.ActorTrackOwnership;
import com.director.actor.runtime.ActorRehearsalFrame;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import java.util.*;
import imgui.ImGui;
import net.minecraft.client.resource.language.I18n;

import java.util.function.LongSupplier;

/** Session-local draft; the actor pass reads the clock without advancing the timeline. */
public final class SoloRehearsal extends RehearsalSession {
    private static RehearsalSession active;
    private static boolean drawn;
    private final TimelineTrack track;
    private final UUID actor;
    private final AnimationAsset motion;
    private final SoloStaging.Plan plan;
    private final SoloStaging.Timing timing;
    private final ActorCrowd.Gaze gaze;
    private final boolean atStops;
    private final List<ActorRouteClip> routes;
    private final List<EntityLookAtClip> looks;
    private final long trackRevision;

    SoloRehearsal(TimelineModel model,UUID actor,AnimationAsset motion,float rate,
                  SoloStaging.Timing timing,ActorCrowd.Gaze gaze,boolean atStops,LongSupplier clock) {
        super(model,clock);
        this.actor=actor;
        this.motion=motion;
        this.gaze=gaze;
        this.atStops=atStops;
        this.timing=timing;
        track=ActorAnimationAssetEditing.resolveActorTrack(model,actor);
        var payload=track.getActorTrackPayload();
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
        trackRevision=payload.samplingRevision();
        schedule(track,motion,0,plan.speed(),plan.start());
    }

    @Override ActorRehearsalFrame.Layer historicalLayer(TimelineTrack owner,float time) {
        if (owner!=track) return null;
        var draft=time<plan.start() || time>plan.end() ? null :
                new Draft(motion.rig(),sampleMotion(motion,time-plan.start(),plan.speed()));
        return new ActorRehearsalFrame.Layer(routes,looks,List.of(),draft);
    }

    float duration() { return plan.end()-plan.start(); }
    ActorRehearsalFrame sample(ActorTimelineSource source) {
        if (!valid(source)
                || track.isLocked() || track.isMuted() || track.getActorTrackPayload()==null
                || !track.getActorTrackPayload().isEnabled() || !actor.equals(track.getActorTrackPayload().getActorId())
                || track.getActorTrackPayload().samplingRevision()!=trackRevision) return null;
        var bound=ActorRegistryManager.getInstance().getActor(actor).orElse(null);
        if (bound==null || !ActorRigCompatibility.acceptsForPlayback(bound,motion.rig())) return null;
        float cursor=sampleSeconds();
        float time=Math.min(plan.start()+cursor,plan.end());
        if (ActorTrackOwnership.resolveOwnerTrack(model.getTracks(),actor,time)!=track) return null;
        var pose=sampleMotion(motion,cursor,plan.speed());
        return staged(time,Map.of(track,new ActorRehearsalFrame.Layer(routes,looks,List.of(),new Draft(motion.rig(),pose))));
    }

    public static com.director.timeline.playback.camera.CameraSample rehearsalCamera(com.director.timeline.actor.ActorTimelineSource source, com.director.timeline.playback.camera.CameraSample base) {
        return active!=null && active.valid(source) ? active.camera(base) : base;
    }

    public static ActorRehearsalFrame frame(ActorTimelineSource source) {
        if (active==null) return null;
        var result=active.sample(source);
        if (result==null) stop();
        return result;
    }

    static float ensembleCursor(TimelineModel model) {
        return active instanceof EnsembleRehearsal group && group.cast instanceof EnsembleRehearsal.Custom
                && group.valid(model) ? group.seconds() : -1;
    }

    public static void stop() { active=null; }
    public static void beginPass() { drawn=false; }
    public static void endPass() { if (!drawn) stop(); }

    private static String label(String key) { return I18n.translate("gui.director.actor.assets."+key); }

    static boolean draw(TimelineModel model,UUID actor,AnimationAsset asset,float speed,SoloStagingPanel staging,
                        boolean readOnly) {
        drawn=true;
        if (active!=null && (!(active instanceof SoloRehearsal solo) || readOnly || !staging.valid() || solo.model!=model || !solo.actor.equals(actor)
                || solo.motion!=asset || !Objects.equals(solo.gaze,staging.gaze())
                || solo.atStops!=staging.atStops() || solo.plan.speed()!=speed
                || solo.timing!=staging.timing() || solo.playhead!=model.getCurrentTime()
                || solo.revision!=model.getEditRevision() || solo.track.getActorTrackPayload()==null
                || solo.trackRevision!=solo.track.getActorTrackPayload().samplingRevision())) stop();
        return controls(readOnly || !staging.valid(),()->new SoloRehearsal(model,actor,asset,speed,
                staging.timing(),staging.gaze(),staging.atStops(),System::nanoTime));
    }

    static void ensemble(TimelineModel model,EnsembleRehearsal.Cast cast,boolean disabled) {
        drawn=true;
        if (!(active instanceof EnsembleRehearsal group) || disabled || !group.valid(model)
                || !group.cast.equals(cast)) stop();
        try {
            controls(disabled,()->{
                if (cast instanceof EnsembleRehearsal.Crowd crowd && crowd.formation()!=null)
                    CrowdFormationPanel.confirm(crowd.batch(),crowd.parts(),crowd.formation());
                return new EnsembleRehearsal(model,cast,System::nanoTime);
            });
        } catch (IllegalArgumentException conflict) {
            ImGui.textWrapped(conflict.getMessage());
        }
    }

    private static boolean controls(boolean disabled,java.util.function.Supplier<RehearsalSession> factory) {
        if (active==null) {
            ImGui.beginDisabled(disabled);
            boolean start=ImGui.button(label("rehearse"),-1,0);
            ImGui.endDisabled();
            if (start) {
                var next=factory.get();
                ActorAnimationTryOnSession.getInstance().stop();
                active=next;
            }
        }
        if (active==null) return false;
        var session=active;
        int action=ActorAssetNavigation.row("rehearsalControls",-1,new String[]{
                label(session.paused?"sequence_play":"sequence_pause"),label("rehearse_restart"),label("rehearse_stop")});
        if (action==0) session.seek(session.seconds(),!session.paused);
        if (action==1) session.restart();
        if (action==2) { stop(); return false; }
        float[] cursor={session.seconds()};
        ImGui.setNextItemWidth(-1);
        if (ImGui.sliderFloat("##sceneCursor",cursor,0,session.duration(),"%.2f s",imgui.flag.ImGuiSliderFlags.AlwaysClamp))
            session.seek(cursor[0],true);
        ImGui.textWrapped(label("rehearse_hint"));
        return true;
    }
}
