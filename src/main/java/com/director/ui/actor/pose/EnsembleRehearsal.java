package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.runtime.ActorRehearsalFrame;
import com.director.actor.runtime.ActorRehearsalFrame.Layer;
import com.director.timeline.actor.ActorTimelineSource;
import com.director.timeline.actor.ActorTrackOwnership;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityLookAtClip;

import java.util.*;
import java.util.function.LongSupplier;

/** One clock for all performers, including the lead-in before the first crowd cue. */
final class EnsembleRehearsal extends RehearsalSession {
    sealed interface Cast permits Duet,Crowd,Custom {}
    record Custom(com.director.actor.animation.pack.EnsembleTemplate template,List<TimelineTrack> tracks,EnsembleUpdate edit) implements Cast {
        Custom(com.director.actor.animation.pack.EnsembleTemplate template,List<TimelineTrack> tracks) {
            this(template,tracks,null);
        }
        Custom { tracks=List.copyOf(tracks); }
    }
    record Duet(TimelineTrack first,TimelineTrack second,ActorDuet.Plan plan,ActorDuetBatch batch) implements Cast {
        Duet(TimelineTrack first,TimelineTrack second,ActorDuet.Plan plan) {
            this(first,second,plan,null);
        }
    }
    record Crowd(List<ActorCrowd.Part> parts,ActorCrowd.Gaze gaze,ActorCrowdBatch batch,
                 com.director.actor.animation.asset.AnimationAssetLibrary library,CrowdFormation formation) implements Cast {
        Crowd(List<ActorCrowd.Part> parts,ActorCrowd.Gaze gaze,ActorCrowdBatch batch,
              com.director.actor.animation.asset.AnimationAssetLibrary library) {
            this(parts,gaze,batch,library,null);
        }
        Crowd(List<ActorCrowd.Part> parts,ActorCrowd.Gaze gaze) { this(parts,gaze,null,null); }
        Crowd { parts=List.copyOf(parts); }
    }

    private record Member(TimelineTrack track,UUID actor,long revision,float start,float end,
                          Layer layer,AnimationAsset motion,float speed) {
        Layer at(RehearsalSession session,float time) {
            if (motion==null) return layer;
            var pose=session.sampleMotion(motion,time-start,speed);
            Draft draft=null;
            for (var clip:layer.excluded()) {
                if (clip instanceof com.director.timeline.model.entity.EntityAnimationClip original) {
                    var blend=original.getBlendSettings();
                    draft=new Draft(motion.rig(),pose,blend,blend.envelopeAt(time-start,end-start));
                }
            }
            if (draft==null) draft=new Draft(motion.rig(),pose);
            return new Layer(layer.routes(),layer.looks(),layer.stagedClips(),draft,layer.excluded());
        }
    }

    final Cast cast;
    private final List<Member> members=new ArrayList<>();
    private final float origin,length;

    EnsembleRehearsal(TimelineModel model,Cast cast,LongSupplier clock) {
        this(model,cast,clock,false);
    }

