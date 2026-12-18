package com.director.ui.actor.model;

import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.texture.CustomModelResourceService;
import com.director.actor.model.bbmodel.BbModelImportResult;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import com.director.actor.model.bbmodel.BbModelImporter;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Undoable Blockbench .bbmodel import into project custom rig + model libraries. */
public final class BbModelAssetEditing {
    private static final Pattern ID_SANITIZER = Pattern.compile("[^a-z0-9_\\-:]");
    private static final String DEFAULT_BLOCK_STATE_ID = "minecraft:white_concrete";

    private BbModelAssetEditing() {}

    public static BbModelImportResult importFile(
            TimelineModel model,
            Path file,
            String rigId,
            String modelId,
            Actor actor) throws IOException {
        return importFile(model, file, rigId, modelId, DEFAULT_BLOCK_STATE_ID, actor);
    }

    public static BbModelImportResult importFile(
            TimelineModel model,
            Path file,
            String rigId,
            String modelId,
            String defaultBlockStateId,
            Actor actor) throws IOException {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(file, "file");
        String resolvedRigId = requireNewId(rigId, "骨架");
        String resolvedModelId = requireNewModelId(modelId, "模型");
        BbModelImportResult result = BbModelImporter.importFile(
                file, resolvedRigId, resolvedModelId, defaultBlockStateId);

        // Importer may have already written textures; roll back using import-time prior ownership.
        try {
            Map<Path, byte[]> textureBytes = new java.util.LinkedHashMap<>();
            for (Path texture : result.extractedTextures().values()) {
                textureBytes.put(texture, Files.readAllBytes(texture));
            }
            Map<Path, byte[]> importPriors = result.texturePriorBytes();
            String previousRigId = actor == null ? null : actor.getCustomRigId();
            String previousModelId = actor == null ? null : actor.getCustomModelId();
            CustomRigLibrary rigLibrary = CustomRigLibrary.getInstance();
            CustomModelLibrary modelLibrary = CustomModelLibrary.getInstance();

            TimelineCommandBridge.execute(new StateChangeCommand(model, "Import Blockbench model",
                    () -> {
                        // Authored animations may outlive the model import command.
                        if (com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().all().stream()
                                .noneMatch(asset -> resolvedRigId.equals(asset.rigId())))
                            rigLibrary.remove(resolvedRigId);
                        modelLibrary.remove(resolvedModelId);
                        restoreActorBinding(actor, previousRigId, previousModelId);
                        rollbackTextureWrites(List.copyOf(result.extractedTextures().values()), importPriors);
                    },
                    () -> applyImport(result, textureBytes, importPriors, actor, previousRigId, previousModelId,
                            resolvedRigId, resolvedModelId, rigLibrary, modelLibrary)));
            return result;
        } catch (RuntimeException | IOException failure) {
            rollbackTextureWrites(List.copyOf(result.extractedTextures().values()), result.texturePriorBytes());
            throw failure;
        }
    }

    /** Execute/Redo path: pre-check IDs, then insert only this import's assets with scoped rollback. */
    static void applyImport(
            BbModelImportResult result,
            Map<Path, byte[]> textureBytes,
            Map<Path, byte[]> importPriors,
            Actor actor,
            String previousRigId,
            String previousModelId,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary) {
        // Re-check before mutating so Redo cannot clash with assets created after the first execute.
        if (rigLibrary.contains(resolvedRigId)) {
            throw new IllegalArgumentException("骨架 ID 已存在，请填写新的 ID");
        }
        if (modelLibrary.contains(resolvedModelId)) {
            throw new IllegalArgumentException("模型 ID 已存在，请填写新的 ID");
        }

        TextureWriteBatch texturesWritten = TextureWriteBatch.EMPTY;
        boolean rigInserted = false;
        boolean modelInserted = false;
        boolean actorBound = false;
        try {
            // Re-write committed import bytes; ownership for rollback stays the import-time priors.
            texturesWritten = restoreTextures(textureBytes, importPriors);
            if (!rigLibrary.addIfAbsent(result.rig())) {
                throw new IllegalArgumentException("骨架 ID 已存在，请填写新的 ID");
            }
            rigInserted = true;
            if (!modelLibrary.addIfAbsent(result.model())) {
                throw new IllegalArgumentException("模型 ID 已存在，请填写新的 ID");
            }
            modelInserted = true;
            if (actor != null && actor.getType() == ActorType.CUSTOM) {
                actor.setCustomRigId(resolvedRigId);
                actor.setCustomModelId(resolvedModelId);
                actorBound = true;
                ActorRegistryManager.scheduleSave();
            }
            buildClientResources(result);
        } catch (RuntimeException failure) {
            if (actorBound) {
                restoreActorBinding(actor, previousRigId, previousModelId);
            }
            if (modelInserted) {
                modelLibrary.remove(resolvedModelId);
            }
            if (rigInserted
                    && com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().all().stream()
                    .noneMatch(asset -> resolvedRigId.equals(asset.rigId()))) {
                rigLibrary.remove(resolvedRigId);
            }
            rollbackTextureWrites(texturesWritten.written(), texturesWritten.priorBytes());
            throw failure;
        }
    }

    /** Paths written in this restore plus any prior content that must be restored on rollback. */
    record TextureWriteBatch(List<Path> written, Map<Path, byte[]> priorBytes) {
        static final TextureWriteBatch EMPTY = new TextureWriteBatch(List.of(), Map.of());
    }

