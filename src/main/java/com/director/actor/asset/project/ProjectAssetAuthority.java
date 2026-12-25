package com.director.actor.asset.project;

import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.texture.CustomModelTexturePaths;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.util.WorldIdentifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * Save / dependency-collect authority: project overlay &gt; shared editor / disk.
 * Never consults {@link com.director.export.video.ExportResourceViews} — export freeze
 * must not rewrite the next project save.
 */
public final class ProjectAssetAuthority {
    private ProjectAssetAuthority() {}

    /** Project-merge when a project overlay is active; otherwise the shared editor library. */
    public static AnimationAssetLibrary animations() {
        return ProjectAssetViews.resolve(
                AnimationAssetLibrary.class, AnimationAssetLibrary.getEditorInstance());
    }

    public static CustomRigLibrary rigs() {
        return ProjectAssetViews.resolve(
                CustomRigLibrary.class, CustomRigLibrary.getEditorInstance());
    }

    public static CustomModelLibrary models() {
        return ProjectAssetViews.resolve(
                CustomModelLibrary.class, CustomModelLibrary.getEditorInstance());
    }

    public static Optional<AnimationAsset> findAnimation(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return animations().find(id);
    }

    public static Optional<RigDefinition> findRig(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return rigs().find(id);
    }

    public static Optional<CustomModelDefinition> findModel(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        return models().find(id);
    }

    /**
     * Save-path binary resolve: project overlay bytes → shared disk (never export freeze).
     * Returns a defensive copy. Missing file → empty; security / budget → {@link ProjectAssetAccessException}.
     */
    public static Optional<byte[]> findSkinBytesForSave(String relativePath)
            throws ProjectAssetAccessException {
        if (relativePath == null || relativePath.isBlank()) return Optional.empty();
        String relative;
        try {
            relative = ProjectAssetPathSafety.requireSafeRelativePath(relativePath.trim());
        } catch (RuntimeException illegal) {
            throw new ProjectAssetAccessException(
                    ProjectAssetAccessException.Kind.SECURITY, illegal.getMessage(), illegal);
        }
        Optional<byte[]> project = ProjectAssetViews.findSkinBytesLocalStatic(relative);
        if (project.isPresent()) return Optional.of(project.get().clone());
        return readSharedSkin(relative).map(byte[]::clone);
    }

    /** Save-path model texture: project overlay → shared disk (never export freeze). */
    public static Optional<byte[]> findModelTextureBytesForSave(String modelId, String textureKey)
            throws ProjectAssetAccessException {
        if (modelId == null || textureKey == null || modelId.isBlank() || textureKey.isBlank()) {
            return Optional.empty();
        }
        Optional<byte[]> project = ProjectAssetViews.findModelTextureBytesLocalStatic(modelId, textureKey);
        if (project.isPresent()) return Optional.of(project.get().clone());
        return readSharedModelTexture(modelId, textureKey).map(byte[]::clone);
    }

    /**
     * Shared-disk skin read. Empty only when the world path is unavailable or the file is absent.
     * Path escape / symlink / budget throw {@link ProjectAssetAccessException}.
     */
    static Optional<byte[]> readSharedSkin(String relative) throws ProjectAssetAccessException {
        Path world = WorldIdentifier.getWorldSavePath();
        if (world == null) return Optional.empty();
        Path directorRoot = world.resolve("director");
        Path file = directorRoot.resolve(relative.replace('/', java.io.File.separatorChar)).normalize();
        try {
            ProjectAssetPathSafety.requireInsideRoot(directorRoot, file);
            ProjectAssetPathSafety.rejectSymlinkEscape(file);
            if (!Files.isRegularFile(file)) return Optional.empty();
            return Optional.of(ProjectAssetIntegrity.readBounded(file, ProjectAssetLimits.MAX_BINARY_FILE_BYTES));
        } catch (ProjectAssetAccessException access) {
            throw access;
        } catch (IOException | RuntimeException failure) {
            throw classifySharedRead(failure);
        }
    }

    static Optional<byte[]> readSharedModelTexture(String modelId, String textureKey)
            throws ProjectAssetAccessException {
        try {
            Map<String, Path> textures = CustomModelTexturePaths.loadFromWorld(modelId);
            Path file = textures.get(textureKey);
            if (file == null || !Files.isRegularFile(file)) {
                Path root = CustomModelTexturePaths.worldTextureRoot(modelId);
                if (root != null) file = root.resolve(textureKey + ".png");
            }
            if (file == null || !Files.isRegularFile(file)) return Optional.empty();
            Path root = CustomModelTexturePaths.worldTextureRoot(modelId);
            if (root != null) ProjectAssetPathSafety.requireInsideRoot(root, file);
            ProjectAssetPathSafety.rejectSymlinkEscape(file);
            return Optional.of(ProjectAssetIntegrity.readBounded(file, ProjectAssetLimits.MAX_BINARY_FILE_BYTES));
        } catch (ProjectAssetAccessException access) {
            throw access;
        } catch (IOException | RuntimeException failure) {
            throw classifySharedRead(failure);
        }
    }

    private static ProjectAssetAccessException classifySharedRead(Exception failure) {
        String message = failure.getMessage();
        if (failure instanceof IllegalArgumentException
                || ProjectAssetAccessException.isSecurityMessage(message)) {
            return new ProjectAssetAccessException(
                    ProjectAssetAccessException.Kind.SECURITY, message, failure);
        }
        if (ProjectAssetAccessException.isBudgetMessage(message)) {
            return new ProjectAssetAccessException(
                    ProjectAssetAccessException.Kind.BUDGET, message, failure);
        }
        return new ProjectAssetAccessException(
                ProjectAssetAccessException.Kind.IO, message, failure);
    }
}
