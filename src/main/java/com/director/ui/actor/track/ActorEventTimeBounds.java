package com.director.ui.actor.track;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Single source of truth for actor sound-event ({@link EntityActionClip.ActionType#PLAY_SOUND})
 * time constraints relative to the actor's active {@link EntitySpawnClip} intervals.
 *
 * <p>Shared by clip authoring, property-panel editing, timeline dragging, and timeline
 * move/resize commands so all entry points enforce identical Spawn presence rules.</p>
 */
public final class ActorEventTimeBounds {
    public static final float MIN_SOUND_DURATION_SECONDS = 0.05f;

    private ActorEventTimeBounds() {}

    public static boolean isSoundEvent(EntityClip clip) {
        return clip instanceof EntityActionClip action
                && action.getActionType() == EntityActionClip.ActionType.PLAY_SOUND;
    }

    public static boolean isSoundEvent(TimelineClip clip) {
        return clip instanceof EntityTimelineClip entity && isSoundEvent(entity.getEntityClip());
    }

    /** Returns all active (non-muted) Spawn clips on {@code payload}, sorted by start time. */
    public static List<EntitySpawnClip> activeSpawns(ActorTrack payload) {
        if (payload == null) return List.of();
        List<EntitySpawnClip> spawns = new ArrayList<>();
        for (var clip : payload.getClips()) {
            if (clip instanceof EntitySpawnClip spawn && !spawn.isMuted()) {
                spawns.add(spawn);
            }
        }
        spawns.sort(Comparator.comparingDouble(EntitySpawnClip::getStartTime));
        return spawns;
    }

    /**
     * Whether {@code triggerTime} falls inside at least one active Spawn on {@code payload}.
     * Unbound actor tracks (no actorRef) are treated as unrestricted isolated assets, matching
     * {@link com.director.timeline.playback.entity.ActorEventSources#present}.
     */
    public static boolean isValidSoundTriggerTime(ActorTrack payload, float triggerTime) {
        if (!Float.isFinite(triggerTime) || triggerTime < 0f) return false;
        if (payload == null || payload.getActorRef() == null) return true;
        return payload.findSpawnClipAt(triggerTime) != null;
    }

    /** Validates a sound event's time range against the owning actor track's active Spawns. */
    public static void requireValidSoundTime(ActorTrack payload, float startTime, float endTime) {
        if (!Float.isFinite(startTime) || startTime < 0f
                || !Float.isFinite(endTime) || endTime <= startTime) {
            throw new IllegalArgumentException("声音事件时间范围无效");
        }
        if (!isValidSoundTriggerTime(payload, startTime)) {
            throw new IllegalArgumentException("声音事件触发时间必须在演员有效出场（Spawn）范围内");
        }
    }

    /**
     * Finds the active Spawn covering {@code candidateTime}, or the nearest active Spawn if
     * {@code candidateTime} lies in a gap between Spawns. Returns {@code null} when no active
     * Spawn exists on the track.
     */
    public static EntitySpawnClip findCoveringOrNearestSpawn(ActorTrack payload, float candidateTime) {
        if (payload == null || !Float.isFinite(candidateTime)) return null;
        EntitySpawnClip covering = payload.findSpawnClipAt(candidateTime);
        if (covering != null) return covering;
        EntitySpawnClip nearest = null;
        float bestDistance = Float.POSITIVE_INFINITY;
        for (EntitySpawnClip spawn : activeSpawns(payload)) {
            float dist = candidateTime < spawn.getStartTime()
                    ? spawn.getStartTime() - candidateTime
                    : candidateTime - spawn.getEndTime();
            if (dist < bestDistance) {
                bestDistance = dist;
                nearest = spawn;
            }
        }
        return nearest;
    }

    /**
     * Clamps a candidate sound-event start time into the covering or nearest active Spawn
     * (supporting multi-Spawn tracks without locking the event to its creation Spawn).
     * Returns {@code Float.NaN} if no active Spawn exists.
     */
    public static float clampToNearestSpawn(ActorTrack payload, float candidateStart, float duration) {
        EntitySpawnClip target = findCoveringOrNearestSpawn(payload, candidateStart);
        if (target == null) return Float.NaN;
        float len = Float.isFinite(duration) && duration > 0f ? duration : MIN_SOUND_DURATION_SECONDS;
        float maxStart = Math.max(target.getStartTime(), target.getEndTime() - len);
        // If the sound clip is longer than the Spawn, clamping trigger time into [spawnStart, spawnEnd]
        // still guarantees startTime is inside the Spawn so ActorEventSources fires it.
        if (maxStart < target.getStartTime()) {
            return target.getStartTime();
        }
        return Math.clamp(candidateStart, target.getStartTime(), target.getEndTime());
    }

    /** Resolves the ActorTrack payload from a TimelineTrack, or null if not an actor track. */
    public static ActorTrack resolveActorTrack(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.ACTOR) return null;
        return track.getActorTrackPayload();
    }
}
