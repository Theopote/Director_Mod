package com.director.ui.actor.pose;

import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.timeline.model.*;
import com.director.timeline.playback.entity.EntityClipSampler;
import com.director.ui.actor.pose.SequenceRoutePreview.Line;
import imgui.ImGui;
import imgui.type.ImBoolean;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.util.math.Vec3d;
import java.util.*;

final class EnsemblePreview {
    private record Request(EnsembleTemplate template,List<TimelineTrack> tracks,EnsembleUpdate edit,
                           float origin,long revision,long context,long assets,List<Long> sampling) {}
    private final ImBoolean enabled=new ImBoolean(false);
    private Request request;
    private long changed;
    private java.lang.ref.WeakReference<Object> world=new java.lang.ref.WeakReference<>(null);
    private List<Line> lines=List.of();
    private List<CrowdTraffic.Reservation> cast=List.of();
    private List<EnsembleAvoidance.Conflict> hits=List.of();
    private EnsembleAvoidance.Fix fix;
    private final ArrayDeque<EnsembleAvoidance.Fix> pending=new ArrayDeque<>();
    private SequenceTerrain.Blocked obstacle;
    private SequenceDetour search;
    private int controlCount;
    private List<Line> proposed=List.of();
    private float heading;
    private String message;
    private boolean ready;

    private static String tr(String key) { return I18n.translate("gui.director.actor.assets.ensemble_"+key); }

    void reset() {
        request=null;
        world.clear();
        lines=List.of();
        cast=List.of();
        hits=List.of();
        ready=false;
        pending.clear();
        obstacle=null;
        search=null;
        controlCount=0;
        proposed=List.of();
        message=null;
        fix=null;
    }

    static List<Line> geometry(List<EnsembleUpdate.Cue> cues,List<EnsembleAvoidance.Conflict> hits) {
        var result=new ArrayList<Line>();
        for (int i=0;i<cues.size();i++) {
            var cue=cues.get(i);
            var mark=cue.mark();
            Vec3d pos;
            float yaw;
            if (mark!=null) {
                pos=SequenceTerrain.vec(mark.getFromPos());
                yaw=mark.getFromRot().x;
            } else {
                var sample=new EntityClipSampler(cue.part().track().getActorTrackPayload())
                        .sampleRehearsal(cue.plan().start(),List.of(),List.of(),List.of(),cue.excluded());
                pos=SequenceTerrain.vec(sample.position);
                yaw=sample.rotation.x;
            }
            double angle=Math.toRadians(yaw);
            var feet=pos.add(0,.07,0);
            var tip=feet.add(-.7*Math.sin(angle),0,.7*Math.cos(angle));
            result.add(new Line(List.of(feet,tip),false,i,true));
            for (var segment:cue.paths())
                result.add(new Line(SequenceRoutePreview.raised(segment.points()),false,i,false));
        }
        for (var conflict:hits) {
            var point=conflict.contact().position().add(0,.1,0);
            result.add(new Line(List.of(point,point.add(0,.2,0)),true));
        }
        return List.copyOf(result);
    }

    private void inspect(TimelineModel model) {
        var r=request;
        ready=true;
        try {
            var cues=EnsembleUpdate.inspect(model,r.template,r.tracks,r.origin,r.edit);
            if (r.template.formation()!=null) {
                heading=cues.getFirst().mark().getEnsemblePosition().heading();
                cast=EnsembleUpdate.reservations(cues);
                hits=EnsembleAvoidance.conflicts(cast);
            }
            lines=geometry(cues,hits);
        } catch (IllegalArgumentException conflict) {
            message=conflict.getMessage();
            if (conflict instanceof SequenceTerrain.Blocked blocked) {
                if (blocked.role>=0) {
                    obstacle=blocked;
                    message=(char)('A'+blocked.role)+" · "+message;
                }
                SequenceRoutePreview.show(model,blocked.completed,blocked);
                lines=SequenceRoutePreview.lines(model);
            }
        }
    }

    private List<Line> validate(TimelineModel model,EnsembleTemplate candidate) {
        var cues=EnsembleUpdate.inspect(model,candidate,request.tracks,request.origin,request.edit);
        if (candidate.formation()!=null) EnsembleGround.checkCast(EnsembleUpdate.reservations(cues));
        return geometry(cues,List.of());
    }

