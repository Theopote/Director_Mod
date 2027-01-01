package com.director.timeline.playback.entity;

import com.director.actor.ActorRegistryManager;
import com.director.timeline.model.entity.*;
import java.util.*;
import java.util.function.Predicate;

/** Shared, side-effect-free event selection for playback, props and audio export. */
public final class ActorEventSources {
    private ActorEventSources() {}
    private static final ThreadLocal<Set<EntityAnimationClip>> WARNED = ThreadLocal.withInitial(
            () -> Collections.newSetFromMap(new WeakHashMap<>()));
    /** A traversed interval. Loop starts include the left boundary. */
    public record PlaybackWindow(float from, float to, boolean loopStart) {}

    private record TimedAction(float time,EntityActionEvent action) {}

    public record Occurrence(String id, float time, EntityActionEvent action) {}

    public static List<EntityAnimationClip> animations(ActorTrack track) {
        var result = new ArrayList<EntityAnimationClip>();
        for (var clip : track.getClips()) {
            if (clip instanceof EntityAnimationClip animation) result.add(animation);
            else if (clip instanceof EntitySpawnClip spawn && spawn.getBoneAnimation() != null)
                result.add(spawn.getBoneAnimation());
        }
        return result;
    }

    /** Unbound payloads can be queried as isolated assets; scene bindings require a live Spawn. */
    public static boolean present(ActorTrack track, float time) {
        return track.isEnabled() && (track.getActorRef() == null || track.isPresentAt(time));
    }

    public static boolean selected(ActorTrack track, EntityAnimationClip animation, float time) {
        return selected(track,animation,time,Set.of());
    }

    private static boolean selected(ActorTrack track,EntityAnimationClip animation,float time,Set<EntityClip> excluded) {
        if (!present(track, time) || animation.isMuted() || !animation.hasAnimation()) return false;
        EntityAnimationClip top = null;
        for (var clip : track.getClips()) {
            if (clip instanceof EntitySpawnClip spawn && spawn.getBoneAnimation() == animation)
                return track.findSpawnClipAt(time) == spawn;
            if (clip instanceof EntityAnimationClip candidate && !excluded.contains(candidate) && !candidate.isMuted() && candidate.hasAnimation()
                    && time >= candidate.getStartTime() && time <= candidate.getEndTime()
                    && (top == null || candidate.compareTo(top) > 0)) top = candidate;
        }
        return top == animation;
    }

    public static List<Occurrence> collect(ActorTrack track, float from, float to,
                                          Predicate<EntityActionClip.ActionType> types,
                                          boolean includeActions) {
        return collect(track,from,to,types,includeActions,Set.of());
    }

    public static List<Occurrence> collect(ActorTrack track,float from,float to,
            Predicate<EntityActionClip.ActionType> types,boolean includeActions,Set<EntityClip> excluded) {
        if (track == null || !track.isEnabled() || Float.isNaN(from) || !Float.isFinite(to) || from > to)
            return List.of();
        var result = new ArrayList<Occurrence>();
        for (var animation : animations(track)) {
            if (excluded.contains(animation) || animation.isMuted() || animation.getEndTime() < from || animation.getStartTime() > to) continue;
            var asset=animation.hasAnimation()?com.director.actor.animation.asset.AnimationAssetLibrary
                    .getInstance().find(animation.getAnimationId()).orElse(null):null;
            boolean sequenceEvents=asset!=null && asset.duration()>0 && !asset.markers().isEmpty()
                    && asset.recipe()!=null && asset.recipe().sequence().stream().anyMatch(step->
                    step.embedded()!=null && step.embedded().extras()!=null && !step.embedded().extras().props().isEmpty());
            if (!animation.hasEvents() && !sequenceEvents) continue;
            var clock = AnimationEventClock.projection(track, animation, from, to);
            var selectionAtTime = new HashMap<Float, Boolean>();
            Set<TimedAction> explicit=sequenceEvents && animation.hasEvents()?new HashSet<>():null;
            int index = 0;
            for (var marker : animation.getEvents()) {
                if (types.test(marker.getAction().type())) for (float at : clock.times(marker)) {
                    if (selectionAtTime.computeIfAbsent(at, time -> selected(track, animation, time, excluded))) {
                        result.add(new Occurrence(
                                animation.getId() + ":" + index + ":" + at, at, marker.getAction()));
                        if (explicit!=null) explicit.add(new TimedAction(at,marker.getAction()));
                    }
                }
                index++;
            }
            if (sequenceEvents) {
                int markerIndex=0;
                for (var marker:asset.markers()) {
                    var action=marker.resolvedAction();
                    int ordinal=markerIndex++;
                    if (action==null || !types.test(action.type())) continue;
                    for (float at:clock.times(marker.time()/asset.duration())) {
                        if (explicit!=null && explicit.contains(new TimedAction(at,action))) continue;
                        if (selectionAtTime.computeIfAbsent(at,time->selected(track,animation,time,excluded)))
                            result.add(new Occurrence(animation.getId()+":sequence:"+ordinal+":"+at,at,action));
                    }
                }
            }
            if (clock.isTruncated() && WARNED.get().add(animation))
                org.slf4j.LoggerFactory.getLogger(ActorEventSources.class).warn(
                        "Actor animation event budget exceeded in {}; using the most recent crossings", animation.getName());
        }
        for (var clip : track.getClips()) {
            if (!(clip instanceof EntitySpawnClip spawn) || spawn.isMuted()
                    || spawn.getEndTime() < from || spawn.getStartTime() > to) continue;
            collectPresetMarkerEvents(result, track, spawn, spawn.getPreset(), "primary", from, to, types);
            collectPresetMarkerEvents(result, track, spawn, spawn.getSecondaryPreset(), "secondary", from, to, types);
        }
        if (includeActions) {
            for (var clip : track.getClips()) {
                if (clip instanceof EntityActionClip action && !excluded.contains(action) && !action.isMuted() && types.test(action.getActionType())
                        && action.getStartTime() >= from && action.getStartTime() <= to
                        && present(track, action.getStartTime())) {
                    result.add(new Occurrence(action.getId().toString(), action.getStartTime(),
                            new EntityActionEvent(action.getActionType(), action.getParams())));
                }
            }
            com.director.actor.group.ActorGroupClipInheritance.collectInheritedActions(track, from, to, types, result);
        }
        result.sort(Comparator.comparingDouble(Occurrence::time).thenComparing(Occurrence::id));
        return List.copyOf(result);
    }

