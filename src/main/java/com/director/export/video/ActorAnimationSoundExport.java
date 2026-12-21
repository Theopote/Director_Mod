package com.director.export.video;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.playback.entity.AnimationEventClock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Offline collection of actor animation {@code PLAY_SOUND} cues for video audio export.
 * Preview still plays through the realtime sound manager; this path feeds {@link ScheduledAudioMixer}.
 */
public final class ActorAnimationSoundExport {
    public record Cue(float timeSec, String soundId, float volume, float pitch) {}

    private ActorAnimationSoundExport() {}

    public static List<Cue> collect(TimelineModel model, float startTimeSec, float endTimeSec) {
        if (model == null || !Float.isFinite(startTimeSec) || !Float.isFinite(endTimeSec) || endTimeSec < startTimeSec) {
            return List.of();
        }
        List<Cue> result = new ArrayList<>();
        for (TimelineTrack track : model.getTracks()) {
            if (track == null || track.isMuted() || track.getType() != TrackType.ACTOR) continue;
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            var actorRef = payload.getActorRef();
            var actorId = actorRef != null ? actorRef.getActorId() : null;
            for (var event : com.director.timeline.playback.entity.ActorEventSources.collect(
                    payload, startTimeSec, endTimeSec,
                    type -> type == EntityActionClip.ActionType.PLAY_SOUND, true)) {
                if (actorId != null
                        && com.director.timeline.actor.ActorTrackOwnership.resolveOwnerTrack(
                                model.getTracks(), actorId, event.time()) != track) {
                    continue;
                }
                var params = event.action().params();
                String soundId = params.get("soundId") instanceof String text ? text : "";
                if (!soundId.isBlank()) result.add(new Cue(event.time(), soundId,
                        number(params.get("volume"), .8f), number(params.get("pitch"), 1f)));
            }
        }
        result.sort(Comparator.comparingDouble(Cue::timeSec));
        return List.copyOf(result);
    }

    private static float number(Object raw, float fallback) {
        return raw instanceof Number n && Float.isFinite(n.floatValue()) ? n.floatValue() : fallback;
    }
}
