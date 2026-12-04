package com.director.export.video;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
class PngOverwritePreflightTest {
    @Test void sameRulesRejectUnrelatedFilesBeforeOverwriteConfirmation(@TempDir Path temp) throws Exception {
        var requested=temp.resolve("video.png");var output=Files.createDirectory(temp.resolve("video"));
        Files.writeString(output.resolve("frame_00001.png"),"frame");
        assertDoesNotThrow(()->PngSequenceEncoder.validateExistingTarget(requested));
        var unrelated=output.resolve("notes.txt");Files.writeString(unrelated,"keep me");
        assertThrows(java.io.IOException.class,()->PngSequenceEncoder.validateExistingTarget(requested));
        assertEquals("keep me",Files.readString(unrelated));
    }
}
