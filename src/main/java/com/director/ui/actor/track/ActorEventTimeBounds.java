package com.director.ui.actor.track;

import com.director.timeline.layout.TimelineClipLayoutResolver;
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
 * <p><b>Instantaneous trigger semantics</b>: independent sound events fire at {@code startTime}
 * whenever {@code startTime} lies inside at least one active (non-muted) Spawn clip
 * {@code [spawn.getStartTime(), spawn.getEndTime()]} (both endpoints inclusive), matching
 * {@link ActorTrack#findSpawnClipAt(float)} and
 * {@link com.director.timeline.playback.entity.ActorEventSources#present(ActorTrack, float)}.
 * The audible tail or visual clip width does not need to remain inside the Spawn.</p>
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
     * Whether {@code triggerTime} falls inside at least one active Spawn on {@code payload}
     * (inclusive of Spawn start and end endpoints, matching {@link ActorTrack#findSpawnClipAt}).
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
     * Clamps a candidate instantaneous trigger time into the covering or nearest active Spawn
     * {@code [spawnStart, spawnEnd]} (inclusive). Returns {@code Float.NaN} when no active Spawn
     * exists on {@code payload}.
     */
    public static float clampTriggerTimeToNearestSpawn(ActorTrack payload, float candidateStart) {
        if (!Float.isFinite(candidateStart)) return Float.NaN;
        EntitySpawnClip target = findCoveringOrNearestSpawn(payload, candidateStart);
        if (target == null) return Float.NaN;
        float lo = Math.max(0f, target.getStartTime());
        float hi = Math.max(lo, target.getEndTime());
        return Math.clamp(candidateStart, lo, hi);
    }

    /**
     * Resolves a legal left-edge resize start time for a sound event by intersecting each active
     * Spawn with {@code [minAllowedStart, maxAllowedStart]} and picking the closest legal value
     * to {@code candidateStart}. Never throws when a Spawn does not overlap the legal resize range;
     * returns {@code Float.NaN} if no active Spawn has a non-empty legal intersection.
     */
    public static float resolveSoundResizeStart(
            ActorTrack payload,
            float candidateStart,
            float minAllowedStart,
            float maxAllowedStart) {
        if (!Float.isFinite(candidateStart) || !Float.isFinite(minAllowedStart)
                || !Float.isFinite(maxAllowedStart) || minAllowedStart > maxAllowedStart) {
            return Float.NaN;
        }
        if (payload == null || payload.getActorRef() == null) {
            return Math.clamp(candidateStart, Math.max(0f, minAllowedStart), maxAllowedStart);
        }
        float best = Float.NaN;
        float bestDist = Float.POSITIVE_INFINITY;
        for (EntitySpawnClip spawn : activeSpawns(payload)) {
            float lo = Math.max(Math.max(0f, minAllowedStart), spawn.getStartTime());
            float hi = Math.min(maxAllowedStart, spawn.getEndTime());
            if (lo > hi) continue;
            float clamped = Math.clamp(candidateStart, lo, hi);
            float dist = Math.abs(clamped - candidateStart);
            if (dist < bestDist) {
                bestDist = dist;
                best = clamped;
            }
        }
        return best;
    }

    /**
     * Resolves a dragged sound event's start time so it simultaneously satisfies:
     * <ol>
     *   <li>Active Spawn trigger-time constraint ({@code [spawnStart, spawnEnd]} inclusive)</li>
     *   <li>Track non-overlap intervals ({@code occupied} sorted by start)</li>
     *   <li>Minimum timeline time ({@code minTime >= 0})</li>
     * </ol>
     * Returns {@code Float.NaN} when no legal position exists (e.g. zero active Spawns or every
     * Spawn is fully blocked by occupied intervals).
     */
    public static float resolveSoundDragStart(
            ActorTrack payload,
            List<TimelineClipLayoutResolver.Interval> occupied,
            float candidateStart,
            float length,
            float minTime) {
        if (!Float.isFinite(candidateStart) || !Float.isFinite(minTime)) return Float.NaN;
        float effectiveMin = Math.max(0f, minTime);
        float effectiveLen = Float.isFinite(length) && length > 0f ? length : 0f;
        List<TimelineClipLayoutResolver.Interval> occ = occupied == null ? List.of() : occupied;

        if (payload == null || payload.getActorRef() == null) {
            return TimelineClipLayoutResolver.resolveNearestStartSorted(occ, candidateStart, effectiveLen, effectiveMin);
        }

        float best = Float.NaN;
        float bestDist = Float.POSITIVE_INFINITY;
        for (EntitySpawnClip spawn : activeSpawns(payload)) {
            float spawnLo = Math.max(effectiveMin, spawn.getStartTime());
            float spawnHi = spawn.getEndTime();
            if (spawnLo > spawnHi) continue;

            if (occ.isEmpty() || effectiveLen <= 0f) {
                float clamped = Math.clamp(candidateStart, spawnLo, spawnHi);
                float dist = Math.abs(clamped - candidateStart);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = clamped;
                }
                continue;
            }

            // Carve out blocked start ranges (interval.start - len, interval.end) from [spawnLo, spawnHi]
            float freeLo = spawnLo;
            for (TimelineClipLayoutResolver.Interval interval : occ) {
                if (interval.end() <= freeLo) continue;
                float freeHi = Math.min(spawnHi, interval.start() - effectiveLen);
                if (freeHi >= freeLo) {
                    float clamped = Math.clamp(candidateStart, freeLo, freeHi);
                    float dist = Math.abs(clamped - candidateStart);
                    if (dist < bestDist) {
                        bestDist = dist;
                        best = clamped;
                    }
                }
                freeLo = Math.max(freeLo, interval.end());
                if (freeLo > spawnHi) break;
            }
            if (freeLo <= spawnHi) {
                float clamped = Math.clamp(candidateStart, freeLo, spawnHi);
                float dist = Math.abs(clamped - candidateStart);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = clamped;
                }
            }
        }
        return best;
    }

    /** Resolves the ActorTrack payload from a TimelineTrack, or null if not an actor track. */
    public static ActorTrack resolveActorTrack(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.ACTOR) return null;
        return track.getActorTrackPayload();
    }
}
