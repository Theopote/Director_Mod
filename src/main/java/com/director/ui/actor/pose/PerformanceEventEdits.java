package com.director.ui.actor.pose;

import com.director.actor.animation.ActorPerformance.Recipe;
import com.director.actor.animation.asset.*;
import java.util.*;

/** Reconcile an edited asset against its original recipe without changing the shared source. */
final class PerformanceEventEdits {
    private PerformanceEventEdits() {}

    static boolean matchesExceptMarkers(AnimationAsset asset,AnimationAsset expected) {
        var left=AnimationAssetPersistence.toJsonObject(asset);
        var right=AnimationAssetPersistence.toJsonObject(expected);
        left.remove("markers");
        right.remove("markers");
        return left.equals(right);
    }

    static void preserve(AnimationAsset source,AnimationAsset baked) {
        if (source==null || source.recipe()==null || baked.recipe()==null || source==baked) return;
        if (source.recipe().equals(baked.recipe()) && source.duration()==baked.duration()) {
            if (!source.markers().equals(baked.markers())) baked.setMarkers(source.markers());
            return;
        }
        review(source,baked.recipe()).apply(source,baked,Set.of());
    }

    record Selection(Review review,Set<Integer> restore) {
        Selection { restore=Set.copyOf(restore); }
    }

    record Batch(Map<com.director.timeline.model.entity.EntityAnimationClip,Selection> choices) {
        static final Batch EMPTY=new Batch(Map.of());
        Batch { choices=Map.copyOf(choices); }

        boolean restoring() {
            return choices.values().stream().anyMatch(choice->!choice.restore().isEmpty());
        }

        void requireCast(Collection<com.director.timeline.model.entity.EntityAnimationClip> clips) {
            if (!choices.isEmpty() && (choices.size()!=clips.size() || !choices.keySet().containsAll(clips)))
                throw new IllegalArgumentException("演员片段已变化，请重新检查事件");
        }

        void apply(com.director.timeline.model.entity.EntityAnimationClip clip,AnimationAsset old,AnimationAsset next) {
            if (choices.isEmpty()) { preserve(old,next); return; }
            var choice=choices.get(clip);
            if (choice==null) throw new IllegalArgumentException("角色缺少事件预览");
            choice.review().apply(old,next,choice.restore());
        }
    }

    enum Kind { KEEP, MOVE, ADD, REMOVE, REPLACE, OVERRIDE, SUPPRESSED }
    record Row(AnimationMarker before, AnimationMarker after, AnimationMarker original, Kind kind) {
        boolean restorable() { return kind==Kind.OVERRIDE || kind==Kind.SUPPRESSED; }
    }

    record Review(AnimationAsset source,long revision,Recipe recipe,List<Row> rows) {
        boolean matches(AnimationAsset current,Recipe target) {
            return source==current && revision==current.revision() && recipe.equals(target);
        }

        List<AnimationMarker> resolve(Set<Integer> restore) {
            var result=new ArrayList<AnimationMarker>();
            for (int i=0;i<rows.size();i++) {
                var row=rows.get(i);
                var marker=row.restorable() && restore.contains(i)?row.original():row.after();
                if (marker!=null) result.add(marker);
            }
            result.sort(Comparator.comparingDouble(AnimationMarker::time));
            return List.copyOf(result);
        }

        void apply(AnimationAsset current,AnimationAsset baked,Set<Integer> restore) {
            if (!matches(current,baked.recipe()) || source==baked)
                throw new IllegalArgumentException("事件预览已过期，请重新检查目标动作");
            var result=resolve(restore);
            if (!result.equals(baked.markers())) baked.setMarkers(result);
        }
    }

