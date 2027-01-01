package com.director.export.video;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-E.2: Orthographic Camera High-resolution Image &amp; Architectural Blueprint Export Audit tests.
 *
 * <p>Covers orthographic scale bar mathematics (including world viewport height vs outer border),
 * disabling metric scale bars in perspective/telephoto modes, north arrow screen projection &amp;
 * elevation degeneracy hiding, layout non-overlap across 16:9 / 1:1 / 9:16 / 4:3, Chinese/English
 * title ellipsis, staged PNG file safety with Chinese paths &amp; abort cleanup, and i18n symmetry.
 * (Actual GPU offscreen rendering and Vanilla/Sodium/Iris+BSL visual inspection require live-client tests.)</p>
 */
class Phase212E2StillAndBlueprintExportAuditTest {

    @Test
    void orthographicScaleBarMathAcrossResolutionsAspectRatiosAndWorldViewportHeight() {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        int[][] cases = {
                {1920, 1080},
                {2560, 1440},
                {3840, 2160},
                {1080, 1080},
                {1080, 1920},
                {1600, 1200}
        };
        for (int[] wh : cases) {
            float halfH = 32.0f;
            BlueprintOverlayLayout.Layout layout = BlueprintOverlayLayout.compute(
                    wh[0], wh[1], wh[1], halfH, 180.0f, 90.0f,
                    CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "City Plan", "Plan");

            double expectedPpb = wh[1] / (2.0 * halfH);
            assertEquals(expectedPpb, layout.pixelsPerBlock(), 1e-6);
            assertTrue(layout.showScaleBar());
            assertEquals(
                    Math.round(layout.scaleBlocks() * expectedPpb),
                    layout.scaleBarRect().width(),
                    1.0,
                    "Scale bar pixel width must match scaleBlocks * pixelsPerBlock without clamping distortion");
            assertTrue(layout.scaleBarRect().right() < layout.titleBlockRect().x(),
                    "Scale bar must never overlap title block for " + wh[0] + "x" + wh[1]);
            assertTrue(layout.scaleBarRect().x() >= layout.innerBorder().x());
            assertTrue(layout.titleBlockRect().right() <= layout.innerBorder().right());
        }

        // Outer margin / smaller worldViewportHeightPx: pixelsPerBlock must use worldViewportHeightPx, not canvasHeight
        BlueprintOverlayLayout.Layout framed = BlueprintOverlayLayout.compute(
                3840, 2160, 1800, 32.0f, 180.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Framed", "Plan");
        assertEquals(1800.0 / 64.0, framed.pixelsPerBlock(), 1e-6);
        assertEquals(Math.round(framed.scaleBlocks() * (1800.0 / 64.0)), framed.scaleBarRect().width(), 1.0);
    }

    @Test
    void perspectiveAndTelephotoDisableStrictMetricScaleBar() {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        cfg.setShowScaleBar(true);

        BlueprintOverlayLayout.Layout persp = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 20.0f, 180.0f, 45.0f,
                CameraProjectionMode.PERSPECTIVE, OrthoViewPreset.AXONOMETRIC_SW, cfg, "Shot", "Perspective");
        assertFalse(persp.showScaleBar(), "PERSPECTIVE mode must disable strict orthographic scale bar");
        assertTrue(persp.scaleCaption().isEmpty());

        BlueprintOverlayLayout.Layout tele = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 20.0f, 180.0f, 45.0f,
                CameraProjectionMode.SHADER_COMPAT_TELEPHOTO, OrthoViewPreset.AXONOMETRIC_SW, cfg, "Shot", "Telephoto");
        assertFalse(tele.showScaleBar(), "SHADER_COMPAT_TELEPHOTO must disable strict orthographic scale bar");
        assertTrue(tele.scaleCaption().isEmpty());
    }

    @Test
    void northArrowScreenProjectionAndElevationDegeneracyHiding() {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        cfg.setShowNorthArrow(true);

        // Plan top (pitch = 90 deg):
        // yaw=180 (screen top = North -Z) -> 0 deg (up)
        BlueprintOverlayLayout.Layout planN = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 24.0f, 180.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Plan", "Plan");
        assertTrue(planN.showNorthArrow());
        assertEquals(0.0f, planN.northAngleDegrees(), 1e-2f);
        assertTrue(planN.northCenterY() - planN.northRadius() > planN.innerBorder().y(),
                "North arrow and 'N' label must stay strictly inside top inner border");

        // yaw=0 (screen top = South +Z) -> 180 deg (down)
        BlueprintOverlayLayout.Layout planS = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 24.0f, 0.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Plan", "Plan");
        assertTrue(planS.showNorthArrow());
        assertEquals(180.0f, planS.northAngleDegrees(), 1e-2f);

        // yaw=90 (screen top = West -X, North is right) -> 90 deg (right)
        BlueprintOverlayLayout.Layout planW = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 24.0f, 90.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Plan", "Plan");
        assertTrue(planW.showNorthArrow());
        assertEquals(90.0f, planW.northAngleDegrees(), 1e-2f);

        // yaw=-90 (screen top = East +X, North is left) -> 270 deg (left)
        BlueprintOverlayLayout.Layout planE = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 24.0f, -90.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Plan", "Plan");
        assertTrue(planE.showNorthArrow());
        assertEquals(270.0f, planE.northAngleDegrees(), 1e-2f);

        // Axonometric (pitch = 35.264 deg) -> valid non-degenerate projection
        BlueprintOverlayLayout.Layout axo = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 24.0f, 45.0f, 35.264f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.AXONOMETRIC_SW, cfg, "Axo", "Axo");
        assertTrue(axo.showNorthArrow());

        // Horizontal Elevation & Section (pitch = 0 deg) -> north arrow must be hidden
        BlueprintOverlayLayout.Layout elev = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 24.0f, 180.0f, 0.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.ELEVATION_SOUTH, cfg, "Elev", "South Elevation");
        assertFalse(elev.showNorthArrow(), "Horizontal elevation must hide plan north arrow");

        BlueprintOverlayLayout.Layout section = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 24.0f, 0.0f, 0.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.SECTION_FRONT, cfg, "Sec", "Section");
        assertFalse(section.showNorthArrow(), "Horizontal section must hide plan north arrow");
    }

    @Test
    void blueprintCompositorRendersBothThemesAndEllipsizesLongChineseTitles() {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        cfg.setCustomTitle("这是一个非常非常长的中文建筑图纸主标题用于验证自动省略不会溢出边界");
        cfg.setSubtitle("Architectural Section Cut Sheet #01 - Extra Long Subtitle");

        for (BlueprintOverlayConfig.Theme theme : BlueprintOverlayConfig.Theme.values()) {
            cfg.setTheme(theme);
            BlueprintOverlayLayout.Layout layout = BlueprintOverlayLayout.compute(
                    1920, 1080, 1080, 32.0f, 135.0f, 35.264f,
                    CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.AXONOMETRIC_SE, cfg, "Fallback", "Sub");
            BufferedImage img = BlueprintSheetCompositor.renderOverlayLayer(layout);
            assertEquals(1920, img.getWidth());
            assertEquals(1080, img.getHeight());

            Graphics2D g = img.createGraphics();
            try {
                g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 18));
                String truncated = BlueprintSheetCompositor.ellipsize(g, cfg.getCustomTitle(), 120);
                assertTrue(truncated.endsWith("..."), "Long title must ellipsize cleanly");
                assertTrue(g.getFontMetrics().stringWidth(truncated) <= 120);
            } finally {
                g.dispose();
            }
        }
    }

    @Test
    void stillExportStagedOutputHandlesChinesePathsAndPreservesExistingOnAbort(@TempDir Path tempDir) throws Exception {
        Path chineseTarget = tempDir.resolve("建筑图纸").resolve("主楼剖面_01.png");
        byte[] originalPayload = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x01, 0x02};

        // 1. Successful atomic commit creates directory and writes exact PNG bytes
        try (StagedVideoOutput out = StagedVideoOutput.still(chineseTarget)) {
            Files.write(out.path(), originalPayload);
            out.commit();
        }
        assertTrue(Files.exists(chineseTarget));
        assertArrayEquals(originalPayload, Files.readAllBytes(chineseTarget));

        // 2. Aborted export (no commit) cleans temp file and preserves existing target untouched
        Path stagingPath;
        try (StagedVideoOutput aborted = StagedVideoOutput.still(chineseTarget)) {
            stagingPath = aborted.path();
            Files.write(stagingPath, new byte[]{0x00, 0x00});
            // intentionally do NOT call commit()
        }
        assertFalse(Files.exists(stagingPath), "Aborted still export must clean temporary staging file");
        assertArrayEquals(originalPayload, Files.readAllBytes(chineseTarget),
                "Existing PNG must remain intact after failed/aborted overwrite");
    }

    @Test
    void stillExportSettingsValidationAndPhase212E2I18nSymmetry() throws Exception {
        VideoExportSettings valid = new VideoExportSettings();
        valid.format = VideoExportSettings.FORMAT_PNG_STILL;
        valid.width = 3840;
        valid.height = 2160;
        valid.nativeResolution = true;
        valid.outputPath = "exports/sheet.png";
        assertTrue(valid.validate());
        assertTrue(valid.usesOffscreenRendering());

        VideoExportSettings invalid = new VideoExportSettings();
        invalid.format = VideoExportSettings.FORMAT_PNG_STILL;
        invalid.width = 0;
        invalid.height = 1080;
        invalid.outputPath = "exports/sheet.png";
        assertFalse(invalid.validate());

        JsonObject en = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject zh = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(en.size(), zh.size(), "en_us.json and zh_cn.json must remain symmetric");
        for (String key : new String[]{
                "gui.director.still_export.title",
                "gui.director.still_export.output_type",
                "gui.director.still_export.type.clean_png",
                "gui.director.still_export.type.blueprint_png",
                "gui.director.still_export.scale_bar_ortho_only",
                "gui.director.still_export.export_btn"
        }) {
            assertTrue(en.has(key), "Missing EN key: " + key);
            assertTrue(zh.has(key), "Missing ZH key: " + key);
        }
    }
}
