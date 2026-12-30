package com.director.ui.actor.pose;

import com.director.actor.animation.AnimationLibrary;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import java.util.*;

/** Resolve only complete duet signatures. Other actor tools also use groupBatchId. */
record ActorDuetBatch(UUID id,TimelineTrack first,TimelineTrack second,ActorDuet.Scene scene,
                      List<EntityAnimationClip> motions,List<EntityLookAtClip> looks) {
    static ActorDuetBatch selected(TimelineModel model,TimelineTrack first) {
        UUID id=null;
        for (var item:model.getSelectedItems()) {
            if (!(item instanceof EntityTimelineClip wrapper)) return null;
            UUID next=wrapper.getEntityClip().getGroupBatchId();
            if (next==null || id!=null && !id.equals(next)) return null;
            id=next;
        }
        return id==null ? null : resolve(model,first,id);
    }

    private static ActorDuetBatch resolve(TimelineModel model,TimelineTrack first,UUID id) {
        var motions=new ArrayList<EntityAnimationClip>();
        var looks=new ArrayList<EntityLookAtClip>();
        var tracks=new LinkedHashSet<TimelineTrack>();
        for (var track:model.getAllTracks()) {
            var payload=track.getActorTrackPayload();
            if (payload==null) continue;
            for (var clip:payload.getClips()) {
                if (!id.equals(clip.getGroupBatchId())) continue;
                if (clip.getTimelineClip()==null || clip.getTimelineClip().getParentTrack()!=track) return null;
                if (clip instanceof EntityAnimationClip motion && motion.getSource()==EntityAnimationClip.AnimationSource.BUILT_IN)
                    motions.add(motion);
                else if (clip instanceof EntityLookAtClip look) looks.add(look);
                else return null;
                tracks.add(track);
            }
        }
        if (motions.size()!=4 || tracks.size()!=2 || !tracks.remove(first) || !(looks.isEmpty() || looks.size()==2)) return null;
        var second=tracks.iterator().next();
        motions.sort(Comparator.comparingDouble(EntityClip::getStartTime));
        var a=owner(motions.getFirst());
        if (owner(motions.getLast())!=a || owner(motions.get(1))==a || owner(motions.get(2))==a) return null;
        if (!looks.isEmpty() && owner(looks.getFirst())==owner(looks.getLast())) return null;
        for (var look:looks) {
            var other=owner(look)==first ? second : first;
            if (look.getMode()!=EntityLookAtClip.TargetMode.ENTITY_UUID || look.getTargetEntityUuid()==null ||
                    !look.getTargetEntityUuid().equals(other.getActorTrackPayload().getActorId())) return null;
        }
        var keys=motions.stream().map(EntityAnimationClip::getAnimationId).toList();
        // Previously generated conversations keep their group editing entry point.
        if (keys.equals(List.of("point","nod","point","nod")))
            return new ActorDuetBatch(id,first,second,ActorDuet.Scene.TALK,List.copyOf(motions),List.copyOf(looks));
        for (var scene:ActorDuet.Scene.values()) if (scene.actions.equals(keys))
            return new ActorDuetBatch(id,first,second,scene,List.copyOf(motions),List.copyOf(looks));
        return null;
    }

    private static TimelineTrack owner(EntityClip clip) { return clip.getTimelineClip().getParentTrack(); }
    private Set<EntityClip> members() {
        Set<EntityClip> all=new LinkedHashSet<>(motions);
        all.addAll(looks);
        return all;
    }
    float start() { return motions.getFirst().getStartTime(); }
    boolean swapped() { return owner(motions.getFirst())==second; }

    void select(TimelineModel model) {
        // Leave the initiating actor as the last clicked item.
        var wrappers=new ArrayList<EntityTimelineClip>();
        for (var track:List.of(second,first)) for (var clip:members())
            if (owner(clip)==track) wrappers.add(clip.getTimelineClip());
        model.addItemsToSelection(wrappers,true);
    }

    void move(TimelineModel model,float to) {
        float delta=to-start();
        var cues=new ArrayList<ActorDuet.Cue>();
        float min=Float.POSITIVE_INFINITY,max=Float.NEGATIVE_INFINITY;
        for (var clip:members()) {
            min=Math.min(min,clip.getStartTime()+delta);
            max=Math.max(max,clip.getEndTime()+delta);
            if (clip instanceof EntityAnimationClip m)
                cues.add(new ActorDuet.Cue(owner(m)==second,AnimationLibrary.getInstance().get(m.getAnimationId()).orElseThrow(),
                        m.getStartTime()+delta,m.getEndTime()+delta));
        }
        apply(model,second,new ActorDuet.Plan(cues,min,max,1,!looks.isEmpty()),delta);
    }

    void rearrange(TimelineModel model,TimelineTrack partner,ActorDuet.Plan plan) {
        apply(model,partner,plan,null);
    }

    ActorDuet.Cue cueFor(EntityAnimationClip m,ActorDuet.Plan plan) {
        int index=motions.indexOf(m);
        int slot=swapped()==plan.cues().getFirst().second() ? index : switch(index) {
            case 0 -> 1; case 1 -> 0; case 2 -> 3; default -> 2;
        };
        return plan.cues().get(slot);
    }

    Set<EntityClip> validatePreview(TimelineModel model,TimelineTrack partner,ActorDuet.Plan plan) {
        preflight(model,partner,plan,null).run();
        return Set.copyOf(members());
    }

    private Runnable preflight(TimelineModel model,TimelineTrack partner,ActorDuet.Plan plan,Float delta) {
        if (plan.cues().size()!=4 || plan.cues().stream().anyMatch(c->!(c.end()>c.start())))
            throw new IllegalArgumentException("表演时间区间无效");
        var a=ActorDuet.Role.of(first,false);
        var b=ActorDuet.Role.of(partner,true);
        var old=ActorDuet.Role.of(second,true);
        var all=members();
        return ()->{
            if (plan.gaze()==looks.isEmpty()) throw new IllegalArgumentException("重新编排时请保留原注视设置");
            ActorMotionDrop.requireEditable(model);
            if (!equals(resolve(model,first,id)) || a.id().equals(b.id()) || second.isLocked() || second.isMuted() ||
                    second.getActorTrackPayload()!=old.payload() || !old.id().equals(old.payload().getActorId()))
                throw new IllegalArgumentException("表演或演员绑定已变化，请重新选择");
            for (var clip:all) {
                if (clip.isMuted() || !clip.getKeyframes().isEmpty() ||
                        clip instanceof EntityAnimationClip m && m.hasEvents() ||
                        delta==null && (clip.getSourceOffset()!=0 || clip.getStoredSourceLength()!=null ||
                                clip instanceof EntityAnimationClip motion && motion.isLoop()))
                    throw new IllegalArgumentException("请先处理静音、片段关键帧、事件或裁剪循环设置");
            }
            a.check(model,plan,all);
            b.check(model,plan,all);
        };
    }

    private void apply(TimelineModel model,TimelineTrack partner,ActorDuet.Plan plan,Float delta) {
        var check=preflight(model,partner,plan,delta);
        var a=ActorDuet.Role.of(first,false);
        var b=ActorDuet.Role.of(partner,true);
        var old=ActorDuet.Role.of(second,true);
        var all=members();
        check.run();
        var changes=new ArrayList<ActorAnimationAssetCommand.Change>();
        for (var clip:all) {
            boolean isB=owner(clip)==second;
            float from=clip.getStartTime(),until=clip.getEndTime();
            if (isB && partner!=second) transfer(clip,old,b,changes);
            if (delta!=null) {
                changes.add(new ActorAnimationAssetCommand.Change(()->clip.setTimeRange(from,until),
                        ()->clip.setTimeRange(from+delta,until+delta)));
            } else if (clip instanceof EntityLookAtClip look) {
                var target=look.getTargetEntityUuid();
                changes.add(new ActorAnimationAssetCommand.Change(()->{
                    look.setTimeRange(from,until);
                    look.setTargetEntityUuid(target);
                },()->{
                    look.setTimeRange(plan.start(),plan.end());
                    look.setTargetEntityUuid(isB ? a.id() : b.id());
                }));
            } else if (clip instanceof EntityAnimationClip m) {
                var cue=cueFor(m,plan);
                String key=m.getAnimationId(), name=m.getName();
                float speed=m.getSpeed();
                boolean automatic=AnimationLibrary.getInstance().get(key).map(data->data.getName().equals(name)).orElse(false);
                changes.add(new ActorAnimationAssetCommand.Change(()->{
                    m.setTimeRange(from,until);
                    m.setSpeed(speed);
                    m.setAnimationId(key);
                    m.setName(name);
                },()->{
                    m.setTimeRange(cue.start(),cue.end());
                    m.setSpeed(plan.speed());
                    m.setAnimationId(cue.motion().getId());
                    if (automatic) m.setName(cue.motion().getName());
                }));
            }
        }
        var command=new ActorAnimationAssetCommand(model,delta==null?"重新编排双人表演":"移动双人表演",check,changes);
        if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED)
            throw new IllegalArgumentException("双人表演未更新");
    }

    private static void transfer(EntityClip clip,ActorDuet.Role old,ActorDuet.Role next,
                                 List<ActorAnimationAssetCommand.Change> changes) {
        var wrapper=clip.getTimelineClip();
        if (next.payload().getClips().stream().anyMatch(c->c.getId().equals(clip.getId())))
            throw new IllegalArgumentException("搭档轨道存在相同片段 ID");
        changes.add(new ActorAnimationAssetCommand.Change(()->{
            old.payload().addClip(clip);
            if (!old.track().addMovedClip(wrapper)) throw new IllegalStateException("无法恢复原轨道");
        },()->{
            old.track().removeClip(wrapper);
            old.payload().removeClip(clip.getId());
        }));
        changes.add(new ActorAnimationAssetCommand.Change(()->{
            next.track().removeClip(wrapper);
            next.payload().removeClip(clip.getId());
        },()->{
            next.payload().addClip(clip);
            if (!next.track().addMovedClip(wrapper)) throw new IllegalArgumentException("搭档轨道无法接收片段");
        }));
    }
}
