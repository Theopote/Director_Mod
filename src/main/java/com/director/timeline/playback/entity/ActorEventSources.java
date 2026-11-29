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
        if (!present(track, time) || animation.isMuted() || !animation.hasAnimation()) return false;
        EntityAnimationClip top = null;
        for (var clip : track.getClips()) {
            if (clip instanceof EntitySpawnClip spawn && spawn.getBoneAnimation() == animation)
                return track.findSpawnClipAt(time) == spawn;
            if (clip instanceof EntityAnimationClip candidate && !candidate.isMuted() && candidate.hasAnimation()
                    && time >= candidate.getStartTime() && time <= candidate.getEndTime()
                    && (top == null || candidate.compareTo(top) > 0)) top = candidate;
        }
        return top == animation;
    }

    public static List<Occurrence> collect(ActorTrack track, float from, float to,
                                          Predicate<EntityActionClip.ActionType> types,
                                          boolean playback, boolean includeActions) {
        if (track == null || !track.isEnabled() || Float.isNaN(from) || !Float.isFinite(to) || from > to)
            return List.of();
        var result = new ArrayList<Occurrence>();
        for (var animation : animations(track)) {
            if (animation.isMuted() || !animation.hasEvents() || animation.getEndTime() < from
                    || animation.getStartTime() > to) continue;
            var clock = playback ? AnimationEventClock.playbackProjection(track, animation, from, to)
                    : AnimationEventClock.projection(track, animation, from, to);
            int index = 0;
            for (var marker : animation.getEvents()) {
                if (types.test(marker.getAction().type())) for (float at : clock.times(marker)) {
                    if (selected(track, animation, at)) result.add(new Occurrence(
                            animation.getId() + ":" + index + ":" + at, at, marker.getAction()));
                }
                index++;
            }
            if (clock.isTruncated() && WARNED.get().add(animation))
                org.slf4j.LoggerFactory.getLogger(ActorEventSources.class).warn(
                        "Actor animation event budget exceeded in {}; using the most recent crossings", animation.getName());
        }
        if (includeActions) for (var clip : track.getClips()) {
            if (clip instanceof EntityActionClip action && !action.isMuted() && types.test(action.getActionType())
                    && action.getStartTime() >= from && action.getStartTime() <= to
                    && present(track, action.getStartTime())) {
                result.add(new Occurrence(action.getId().toString(), action.getStartTime(),
                        new EntityActionEvent(action.getActionType(), action.getParams())));
            }
        }
        result.sort(Comparator.comparingDouble(Occurrence::time).thenComparing(Occurrence::id));
        return List.copyOf(result);
    }

    /** Inputs used by distance-clock projection that are not contained in the clip revision. */
    public static int clockStyle(ActorTrack track) {
        if (track == null || track.getActorRef() == null) return 0;
        var actor = ActorRegistryManager.getInstance().getActor(track.getActorRef().getActorId()).orElse(null);
        if (actor == null || actor.getRigProfile() == null) return 0;
        var style = actor.getRigProfile().getStyle();
        return Objects.hash(actor.getType(), actor.getRigProfile(), style.motionScale, style.tempo,
                style.leanBias, style.armExpressiveness, style.legExpressiveness);
    }
}