    static Review review(AnimationAsset source,Recipe target) {
        var old=source.recipe().eventOrigins();
        var next=target.eventOrigins();
        var pending=new LinkedHashMap<>(next);
        var byId=new HashMap<UUID,Recipe.EventOrigin>();
        var byValue=new HashMap<com.google.gson.JsonElement,Deque<Recipe.EventOrigin>>();
        old.forEach((origin,event)->{
            byValue.computeIfAbsent(json.toJsonTree(event),key->new ArrayDeque<>()).add(origin);
            if (event.eventId()!=null) byId.put(event.eventId(),origin);
        });
        next.forEach((origin,event)->{
            if (event.eventId()!=null) byId.putIfAbsent(event.eventId(),origin);
        });
        var rows=new ArrayList<Row>();
        float unit=source.recipe().rawDuration()/source.recipe().repeats();
        float nextUnit=target.rawDuration()/target.repeats();
        float duration=target.duration();
        boolean unchanged=target.equals(source.recipe()) && duration==source.duration();
        for (var marker:source.markers()) {
            var matches=byValue.get(json.toJsonTree(marker));
            boolean generated=matches!=null && !matches.isEmpty();
            var origin=generated?matches.removeFirst():byId.get(marker.eventId());
            var replacement=origin==null?null:pending.remove(origin);
            if (generated) {
                var after=unchanged?marker:replacement;
                rows.add(new Row(marker,after,null,classify(marker,after)));
                continue;
            }
            float time=unchanged?marker.time():retime(marker.time(),source,target,duration,unit,nextUnit);
            var prior=old.get(origin);
            if (!unchanged && replacement!=null && prior!=null) {
                float delta=source.recipe().unmapped(marker.time())-source.recipe().unmapped(prior.time());
                time=delta==0 ? replacement.time() : Math.clamp(target.mapped(
                        target.unmapped(replacement.time())+delta),0,duration);
            }
            var after=time==marker.time()?marker:new AnimationMarker(time,marker.name(),marker.sound(),marker.action(),marker.eventId());
            rows.add(new Row(marker,after,replacement,replacement!=null?Kind.OVERRIDE:classify(marker,after)));
        }
        pending.forEach((origin,marker)->{
            if (old.containsKey(origin))
                rows.add(new Row(null,null,marker,Kind.SUPPRESSED));
            else rows.add(new Row(null,marker,null,Kind.ADD));
        });
        return new Review(source,source.revision(),target,List.copyOf(rows));
    }

    private static Kind classify(AnimationMarker before,AnimationMarker after) {
        if (after==null) return Kind.REMOVE;
        if (!before.name().equals(after.name()) ||
                !json.toJsonTree(before.resolvedAction()).equals(json.toJsonTree(after.resolvedAction())))
            return Kind.REPLACE;
        return before.time()==after.time()?Kind.KEEP:Kind.MOVE;
    }

    private static final com.google.gson.Gson json=new com.google.gson.Gson();

    private static float retime(float time,AnimationAsset source,Recipe after,float duration,float unit,float nextUnit) {
        var before=source.recipe();
        if (time<=0) return 0;
        if (time>=source.duration()) return duration;
        float local=before.unmapped(time);
        // Phase 2.13-B.2 (B2-P1-01): 跨不同独立预设切换时，旧预设的重复轮次与新预设无对应关系，
        // 按总原始时长比例映射可避免轮次边界（如 2 轮中点 → 1 轮）被误折叠到 0.0。
        if (before.preset()!=after.preset()
                && (before.customSteps()==null || before.customSteps().isEmpty())
                && (after.customSteps()==null || after.customSteps().isEmpty())
                && before.rawDuration()>0 && after.rawDuration()>0) {
            float progress=Math.clamp(local/before.rawDuration(),0f,1f);
            return Math.clamp(after.mapped(progress*after.rawDuration()),0f,duration);
        }
        int cycle=Math.min(before.repeats()-1,(int)(local/unit));
        float phase=Math.clamp((local-cycle*unit)/unit,0,1);
        float mapped=after.mapped((Math.min(cycle,after.repeats()-1)+phase)*nextUnit);
        return Math.clamp(mapped,0,duration);
    }
}
