package com.director.ui.video;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.7.3-R3 (R3-T16 / DIR-073-R3-04): Video export output path resolution,
 * CJK/space handling, OS command generation, and consecutive export state reset.
 */
class Phase273R3VideoExportOutputPathTest {

    @Test
    void r3T16_resolvesMp4PngSequenceDirRelativeCjkSpaceAndMissingPaths(@TempDir Path tempDir) throws Exception {
        // 1. Existing MP4 file with Chinese characters and spaces
        Path cjkDir = Files.createDirectories(tempDir.resolve("导出 视频 文件夹"));
        Path mp4 = Files.writeString(cjkDir.resolve("最终 成片.mp4"), "fake");
        var mp4Res = VideoExportProgressOverlay.resolveOutputTarget(mp4.toString());
        assertTrue(mp4Res.isValid());
        assertEquals(mp4.toAbsolutePath().normalize(), mp4Res.targetFile());
        assertEquals(cjkDir.toAbsolutePath().normalize(), mp4Res.targetDir());
        assertEquals(List.of("explorer.exe", "/select," + mp4.toAbsolutePath().normalize()),
                VideoExportProgressOverlay.buildOpenCommand("Windows 11", mp4Res));
        assertEquals(List.of("open", "-R", mp4.toAbsolutePath().normalize().toString()),
                VideoExportProgressOverlay.buildOpenCommand("Mac OS X", mp4Res));
        assertEquals(List.of("xdg-open", cjkDir.toAbsolutePath().normalize().toString()),
                VideoExportProgressOverlay.buildOpenCommand("Linux", mp4Res));

        // 2. Existing PNG sequence directory directly
        Path pngDir = Files.createDirectories(tempDir.resolve("frames_seq"));
        var dirRes = VideoExportProgressOverlay.resolveOutputTarget(pngDir.toString());
        assertTrue(dirRes.isValid());
        assertNull(dirRes.targetFile());
        assertEquals(pngDir.toAbsolutePath().normalize(), dirRes.targetDir());
        assertEquals(List.of("explorer.exe", pngDir.toAbsolutePath().normalize().toString()),
                VideoExportProgressOverlay.buildOpenCommand("Windows 11", dirRes));

        // 3. PNG base path (.png does not exist, sibling directory without .png exists)
        Path pngBasePath = tempDir.resolve("frames_seq.png");
        var pngBaseRes = VideoExportProgressOverlay.resolveOutputTarget(pngBasePath.toString());
        assertTrue(pngBaseRes.isValid());
        assertNull(pngBaseRes.targetFile());
        assertEquals(pngDir.toAbsolutePath().normalize(), pngBaseRes.targetDir());

        // 4. Relative path resolves cleanly
        var relRes = VideoExportProgressOverlay.resolveOutputTarget(".");
        assertTrue(relRes.isValid());
        assertNotNull(relRes.targetDir());

        // 5. Completely non-existent path + non-existent parent -> invalid
        Path missing = tempDir.resolve("does_not_exist_dir").resolve("missing.mp4");
        var missingRes = VideoExportProgressOverlay.resolveOutputTarget(missing.toString());
        assertFalse(missingRes.isValid());
        assertTrue(VideoExportProgressOverlay.buildOpenCommand("Windows 11", missingRes).isEmpty());

        // 6. Blank/null input -> invalid
        assertFalse(VideoExportProgressOverlay.resolveOutputTarget(null).isValid());
        assertFalse(VideoExportProgressOverlay.resolveOutputTarget("   ").isValid());
    }

    @Test
    void consecutiveShowResetsCompletedOutputState() throws Exception {
        VideoExportProgressOverlay overlay = new VideoExportProgressOverlay();
        overlay.show();
        overlay.rememberCompletedOutput("C:/exports/video1.mp4");
        overlay.setFinished(true, "Done");

        var field = VideoExportProgressOverlay.class.getDeclaredField("completedOutput");
        field.setAccessible(true);
        assertEquals("C:/exports/video1.mp4", field.get(overlay));

        // Next export starts -> completedOutput must be cleared
        overlay.show();
        assertNull(field.get(overlay), "Consecutive export show() must reset completedOutput");
    }
}
