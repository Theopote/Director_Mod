package com.director.actor;

import com.director.actor.persistence.ActorRegistryPersistence;
import com.director.actor.query.ActorProjectDiagnostics;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.entity.ActorRelationClip;
import com.director.timeline.model.entity.ActorTrack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * C.2.2: Legacy Format v2 archives without {@code actor_registry.json} (ABSENT).
 * Resolve only actors/groups actually referenced by the staging timeline from the
 * current world registry — never copy the entire world registry into the project.
 */
public final class ActorRegistryLegacyProjectCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorRegistryLegacyProjectCompat.class);

    private ActorRegistryLegacyProjectCompat() {}

    /**
     * Build a project-scoped registry from world-registry actors referenced by {@code staging}.
     * Unresolved refs remain on the timeline; diagnostics are logged (tracks are not deleted).
     */
    public static ActorRegistry resolveReferencedFromWorld(TimelineModel staging, ActorRegistry worldRegistry) {
        if (staging == null || worldRegistry == null) {
            return new ActorRegistry();
        }
        Set<UUID> needed = collectReferencedActorIds(staging);
        ActorRegistry selected = new ActorRegistry();
        for (UUID id : needed) {
            worldRegistry.getActor(id).ifPresent(selected::registerActor);
        }
        for (ActorGroup group : worldRegistry.getAllGroups()) {
            if (group.getActorIds().isEmpty()) continue;
            boolean allPresent = true;
            boolean anyNeeded = false;
            for (UUID member : group.getActorIds()) {
                if (needed.contains(member)) anyNeeded = true;
                if (!selected.contains(member)) allPresent = false;
            }
            if (anyNeeded && allPresent) {
                selected.registerGroup(group);
            }
        }
        ActorRegistry result = selected.size() == 0 && selected.groupSize() == 0
                ? new ActorRegistry()
                : ActorRegistryPersistence.copy(selected);
        int missing = 0;
        for (UUID id : needed) {
            if (!result.contains(id)) missing++;
        }
        if (missing > 0) {
            LOGGER.warn("[ActorRegistryLegacy] 旧工程缺少演员快照：时间线引用 {} 个演员，世界注册表仅解析 {} 个，保留未解析引用与轨道",
                    needed.size(), result.size());
            try {
                var issues = ActorProjectDiagnostics.scan(staging, result);
                if (!issues.isEmpty()) {
                    LOGGER.warn("[ActorRegistryLegacy] 诊断: {} 条问题（不删除轨道）", issues.size());
                }
            } catch (RuntimeException ignored) {
                // Diagnostics are best-effort for legacy open.
            }
        }
        return result;
    }

    /**
     * Collect actor UUIDs referenced by the staging timeline.
     * Covers ActorTrack refs, relation targets, and camera LookAt actor ids that exist in the model.
     */
    public static Set<UUID> collectReferencedActorIds(TimelineModel model) {
        Set<UUID> ids = new HashSet<>();
        if (model == null) return ids;
        for (TimelineTrack track : model.getTracks()) {
            if (track == null) continue;
            if (track.getType() == TrackType.ACTOR) {
                ActorTrack payload = track.getActorTrackPayload();
                if (payload != null) {
                    if (payload.getActorRef() != null && payload.getActorRef().getActorId() != null) {
                        ids.add(payload.getActorRef().getActorId());
                    }
                    for (var clip : payload.getClips()) {
                        if (clip instanceof ActorRelationClip relation && relation.getTargetActorId() != null) {
                            ids.add(relation.getTargetActorId());
                        }
                    }
                }
            }
            if (track.getType() == TrackType.CAMERA) {
                for (CameraPathClip pathClip : track.getCameraPathClips()) {
                    if (pathClip != null && pathClip.getLookAtActorId() != null) {
                        ids.add(pathClip.getLookAtActorId());
                    }
                }
            }
        }
        try {
            for (var issue : ActorProjectDiagnostics.scan(model, new ActorRegistry())) {
                if (issue == null) continue;
                if (issue.reason() != ActorProjectDiagnostics.Reason.MISSING_ACTOR
                        && issue.reason() != ActorProjectDiagnostics.Reason.MISSING_RELATION_TARGET) {
                    continue;
                }
                if (issue.reference() == null || issue.reference().isBlank()) continue;
                // Relation diagnostics embed "clipName · uuid" — extract trailing UUID when present.
                String ref = issue.reference().trim();
                int sep = ref.lastIndexOf('·');
                String candidate = sep >= 0 ? ref.substring(sep + 1).trim() : ref;
                try {
                    ids.add(UUID.fromString(candidate));
                } catch (IllegalArgumentException ignored) {
                    // Non-UUID reference strings are ignored.
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to track/clip collection.
        }
        return ids;
    }
}
