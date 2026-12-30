package com.director.ui.actor.pose;

import com.director.actor.ActorRegistryManager;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationLoopMode;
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
    sealed interface Cast permits Duet,Crowd {}
    record Duet(TimelineTrack first,TimelineTrack second,ActorDuet.Plan plan,ActorDuetBatch batch) implements Cast {
        Duet(TimelineTrack first,TimelineTrack second,ActorDuet.Plan plan) {
            this(first,second,plan,null);
        }
    }
    record Crowd(List<ActorCrowd.Part> parts,ActorCrowd.Gaze gaze) implements Cast {
        Crowd { parts=List.copyOf(parts); }
    }

    private record Member(TimelineTrack track,UUID actor,long revision,float start,float end,
                          Layer layer,AnimationAsset motion,float speed) {
        Layer at(float time) {
            if (motion==null) return layer;
            var pose=motion.sampleScaled(time-start,speed,AnimationLoopMode.ONCE);
            return new Layer(layer.routes(),layer.looks(),layer.animations(),new Draft(motion.rig(),pose));
        }
    }

    final Cast cast;
    private final List<Member> members=new ArrayList<>();
    private final float origin,length;

    EnsembleRehearsal(TimelineModel model,Cast cast,LongSupplier clock) {
        super(model,clock);
        this.cast=cast;
        origin=cast instanceof Duet pair ? pair.plan().start() : playhead;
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
        } else if (cast instanceof Crowd crowd) {
            if (crowd.parts().size()<2) throw new IllegalArgumentException("请至少选择两名演员");
            ActorCrowd.check(model,crowd.parts(),crowd.gaze());
            for (var part:crowd.parts()) {
                var motion=part.recipe().bake("preview:crowd_"+members.size(),part.name(),part.rig());
                var layer=new Layer(List.of(),crowd.gaze()==null?List.of():List.of(crowd.gaze().create(part)),
                        List.of(),null);
                members.add(new Member(part.track(),part.actor(),part.payload().samplingRevision(),
                        part.start(),part.end(),layer,motion,part.speed()));
            }
        }
        length=members.stream().map(Member::end).max(Float::compare).orElseThrow()-origin;
        if (!(length>0 && Float.isFinite(length))) throw new IllegalArgumentException("无效的试演时长");
        seek(0,false);
    }

    @Override float duration() { return length; }

    @Override ActorRehearsalFrame sample(ActorTimelineSource source) {
        if (!valid(source)) return null;
        float time=origin+seconds();
        var layers=new HashMap<TimelineTrack,Layer>();
        for (var member:members) {
            var track=member.track();
            var payload=track.getActorTrackPayload();
            if (track.isLocked() || track.isMuted() || payload==null || !payload.isEnabled()
                    || payload.samplingRevision()!=member.revision() || !member.actor().equals(payload.getActorId()))
                return null;
            var actor=ActorRegistryManager.getInstance().getActor(member.actor()).orElse(null);
            if (actor==null || member.motion()!=null && !ActorRigCompatibility.acceptsForPlayback(actor,member.motion().rig()))
                return null;
            if (time<member.start() || time>member.end()) continue;
            if (!(cast instanceof Duet pair && pair.batch()!=null && track==pair.batch().second() && track!=pair.second())
                    && ActorTrackOwnership.resolveOwnerTrack(model.getTracks(),member.actor(),time)!=track) return null;
            layers.put(track,member.at(time));
        }
        return new ActorRehearsalFrame(time,layers);
    }
}
