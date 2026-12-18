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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Undoable Blockbench .bbmodel import into project custom rig + model libraries. */
public final class BbModelAssetEditing {
    private static final Logger LOGGER = LoggerFactory.getLogger(BbModelAssetEditing.class);
    private static final Pattern ID_SANITIZER = Pattern.compile("[^a-z0-9_\\-:]");
    private static final String DEFAULT_BLOCK_STATE_ID = "minecraft:white_concrete";

    private static final AtomicInteger TEXTURE_ROLLBACK_CALLS = new AtomicInteger();
    private static final ThreadLocal<Integer> FAIL_NEXT_TEXTURE_ROLLBACKS =
            ThreadLocal.withInitial(() -> 0);

    private BbModelAssetEditing() {}

    /**
     * Test-only scoped fault injection for {@link #rollbackTextureWrites}.
     * Always use try-with-resources so injection cannot leak across tests.
     */
    public static final class TextureRollbackFaultScope implements AutoCloseable {
        private TextureRollbackFaultScope() {}

        @Override
        public void close() {
            FAIL_NEXT_TEXTURE_ROLLBACKS.remove();
        }
    }

    /** Test-only: next {@code count} rollback calls throw; clear via {@link TextureRollbackFaultScope#close()}. */
    public static TextureRollbackFaultScope installFailNextTextureRollback(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count must be >= 0");
        }
        FAIL_NEXT_TEXTURE_ROLLBACKS.set(count);
        return new TextureRollbackFaultScope();
    }

    public static TextureRollbackFaultScope installFailNextTextureRollback() {
        return installFailNextTextureRollback(1);
    }

    /** Test-only: cumulative {@link #rollbackTextureWrites} invocations since last reset. */
    public static int textureRollbackCallCount() {
        return TEXTURE_ROLLBACK_CALLS.get();
    }

    public static void resetTextureRollbackCallCount() {
        TEXTURE_ROLLBACK_CALLS.set(0);
    }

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

            if (!TimelineCommandBridge.isBound()) {
                // Command never runs — importer remains the sole rollback owner.
                throw new IllegalStateException(
                        "Timeline command history is not bound: Import Blockbench model");
            }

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
            } catch (RuntimeException commandFailure) {
                // Command framework ran (and may have compensated). Do not double-rollback.
                needsImporterRollback = false;
                throw commandFailure;
            }

            if (commandResult != TimelineCommand.Result.APPLIED) {
                // Claim rollback ownership before attempting so a throwing rollback cannot re-enter.
                needsImporterRollback = false;
                try {
                    rollbackTextureWrites(extractedPaths, importPriors);
                } catch (RuntimeException rollbackFailure) {
                    IllegalStateException failure = new IllegalStateException(
                            "Blockbench import command was not applied (" + commandResult + ")");
                    failure.addSuppressed(rollbackFailure);
                    throw failure;
                }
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
     * <p>
     * On failure this method rolls back <em>only mutations it performed</em> and rethrows the
     * original business exception (compensation failures attached via {@link Throwable#addSuppressed}).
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
            compensateApplyFailure(
                    failure, actor, previousRigId, previousModelId,
                    resolvedRigId, resolvedModelId, rigLibrary, modelLibrary,
                    texturesWritten, rigInserted, modelInserted, actorBound);
            throw failure;
        }
    }

    private static void compensateApplyFailure(
            RuntimeException failure,
            Actor actor,
            String previousRigId,
            String previousModelId,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary,
            TextureWriteBatch texturesWritten,
            boolean rigInserted,
            boolean modelInserted,
            boolean actorBound) {
        if (actorBound) {
            try {
                restoreActorBinding(actor, previousRigId, previousModelId);
            } catch (RuntimeException compensateFailure) {
                failure.addSuppressed(compensateFailure);
                LOGGER.error("[BbModelAssetEditing] actor binding compensate failed", compensateFailure);
            }
        }
        if (modelInserted) {
            try {
                modelLibrary.remove(resolvedModelId);
            } catch (RuntimeException compensateFailure) {
                failure.addSuppressed(compensateFailure);
                LOGGER.error("[BbModelAssetEditing] model remove compensate failed", compensateFailure);
            }
        }
        if (rigInserted) {
            try {
                if (com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().all().stream()
                        .noneMatch(asset -> resolvedRigId.equals(asset.rigId()))) {
                    rigLibrary.remove(resolvedRigId);
                }
            } catch (RuntimeException compensateFailure) {
                failure.addSuppressed(compensateFailure);
                LOGGER.error("[BbModelAssetEditing] rig remove compensate failed", compensateFailure);
            }
        }
        try {
            rollbackTextureWrites(texturesWritten.written(), texturesWritten.priorBytes());
        } catch (RuntimeException compensateFailure) {
            failure.addSuppressed(compensateFailure);
            LOGGER.error("[BbModelAssetEditing] texture compensate failed", compensateFailure);
        }
    }

    /**
     * Removes assets created by a successful import and restores prior actor binding.
     * Returns what actually changed so callers can compensate selectively.
     */
    public static AssetRevertResult revertImportAssets(
            BbModelImportResult result,
            Actor actor,
            String previousRigId,
            String previousModelId,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary) {
        boolean animRefs = com.director.actor.animation.asset.AnimationAssetLibrary.getInstance().all().stream()
                .anyMatch(asset -> resolvedRigId.equals(asset.rigId()));
        boolean rigRemoved = false;
        boolean rigRetainedDueToAnimation = false;
        if (animRefs) {
            rigRetainedDueToAnimation = rigLibrary.contains(resolvedRigId);
        } else {
            rigRemoved = rigLibrary.remove(resolvedRigId);
        }
        boolean modelRemoved = modelLibrary.remove(resolvedModelId);
        boolean actorRestored = false;
        if (actor != null) {
            String currentRig = actor.getCustomRigId();
            String currentModel = actor.getCustomModelId();
            if (Objects.equals(currentRig, resolvedRigId) || Objects.equals(currentModel, resolvedModelId)) {
                restoreActorBinding(actor, previousRigId, previousModelId);
                actorRestored = true;
            }
        }
        return new AssetRevertResult(modelRemoved, rigRemoved, actorRestored, rigRetainedDueToAnimation);
    }

    /**
     * Restores post-execute library/actor/texture state after a partial undo, without requiring
     * absent rig IDs when the rig was retained due to animation references.
     */
    public static void restorePostExecuteAssets(
            BbModelImportResult result,
            Map<Path, byte[]> texturePayload,
            Actor actor,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary,
            AssetRevertResult reverted) {
        RuntimeException primary = null;
        try {
            restoreTextures(texturePayload, null);
        } catch (RuntimeException failure) {
            primary = failure;
            LOGGER.error("[BbModelAssetEditing] post-execute texture restore failed", failure);
        }
        if (reverted.rigRemoved() && !rigLibrary.contains(resolvedRigId)) {
            try {
                if (!rigLibrary.addIfAbsent(result.rig())) {
                    throw new IllegalStateException("Unable to restore rig after partial undo: " + resolvedRigId);
                }
            } catch (RuntimeException failure) {
                primary = attachOrPrimary(primary, failure);
            }
        }
        if (!modelLibrary.contains(resolvedModelId)) {
            try {
                if (!modelLibrary.addIfAbsent(result.model())) {
                    throw new IllegalStateException(
                            "Unable to restore model after partial undo: " + resolvedModelId);
                }
            } catch (RuntimeException failure) {
                primary = attachOrPrimary(primary, failure);
            }
        }
        if (reverted.actorRestored() && actor != null && actor.getType() == ActorType.CUSTOM) {
            try {
                actor.setCustomRigId(resolvedRigId);
                actor.setCustomModelId(resolvedModelId);
                ActorRegistryManager.scheduleSave();
            } catch (RuntimeException failure) {
                primary = attachOrPrimary(primary, failure);
            }
        }
        if (primary != null) {
            throw primary;
        }
    }

    private static RuntimeException attachOrPrimary(RuntimeException primary, RuntimeException next) {
        if (primary == null) {
            return next;
        }
        primary.addSuppressed(next);
        return primary;
    }

    /** What {@link #revertImportAssets} actually changed. */
    public record AssetRevertResult(
            boolean modelRemoved,
            boolean rigRemoved,
            boolean actorRestored,
            boolean rigRetainedDueToAnimation) {
        public static final AssetRevertResult NONE = new AssetRevertResult(false, false, false, false);

        public boolean anyChange() {
            return modelRemoved || rigRemoved || actorRestored;
        }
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
            UncheckedIOException business = new UncheckedIOException(
                    "Unable to restore imported model textures", failure);
            try {
                rollbackTextureWrites(written, priorBytes);
            } catch (RuntimeException rollbackFailure) {
                business.addSuppressed(rollbackFailure);
            }
            throw business;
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
        TEXTURE_ROLLBACK_CALLS.incrementAndGet();
        int injected = FAIL_NEXT_TEXTURE_ROLLBACKS.get();
        if (injected > 0) {
            FAIL_NEXT_TEXTURE_ROLLBACKS.set(injected - 1);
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
