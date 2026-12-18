package com.director.ui.timeline.commands;

import com.director.actor.model.CustomModelLibrary;
import com.director.actor.rig.skeleton.CustomRigLibrary;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.VisibilityKeyframe;
import com.director.ui.actor.model.BbModelAssetEditing;
import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.5.2: DIR-021-R01…R05 edit-transaction integrity. */
class Phase252EditTransactionIntegrityTest {
    private static final String TINY_PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";
    private static final String ALT_PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1cAAAAASUVORK5CYII=";

    private TimelineCommandHistory history;
    private TimelineModel model;
    private TimelineTrack track;
    private TimelineClip clip;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        history = new TimelineCommandHistory();
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        track = new TimelineTrack("blocks", TrackType.CONTAINER);
        model.addTrack(track);
        clip = new TimelineClip("c", 0f, 10f, 0);
        track.addClip(clip);
    }

    @AfterEach
    void tearDown() {
        TimelineCommandBridge.bind(null);
        WorldIdentifier.overrideWorldSavePathForTesting(null);
        CustomRigLibrary.getInstance().clear();
        CustomModelLibrary.getInstance().clear();
    }

    @Test
    void multiVisibilitySlotUndoRedoRestoresFullSetViaCommandHistory() {
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1.00000f, 0.2f)));
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1.00150f, 0.3f)));
        assertEquals(2, clip.getVisibilityKeyframes().size());

        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(
                        model, clip, VisibilityKeyframe.ghost(1.00075f, 0.8f))));
        assertEquals(1, clip.getVisibilityKeyframes().size());
        assertEquals(0.8f, clip.computeAlphaAt(1.00075f), 1e-5f);

        for (int round = 0; round < 10; round++) {
            assertTrue(history.undo(), "undo round " + round);
            assertEquals(2, clip.getVisibilityKeyframes().size(), "undo restores both keys");
            assertEquals(0.2f, clip.findVisibilityKeyframeNear(1.00000f).getAlpha(), 1e-5f);
            assertEquals(0.3f, clip.findVisibilityKeyframeNear(1.00150f).getAlpha(), 1e-5f);

            assertTrue(history.redo(), "redo round " + round);
            assertEquals(1, clip.getVisibilityKeyframes().size(), "redo re-merges");
            assertEquals(0.8f, clip.computeAlphaAt(1.00075f), 1e-5f);
        }
    }

    @Test
    void multiCandidateSameAsFirstStillMergesNotNoChange() {
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1.00000f, 0.5f)));
        assertTrue(clip.addVisibilityKeyframe(VisibilityKeyframe.ghost(1.00150f, 0.9f)));
        assertEquals(2, clip.getVisibilityKeyframes().size());

        assertEquals(TimelineCommand.Result.APPLIED,
                TimelineCommandBridge.execute(new AddVisibilityKeyframeCommand(
                        model, clip, VisibilityKeyframe.ghost(1.00075f, 0.5f))),
                "multiple candidates must merge even when first attrs match");
        assertEquals(1, clip.getVisibilityKeyframes().size());
        assertEquals(0.5f, clip.computeAlphaAt(1.00075f), 1e-5f);

        assertTrue(history.undo());
        assertEquals(2, clip.getVisibilityKeyframes().size());
        assertEquals(0.5f, clip.findVisibilityKeyframeNear(1.00000f).getAlpha(), 1e-5f);
        assertEquals(0.9f, clip.findVisibilityKeyframeNear(1.00150f).getAlpha(), 1e-5f);
    }

    @Test
    void bbModelRedoThenUndoRestoresExternalEditNotStaleImportPrior() throws Exception {
        WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
        byte[] bytesA = java.util.Base64.getDecoder().decode(ALT_PNG_B64);
        byte[] bytesC = new byte[] {3, 3, 3, 3, 3, 3, 3, 3};

        Path file = tempDir.resolve("owned.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));

        // Seed disk ownership A at the path the importer will overwrite.
        Path priorTexture = tempDir.resolve("director").resolve("custom_model_textures")
                .resolve("project_own_model").resolve("0.png");
        Files.createDirectories(priorTexture.getParent());
        Files.write(priorTexture, bytesA);

        var result = BbModelAssetEditing.importFile(
                model, file, "project:own_rig", "project:own_model", null);
        Path texture = result.extractedTextures().get("0");
        assertNotNull(texture);
        assertEquals(priorTexture.toAbsolutePath().normalize(),
                texture.toAbsolutePath().normalize());
        byte[] bytesB = Files.readAllBytes(texture);
        assertFalse(java.util.Arrays.equals(bytesA, bytesB));

        assertTrue(history.undo());
        assertTrue(Files.isRegularFile(texture), "first undo must restore file A, not delete");
        assertArrayEquals(bytesA, Files.readAllBytes(texture), "first undo restores A");

        Files.write(texture, bytesC);
        assertArrayEquals(bytesC, Files.readAllBytes(texture));

        assertTrue(history.redo());
        assertArrayEquals(bytesB, Files.readAllBytes(texture), "redo writes B");

        assertTrue(history.undo());
        assertArrayEquals(bytesC, Files.readAllBytes(texture),
                "second undo must restore C (redo-time baseline), not stale A");
    }

    @Test
    void bbModelUndoRefusesExternalConflictWithoutOverwriting() throws Exception {
        WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
        Path file = tempDir.resolve("conflict.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));

        var result = BbModelAssetEditing.importFile(
                model, file, "project:conflict_rig", "project:conflict_model", null);
        Path texture = result.extractedTextures().get("0");
        byte[] bytesB = Files.readAllBytes(texture);

        Files.write(texture, new byte[] {9, 9, 9, 9});

        assertThrows(IllegalStateException.class, history::undo);
        assertArrayEquals(new byte[] {9, 9, 9, 9}, Files.readAllBytes(texture),
                "conflict must not silently overwrite user bytes");
        assertEquals(1, history.getUndoSize(), "failed undo keeps command on stack");
        assertTrue(CustomRigLibrary.getInstance().contains("project:conflict_rig"),
                "assets remain after refused undo");
        assertTrue(Files.isRegularFile(texture));
        // bytesB still the last successful write; conflict left external bytes intact.
        assertFalse(java.util.Arrays.equals(bytesB, Files.readAllBytes(texture)));
    }

    @Test
    void undoTextureFailureReappliesAssetsViaLocalCompensate() throws Exception {
        WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
        Path file = tempDir.resolve("compensate.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));

        var result = BbModelAssetEditing.importFile(
                model, file, "project:comp_rig", "project:comp_model", null);
        Path texture = result.extractedTextures().get("0");
        byte[] bytesB = Files.readAllBytes(texture);

        try (var ignored = BbModelAssetEditing.installFailNextTextureRollback()) {
            assertThrows(java.io.UncheckedIOException.class, history::undo);
        }

        assertEquals(1, history.getUndoSize(), "failed undo keeps command on stack");
        assertTrue(CustomRigLibrary.getInstance().contains("project:comp_rig"),
                "local compensate must re-apply assets after texture undo failure");
        assertTrue(CustomModelLibrary.getInstance().contains("project:comp_model"));
        assertTrue(Files.isRegularFile(texture));
        assertArrayEquals(bytesB, Files.readAllBytes(texture),
                "compensate must restore post-execute texture bytes");
    }

    @Test
    void rejectedImportRollsBackTexturesOnce() throws Exception {
        WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
        TimelineCommandBridge.bind(new TimelineCommandHistory() {
            @Override
            public TimelineCommand.Result executeCommand(TimelineCommand command) {
                return TimelineCommand.Result.REJECTED;
            }
        });

        Path file = tempDir.resolve("reject.bbmodel");
        Files.writeString(file, texturedModelJson(TINY_PNG_B64));
        Path textureFile = tempDir.resolve("director").resolve("custom_model_textures")
                .resolve("reject_once").resolve("0.png");

        assertThrows(IllegalStateException.class, () ->
                BbModelAssetEditing.importFile(model, file, "rig_once", "reject_once", null));
        assertFalse(Files.exists(textureFile));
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
