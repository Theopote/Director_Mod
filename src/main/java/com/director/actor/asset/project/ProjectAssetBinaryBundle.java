package com.director.actor.asset.project;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Frozen skin / model-texture bytes for an export session (or a captured project view).
 * Looked up before live project/shared disk so export frames stay stable.
 */
public final class ProjectAssetBinaryBundle {
    private final Map<String, byte[]> skinsByRelativePath;
    private final Map<String, byte[]> modelTexturesByRef;

    public ProjectAssetBinaryBundle(
            Map<String, byte[]> skinsByRelativePath,
            Map<String, byte[]> modelTexturesByRef) {
        this.skinsByRelativePath = Map.copyOf(skinsByRelativePath == null ? Map.of() : skinsByRelativePath);
        this.modelTexturesByRef = Map.copyOf(modelTexturesByRef == null ? Map.of() : modelTexturesByRef);
    }

    public static ProjectAssetBinaryBundle empty() {
        return new ProjectAssetBinaryBundle(Map.of(), Map.of());
    }

    public Optional<byte[]> skin(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) return Optional.empty();
        return Optional.ofNullable(skinsByRelativePath.get(relativePath.trim()));
    }

    public Optional<byte[]> modelTexture(String modelId, String textureKey) {
        if (modelId == null || textureKey == null) return Optional.empty();
        return Optional.ofNullable(modelTexturesByRef.get(modelId + "/" + textureKey));
    }

    public Map<String, byte[]> skins() {
        return skinsByRelativePath;
    }

    public Map<String, byte[]> modelTextures() {
        return modelTexturesByRef;
    }

    /** Capture currently effective project binaries (for export freeze). */
    public static ProjectAssetBinaryBundle captureLive() {
        ProjectAssetViews view = ProjectAssetViews.captureActive();
        if (view == null) return empty();
        Map<String, byte[]> skins = new LinkedHashMap<>();
        Map<String, byte[]> textures = new LinkedHashMap<>();
        for (ProjectAssetSnapshot.AssetEntry entry : view.snapshot().assets()) {
            if (entry.kind() == ProjectAssetKind.SKIN) {
                view.findSkinBytesLocal(entry.id()).ifPresent(b -> skins.put(entry.id(), b));
            } else if (entry.kind() == ProjectAssetKind.MODEL_TEXTURE) {
                int slash = entry.id().indexOf('/');
                if (slash > 0) {
                    String modelId = entry.id().substring(0, slash);
                    String key = entry.id().substring(slash + 1);
                    view.findModelTextureBytesLocal(modelId, key)
                            .ifPresent(b -> textures.put(entry.id(), b));
                }
            }
        }
        // Also include live overlay maps (edited after install).
        skins.putAll(view.skinBytesSnapshot());
        textures.putAll(view.modelTextureBytesSnapshot());
        return new ProjectAssetBinaryBundle(skins, textures);
    }
}
