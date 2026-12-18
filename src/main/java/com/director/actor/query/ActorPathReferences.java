package com.director.actor.query;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.entity.ActorRouteClip;

import java.util.Objects;
import java.util.UUID;

/** Counts timeline route clips that still bind a library path identity. */
public final class ActorPathReferences {
    private ActorPathReferences() {}

    public static int referenceCount(TimelineModel model, UUID pathId) {
        if (model == null || pathId == null) {
            return 0;
        }
        int count = 0;
        for (var track : model.getAllTracks()) {
            var payload = track.getActorTrackPayload();
            if (payload == null) {
                continue;
            }
            for (var clip : payload.getClips()) {
                if (clip instanceof ActorRouteClip route && Objects.equals(pathId, route.getSourcePathId())) {
                    count++;
                }
            }
        }
        return count;
    }
}
