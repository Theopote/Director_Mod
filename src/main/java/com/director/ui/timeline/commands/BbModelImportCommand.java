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
    }

    @Override
    protected void doUndo() {
        if (!applied) {
            setResult(TimelineCommand.Result.NO_CHANGE);
            return;
        }
        assertTexturesMatchLastWrite();
        BbModelAssetEditing.revertImportAssets(
                result, actor, previousRigId, previousModelId,
                resolvedRigId, resolvedModelId, rigLibrary, modelLibrary);
        try {
            BbModelAssetEditing.rollbackTextureWrites(texturePaths, undoTextureBaseline);
        } catch (RuntimeException textureFailure) {
            // Assets already reverted — locally re-apply full post-execute state before failing.
            try {
                reapplyPostExecuteState();
            } catch (RuntimeException compensateFailure) {
                textureFailure.addSuppressed(compensateFailure);
            }
            throw textureFailure;
        }
        applied = false;
    }

    @Override
    protected void compensateUndo() {
        if (applied) {
            // Failed before clearing applied (e.g. conflict check) — post-execute state intact.
            return;
        }
        LOGGER.error("[BbModelImportCommand] compensating failed undo by re-applying import");
        reapplyPostExecuteState();
        applied = true;
    }

    @Override
    protected void compensateExecute() {
        try {
            BbModelAssetEditing.revertImportAssets(
                    result, actor, previousRigId, previousModelId,
                    resolvedRigId, resolvedModelId, rigLibrary, modelLibrary);
        } catch (RuntimeException assetCompensateFailure) {
            LOGGER.error("[BbModelImportCommand] asset compensate after failed execute",
                    assetCompensateFailure);
        }
        // applyImportCapturingPriors already restored its execution-time texture batch on failure.
        // Only the first Execute still needs importer pre-write ownership (A) restored here.
        if (!completedAtLeastOneApply) {
            BbModelAssetEditing.rollbackTextureWrites(texturePaths, undoTextureBaseline);
        }
        applied = false;
    }

    private void reapplyPostExecuteState() {
        BbModelAssetEditing.applyImportCapturingPriors(
                result, texturePayload, actor, previousRigId, previousModelId,
                resolvedRigId, resolvedModelId, rigLibrary, modelLibrary);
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