    /**
     * Writes textures one-by-one. If a path already existed, its prior bytes are restored on failure
     * instead of deleting the file (REPLACE_EXISTING must not destroy foreign/prior content).
     */
    static TextureWriteBatch restoreTextures(Map<Path, byte[]> textures) {
        return restoreTextures(textures, null);
    }

    /**
     * @param importPriors optional import-time snapshots; when non-null, used as the rollback baseline
     *                     instead of re-reading disk (which may already hold importer output).
     */
    static TextureWriteBatch restoreTextures(Map<Path, byte[]> textures, Map<Path, byte[]> importPriors) {
        List<Path> written = new ArrayList<>();
        Map<Path, byte[]> priorBytes = new java.util.LinkedHashMap<>();
        if (importPriors != null) {
            priorBytes.putAll(importPriors);
        }
        java.util.Set<Path> claimed = new java.util.HashSet<>(priorBytes.keySet());
        try {
            for (var entry : textures.entrySet()) {
                Path target = entry.getKey();
                Files.createDirectories(target.getParent());
                if (!claimed.contains(target)) {
                    claimed.add(target);
                    if (importPriors == null && Files.exists(target)) {
                        priorBytes.put(target, Files.readAllBytes(target));
                    }
                    // When importPriors is provided: absent key means "did not exist before import".
                }
                Path temporary = Files.createTempFile(target.getParent(), "director-texture-", ".tmp");
                try {
                    Files.write(temporary, entry.getValue());
                    try {
                        Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                    } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                        Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(temporary);
                }
                if (!written.contains(target)) {
                    written.add(target);
                }
            }
        } catch (IOException failure) {
            rollbackTextureWrites(written, priorBytes);
            throw new java.io.UncheckedIOException("Unable to restore imported model textures", failure);
        }
        return new TextureWriteBatch(List.copyOf(written), Map.copyOf(priorBytes));
    }

    /** Restores prior content for overwritten paths; deletes only paths that did not previously exist. */
    static void rollbackTextureWrites(List<Path> written, Map<Path, byte[]> priorBytes) {
        if (written == null) {
            return;
        }
        for (int i = written.size() - 1; i >= 0; i--) {
            Path path = written.get(i);
            if (path == null) {
                continue;
            }
            byte[] prior = priorBytes != null ? priorBytes.get(path) : null;
            try {
                if (prior != null) {
                    Files.write(path, prior);
                } else {
                    Files.deleteIfExists(path);
                }
            } catch (IOException ignored) {
                // Best-effort rollback.
            }
        }
    }

    /**
     * Builds client GPU resources only when a real client is present.
     * Missing Fabric launcher / client (unit tests, dedicated server) is skipped.
     * Real client build failures propagate so {@link #applyImport} can roll back.
     */
    static void buildClientResources(BbModelImportResult result) {
        final EnvType environment;
        try {
            environment = FabricLoader.getInstance().getEnvironmentType();
        } catch (RuntimeException | ExceptionInInitializerError | NoClassDefFoundError missingLauncher) {
            // FabricLauncherBase.getLauncher() is null in plain unit tests.
            return;
        }
        if (environment != EnvType.CLIENT) {
            return;
        }
        final MinecraftClient client;
        try {
            client = MinecraftClient.getInstance();
        } catch (RuntimeException missingBootstrap) {
            return;
        }
        if (client == null) {
            return;
        }
        CustomModelResourceService.buildForModel(
                result.model(),
                result.extractedTextures(),
                result.textureAtlasWidth(),
                result.textureAtlasHeight());
    }

    public static String suggestRigId(Path file) {
        return "project:" + sanitizeIdStem(file);
    }

    public static String suggestModelId(Path file) {
        return "project:" + sanitizeIdStem(file) + "_model";
    }

    private static void restoreActorBinding(Actor actor, String rigId, String modelId) {
        if (actor == null) {
            return;
        }
        actor.setCustomRigId(rigId);
        actor.setCustomModelId(modelId);
        ActorRegistryManager.scheduleSave();
    }

    private static void deleteExtractedTextures(Map<String, Path> extractedTextures) {
        if (extractedTextures == null || extractedTextures.isEmpty()) {
            return;
        }
        deletePaths(extractedTextures.values());
    }

    private static void deletePaths(Iterable<Path> paths) {
        if (paths == null) {
            return;
        }
        for (Path path : paths) {
            if (path == null) {
                continue;
            }
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignored) {
                // Best-effort cleanup; orphaned PNGs are harmless.
            }
        }
    }

    private static String requireNewId(String id, String label) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(label + " ID 不能为空");
        }
        String trimmed = id.trim();
        if (CustomRigLibrary.getInstance().contains(trimmed)) {
            throw new IllegalArgumentException(label + " ID 已存在，请填写新的 ID");
        }
        return trimmed;
    }

    private static String requireNewModelId(String id, String label) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(label + " ID 不能为空");
        }
        String trimmed = id.trim();
        if (CustomModelLibrary.getInstance().contains(trimmed)) {
            throw new IllegalArgumentException(label + " ID 已存在，请填写新的 ID");
        }
        return trimmed;
    }

    private static String sanitizeIdStem(Path file) {
        Path fileName = file.getFileName();
        String stem = fileName == null ? "bbmodel" : fileName.toString();
        int dot = stem.lastIndexOf('.');
        if (dot > 0) {
            stem = stem.substring(0, dot);
        }
        stem = stem.toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        stem = ID_SANITIZER.matcher(stem).replaceAll("");
        return stem.isBlank() ? "bbmodel" : stem;
    }
}
