package com.director.ui.actor.pose;

import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.pack.EnsembleTemplate;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import java.util.*;

/** Recover a copy of the recipes, never overwrite separately edited timeline clips. */
record EnsembleDraft(EnsembleTemplate template,List<TimelineTrack> tracks,UUID batch,float start,
                     List<UUID> actors,Map<TimelineTrack,EntityAnimationClip> motions,
                     Map<TimelineTrack,EntityLookAtClip> looks,Map<TimelineTrack,List<ActorRouteClip>> paths,Map<TimelineTrack,EntityTransformClip> marks) {
    Set<EntityClip> excluded(TimelineTrack track) {
        var all=new HashSet<EntityClip>(paths.get(track));
        all.add(motions.get(track));
        if (marks.containsKey(track)) all.add(marks.get(track));
        if (looks.containsKey(track)) all.add(looks.get(track));
        return Set.copyOf(all);
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("请选择同一组完整的多人编排，检查角色、动作资产和关联注视");
    }

    static EnsembleDraft selected(TimelineModel model,AnimationAssetLibrary library) {
        UUID batch=null;
        for (var item:model.getSelectedItems()) {
            if (!(item instanceof EntityTimelineClip wrapper)) throw invalid();
            var id=wrapper.getEntityClip().getGroupBatchId();
            if (id==null || batch!=null && !batch.equals(id)) throw invalid();
            batch=id;
        }
        if (batch==null) throw invalid();
        return resolve(model,library,batch);
    }

    static EnsembleDraft resolve(TimelineModel model,AnimationAssetLibrary library,UUID batch) {
        String prefix="project:ensemble_"+batch+"_";
        var marks=new HashMap<TimelineTrack,EntityTransformClip>();
        var motions=new HashMap<TimelineTrack,EntityAnimationClip>();
        var looks=new HashMap<TimelineTrack,EntityLookAtClip>();
        var routes=new HashMap<TimelineTrack,Integer>();
        var order=new HashMap<String,TimelineTrack>();
        float start=Float.POSITIVE_INFINITY;
        for (var track:model.getAllTracks()) {
            var payload=track.getActorTrackPayload();
            if (payload==null) continue;
            for (var clip:payload.getClips()) {
                if (!batch.equals(clip.getGroupBatchId())) continue;
                if (clip.isMuted() || clip.getTimelineClip()==null || clip.getTimelineClip().getParentTrack()!=track)
                    throw invalid();
                if (clip instanceof EntityAnimationClip motion) {
                    if (motion.getSource()!=EntityAnimationClip.AnimationSource.CUSTOM || motion.isLoop()
                            || motion.getSourceOffset()!=0 || motion.getStoredSourceLength()!=null
                            || motions.put(track,motion)!=null || order.put(motion.getAnimationId(),track)!=null)
                        throw invalid();
                    start=Math.min(start,motion.getStartTime());
                } else if (clip instanceof EntityTransformClip mark) {
                    if (mark.getEnsemblePosition()==null || marks.put(track,mark)!=null) throw invalid();
                } else if (clip instanceof EntityLookAtClip look) {
                    if (look.getMode()!=EntityLookAtClip.TargetMode.ENTITY_UUID || looks.put(track,look)!=null)
                        throw invalid();
                } else if (clip instanceof ActorRouteClip) routes.merge(track,1,Integer::sum);
                else throw invalid();
            }
        }
        if (motions.size()<2 || motions.size()>8 || !motions.keySet().containsAll(looks.keySet())
                || !motions.keySet().containsAll(routes.keySet())) throw invalid();
        EnsembleTemplate.Formation formation=null;
        if (!marks.isEmpty()) {
            if (!marks.keySet().equals(motions.keySet())) throw invalid();
            var first=marks.values().iterator().next().getEnsemblePosition();
            formation=first.formation();
            if (formation==null || first.start()>start) throw invalid();
            start=first.start();
            for (var mark:marks.values()) {
                var pos=mark.getEnsemblePosition();
                if (!formation.equals(pos.formation()) || pos.start()!=start || pos.end()!=first.end()
                        || pos.heading()!=first.heading()) throw invalid();
            }
        }
        var tracks=new ArrayList<TimelineTrack>();
        var ids=new ArrayList<UUID>();
        for (int i=0;i<motions.size();i++) {
            var track=order.get(prefix+i);
            if (track==null) throw invalid();
            var id=track.getActorTrackPayload().getActorId();
            if (id==null || ids.contains(id)) throw invalid();
            ids.add(id);
            tracks.add(track);
        }
        // Detect a missing trailing role while its project asset still exists.
        if (library.contains(prefix+tracks.size())) throw invalid();
        var roles=new ArrayList<EnsembleTemplate.Role>();
        for (var track:tracks) {
            var motion=motions.get(track);
            var asset=library.find(motion.getAnimationId()).orElseThrow(EnsembleDraft::invalid);
            var recipe=asset.recipe();
            if (recipe==null || Math.abs(motion.getEndTime()-motion.getStartTime()-recipe.duration()/motion.getSpeed())>.002f)
                throw invalid();
            int[] count={0};
            recipe.forEachMove((step,time)->count[0]++);
            if (count[0]!=routes.getOrDefault(track,0)) throw invalid();
            var look=looks.get(track);
            int gaze=-1;
            if (look!=null) {
                gaze=ids.indexOf(look.getTargetEntityUuid());
                if (gaze<0 || gaze==roles.size() || look.getStartTime()!=motion.getStartTime()
                        || look.getEndTime()!=motion.getEndTime()) throw invalid();
            }
            float delay=motion.getStartTime()-start;
            if (delay>60.001f) throw invalid();
            var role=new EnsembleTemplate.Role(asset.name(),recipe,motion.getSpeed(),Math.min(60,delay),gaze);
            var link=asset.ensembleLink();
            // Keep manual timeline edits authoritative when recovering a draft.
            if (link!=null && link.leader()<roles.size()) {
                try {
                    var resolved=link.resolve(roles.get(link.leader()),role);
                    if (resolved.recipe().equals(role.recipe()) && Math.abs(resolved.delay()-delay)<.002f && Math.abs(resolved.speed()-role.speed())<.00001f)
                        role=resolved;
                } catch (IllegalArgumentException stale) {
                    // An independently edited action may no longer have both cue points.
                }
            }
            roles.add(role);
        }
        var paths=new HashMap<TimelineTrack,List<ActorRouteClip>>();
        for (var track:tracks) paths.put(track,track.getActorTrackPayload().getClips().stream()
                .filter(c->batch.equals(c.getGroupBatchId()) && c instanceof ActorRouteClip)
                .map(ActorRouteClip.class::cast).sorted(Comparator.comparingDouble(EntityClip::getStartTime)).toList());
        return new EnsembleDraft(new EnsembleTemplate(roles,formation),List.copyOf(tracks),batch,start,List.copyOf(ids),
                Map.copyOf(motions),Map.copyOf(looks),Map.copyOf(paths),Map.copyOf(marks));
    }
}
