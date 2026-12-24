package com.director.actor.path;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.entity.ActorRouteClip;
import org.joml.Vector3f;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Keeps each bound route clip's <em>local</em> waypoint store aligned with the shared library path.
 * <p>Live sampling still reads the library while {@code sourcePathId} resolves; the local store is the
 * fallback when the library entry is missing or removed, so multi-actor shared edits must not leave
 * attach-time stale geometry behind.
 */
public final class ActorPathBoundGeometry {
    private ActorPathBoundGeometry() {}

    /** Mirror {@code path} into every timeline route that still references its id. */
    public static void mirrorLocalFromLibrary(ActorPathDefinition path) {
        if (path == null) return;
        TimelineModel model = currentTimeline();
        if (model != null) mirrorLocalFromLibrary(model, path);
    }

    public static void mirrorLocalFromLibrary(TimelineModel model, ActorPathDefinition path) {
        if (model == null || path == null) return;
        UUID pathId = path.getId();
        List<Vector3f> points = path.getWaypoints();
        var mode = path.getInterpolationMode();
        boolean closed = path.isClosed();
        for (var track : model.getAllTracks()) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (var clip : payload.getClips()) {
                if (!(clip instanceof ActorRouteClip route)) continue;
                if (!Objects.equals(pathId, route.getSourcePathId())) continue;
                writeLocal(route, points, mode, closed);
            }
        }
    }

    /** Mirror every remaining library path before a bulk clear/replace. */
    public static void mirrorAllInLibrary(ActorPathLibrary library) {
        if (library == null) return;
        TimelineModel model = currentTimeline();
        if (model == null) return;
        for (ActorPathDefinition path : library.getAll()) {
            mirrorLocalFromLibrary(model, path);
        }
    }

    static void writeLocal(ActorRouteClip route, List<Vector3f> points,
                           ActorRouteClip.InterpolationMode mode, boolean closed) {
        // setWaypoints / setInterpolationMode / setClosed always mutate the local store,
        // even while get* still resolves through the library binding.
        route.setWaypoints(points);
        route.setInterpolationMode(mode);
        route.setClosed(closed);
    }

    private static TimelineModel currentTimeline() {
        try {
            if (!com.director.core.DirectorServices.isInitialized()) return null;
            return com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
