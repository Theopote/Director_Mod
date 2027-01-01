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
        var old=source.recipe().eventOrigins();
        if (old.isEmpty() && source.markers().isEmpty()) return;
        var unmatched=new LinkedHashMap<>(old);
        var byValue=new HashMap<com.google.gson.JsonElement,Deque<Recipe.EventOrigin>>();
        for (var entry:old.entrySet())
            byValue.computeIfAbsent(json.toJsonTree(entry.getValue()),key->new ArrayDeque<>()).add(entry.getKey());
        var manual=new ArrayList<AnimationMarker>();
        for (var marker:source.markers()) {
            var matches=byValue.get(json.toJsonTree(marker));
            if (matches==null || matches.isEmpty()) manual.add(marker);
            else unmatched.remove(matches.removeFirst());
        }
        if (manual.isEmpty() && unmatched.isEmpty()) return;
        var manualIds=new HashSet<UUID>();
        for (var marker:manual) if (marker.eventId()!=null) manualIds.add(marker.eventId());
        var result=new ArrayList<AnimationMarker>();
        var oldById=new HashMap<UUID,AnimationMarker>();
        var replacements=new HashMap<UUID,AnimationMarker>();
        var next=baked.recipe().eventOrigins();
        for (var entry:unmatched.entrySet()) {
            var prior=entry.getValue();
            if (prior.eventId()!=null) oldById.put(prior.eventId(),prior);
            if (prior.eventId()!=null && next.containsKey(entry.getKey()))
                replacements.put(prior.eventId(),next.get(entry.getKey()));
        }
        next.forEach((origin,marker)->{
            if (!unmatched.containsKey(origin) && !manualIds.contains(marker.eventId())) result.add(marker);
        });
        float unit=source.recipe().rawDuration()/source.recipe().repeats();
        float nextUnit=baked.recipe().rawDuration()/baked.recipe().repeats();
        for (var marker:manual) {
            float time=retime(marker.time(),source,baked,unit,nextUnit);
            var replacement=replacements.get(marker.eventId());
            if (replacement!=null) {
                var prior=oldById.get(marker.eventId());
                // Parameter-only overrides follow the step. Preserve a dragged offset in recipe seconds.
                float delta=source.recipe().unmapped(marker.time())-source.recipe().unmapped(prior.time());
                time=delta==0 ? replacement.time() : Math.clamp(baked.recipe().mapped(
                        baked.recipe().unmapped(replacement.time())+delta),0,baked.duration());
            }
            result.add(new AnimationMarker(time,marker.name(),marker.sound(),marker.action(),marker.eventId()));
        }
        baked.setMarkers(result);
    }

    private static final com.google.gson.Gson json=new com.google.gson.Gson();

    private static float retime(float time,AnimationAsset source,AnimationAsset baked,float unit,float nextUnit) {
        var before=source.recipe();
        var after=baked.recipe();
        if (time<=0) return 0;
        if (time>=source.duration()) return baked.duration();
        float local=before.unmapped(time);
        int cycle=Math.min(before.repeats()-1,(int)(local/unit));
        float phase=Math.clamp((local-cycle*unit)/unit,0,1);
        float mapped=after.mapped((Math.min(cycle,after.repeats()-1)+phase)*nextUnit);
        return Math.clamp(mapped,0,baked.duration());
    }
}
