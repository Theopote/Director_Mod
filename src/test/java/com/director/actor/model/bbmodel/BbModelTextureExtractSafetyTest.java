package com.director.actor.model.bbmodel;

import com.director.util.WorldIdentifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.4 DIR-019-00 D: extractTextures must backup/restore prior texture bytes. */
class BbModelTextureExtractSafetyTest {

    private static final String TINY_PNG_B64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        WorldIdentifier.overrideWorldSavePathForTesting(tempDir);
    }

    @AfterEach
    void tearDown() {
        WorldIdentifier.overrideWorldSavePathForTesting(null);
    }

    @Test
    void extractOverwritesBackupPriorBytesAndRollbackRestoresThem() throws Exception {
        Path target = tempDir.resolve("director").resolve("custom_model_textures")
                .resolve("model_a").resolve("0.png");
        Files.createDirectories(target.getParent());
        byte[] original = new byte[] {10, 20, 30, 40};
        Files.write(target, original);

        BbModelFile.Texture texture = new BbModelFile.Texture();
        texture.id = "0";
        texture.source = "data:image/png;base64," + TINY_PNG_B64;
        List<String> warnings = new ArrayList<>();

        var extraction = BbModelImporter.extractTextures(List.of(texture), "model_a", warnings);
        assertTrue(warnings.isEmpty(), () -> warnings.toString());
        assertFalse(extraction.written().isEmpty());
        assertArrayEquals(original, extraction.priorBytes().get(target));
        assertFalse(java.util.Arrays.equals(original, Files.readAllBytes(target)));

        BbModelImporter.rollbackTextureWrites(extraction.written(), extraction.priorBytes());
        assertArrayEquals(original, Files.readAllBytes(target));
    }

    @Test
    void extractCreatesNewFileAndRollbackDeletesIt() throws Exception {
        BbModelFile.Texture texture = new BbModelFile.Texture();
        texture.id = "skin";
        texture.source = TINY_PNG_B64;
        List<String> warnings = new ArrayList<>();

        var extraction = BbModelImporter.extractTextures(List.of(texture), "model_b", warnings);
        assertTrue(warnings.isEmpty(), () -> warnings.toString());
        Path written = extraction.written().getFirst();
        assertTrue(Files.exists(written));
        assertTrue(extraction.priorBytes().isEmpty());

        BbModelImporter.rollbackTextureWrites(extraction.written(), extraction.priorBytes());
        assertFalse(Files.exists(written), "new extract must be deleted on rollback");
    }

    @Test
    void sanitizeCollisionDoesNotTreatFirstWriteAsPrior() throws Exception {
        BbModelFile.Texture a = new BbModelFile.Texture();
        a.id = "Skin!";
        a.source = "data:image/png;base64," + TINY_PNG_B64;
        BbModelFile.Texture b = new BbModelFile.Texture();
        b.id = "Skin?"; // sanitizes to same key as Skin!
        b.source = "data:image/png;base64," + TINY_PNG_B64;
        List<String> warnings = new ArrayList<>();

        var extraction = BbModelImporter.extractTextures(List.of(a, b), "model_collision", warnings);
        assertFalse(extraction.written().isEmpty());
        Path target = extraction.written().getFirst();
        assertTrue(extraction.priorBytes().isEmpty(),
                "batch-created file must not be snapshotted as prior on second write");
        assertTrue(Files.exists(target));

        BbModelImporter.rollbackTextureWrites(extraction.written(), extraction.priorBytes());
        assertFalse(Files.exists(target), "rollback must delete paths that did not exist before import");
    }

    @Test
    void importFileCatchPathUsesRollbackHelperContract() throws Exception {
        // buildCuboids rarely throws; verify the same rollback helper importFile catch invokes
        // restores prior content when handed the extraction batch from a successful extract.
        Path target = tempDir.resolve("director").resolve("custom_model_textures")
                .resolve("model_c").resolve("0.png");
        Files.createDirectories(target.getParent());
        byte[] original = new byte[] {1, 2, 3};
        Files.write(target, original);

        BbModelFile.Texture texture = new BbModelFile.Texture();
        texture.id = "0";
        texture.source = "data:image/png;base64," + TINY_PNG_B64;
        var extraction = BbModelImporter.extractTextures(List.of(texture), "model_c", new ArrayList<>());
        assertFalse(java.util.Arrays.equals(original, Files.readAllBytes(target)));

        // Mimic importFile catch after extract succeeded.
        BbModelImporter.rollbackTextureWrites(extraction.written(), extraction.priorBytes());
        assertArrayEquals(original, Files.readAllBytes(target));
    }
}
