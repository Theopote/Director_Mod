package com.director.export.video;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
class Mp4OverwritePreflightTest {
    @Test void rejectsDirectoryButAcceptsMissingOrRegularTarget(@TempDir Path temp) throws Exception {
        var target=temp.resolve("video.mp4");
        assertDoesNotThrow(()->FFmpegVideoEncoder.validateExistingTarget(target));
        Files.createDirectory(target);
        assertThrows(java.io.IOException.class,()->FFmpegVideoEncoder.validateExistingTarget(target));
        assertTrue(Files.isDirectory(target));
        Files.delete(target); Files.writeString(target,"previous export");
        assertDoesNotThrow(()->FFmpegVideoEncoder.validateExistingTarget(target));
        assertEquals("previous export",Files.readString(target));
    }
}
