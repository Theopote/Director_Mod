package com.director.actor.path;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.entity.ActorRouteClip;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * C.2.1 legacy archive without {@code actor_paths.json}: preserve motion via baked local geometry
 * instead of inheriting the current workspace path library by UUID.
 */
public final class ActorPathLegacyProjectCompat {

    private static final Logger LOGGER = LoggerFactory.getLogger(ActorPathLegacyProjectCompat.class);

    private ActorPathLegacyProjectCompat() {}

    public record CompatReport(int detachedWithLocalGeometry, int missingGeometryDiagnosed) {}

    /**
     * For every route still holding {@code sourcePathId}, keep valid local geometry and clear the
     * untrusted shared reference. Does not invent paths or merge geometry across clips.
     */
    public static CompatReport detachUntrustedSharedRefs(TimelineModel staging) {
        if (staging == null) {
            return new CompatReport(0, 0);
        }
        int detached = 0;
        int missing = 0;
        for (var track : staging.getAllTracks()) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            for (var clip : payload.getClips()) {
                if (!(clip instanceof ActorRouteClip route)) continue;
                UUID sourceId = route.getSourcePathId();
                if (sourceId == null) continue;
                List<?> local = route.getLocalWaypoints();
                if (local != null && local.size() >= 2) {
                    // Local store already holds motion geometry (BoundGeometry / attach bake).
                    route.setSourcePathId(null);
                    detached++;
                } else {
                    route.setSourcePathId(null);
                    missing++;
                    LOGGER.warn("[ActorPathLegacyCompat] Route clip {} lost shared path {} with no local geometry",
                            route.getId(), sourceId);
                }
            }
        }
        if (detached > 0 || missing > 0) {
            LOGGER.info("[ActorPathLegacyCompat] Legacy path snapshot absent: detached={}, missingGeometry={}",
                    detached, missing);
        }
        return new CompatReport(detached, missing);
    }

    public static List<String> diagnosticMessages(CompatReport report) {
        List<String> messages = new ArrayList<>();
        if (report == null) return messages;
        if (report.detachedWithLocalGeometry() > 0) {
            messages.add("旧工程缺少路径快照：已用片段本地几何保留 "
                    + report.detachedWithLocalGeometry() + " 条路径运动，并断开不可信共享引用");
        }
        if (report.missingGeometryDiagnosed() > 0) {
            messages.add("旧工程有 " + report.missingGeometryDiagnosed()
                    + " 条路径引用缺少本地几何，已断开共享引用且未伪造路径");
        }
        return messages;
    }
}