    EnsembleTemplate draw(TimelineModel model,EnsembleTemplate template,List<TimelineTrack> tracks,
                          EnsembleUpdate edit,boolean disabled) {
        ImGui.checkbox(tr("overlay"),enabled);
        if (!enabled.get() || disabled) { reset(); return null; }
        var current=MinecraftClient.getInstance().world;
        var next=new Request(template,List.copyOf(tracks),edit,edit==null?model.getCurrentTime():edit.source().start(),
                model.getEditRevision(),model.getActorEditContextRevision(),edit==null?0:edit.library().revision(),
                tracks.stream().map(t->t.getActorTrackPayload().samplingRevision()).toList());
        long now=System.nanoTime();
        if (world.get()!=current || !next.equals(request)) {
            reset();
            request=next;
            world=new java.lang.ref.WeakReference<>(current);
            changed=now;
        }
        if (ImGui.button(tr("refresh"),-1,0)) {
            reset();
            request=next;
            world=new java.lang.ref.WeakReference<>(current);
            changed=now-200_000_000L;
        }
        if (!ready && now-changed>=150_000_000L) inspect(model);
        if (!ready) return null;
        if (search!=null) {
            if (ImGui.button(tr("cancel_search"),-1,0)) { search=null; return null; }
            try {
                int role=obstacle.role,move=search.move;
                if (!search.advance(EnsembleGround.terrain(tracks.get(role),obstacle.scale))) {
                    SequenceRoutePreview.publish(model,lines);
                    return null;
                }
                var controls=search.controls();
                var route=EnsembleAvoidance.changePath(template,role,move,d->d.withVia(controls));
                controlCount=controls.size();
                pending.add(new EnsembleAvoidance.Fix(List.of(new EnsembleAvoidance.Adjustment(role,0,0,0,move,0)),route));
            } catch (IllegalArgumentException failure) { message=failure.getMessage(); }
            search=null;
        }
        // Terrain reads must stay on the client thread. Test at most one candidate per UI pass.
        if (!pending.isEmpty()) {
            var candidate=pending.removeFirst();
            try {
                proposed=validate(model,candidate.template());
                fix=candidate;
                message=null;
                pending.clear();
            } catch (IllegalArgumentException failed) {
                if (pending.isEmpty()) message=tr("no_fix")+" "+failed.getMessage();
            }
        }
        SequenceRoutePreview.publish(model,fix==null?lines:proposed);
        if (message!=null) ImGui.textWrapped(message);
        if (hits.isEmpty() && obstacle==null) {
            if (message==null) ImGui.textWrapped(tr(cast.isEmpty()?"overlay_only":"overlay_clear"));
            return null;
        }
        if (!pending.isEmpty()) {
            ImGui.textWrapped(tr("checking"));
            return null;
        }
        if (fix==null) {
            for (var hit:hits) ImGui.textWrapped(tr("hit")+String.format(Locale.ROOT,"  %c / %c · %.2f s",
                    (char)('A'+hit.first()),(char)('A'+hit.second()),hit.contact().time()-next.origin));
            if (obstacle!=null && ImGui.button(tr("find_route"),-1,0)) {
                try {
                    var terrain=EnsembleGround.terrain(tracks.get(obstacle.role),obstacle.scale);
                    search=new SequenceDetour(obstacle,terrain,template.roles().get(obstacle.role).recipe());
                    message=null;
                } catch (IllegalArgumentException invalid) { message=invalid.getMessage(); }
                return null;
            }
            boolean joint=obstacle==null && ImGui.button(tr("suggest"),-1,0);
            if (joint || ImGui.button(tr("detour"),-1,0)) {
                message=null;
                controlCount=0;
                pending.addAll(obstacle==null?EnsembleAvoidance.options(template,cast,heading,!joint)
                        :EnsembleAvoidance.blocked(template,obstacle.role,obstacle.completed.size()));
                if (pending.isEmpty()) message=tr("no_fix");
            }
        } else {
            ImGui.textWrapped(tr("proposal"));
            for (var change:fix.changes()) {
                char actor=(char)('A'+change.index());
                if (controlCount>0)
                    ImGui.textWrapped(tr("controls")+String.format(Locale.ROOT,"  %c · #%d · %d",actor,change.move()+1,controlCount));
                else if (change.move()>=0)
                    ImGui.textWrapped(tr("bend_fix")+String.format(Locale.ROOT,"  %c · #%d  %+.2f",actor,change.move()+1,change.lateral()));
                else if (change.seconds()!=0)
                    ImGui.textWrapped(tr("delay_fix")+String.format(Locale.ROOT,"  %c  %+.2f s",actor,change.seconds()));
                else ImGui.textWrapped(tr("move_fix")+String.format(Locale.ROOT,"  %c  X %+.2f · Z %+.2f",actor,change.dx(),change.dz()));
            }
            if (ImGui.button(tr("discard_fix"),-1,0)) {
                reset();
                return null;
            }
            if (ImGui.button(tr("accept_fix"),-1,0)) {
                try {
                    validate(model,fix.template());
                    var result=fix.template();
                    reset();
                    return result;
                } catch (IllegalArgumentException blocked) { message=blocked.getMessage(); fix=null; }
            }
        }
        return null;
    }
}
