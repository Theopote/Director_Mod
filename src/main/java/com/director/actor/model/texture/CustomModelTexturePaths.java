package com.director.actor.model.texture;

import com.director.actor.asset.project.ProjectAssetIntegrity;
import com.director.actor.asset.project.ProjectAssetLimits;
import com.director.actor.asset.project.ProjectAssetPathSafety;
import com.director.actor.asset.project.ProjectAssetViews;
import com.director.util.WorldIdentifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Resolves persisted Blockbench texture PNG paths inside the current world save. */
public final class CustomModelTexturePaths {
    private CustomModelTexturePaths() {}

    public static Path worldTextureRoot(String modelId) {
        Path save = WorldIdentifier.getWorldSavePath();
        if (save == null || modelId == null || modelId.isBlank()) {
            return null;
        }
        return save.resolve("director").resolve("custom_model_textures")
                .resolve(DirectorRuntimeResourcePack.sanitize(modelId));
    }

    public static Map<String, Path> loadFromWorld(String modelId) {
        Path root = worldTextureRoot(modelId);
        if (root == null || !Files.isDirectory(root)) {
            return Map.of();
        }
        Map<String, Path> textures = new LinkedHashMap<>();
        try (Stream<Path> files = Files.list(root)) {
            for (Path file : files.toList()) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String name = file.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".png")) {
                    continue;
                }
                String textureId = name.substring(0, name.length() - 4);
                textures.put(textureId, file);
            }
        } catch (IOException ignored) {
            return Map.of();
        }
        return textures;
    }

    /**
     * Effective textures for rendering / atlas: project snapshot bytes win over world files.
     * Project bytes are materialized under {@code director/.project_texture_cache/} keyed by
     * content hash so same modelId + different content never aliases GPU cache entries.
     */
    public static Map<String, Path> loadEffective(String modelId) {
        Map<String, Path> textures = new LinkedHashMap<>(loadFromWorld(modelId));
        Set<String> projectKeys = ProjectAssetViews.modelTextureKeys(modelId);
        Path save = WorldIdentifier.getWorldSavePath();
        if (save == null || projectKeys.isEmpty()) {
            return textures;
        }
        Path directorRoot = save.resolve("director");
        Path cacheRoot = directorRoot.resolve(".project_texture_cache")
                .resolve(DirectorRuntimeResourcePack.sanitize(modelId));
        for (String textureKey : projectKeys) {
            // Preview/export path: Export freeze → project overlay (never write shared disk).
            byte[] bytes = ProjectAssetViews.findModelTextureBytes(modelId, textureKey).orElse(null);
            if (bytes == null) continue;
            try {
                String hash = ProjectAssetIntegrity.sha256Hex(bytes);
                Path file = cacheRoot.resolve(hash).resolve(
                        DirectorRuntimeResourcePack.sanitize(textureKey) + ".png");
                ProjectAssetPathSafety.requireInsideRoot(directorRoot, file);
                ProjectAssetPathSafety.rejectSymlinkEscape(file);
                if (Files.isRegularFile(file)
                        && Files.size(file) == bytes.length
                        && java.util.Arrays.equals(
                                ProjectAssetIntegrity.readBounded(
                                        file, ProjectAssetLimits.MAX_BINARY_FILE_BYTES),
                                bytes)) {
                    textures.put(textureKey, file);
                    continue;
                }
                // Same-length corrupt / symlink / first materialize — rewrite under hash key.
                Files.createDirectories(file.getParent());
                Files.write(file, bytes);
                ProjectAssetPathSafety.requireInsideRoot(directorRoot, file);
                ProjectAssetPathSafety.rejectSymlinkEscape(file);
                textures.put(textureKey, file);
            } catch (IOException | RuntimeException ignored) {
                // Fall through to world path if materialization fails.
            }
        }
        return textures;
    }

}