    EnsembleRehearsal(TimelineModel model,Cast cast,LongSupplier clock,boolean eagerCopy) {
        super(model,clock,eagerCopy);
        this.cast=cast;
        var formation=cast instanceof Crowd crowd ? crowd.formation() : null;
        float start=cast instanceof Custom custom && custom.edit()!=null ? custom.edit().source().start()
                : cast instanceof Duet pair ? pair.plan().start()
                : cast instanceof Crowd crowd && crowd.batch()!=null ? crowd.batch().setup().origin() : playhead;
        origin=start-(formation==null?0:formation.settings().entrance());
        if (cast instanceof Duet duet) {
            var plan=duet.plan();
            var a=ActorDuet.Role.of(duet.first(),false);
            var b=ActorDuet.Role.of(duet.second(),true);
            if (a.id().equals(b.id())) throw new IllegalArgumentException("双人表演需要两名不同演员");
            var batch=duet.batch();
            Set<EntityClip> excluded=batch==null ? Set.of() : batch.validatePreview(model,b.track(),plan);
            if (batch!=null && batch.second()!=b.track()) {
                // The previous partner stays visible, without the actions being transferred.
                var old=ActorDuet.Role.of(batch.second(),true);
                members.add(new Member(old.track(),old.id(),old.payload().samplingRevision(),
                        plan.start(),plan.end(),new Layer(List.of(),List.of(),List.of(),null,excluded),null,1));
            }
            for (var role:List.of(a,b)) {
                if (batch==null) role.check(model,plan,excluded);
                var clips=plan.cues().stream().filter(c->c.second()==role.second()).map(c->{
                    var clip=ActorDuet.animation(c,plan);
                    if (batch!=null) {
                        var original=batch.motions().stream().filter(m->batch.cueFor(m,plan)==c).findFirst().orElseThrow();
                        clip.setBlendSettings(original.getBlendSettings());
                    }
                    return clip;
                }).toList();
                List<EntityLookAtClip> looks=List.of();
                if (plan.gaze()) {
                    var look=ActorDuet.gaze(role,a,b,plan);
                    if (batch!=null) {
                        var owner=role.second()?batch.second():batch.first();
                        var original=batch.looks().stream().filter(l->l.getTimelineClip().getParentTrack()==owner)
                                .findFirst().orElseThrow();
                        look.setStrength(original.getStrength());
                        look.setFadeIn(original.getFadeIn());
                        look.setFadeOut(original.getFadeOut());
                        look.setGazeSettings(original.getGazeSettings());
                    }
                    looks=List.of(look);
                }
                var layer=new Layer(List.of(),looks,clips,null,excluded);
                members.add(new Member(role.track(),role.id(),role.payload().samplingRevision(),
                        plan.start(),plan.end(),layer,null,plan.speed()));
            }
        } else if (cast instanceof Custom custom) {
            for (var cue:EnsembleUpdate.prepare(model,custom.template(),custom.tracks(),origin,custom.edit())) {
                var track=cue.part().track();
                var payload=track.getActorTrackPayload();
                var routes=new ArrayList<com.director.timeline.model.entity.ActorRouteClip>();
                for (int i=0;i<cue.paths().size();i++) routes.add(cue.paths().get(i).clip(i+1));
                var layer=new Layer(List.copyOf(routes),cue.look()==null?List.of():List.of(cue.look()),
                        cue.mark()==null?List.of():List.of(cue.mark()),null,cue.excluded());
                members.add(new Member(track,payload.getActorId(),payload.samplingRevision(),
                        cue.plan().start(),cue.plan().end(),layer,cue.part().asset(),cue.plan().speed()));
            }
        } else if (cast instanceof Crowd crowd) {
            if (crowd.parts().size()<2) throw new IllegalArgumentException("请至少选择两名演员");
            if (crowd.batch()==null) ActorCrowd.check(model,crowd.parts(),crowd.gaze());
            else {
                crowd.batch().check(model,crowd.parts(),crowd.gaze());
                crowd.batch().verifyAssets(crowd.library(),crowd.parts());
            }
            if (crowd.formation()!=null) crowd.formation().validate(crowd.batch(),crowd.parts());
            for (var part:crowd.parts()) {
                var motion=part.recipe().bake("preview:crowd_"+members.size(),part.name(),part.rig());
                var old=crowd.batch()==null?null:crowd.batch().members().get(part.track());
                if (old!=null) PerformanceEventEdits.preserve(
                        crowd.library().find(old.clip().getAnimationId()).orElseThrow(),motion);
                var look=crowd.gaze()==null?null:crowd.gaze().create(part);
                if (look!=null && old!=null && old.look()!=null) {
                    look.setFadeIn(old.look().getFadeIn());
                    look.setFadeOut(old.look().getFadeOut());
                    look.setGazeSettings(old.look().getGazeSettings());
                }
                var layer=new Layer(List.of(),look==null?List.of():List.of(look),
                        crowd.formation()==null?List.of():List.of(crowd.formation().clips().get(part.track())),
                        null,old==null?Set.of():old.excluded());
                members.add(new Member(part.track(),part.actor(),part.payload().samplingRevision(),
                        part.start(),part.end(),layer,motion,part.speed()));
            }
        }
        length=members.stream().map(Member::end).max(Float::compare).orElseThrow()
                +(formation==null?0:formation.settings().exit())-origin;
        if (!(length>0 && Float.isFinite(length))) throw new IllegalArgumentException("无效的试演时长");
        for (var member:members) {
            excludeReplacedProps(member.track(),member.layer());
            if (member.motion()!=null)
                schedule(member.track(),member.motion(),member.start()-origin,member.speed(),member.start());
        }
        seek(0,false);
    }

    @Override float duration() { return length; }

    @Override Layer historicalLayer(TimelineTrack track,float time) {
        Layer found=null;
        for (var member:members) if (member.track()==track && time>=member.start() && time<=member.end())
            found=member.at(this,time);
        return found;
    }

    @Override ActorRehearsalFrame sample(ActorTimelineSource source) {
        if (!valid(source)) return null;
        float time=origin+sampleSeconds();
        var layers=new HashMap<TimelineTrack,Layer>();
        Map<UUID,TimelineTrack> owners=null;
        for (var member:members) {
            var track=member.track();
            var payload=track.getActorTrackPayload();
            if (track.isLocked() || track.isMuted() || payload==null || !payload.isEnabled()
                    || payload.samplingRevision()!=member.revision() || !member.actor().equals(payload.getActorId()))
                return null;
            var actor=ActorRegistryManager.getInstance().getActor(member.actor()).orElse(null);
            if (actor==null || member.motion()!=null && !ActorRigCompatibility.acceptsForPlayback(actor,member.motion().rig()))
                return null;
            if (time<member.start() || time>member.end()) {
                // Retimed members must also suppress their old cues during the new gaps.
                if (time>member.end() && !member.layer().routes().isEmpty())
                    layers.put(track,new Layer(member.layer().routes(),List.of(),member.layer().stagedClips(),null,member.layer().excluded()));
                else if (!member.layer().excluded().isEmpty() || !member.layer().stagedClips().isEmpty())
                    layers.put(track,new Layer(List.of(),List.of(),member.layer().stagedClips(),null,member.layer().excluded()));
                continue;
            }
            if (!(cast instanceof Duet pair && pair.batch()!=null && track==pair.batch().second() && track!=pair.second())) {
                // Resolve once per sample, only when the first cue becomes active.
                if (members.size()>2) {
                    if (owners==null) owners=ActorTrackOwnership.resolveOwnersAt(model.getTracks(),time);
                    if (owners.get(member.actor())!=track) return null;
                } else if (ActorTrackOwnership.resolveOwnerTrack(model.getTracks(),member.actor(),time)!=track) return null;
            }
            layers.put(track,member.at(this,time));
        }
        return staged(time,layers);
    }
}
