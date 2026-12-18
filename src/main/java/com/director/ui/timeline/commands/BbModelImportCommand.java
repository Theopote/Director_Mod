package com.director.ui.timeline.commands;

import com.director.actor.Actor;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.bbmodel.BbModelImportResult;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.timeline.model.TimelineModel;
import com.director.ui.actor.model.BbModelAssetEditing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Undoable Blockbench import with per-execution texture undo baselines.
 * <p>
 * First Execute keeps the importer's pre-write priors as the Undo baseline. Each successful
 * Redo snapshots disk state before writing and stores that as the next Undo baseline. Undo
 * refuses to overwrite when disk content no longer matches the bytes this command last wrote.
 * <p>
 * Asset compensation is ownership-based: {@link #compensateExecute()} never deletes library
 * entries by ID alone. {@link BbModelAssetEditing#applyImportCapturingPriors} rolls back only
 * mutations it performed; pre-check ID conflicts are a no-op for assets.
 */
public final class BbModelImportCommand extends BaseTimelineCommand {
    private static final Logger LOGGER = LoggerFactory.getLogger(BbModelImportCommand.class);

    private final BbModelImportResult result;
    private final Map<Path, byte[]> texturePayload;
    private final List<Path> texturePaths;
    private final Actor actor;
    private final String previousRigId;
    private final String previousModelId;
    private final String resolvedRigId;
    private final String resolvedModelId;
    private final CustomRigLibrary rigLibrary;
    private final CustomModelLibrary modelLibrary;

    /** Baseline restored by the next Undo (updated after every successful redo). */
    private final Map<Path, byte[]> undoTextureBaseline = new LinkedHashMap<>();
    /** Bytes this command expects on disk after the last successful write (for conflict checks). */
    private final Map<Path, byte[]> lastWrittenExpected = new LinkedHashMap<>();
    private boolean applied;
    private boolean completedAtLeastOneApply;
    /** Non-null while an Undo has partially mutated assets and needs selective restore. */
    private BbModelAssetEditing.AssetRevertResult pendingUndoRevert;

    public BbModelImportCommand(
            TimelineModel model,
            BbModelImportResult result,
            Map<Path, byte[]> texturePayload,
            Map<Path, byte[]> initialUndoBaseline,
            Actor actor,
            String previousRigId,
            String previousModelId,
            String resolvedRigId,
            String resolvedModelId,
            CustomRigLibrary rigLibrary,
            CustomModelLibrary modelLibrary) {
        super(model, "bbmodel_imported");
        this.result = result;
        this.texturePayload = Map.copyOf(texturePayload);
        this.texturePaths = List.copyOf(texturePayload.keySet());
        this.actor = actor;
        this.previousRigId = previousRigId;
        this.previousModelId = previousModelId;
        this.resolvedRigId = resolvedRigId;
        this.resolvedModelId = resolvedModelId;
        this.rigLibrary = rigLibrary;
        this.modelLibrary = modelLibrary;
        if (initialUndoBaseline != null) {
            undoTextureBaseline.putAll(initialUndoBaseline);
        }
    }

    @Override
    protected void doExecute() {
        BbModelAssetEditing.TextureWriteBatch batch =
                BbModelAssetEditing.applyImportCapturingPriors(
                        result, texturePayload, actor, previousRigId, previousModelId,
                        resolvedRigId, resolvedModelId, rigLibrary, modelLibrary);
        if (completedAtLeastOneApply) {
            // Redo: next Undo must restore whatever was on disk immediately before this write.
            undoTextureBaseline.clear();
            undoTextureBaseline.putAll(batch.priorBytes());
        }
        // First Execute keeps ctor initialUndoBaseline (importer pre-write ownership).
        completedAtLeastOneApply = true;
        lastWrittenExpected.clear();
        lastWrittenExpected.putAll(texturePayload);
        applied = true;
        pendingUndoRevert = null;
    }

    @Override
    protected void doUndo() {
        if (!applied) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        assertTexturesMatchLastWrite();

        BbModelAssetEditing.AssetRevertResult reverted = BbModelAssetEditing.AssetRevertResult.NONE;
        boolean assetsTouched = false;
        try {
            reverted = BbModelAssetEditing.revertImportAssets(
                    result, actor, previousRigId, previousModelId,
                    resolvedRigId, resolvedModelId, rigLibrary, modelLibrary);
            assetsTouched = true;
            pendingUndoRevert = reverted;
            BbModelAssetEditing.rollbackTextureWrites(texturePaths, undoTextureBaseline);
            applied = false;
            pendingUndoRevert = null;
        } catch (RuntimeException failure) {
            if (assetsTouched) {
                try {
                    BbModelAssetEditing.restorePostExecuteAssets(
                            result, texturePayload, actor, resolvedRigId, resolvedModelId,
                            rigLibrary, modelLibrary, reverted);
                    applied = true;
                    pendingUndoRevert = null;
                } catch (RuntimeException compensateFailure) {
                    failure.addSuppressed(compensateFailure);
                    LOGGER.error(
                            "[BbModelImportCommand] undo compensation incomplete; "
                                    + "libraries/disk may be inconsistent (modelRemoved={}, rigRemoved={}, "
                                    + "actorRestored={}, rigRetained={})",
                            reverted.modelRemoved(),
                            reverted.rigRemoved(),
                            reverted.actorRestored(),
                            reverted.rigRetainedDueToAnimation(),
                            compensateFailure);
                    // Keep applied=true so history still treats this as the live post-execute command.
                    applied = true;
                }
            }
            throw failure;
        }
    }

    @Override
    protected void compensateUndo() {
        if (pendingUndoRevert != null) {
            LOGGER.error("[BbModelImportCommand] framework compensateUndo for pending partial undo");
            try {
                BbModelAssetEditing.restorePostExecuteAssets(
                        result, texturePayload, actor, resolvedRigId, resolvedModelId,
                        rigLibrary, modelLibrary, pendingUndoRevert);
                applied = true;
            } catch (RuntimeException compensateFailure) {
                LOGGER.error("[BbModelImportCommand] compensateUndo failed", compensateFailure);
                throw compensateFailure;
            } finally {
                pendingUndoRevert = null;
            }
            return;
        }
        if (!applied) {
            LOGGER.error("[BbModelImportCommand] compensateUndo: applied cleared without successful undo");
            BbModelAssetEditing.restorePostExecuteAssets(
                    result, texturePayload, actor, resolvedRigId, resolvedModelId,
                    rigLibrary, modelLibrary,
                    new BbModelAssetEditing.AssetRevertResult(true, true, true, false));
            applied = true;
        }
    }

    /**
     * Execute failure hook. Does <em>not</em> delete library assets by target ID.
     * {@link BbModelAssetEditing#applyImportCapturingPriors} already rolls back only mutations it
     * made; a pre-check ID conflict is therefore an asset no-op here.
     */
    @Override
    protected void compensateExecute() {
        // First Execute only: restore importer pre-write disk ownership (A). Redo failures must
        // not rewrite disk using the stale first-import baseline.
        if (!completedAtLeastOneApply) {
            try {
                BbModelAssetEditing.rollbackTextureWrites(texturePaths, undoTextureBaseline);
            } catch (RuntimeException textureCompensateFailure) {
                LOGGER.error("[BbModelImportCommand] importer texture compensate after failed execute",
                        textureCompensateFailure);
                throw textureCompensateFailure;
            }
        }
        applied = false;
        pendingUndoRevert = null;
    }

    private void assertTexturesMatchLastWrite() {
        for (Path path : texturePaths) {
            byte[] expected = lastWrittenExpected.get(path);
            if (expected == null) {
                continue;
            }
            try {
                if (!Files.exists(path)) {
                    throw new IllegalStateException(
                            "Texture conflict: expected written file missing: " + path);
                }
                byte[] current = Files.readAllBytes(path);
                if (!Arrays.equals(current, expected)) {
                    throw new IllegalStateException(
                            "Texture conflict: file was modified externally since import/redo: " + path);
                }
            } catch (IOException io) {
                throw new IllegalStateException("Unable to verify texture ownership: " + path, io);
            }
        }
    }

    @Override
    public String getDescription() {
        return "Import Blockbench model";
    }

    @Override
    public boolean canUndo() {
        return applied;
    }
}