    private static void collectPresetMarkerEvents(List<Occurrence> result, ActorTrack track, EntitySpawnClip spawn,
                                                  ActorPresetBinding binding, String slot, float from, float to,
                                                  Predicate<EntityActionClip.ActionType> types) {
        if (binding == null) return;
        var asset = com.director.actor.animation.asset.AnimationAssetLibrary.getInstance()
                .find(binding.animationId()).orElse(null);
        if (asset == null || asset.duration() <= 0 || asset.markers().isEmpty()) return;
        var clock = AnimationEventClock.presetProjection(track, spawn, binding, from, to, asset.duration());
        int index = 0;
        for (var marker : asset.markers()) {
            String id = spawn.getId() + ":" + slot + ":" + index++;
            EntityActionEvent action = marker.resolvedAction();
            if (action == null || !types.test(action.type())) continue;
            for (float at : clock.times(marker.time() / asset.duration())) {
                if (present(track, at) && track.findSpawnClipAt(at) == spawn)
                    result.add(new Occurrence(id + ":" + at, at, action));
            }
        }
    }

    public static List<Occurrence> collectPlayback(ActorTrack track, PlaybackWindow window) {
        var result = new ArrayList<>(collect(track, window.from(), window.to(), type -> true, true));
        if (!window.loopStart()) {
            result.removeIf(event -> event.time() <= window.from());
        } else if (track != null && present(track, window.from())) {
            // An action spanning the loop in-point is entered once on every lap.
            for (var clip : track.findClipsAt(window.from())) {
                if (clip instanceof EntityActionClip action && !action.isMuted()
                        && action.getStartTime() < window.from()) {
                    result.add(new Occurrence(action.getId().toString(), window.from(),
                            new EntityActionEvent(action.getActionType(), action.getParams())));
                }
            }
            result.sort(Comparator.comparingDouble(Occurrence::time).thenComparing(Occurrence::id));
        }
        return result;
    }

    /**
     * Legacy / unbound mode: resolve via {@link ActorRegistryManager#getInstance()}.
     * Prefer {@link #clockStyle(ActorTrack, com.director.actor.ActorRegistry)} when a runtime
     * bind is in effect (Phase 2.8-B-R1 / B-R02).
     */
    public static int clockStyle(ActorTrack track) {
        if (track == null || track.getActorRef() == null) return 0;
        // When ActorRuntimeController is bound, honour that registry without global fallback.
        var bound = com.director.actor.runtime.ActorRuntimeController.getInstance().getBoundRegistry();
        if (bound != null) {
            return clockStyle(track, bound);
        }
        var actor = ActorRegistryManager.getInstance().getActor(track.getActorRef().getActorId()).orElse(null);
        return clockStyle(actor);
    }

    /**
     * Explicit bind mode: query {@code registry} only. Missing actor → default {@code 0};
     * never supplements from the global singleton.
     */
    public static int clockStyle(ActorTrack track, com.director.actor.ActorRegistry registry) {
        if (registry == null) {
            return clockStyle(track);
        }
        if (track == null || track.getActorRef() == null) {
            return 0;
        }
        return clockStyle(registry.getActor(track.getActorRef().getActorId()).orElse(null));
    }

    /**
     * Phase 2.8-B / B07: style hash for an already-resolved Actor instance.
     */
    public static int clockStyle(com.director.actor.Actor actor) {
        if (actor == null || actor.getRigProfile() == null) return 0;
        var style = actor.getRigProfile().getStyle();
        if (style == null) {
            return Objects.hash(actor.getType(), actor.getRigProfile());
        }
        return Objects.hash(actor.getType(), actor.getRigProfile(), style.motionScale, style.tempo,
                style.leanBias, style.armExpressiveness, style.legExpressiveness);
    }

    /**
     * Resolve the Actor used for distance-clock / event projection under the same authority
     * rules as {@link #clockStyle(ActorTrack)} (bound registry first, no global fallback).
     */
    public static com.director.actor.Actor resolveActorForSampling(ActorTrack track) {
        if (track == null || track.getActorRef() == null) {
            return null;
        }
        var id = track.getActorRef().getActorId();
        var bound = com.director.actor.runtime.ActorRuntimeController.getInstance().getBoundRegistry();
        if (bound != null) {
            return bound.getActor(id).orElse(null);
        }
        return ActorRegistryManager.getInstance().getActor(id).orElse(null);
    }
}
