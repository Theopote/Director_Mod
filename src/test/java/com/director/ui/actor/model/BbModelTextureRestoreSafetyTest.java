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
    void successfulRestoreReturnsAllWrittenPaths() throws Exception {
        Path first = tempDir.resolve("one.png");
        Path second = tempDir.resolve("two.png");
        Map<Path, byte[]> textures = new LinkedHashMap<>();
        textures.put(first, new byte[] {9});
        textures.put(second, new byte[] {8});

        List<Path> written = BbModelAssetEditing.restoreTextures(textures);
        assertEquals(List.of(first, second), written);
        assertArrayEquals(new byte[] {9}, Files.readAllBytes(first));
        assertArrayEquals(new byte[] {8}, Files.readAllBytes(second));
    }
}
