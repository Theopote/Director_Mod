package com.director.ui.actor.pose;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationAssetPersistence;
import com.director.actor.animation.asset.AnimationMarker;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Extracts the active animation from a specific actor (including embedded bone animation or
 * active preset + overlapping prop {@link EntityActionClip} events) into a portable
 * {@link AnimationAsset} ready to be saved to the Global Pack Store or exported as a {@code .dirpack}.
 */
public final class ActorActionPackExporter {

    private ActorActionPackExporter() {}

    public record ExtractedAction(AnimationAsset asset, int propEventCount, int soundMarkerCount) {}

    /**
     * Resolves the current actor's active animation clip and packages it (along with overlapping
     * prop events on the actor's track) into a standalone portable {@link AnimationAsset}.
     */
    public static ExtractedAction extractCurrentActorAction(
            TimelineModel model,
            AnimationAssetLibrary library,
            UUID actorId,
            String desiredName,
            String category,
            String author,
            List<String> tags) {
        if (model == null || library == null || actorId == null) {
            throw new IllegalArgumentException("请先选择一个演员");
        }
        TimelineTrack track = ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
        var payload = track.getActorTrackPayload();
        if (payload == null) {
            throw new IllegalArgumentException("当前演员没有时间线轨道");
        }

        float playhead = model.getCurrentTime();
        AnimationAsset sourceAsset = null;
        EntityClip owner = null;
        float speed = 1f;
        boolean loop = false;

        // 1. Prefer active EntityAnimationClip (including embedded bone animation on Spawn)
        EntityAnimationClip activeAnim = ActorAnimationTarget.resolve(model, track);
        if (activeAnim != null && activeAnim.getAnimationId() != null) {
            sourceAsset = library.find(activeAnim.getAnimationId()).orElse(null);
            owner = activeAnim;
            speed = activeAnim.getSpeed();
            loop = activeAnim.isLoop();
        }
        // 2. Fallback to active SpawnClip's primary preset if it references a project/global AnimationAsset
        if (sourceAsset == null) {
            EntitySpawnClip spawn = payload.findSpawnClipAt(playhead);
            if (spawn != null && spawn.getPreset() != null) {
                sourceAsset = library.find(spawn.getPreset().animationId()).orElse(null);
                owner = spawn;
                speed = spawn.getPreset().speed();
                loop = spawn.getPreset().loop();
            }
        }
        if (sourceAsset == null) {
            throw new IllegalArgumentException("当前播放头没有可导出的演员关键帧动作（请先使用姿态工具制作关键帧或绑定动作资产）");
        }

        String finalName = (desiredName == null || desiredName.isBlank()) ? sourceAsset.name() : desiredName.trim();
        String slug = finalName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]+", "_").replaceAll("^_+|_+$", "");
        if (slug.isEmpty()) slug = "action";
        String portableId = ActorAnimationAssetEditing.uniqueId(library, "pack:" + slug);

        // Deep-clone asset via JSON round-trip so original project asset is untouched
        JsonObject json = AnimationAssetPersistence.toJsonObject(sourceAsset);
        json.addProperty("id", portableId);
        json.addProperty("name", finalName);
        AnimationAsset copy = AnimationAssetPersistence.fromJsonObject(json);
        copy.setCategory(category == null ? "" : category.trim());
        copy.setAuthor(author == null ? "" : author.trim());
        copy.setTags(tags == null ? List.of() : tags);

        int soundCount = 0;
        for (AnimationMarker m : copy.markers()) {
            if (m.sound() != null) soundCount++;
        }

        // Capture overlapping EntityActionClip prop events on this actor's track as AnimationMarkers
        int propEventsAdded = 0;
        float clipStart = owner.getStartTime();
        float clipEnd = owner.getEndTime();
        var mode = loop ? copy.loopMode() : AnimationLoopMode.ONCE;
        for (EntityClip clip : payload.getClips()) {
            if (!(clip instanceof EntityActionClip actionClip) || actionClip.isMuted()) continue;
            if (actionClip.getStartTime() < clipStart - 1e-4f || actionClip.getStartTime() > clipEnd + 1e-4f) continue;
            if (actionClip.getActionType() == null) continue;
            // Markers live on the original asset clock, including a trimmed clip's source offset.
            float relTime = copy.normalizeScaledTime(owner.sourceTime(actionClip.getStartTime()), speed, mode);
            Map<String, Object> paramsCopy = new LinkedHashMap<>(actionClip.getParams());
            String label = actionClip.getName() != null && !actionClip.getName().isBlank()
                    ? actionClip.getName()
                    : actionClip.getActionType().name();
            copy.addMarker(AnimationMarker.event(relTime, label,
                    new com.director.timeline.playback.entity.EntityActionEvent(actionClip.getActionType(), paramsCopy)));
            propEventsAdded++;
        }

        return new ExtractedAction(copy, propEventsAdded, soundCount);
    }

    /** Parses comma/space-separated tags string into a clean list. */
    public static List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> result = new ArrayList<>();
        for (String part : raw.split("[,，\\s]+")) {
            String t = part.trim();
            if (!t.isEmpty() && !result.contains(t)) {
                result.add(t);
            }
        }
        return List.copyOf(result);
    }
}
