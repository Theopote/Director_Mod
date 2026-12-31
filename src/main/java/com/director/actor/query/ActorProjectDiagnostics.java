package com.director.actor.query;

import com.director.actor.*;
import com.director.actor.animation.AnimationLibrary;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.texture.CustomModelTexturePaths;
import com.director.actor.rig.ActorRigCompatibility;
import com.director.actor.skin.ActorSkinTextureManager;
import com.director.timeline.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Explicit read-only audit of stored references, including muted and future clips. */
public final class ActorProjectDiagnostics {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorProjectDiagnostics.class);

    /**
     * Format v2 archives store ActorRef / asset id references only; appearance and libraries
     * come from the current world save. This is not version-drift detection.
     */
    public static final String FORMAT_V2_WORLD_ASSET_NOTICE =
            "Format v2 工程使用当前世界共享资产版本；归档不钉扎历史资产内容。";

    public enum Reason {
        MISSING_ACTOR,
        MISSING_ANIMATION,
        INCOMPATIBLE_RIG,
        MISSING_CUSTOM_RIG,
        MISSING_CUSTOM_MODEL,
        MODEL_RIG_MISMATCH,
        MISSING_RELATION_TARGET,
        SELF_RELATION,
        MISSING_PATH,
        MISSING_SKIN,
        MISSING_MODEL_TEXTURE,
        PATH_TRAVERSAL,
        UNSUPPORTED_ACTION,
        UNSUPPORTED_RELATION,
        FORMAT_V2_WORLD_ASSET_SCOPE
    }

    public enum AssetKind {
        ACTOR, ANIMATION, PATH, CUSTOM_RIG, CUSTOM_MODEL, SKIN, MODEL_TEXTURE, RELATION, BEHAVIOR, NOTICE
    }

    public record Issue(TimelineTrack track, Reason reason, String reference,
            com.director.timeline.model.entity.EntityClip clip,
            AssetKind assetKind, String source) {
        public Issue(TimelineTrack track, Reason reason, String reference) {
            this(track, reason, reference, null, kindOf(reason), "timeline");
        }
        public Issue(TimelineTrack track, Reason reason, String reference,
                com.director.timeline.model.entity.EntityClip clip) {
            this(track, reason, reference, clip, kindOf(reason), clip != null ? "clip:" + clip.getName() : "timeline");
        }
        public com.director.timeline.model.entity.EntityTimelineClip currentWrapper(TimelineModel model) {
            if (clip == null || model == null || !model.getAllTracks().contains(track)
                    || track.getActorTrackPayload() == null || !track.getActorTrackPayload().getClips().contains(clip)) return null;
            var wrapper = clip.getTimelineClip();
            return wrapper != null && wrapper.getEntityClip() == clip && wrapper.getParentTrack() == track
                    && track.getClips().contains(wrapper) ? wrapper : null;
        }
        /** Stable key for log / UI dedupe (not per-frame). */
        public String fingerprint() {
            return reason + "|" + assetKind + "|" + reference + "|"
                    + (track != null ? track.getName() : "") + "|" + source;
        }
        public String describe() {
            return assetKind + " · " + reason + " · id=" + reference + " · from=" + source
                    + (track != null ? " · track=" + track.getName() : "");
        }
    }

    private static final ConcurrentHashMap<String, Long> LOGGED = new ConcurrentHashMap<>();
    private static final long LOG_DEDUP_MS = 30_000L;
    static final int MAX_LOG_DEDUP_ENTRIES = 512;

    private ActorProjectDiagnostics() {}

    private static AssetKind kindOf(Reason reason) {
        return switch (reason) {
            case MISSING_ACTOR -> AssetKind.ACTOR;
            case MISSING_ANIMATION, INCOMPATIBLE_RIG -> AssetKind.ANIMATION;
            case MISSING_PATH -> AssetKind.PATH;
            case MISSING_CUSTOM_RIG -> AssetKind.CUSTOM_RIG;
            case MISSING_CUSTOM_MODEL, MODEL_RIG_MISMATCH -> AssetKind.CUSTOM_MODEL;
            case MISSING_SKIN, PATH_TRAVERSAL -> AssetKind.SKIN;
            case MISSING_MODEL_TEXTURE -> AssetKind.MODEL_TEXTURE;
            case MISSING_RELATION_TARGET, SELF_RELATION -> AssetKind.RELATION;
            case UNSUPPORTED_ACTION, UNSUPPORTED_RELATION -> AssetKind.BEHAVIOR;
            case FORMAT_V2_WORLD_ASSET_SCOPE -> AssetKind.NOTICE;
        };
    }

    /** Emit at most once per fingerprint within {@link #LOG_DEDUP_MS}; safe for infrequent scan calls. */
    public static void logOnce(Issue issue) {
        if (issue == null) return;
        long now = System.currentTimeMillis();
        String key = issue.fingerprint();
        Long previous = LOGGED.get(key);
        if (previous != null && now - previous < LOG_DEDUP_MS) return;
        if (LOGGED.size() >= MAX_LOG_DEDUP_ENTRIES) {
            LOGGED.entrySet().removeIf(entry -> now - entry.getValue() >= LOG_DEDUP_MS);
            if (LOGGED.size() >= MAX_LOG_DEDUP_ENTRIES) {
                LOGGED.clear();
            }
        }
        LOGGED.put(key, now);
        LOGGER.warn("[ActorProjectDiagnostics] {}", issue.describe());
    }

    /** Test / world-switch hook: clear log dedupe memory. */
    public static void clearLogDedup() {
        LOGGED.clear();
    }

    /** Package/test inspection hook for bounded-cache verification. */
    public static int logDedupSize() {
        return LOGGED.size();
    }

    public static List<Issue> scan(TimelineModel model, ActorRegistry registry) {
        if (model == null) return List.of();
        List<Issue> issues = new ArrayList<>();
        boolean sawActorTrack = false;
        for (var track : model.getAllTracks()) {
            var payload = track.getActorTrackPayload();
            if (payload == null) continue;
            sawActorTrack = true;
            var actor = payload.getActorRef() == null ? null : registry.getActor(payload.getActorRef().getActorId()).orElse(null);
            if (actor == null) issues.add(new Issue(track, Reason.MISSING_ACTOR,
                    payload.getActorRef() == null ? "" : payload.getActorRef().getActorId().toString(),
                    null, AssetKind.ACTOR, "ActorRef"));
            if (actor != null) {
                diagnoseAppearance(track, actor, issues);
            }
            if (actor != null && actor.getType() == ActorType.CUSTOM) {
                if (actor.getCustomRigId() != null
                        && com.director.actor.rig.skeleton.RigDefinitions.find(actor.getCustomRigId()).isEmpty())
                    issues.add(new Issue(track, Reason.MISSING_CUSTOM_RIG, actor.getCustomRigId(),
                            null, AssetKind.CUSTOM_RIG, "Actor.customRigId"));
                if (actor.getCustomModelId() != null) {
                    var customModel = CustomModelLibrary.getInstance().find(actor.getCustomModelId()).orElse(null);
                    if (customModel == null) issues.add(new Issue(track, Reason.MISSING_CUSTOM_MODEL, actor.getCustomModelId(),
                            null, AssetKind.CUSTOM_MODEL, "Actor.customModelId"));
                    else {
                        if (!Objects.equals(customModel.rigId(), actor.getCustomRigId()))
                            issues.add(new Issue(track, Reason.MODEL_RIG_MISMATCH, actor.getCustomModelId(),
                                    null, AssetKind.CUSTOM_MODEL, "Actor.customModelId"));
                        diagnoseModelTextures(track, customModel, issues);
                    }
                }
            }
            for (var clip : payload.getClips()) {
                if (clip instanceof com.director.timeline.model.entity.ActorRouteClip route && route.getSourcePathId() != null
                        && com.director.actor.path.ActorPathLibraryManager.getPath(route.getSourcePathId()) == null)
                    issues.add(new Issue(track, Reason.MISSING_PATH, clip.getName() + " · " + route.getSourcePathId(), clip,
                            AssetKind.PATH, "ActorRouteClip.sourcePathId"));
                if (clip instanceof com.director.timeline.model.entity.ActorActionClip action && actor != null
                        && !ActorBehaviorCapabilities.supportsAction(actor, action.getActionType()))
                    issues.add(new Issue(track, Reason.UNSUPPORTED_ACTION, clip.getName() + " · " + action.getActionType(), clip));
                if (clip instanceof com.director.timeline.model.entity.ActorRelationClip relation) {
                    if (!ActorBehaviorCapabilities.supportsRelation(relation.getRelationType()))
                        issues.add(new Issue(track, Reason.UNSUPPORTED_RELATION, clip.getName() + " · " + relation.getRelationType(), clip));
                    UUID target = relation.getTargetActorId();
                    if (target == null || registry.getActor(target).isEmpty())
                        issues.add(new Issue(track, Reason.MISSING_RELATION_TARGET, clip.getName() + " · " + target, clip));
                    else if (actor != null && actor.getActorId().equals(target))
                        issues.add(new Issue(track, Reason.SELF_RELATION, clip.getName(), clip));
                }
            }
            for (var clip : payload.getClips()) for (String id : ActorAnimationReferences.ids(clip)) {
                var asset = AnimationAssetLibrary.getInstance().find(id).orElse(null);
                boolean builtIn = AnimationLibrary.getInstance().get(id).isPresent();
                if (asset == null && !builtIn) issues.add(new Issue(track, Reason.MISSING_ANIMATION, id, clip,
                        AssetKind.ANIMATION, "animationId"));
                else if (actor != null && (asset != null ? !ActorRigCompatibility.accepts(actor, asset.rigId())
                        : !ActorRigCompatibility.acceptsBuiltin(
                                ActorRigCompatibility.resolveRig(actor).orElse(null), id)))
                    issues.add(new Issue(track, Reason.INCOMPATIBLE_RIG, id, clip,
                            AssetKind.ANIMATION, "animationId"));
            }
        }
        if (sawActorTrack) {
            issues.add(new Issue(null, Reason.FORMAT_V2_WORLD_ASSET_SCOPE, FORMAT_V2_WORLD_ASSET_NOTICE,
                    null, AssetKind.NOTICE, "archive"));
        }
        return List.copyOf(issues);
    }

    private static void diagnoseAppearance(TimelineTrack track, Actor actor, List<Issue> issues) {
        String skin = actor.getSkinFileName();
        if (skin == null || skin.isBlank()) return;
        Path resolved = ActorSkinTextureManager.resolveSkinPath(actor.getActorId(), skin);
        if (resolved == null) {
            issues.add(new Issue(track, Reason.PATH_TRAVERSAL, skin, null, AssetKind.SKIN, "Actor.skinFileName"));
            return;
        }
        if (!Files.isRegularFile(resolved)) {
            issues.add(new Issue(track, Reason.MISSING_SKIN, skin, null, AssetKind.SKIN, "Actor.skinFileName"));
        }
    }

    private static void diagnoseModelTextures(TimelineTrack track,
            com.director.actor.model.CustomModelDefinition model, List<Issue> issues) {
        Map<String, Path> onDisk = CustomModelTexturePaths.loadFromWorld(model.id());
        for (var cuboid : model.cuboids()) {
            String textureId = cuboid.textureId();
            if (textureId == null || textureId.isBlank() || !cuboid.usesCustomTexture()) continue;
            if (!onDisk.containsKey(textureId)) {
                issues.add(new Issue(track, Reason.MISSING_MODEL_TEXTURE, model.id() + "/" + textureId,
                        null, AssetKind.MODEL_TEXTURE, "CustomModel.cuboid.textureId"));
            }
        }
    }
}
