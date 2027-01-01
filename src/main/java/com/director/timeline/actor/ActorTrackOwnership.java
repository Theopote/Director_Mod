package com.director.timeline.actor;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Deterministic single-owner resolution when multiple {@code ACTOR} tracks reference
 * the same {@code actorId} (DIR-073-F08).
 *
 * <p>Policy:
 * <ol>
 *   <li>Only unmuted {@code ACTOR} tracks with a valid {@code ActorTrack} payload and matching {@code actorId} compete.</li>
 *   <li>Tracks whose actor is currently present ({@link ActorTrack#isPresentAt(float)}) take priority over inactive tracks.</li>
 *   <li>Ties are broken deterministically by timeline track list order (earliest track wins).</li>
 * </ol>
 */
public final class ActorTrackOwnership {
    private ActorTrackOwnership() {}

    public static TimelineTrack resolveOwnerTrack(List<TimelineTrack> tracks, UUID actorId, float time) {
        if (tracks == null || actorId == null) {
            return null;
        }
        TimelineTrack firstFallback = null;
        for (TimelineTrack track : tracks) {
            if (!matchesUnmutedActor(track, actorId)) {
                continue;
            }
            if (firstFallback == null) {
                firstFallback = track;
            }
            if (track.getActorTrackPayload().isPresentAt(time)) {
                return track;
            }
        }
        return firstFallback;
    }

    public static Map<UUID, TimelineTrack> resolveOwnersAt(List<TimelineTrack> tracks, float time) {
        Map<UUID, TimelineTrack> owners = new LinkedHashMap<>();
        if (tracks == null || tracks.isEmpty()) {
            return owners;
        }
        boolean needsFallback = false;
        // Pass 1: active/present unmuted tracks claim ownership first (in deterministic track order).
        for (TimelineTrack track : tracks) {
            UUID actorId = unmutedActorId(track);
            if (actorId == null || owners.containsKey(actorId)) {
                continue;
            }
            if (track.getActorTrackPayload().isPresentAt(time)) {
                owners.put(actorId, track);
            } else {
                needsFallback = true;
            }
        }
        if (!needsFallback) return owners;
        // Pass 2: fallback to earliest unmuted track for actors with no currently present track.
        for (TimelineTrack track : tracks) {
            UUID actorId = unmutedActorId(track);
            if (actorId == null) {
                continue;
            }
            owners.putIfAbsent(actorId, track);
        }
        return owners;
    }

    public static UUID unmutedActorId(TimelineTrack track) {
        if (track == null || track.isMuted() || track.getType() != TrackType.ACTOR) {
            return null;
        }
        ActorTrack payload = track.getActorTrackPayload();
        if (payload == null || payload.getActorRef() == null) {
            return null;
        }
        return payload.getActorRef().getActorId();
    }

    private static boolean matchesUnmutedActor(TimelineTrack track, UUID actorId) {
        return actorId.equals(unmutedActorId(track));
    }
}
