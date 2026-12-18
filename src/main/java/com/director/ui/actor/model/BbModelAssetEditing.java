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
import com.director.persistence.AtomicFileWriter;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.commands.BbModelImportCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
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
    private static final Logger LOGGER = LoggerFactory.getLogger(BbModelAssetEditing.class);
    private static final Pattern ID_SANITIZER = Pattern.compile("[^a-z0-9_\\-:]");
    private static final String DEFAULT_BLOCK_STATE_ID = "minecraft:white_concrete";

    /** Test-only fault injection: next {@link #rollbackTextureWrites} throws once. */
    public static volatile boolean failNextTextureRollback;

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

        List<Path> extractedPaths = List.copyOf(result.extractedTextures().values());
        Map<Path, byte[]> importPriors = result.texturePriorBytes();
        // True until a path that owns texture cleanup finishes (command compensate or explicit rollback).
        boolean needsImporterRollback = true;
        try {
            Map<Path, byte[]> textureBytes = new java.util.LinkedHashMap<>();
            for (Path texture : extractedPaths) {
                textureBytes.put(texture, Files.readAllBytes(texture));
            }
            String previousRigId = actor == null ? null : actor.getCustomRigId();
            String previousModelId = actor == null ? null : actor.getCustomModelId();
            CustomRigLibrary rigLibrary = CustomRigLibrary.getInstance();
            CustomModelLibrary modelLibrary = CustomModelLibrary.getInstance();

            BbModelImportCommand importCommand = new BbModelImportCommand(
                    model,
                    result,
                    textureBytes,
                    importPriors,
                    actor,
                    previousRigId,
                    previousModelId,
                    resolvedRigId,
                    resolvedModelId,
                    rigLibrary,
                    modelLibrary);
            TimelineCommand.Result commandResult;
            try {
                commandResult = TimelineCommandBridge.execute(importCommand);
            } catch (IllegalStateException bridgeFailure) {
                // Unbound history throws before the command runs — importer still owns rollback.
                if (bridgeFailure.getMessage() != null
                        && bridgeFailure.getMessage().startsWith("Timeline command history is not bound")) {
                    throw bridgeFailure;
                }
                needsImporterRollback = false;
                throw bridgeFailure;
            } catch (RuntimeException commandFailure) {
                // Command execute threw after BaseTimelineCommand.compensateExecute.
                needsImporterRollback = false;
                throw commandFailure;
            }

            if (commandResult != TimelineCommand.Result.APPLIED) {
                // Command never took ownership — single rollback exit for importer disk writes.
                rollbackTextureWrites(extractedPaths, importPriors);
                needsImporterRollback = false;
                throw new IllegalStateException(
                        "Blockbench import command was not applied (" + commandResult + ")");
            }
            needsImporterRollback = false;
            return result;
        } catch (RuntimeException | IOException failure) {
            if (needsImporterRollback) {
                try {
                    rollbackTextureWrites(extractedPaths, importPriors);
                } catch (RuntimeException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            throw failure;
        }
    }

    /**
     * Execute/Redo path: snapshots <em>current</em> disk bytes as the failure baseline for this
     * execution, then writes import payload and registers assets.
     *
     * @return write batch whose {@link TextureWriteBatch#priorBytes()} is the undo baseline for
     *         this successful execution
     */
    public static TextureWriteBatch applyImportCapturingPriors(
            BbModelImportResult result,
            Map<Path, byte[]> textureBytes,
            Actor actor,
            String previousRigId,
            String previousModelId,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary) {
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
            // null importPriors ⇒ capture execution-time disk state for this write batch.
            texturesWritten = restoreTextures(textureBytes, null);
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
            return texturesWritten;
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

    /** Removes imported assets and restores prior actor binding (textures handled separately). */
    public static void revertImportAssets(
            BbModelImportResult result,
            Actor actor,
            String previousRigId,
            String previousModelId,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary) {
        if (com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().all().stream()
                .noneMatch(asset -> resolvedRigId.equals(asset.rigId()))) {
            rigLibrary.remove(resolvedRigId);
        }
        modelLibrary.remove(resolvedModelId);
        restoreActorBinding(actor, previousRigId, previousModelId);
    }

    /**
     * Execute/Redo path used by legacy callers: snapshots current disk bytes, then applies.
     * Prefer {@link #applyImportCapturingPriors} when the prior map must be retained for Undo.
     */
    static void applyImport(
            BbModelImportResult result,
            Map<Path, byte[]> textureBytes,
            Actor actor,
            String previousRigId,
            String previousModelId,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary) {
        applyImportCapturingPriors(
                result, textureBytes, actor, previousRigId, previousModelId,
                resolvedRigId, resolvedModelId, rigLibrary, modelLibrary);
    }

    /** Paths written in this restore plus any prior content that must be restored on rollback. */
    public record TextureWriteBatch(List<Path> written, Map<Path, byte[]> priorBytes) {
        static final TextureWriteBatch EMPTY = new TextureWriteBatch(List.of(), Map.of());
    }

    public static TextureWriteBatch restoreTextures(Map<Path, byte[]> textures) {
        return restoreTextures(textures, null);
    }

    /**
     * @param importPriors when non-null, used as rollback baseline without re-reading disk;
     *                     when null, each path's current on-disk bytes are snapshotted once
     *                     before overwrite (execution-time prior for Redo safety).
     */
    public static TextureWriteBatch restoreTextures(Map<Path, byte[]> textures, Map<Path, byte[]> importPriors) {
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
                }
                writeTextureAtomically(target, entry.getValue());
                if (!written.contains(target)) {
                    written.add(target);
                }
            }
        } catch (IOException failure) {
            rollbackTextureWrites(written, priorBytes);
            throw new UncheckedIOException("Unable to restore imported model textures", failure);
        }
        return new TextureWriteBatch(List.copyOf(written), Map.copyOf(priorBytes));
    }

    private static void writeTextureAtomically(Path target, byte[] bytes) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), "director-texture-", ".tmp");
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Restores prior content for overwritten paths; deletes only paths that did not previously exist.
     * Incomplete rollback throws — callers must not report success when user assets failed to restore.
     */
    public static void rollbackTextureWrites(List<Path> written, Map<Path, byte[]> priorBytes) {
        if (failNextTextureRollback) {
            failNextTextureRollback = false;
            throw new UncheckedIOException(new IOException("injected texture rollback failure"));
        }
        if (written == null) {
            return;
        }
        List<String> failures = new ArrayList<>();
        for (int i = written.size() - 1; i >= 0; i--) {
            Path path = written.get(i);
            if (path == null) {
                continue;
            }
            byte[] prior = priorBytes != null ? priorBytes.get(path) : null;
            try {
                if (prior != null) {
                    AtomicFileWriter.write(path, p -> Files.write(p, prior));
                } else {
                    Files.deleteIfExists(path);
                }
            } catch (IOException rollbackFailure) {
                LOGGER.error("[BbModelAssetEditing] texture rollback failed for {}", path, rollbackFailure);
                failures.add(path + ": " + rollbackFailure.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            throw new UncheckedIOException(
                    new IOException("Texture rollback incomplete: " + String.join("; ", failures)));
        }
    }

    static void buildClientResources(BbModelImportResult result) {
        final EnvType environment;
        try {
            environment = FabricLoader.getInstance().getEnvironmentType();
        } catch (RuntimeException | ExceptionInInitializerError | NoClassDefFoundError missingLauncher) {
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
