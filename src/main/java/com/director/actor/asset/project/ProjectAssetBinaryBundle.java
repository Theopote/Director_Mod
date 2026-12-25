package com.director.actor.asset.project;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.model.CustomModelDefinition;
import com.director.timeline.model.TimelineModel;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Frozen skin / model-texture bytes for an export session.
 * Looked up before live project/shared disk so export frames stay stable.
 * Values are defensive clones — callers cannot mutate the frozen store.
 */
public final class ProjectAssetBinaryBundle {
    private final Map<String, byte[]> skinsByRelativePath;
    private final Map<String, byte[]> modelTexturesByRef;

    public ProjectAssetBinaryBundle(
            Map<String, byte[]> skinsByRelativePath,
            Map<String, byte[]> modelTexturesByRef) {
        this.skinsByRelativePath = freezeMap(skinsByRelativePath);
        this.modelTexturesByRef = freezeMap(modelTexturesByRef);
    }

    private static Map<String, byte[]> freezeMap(Map<String, byte[]> source) {
        if (source == null || source.isEmpty()) return Map.of();
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (Map.Entry<String, byte[]> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            out.put(entry.getKey(), entry.getValue().clone());
        }
        return Map.copyOf(out);
    }

    public static ProjectAssetBinaryBundle empty() {
        return new ProjectAssetBinaryBundle(Map.of(), Map.of());
    }

    public Optional<byte[]> skin(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) return Optional.empty();
        byte[] bytes = skinsByRelativePath.get(relativePath.trim());
        return bytes == null ? Optional.empty() : Optional.of(bytes.clone());
    }

    public Optional<byte[]> modelTexture(String modelId, String textureKey) {
        if (modelId == null || textureKey == null) return Optional.empty();
        byte[] bytes = modelTexturesByRef.get(modelId + "/" + textureKey);
        return bytes == null ? Optional.empty() : Optional.of(bytes.clone());
    }

    public Map<String, byte[]> skins() {
        return freezeMap(skinsByRelativePath);
    }

    public Map<String, byte[]> modelTextures() {
        return freezeMap(modelTexturesByRef);
    }

    /** @deprecated use {@link #captureForExport(TimelineModel, ActorRegistry)} */
    @Deprecated
    public static ProjectAssetBinaryBundle captureLive() {
        return captureForExport(null, ActorRegistryManager.getInstance());
    }

    /**
     * Capture binaries actually used by the export: project overlay first, then shared disk.
     * Works with or without an installed project overlay (new / unarchived projects).
     */
    public static ProjectAssetBinaryBundle captureForExport(TimelineModel timeline, ActorRegistry registry) {
        Map<String, byte[]> skins = new LinkedHashMap<>();
        Map<String, byte[]> textures = new LinkedHashMap<>();
        ActorRegistry actors = registry != null ? registry : ActorRegistryManager.getInstance();

        Set<String> skinIds = new LinkedHashSet<>();
        Set<String> modelIds = new LinkedHashSet<>();
        for (Actor actor : actors.getAllActors()) {
            if (actor.getSkinFileName() != null && !actor.getSkinFileName().isBlank()) {
                skinIds.add(actor.getSkinFileName().trim());
            }
            if (actor.getType() == ActorType.CUSTOM && actor.getCustomModelId() != null) {
                modelIds.add(actor.getCustomModelId());
            }
        }
        // Also pull texture keys from dependency closure when timeline is available.
        if (timeline != null) {
            var closure = ProjectAssetDependencyCollector.collect(timeline, actors);
            for (ProjectAssetRef ref : closure.refs()) {
                if (ref.kind() == ProjectAssetKind.SKIN) skinIds.add(ref.id());
                if (ref.kind() == ProjectAssetKind.MODEL_TEXTURE) {
                    int slash = ref.id().indexOf('/');
                    if (slash > 0) {
                        modelIds.add(ref.id().substring(0, slash));
                        putTexture(textures, ref.id().substring(0, slash), ref.id().substring(slash + 1));
                    }
                }
                if (ref.kind() == ProjectAssetKind.CUSTOM_MODEL) modelIds.add(ref.id());
            }
        }

        for (String skinId : skinIds) {
            try {
                ProjectAssetAuthority.findSkinBytesForSave(skinId).ifPresent(b -> skins.put(skinId, b));
            } catch (ProjectAssetAccessException ignored) {
                // Export freeze records absence; save path separately rejects security/budget.
            }
        }
        for (String modelId : modelIds) {
            CustomModelDefinition model = ProjectAssetAuthority.findModel(modelId).orElse(null);
            Set<String> keys = new LinkedHashSet<>(ProjectAssetViews.modelTextureKeys(modelId));
            keys.addAll(com.director.actor.model.texture.CustomModelTexturePaths.loadFromWorld(modelId).keySet());
            if (model != null && model.cuboids() != null) {
                for (var cuboid : model.cuboids()) {
                    if (cuboid != null && cuboid.textureId() != null && !cuboid.textureId().isBlank()) {
                        keys.add(cuboid.textureId().trim());
                    }
                }
            }
            for (String key : keys) {
                putTexture(textures, modelId, key);
            }
        }
        // Overlay live maps (may include edits not yet in snapshot assets list).
        ProjectAssetViews view = ProjectAssetViews.captureActive();
        if (view != null) {
            view.skinBytesSnapshot().forEach((k, v) -> skins.putIfAbsent(k, v.clone()));
            view.modelTextureBytesSnapshot().forEach((k, v) -> textures.putIfAbsent(k, v.clone()));
        }
        return new ProjectAssetBinaryBundle(skins, textures);
    }

    private static void putTexture(Map<String, byte[]> textures, String modelId, String textureKey) {
        String id = modelId + "/" + textureKey;
        if (textures.containsKey(id)) return;
        try {
            ProjectAssetAuthority.findModelTextureBytesForSave(modelId, textureKey)
                    .ifPresent(b -> textures.put(id, b));
        } catch (ProjectAssetAccessException ignored) {
            // Leave missing in freeze; do not fall through later via shared disk.
        }
    }
}
