package com.director.export.video;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class FFmpegLocatorTest {
    @Test void searchesOnlyDesignatedDirectories(@TempDir Path root) throws Exception {
        String name = FFmpegLocator.executableFileName();
        var stray = Files.createFile(Files.createDirectories(root.resolve("unknown/bin")).resolve(name));
        assertTrue(stray.toFile().setExecutable(true));
        assertNull(FFmpegLocator.findUnderGameDir(root, name));
        var known = Files.move(stray, Files.createDirectories(root.resolve("ffmpeg/bin")).resolve(name));
        assertEquals(known.toString(), FFmpegLocator.findUnderGameDir(root, name));
    }
}
