package com.director.ui.timeline.commands;

import com.director.actor.Actor;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorType;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.actor.animation.asset.AnimationAssetLibrary;
import com.director.actor.animation.asset.AnimationLoopMode;
import com.director.actor.model.BoneCuboid;
import com.director.actor.model.CustomModelDefinition;
import com.director.actor.model.CustomModelLibrary;
import com.director.actor.model.bbmodel.BbModelImportResult;
import com.director.actor.rig.skeleton.BoneCapabilities;
import com.director.actor.rig.skeleton.BoneDefinition;
import com.director.actor.rig.skeleton.BoneTransform;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.actor.model.BbModelAssetEditing;
import com.director.util.WorldIdentifier;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.5.3: DIR-022-R01…R05 asset-transaction finalization. */
class Phase253AssetTransactionFinalizationTest {
    private static final String TINY_PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    private TimelineCommandHistory history;
    private TimelineModel model;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
        BbModelAssetEditing.resetTextureRollbackCallCount();
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        CustomRigLibrary.getInstance().clear();
        CustomModelLibrary.getInstance().clear();
        AnimationAssetLibrary.getInstance().clear();
        BbModelAssetEditing.resetTextureRollbackCallCount();
    }

    @Test
    void firstExecuteIdConflictDoesNotDeleteExistingAssets() throws Exception {
        RigDefinition existingRig = sampleRig("project:conflict_rig", "Existing");
        CustomModelDefinition existingModel = sampleModel(
                "project:conflict_model", "ExistingModel", "project:conflict_rig");
        assertTrue(CustomRigLibrary.getInstance().addIfAbsent(existingRig));
        assertTrue(CustomModelLibrary.getInstance().addIfAbsent(existingModel));

        Path file = tempDir.resolve("conflict_first.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));
        // Build import result/payload without going through importFile ID gates.
        BbModelImportResult imported = com.director.actor.model.bbmodel.BbModelImporter.importFile(
                file, "project:conflict_rig", "project:conflict_model", "minecraft:white_concrete");
        Map<Path, byte[]> payload = readTextures(imported);

        BbModelImportCommand command = new BbModelImportCommand(
                model, imported, payload, imported.texturePriorBytes(),
                null, null, null,
                "project:conflict_rig", "project:conflict_model",
                CustomRigLibrary.getInstance(), CustomModelLibrary.getInstance());

        assertThrows(IllegalArgumentException.class, command::executeResult);
        assertSame(existingRig, CustomRigLibrary.getInstance().find("project:conflict_rig").orElseThrow());
        assertSame(existingModel, CustomModelLibrary.getInstance().find("project:conflict_model").orElseThrow());
        assertEquals("Existing", CustomRigLibrary.getInstance().find("project:conflict_rig").orElseThrow().displayName());
        assertEquals("ExistingModel",
                CustomModelLibrary.getInstance().find("project:conflict_model").orElseThrow().displayName());
    }

    @Test
    void redoIdConflictPreservesExternallyCreatedModel() throws Exception {
        Path file = tempDir.resolve("poison_model.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));
        BbModelAssetEditing.importFile(model, file, "project:poison_rig", "project:poison_model", null);
        assertTrue(history.undo());

        CustomModelDefinition external = sampleModel(
                "project:poison_model", "ExternalB", "project:other_rig");
        assertTrue(CustomModelLibrary.getInstance().addIfAbsent(external));

        assertThrows(RuntimeException.class, history::redo);
        assertSame(external, CustomModelLibrary.getInstance().find("project:poison_model").orElseThrow());
        assertEquals("ExternalB",
                CustomModelLibrary.getInstance().find("project:poison_model").orElseThrow().displayName());
        assertEquals(1, history.getRedoSize(), "failed redo keeps command on redo stack");
    }

    @Test
    void redoIdConflictPreservesExternallyCreatedRig() throws Exception {
        Path file = tempDir.resolve("poison_rig.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));
        BbModelAssetEditing.importFile(model, file, "project:poison_rig2", "project:poison_model2", null);
        assertTrue(history.undo());

        RigDefinition external = sampleRig("project:poison_rig2", "ExternalRigB");
        assertTrue(CustomRigLibrary.getInstance().addIfAbsent(external));

        assertThrows(RuntimeException.class, history::redo);
        assertSame(external, CustomRigLibrary.getInstance().find("project:poison_rig2").orElseThrow());
        assertEquals("ExternalRigB",
                CustomRigLibrary.getInstance().find("project:poison_rig2").orElseThrow().displayName());
        assertEquals(1, history.getRedoSize());
    }

    @Test
    void partialUndoTextureFailureRestoresModelAndActor() throws Exception {
        Actor actor = new ActorRegistry().createActor("Hero", ActorType.CUSTOM);
        Path file = tempDir.resolve("partial_undo.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));
        var imported = BbModelAssetEditing.importFile(
                model, file, "project:partial_rig", "project:partial_model", actor);
        Path texture = imported.extractedTextures().get("0");
        byte[] bytesB = Files.readAllBytes(texture);
        assertEquals("project:partial_rig", actor.getCustomRigId());

        try (var ignored = BbModelAssetEditing.installFailNextTextureRollback()) {
            assertThrows(UncheckedIOException.class, history::undo);
        }

        assertEquals(1, history.getUndoSize());
        assertTrue(CustomRigLibrary.getInstance().contains("project:partial_rig"));
        assertTrue(CustomModelLibrary.getInstance().contains("project:partial_model"));
        assertEquals("project:partial_rig", actor.getCustomRigId());
        assertEquals("project:partial_model", actor.getCustomModelId());
        assertArrayEquals(bytesB, Files.readAllBytes(texture));
    }

    @Test
    void textureUndoFailureWithAnimationHeldRigStillRestoresModelAndActor() throws Exception {
        Actor actor = new ActorRegistry().createActor("AnimHero", ActorType.CUSTOM);
        Path file = tempDir.resolve("anim_held.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));
        var imported = BbModelAssetEditing.importFile(
                model, file, "project:anim_rig", "project:anim_model", actor);
        Path texture = imported.extractedTextures().get("0");
        byte[] bytesB = Files.readAllBytes(texture);

        RigDefinition rig = CustomRigLibrary.getInstance().find("project:anim_rig").orElseThrow();
        AnimationAsset anim = new AnimationAsset(
                "project:anim_clip", "Clip", rig, 1f, AnimationLoopMode.ONCE);
        assertTrue(AnimationAssetLibrary.getInstance().addIfAbsent(anim));

        try (var ignored = BbModelAssetEditing.installFailNextTextureRollback()) {
            assertThrows(UncheckedIOException.class, history::undo);
        }

        assertEquals(1, history.getUndoSize());
        assertTrue(CustomRigLibrary.getInstance().contains("project:anim_rig"), "rig retained by animation");
        assertTrue(CustomModelLibrary.getInstance().contains("project:anim_model"),
                "model must be restored by compensate even if rig was retained");
        assertEquals("project:anim_rig", actor.getCustomRigId());
        assertEquals("project:anim_model", actor.getCustomModelId());
        assertArrayEquals(bytesB, Files.readAllBytes(texture));
    }

    @Test
    void rejectedImportRollsBackTexturesExactlyOnce() throws Exception {
        BbModelAssetEditing.resetTextureRollbackCallCount();
        TimelineCommandBridge.bind(new TimelineCommandHistory() {
            @Override
            public TimelineCommand.Result executeCommand(TimelineCommand command) {
                return TimelineCommand.Result.REJECTED;
            }
        });

        Path file = tempDir.resolve("reject_count.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));
        Path textureFile = tempDir.resolve("director").resolve("custom_model_textures")
                .resolve("reject_count").resolve("0.png");

        assertThrows(IllegalStateException.class, () ->
                BbModelAssetEditing.importFile(model, file, "rig_count", "reject_count", null));
        assertFalse(Files.exists(textureFile));
        assertEquals(1, BbModelAssetEditing.textureRollbackCallCount(),
                "reject path must roll back exactly once");
    }

    @Test
    void businessExceptionKeepsSuppressedRollbackFailure() {
        Path ok = tempDir.resolve("ok.png");
        Path blocker = tempDir.resolve("not-a-dir");
        assertDoesNotThrow(() -> Files.writeString(blocker, "file"));
        Path nested = blocker.resolve("nested.png");

        Map<Path, byte[]> textures = new LinkedHashMap<>();
        textures.put(ok, new byte[] {1});
        textures.put(nested, new byte[] {2});

        try (var ignored = BbModelAssetEditing.installFailNextTextureRollback()) {
            UncheckedIOException thrown = assertThrows(UncheckedIOException.class,
                    () -> BbModelAssetEditing.restoreTextures(textures, null));
            assertTrue(thrown.getMessage().contains("Unable to restore imported model textures")
                            || thrown.getCause() != null,
                    "primary must be the business restore failure");
            assertTrue(thrown.getSuppressed().length >= 1,
                    "rollback failure must be attached via addSuppressed");
            assertTrue(thrown.getSuppressed()[0].getMessage().contains("injected")
                            || thrown.getSuppressed()[0] instanceof UncheckedIOException,
                    "suppressed should be the injected rollback failure");
        }
    }

    private static Map<Path, byte[]> readTextures(BbModelImportResult imported) throws Exception {
        Map<Path, byte[]> payload = new LinkedHashMap<>();
        for (Path path : imported.extractedTextures().values()) {
            payload.put(path, Files.readAllBytes(path));
        }
        return payload;
    }

    private static RigDefinition sampleRig(String id, String name) {
        return new RigDefinition(id, name, List.of(
                new BoneDefinition("root", "Root", -1, BoneTransform.identity(), BoneCapabilities.full())));
    }

    private static CustomModelDefinition sampleModel(String id, String name, String rigId) {
        return new CustomModelDefinition(
                id, name, rigId,
                List.of(new BoneCuboid("root", new Vector3f(), new Vector3f(1, 1, 1), "minecraft:stone")));
    }

    private static String texturedModelJson(String pngB64) {
        return """
                {
                  "meta": { "format_version": "4.5", "model_format": "free" },
                  "resolution": { "width": 16, "height": 16 },
                  "elements": [
                    {
                      "uuid": "e1",
                      "name": "box",
                      "from": [0, 0, 0],
                      "to": [8, 8, 8],
                      "origin": [0, 0, 0],
                      "faces": { "north": { "uv": [0, 0, 8, 8], "texture": 0 } }
                    }
                  ],
                  "outliner": [
                    { "name": "root", "uuid": "b0", "origin": [0, 0, 0], "children": ["e1"] }
                  ],
                  "textures": [
                    {
                      "id": "0",
                      "name": "0",
                      "source": "data:image/png;base64,%s"
                    }
                  ]
                }
                """.formatted(pngB64);
    }
}
