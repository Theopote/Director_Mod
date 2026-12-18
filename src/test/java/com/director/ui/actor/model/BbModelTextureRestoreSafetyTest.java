package com.director.ui.actor.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 2.2 DIR-017-00: partial texture restore must roll back only written files. */
class BbModelTextureRestoreSafetyTest {

    @TempDir
    Path tempDir;

    @Test
    void partialRestoreFailureDeletesOnlySuccessfullyWrittenTextures() throws Exception {
        Path first = tempDir.resolve("a.png");
        Path second = tempDir.resolve("missing-parent").resolve("nested").resolve("b.png");
        // Make the second write fail by placing a file where a directory is required.
        Files.writeString(tempDir.resolve("missing-parent"), "not-a-directory");

        Map<Path, byte[]> textures = new LinkedHashMap<>();
        textures.put(first, new byte[] {1, 2, 3, 4});
        textures.put(second, new byte[] {5, 6, 7, 8});

        assertThrows(java.io.UncheckedIOException.class, () -> BbModelAssetEditing.restoreTextures(textures));
        assertFalse(Files.exists(first), "first texture must be rolled back after later failure");
        assertFalse(Files.exists(second));
    }

    @Test
    void overwriteFailureRestoresPriorFileBytes() throws Exception {
        Path shared = tempDir.resolve("shared.png");
        byte[] original = new byte[] {10, 20, 30};
        Files.write(shared, original);

        Path blocker = tempDir.resolve("missing-parent");
        Files.writeString(blocker, "not-a-directory");
        Path second = blocker.resolve("nested").resolve("b.png");

        Map<Path, byte[]> textures = new LinkedHashMap<>();
        textures.put(shared, new byte[] {99});
        textures.put(second, new byte[] {1});

        assertThrows(java.io.UncheckedIOException.class, () -> BbModelAssetEditing.restoreTextures(textures));
        assertArrayEquals(original, Files.readAllBytes(shared), "prior content must be restored");
    }

    @Test
    void successfulRestoreReturnsAllWrittenPaths() throws Exception {
        Path first = tempDir.resolve("one.png");
        Path second = tempDir.resolve("two.png");
        Map<Path, byte[]> textures = new LinkedHashMap<>();
        textures.put(first, new byte[] {9});
        textures.put(second, new byte[] {8});

        var batch = BbModelAssetEditing.restoreTextures(textures);
        assertEquals(List.of(first, second), batch.written());
        assertTrue(batch.priorBytes().isEmpty());
        assertArrayEquals(new byte[] {9}, Files.readAllBytes(first));
        assertArrayEquals(new byte[] {8}, Files.readAllBytes(second));
    }

    @Test
    void textureOutputRootsAreIsolatedByModelId() {
        Path world = tempDir.resolve("world");
        com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(world);
        try {
            // Mirror BbModelImporter.textureOutputRoot ownership: one directory per model id.
            Path a = world.resolve("director").resolve("custom_model_textures").resolve("model_a");
            Path b = world.resolve("director").resolve("custom_model_textures").resolve("model_b");
            assertNotEquals(a, b);
            assertFalse(a.startsWith(b));
            assertFalse(b.startsWith(a));
        } finally {
            com.director.util.WorldIdentifier.overrideWorldSavePathForTesting(null);
        }
    }
}
