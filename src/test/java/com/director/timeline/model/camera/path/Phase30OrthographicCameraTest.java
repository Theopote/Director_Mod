package com.director.timeline.model.camera.path;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.export.video.BlueprintSheetCompositor;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 3.0 正交投影相机、四视图包围盒对齐、持久化往返与建筑图纸合成行为测试。
 */
class Phase30OrthographicCameraTest {

    @Test
    void trueOrthoDefaultDisablesDofAndTelephotoModeComputesEquivalentDistance() {
        OrthoPathClip clip = new OrthoPathClip("Ortho 1", 0.0f, 10.0f);
        assertEquals(CameraProjectionMode.TRUE_ORTHO, clip.getProjectionMode(),
                "New OrthoPathClip must default to TRUE_ORTHO");
        clip.setTargetCenter(new Vec3d(10, 64, 20));
        clip.setOrthoHalfHeight(20.0f);

        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        camTrack.addCameraPathClip(clip);
        CameraTrackSampler sampler = new CameraTrackSampler();
        CameraSample trueSample = sampler.sampleSnapshot(camTrack, List.of(), 5.0f).orElseThrow();

        assertTrue(trueSample.isTrueOrthographic());
        assertTrue(trueSample.hasValidOrthographic());
        assertEquals(20.0f, trueSample.orthoHalfHeight(), 1e-4f);
        assertFalse(trueSample.hasValidDepthOfField(), "True ortho must automatically skip perspective DoF");

        // Switch to Shader-Compat Telephoto mode
        clip.setProjectionMode(CameraProjectionMode.SHADER_COMPAT_TELEPHOTO);
        clip.setTelephotoFov(2.0f);
        CameraSample teleSample = sampler.sampleSnapshot(camTrack, List.of(), 5.0f).orElseThrow();

        assertEquals(CameraProjectionMode.SHADER_COMPAT_TELEPHOTO, teleSample.projectionMode());
        assertFalse(teleSample.isTrueOrthographic());
        assertEquals(2.0f, teleSample.fov(), 1e-4f);
        double expectedDist = 20.0 / Math.tan(Math.toRadians(1.0));
        assertEquals(expectedDist, teleSample.position().distanceTo(clip.getTargetCenter()), 1.0,
                "Telephoto camera distance must match halfH / tan(fov/2)");
    }

    @Test
    void fitToBoxFramesBuildingAccuratelyAcrossAllFourStandardViews() {
        Box building = new Box(0, 64, 0, 40, 84, 20); // 40m wide (X), 20m tall (Y), 20m deep (Z)
        float aspect = 16.0f / 9.0f;
        OrthoPathClip clip = new OrthoPathClip("Building", 0f, 5f);
        clip.setFramingPadding(0.15f);

        for (OrthoViewPreset preset : List.of(
                OrthoViewPreset.PLAN_TOP,
                OrthoViewPreset.ELEVATION_SOUTH,
                OrthoViewPreset.AXONOMETRIC_SW,
                OrthoViewPreset.SECTION_FRONT)) {
            clip.applyPreset(preset);
            clip.fitToBox(building, aspect);

            assertEquals(20.0, clip.getTargetCenter().x, 1e-4);
            assertEquals(74.0, clip.getTargetCenter().y, 1e-4);
            assertEquals(10.0, clip.getTargetCenter().z, 1e-4);
            assertTrue(clip.getOrthoHalfHeight() >= 10.0f,
                    "Half height must cover building extent for preset " + preset);
            assertTrue(clip.getPullbackDistance() >= 32.0f,
                    "Pullback distance must keep camera outside bounding box");
        }
    }

    @Test
    void persistenceRoundTripsOrthoClipAndBlueprintConfigWithBothThemes() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack camTrack = new TimelineTrack("MainCam", TrackType.CAMERA);
        OrthoPathClip ortho = new OrthoPathClip("Tower Plan", 2.0f, 8.0f);
        ortho.applyPreset(OrthoViewPreset.PLAN_TOP);
        ortho.setProjectionMode(CameraProjectionMode.SHADER_COMPAT_TELEPHOTO);
        ortho.setTargetCenter(new Vec3d(12.5, 70.0, -4.5));
        ortho.setOrthoHalfHeight(24.0f);
        ortho.setEndOrthoHalfHeight(36.0f);
        ortho.setFramingPadding(0.20f);
        ortho.setTelephotoFov(3.0f);
        ortho.setSectionNearOffset(4.5f);
        ortho.getBlueprintConfig().setTheme(BlueprintOverlayConfig.Theme.DARK_BLUEPRINT);
        ortho.getBlueprintConfig().setCustomTitle("CLOCK TOWER");
        ortho.getBlueprintConfig().setSubtitle("LEVEL 1 PLAN");
        camTrack.addCameraPathClip(ortho);
        model.addTrack(camTrack);

        var dto = TimelineModelPersistence.toDTO(model, new TimelineViewportState());
        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(dto, restored, new TimelineViewportState());

        assertEquals(1, restored.getTracks().size());
        var clips = restored.getTracks().get(0).getCameraPathClips();
        assertEquals(1, clips.size());
        assertInstanceOf(OrthoPathClip.class, clips.get(0));

        OrthoPathClip loaded = (OrthoPathClip) clips.get(0);
        assertEquals(CameraProjectionMode.SHADER_COMPAT_TELEPHOTO, loaded.getProjectionMode());
        assertEquals(OrthoViewPreset.PLAN_TOP, loaded.getViewPreset());
        assertEquals(12.5, loaded.getTargetCenter().x, 1e-3);
        assertEquals(24.0f, loaded.getOrthoHalfHeight(), 1e-4f);
        assertEquals(36.0f, loaded.getEndOrthoHalfHeight(), 1e-4f);
        assertEquals(0.20f, loaded.getFramingPadding(), 1e-4f);
        assertEquals(3.0f, loaded.getTelephotoFov(), 1e-4f);
        assertEquals(4.5f, loaded.getSectionNearOffset(), 1e-4f);
        assertEquals(BlueprintOverlayConfig.Theme.DARK_BLUEPRINT, loaded.getBlueprintConfig().getTheme());
        assertEquals("CLOCK TOWER", loaded.getBlueprintConfig().getCustomTitle());
        assertEquals("LEVEL 1 PLAN", loaded.getBlueprintConfig().getSubtitle());
    }

    @Test
    void blueprintLayoutAndCompositorRenderBothLightAndDarkThemesAccurately() {
        for (BlueprintOverlayConfig.Theme theme : BlueprintOverlayConfig.Theme.values()) {
            BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
            cfg.setTheme(theme);
            cfg.setCustomTitle("MAIN HALL");
            cfg.setSubtitle("SOUTH ELEVATION");

            BlueprintOverlayLayout.Layout layout = BlueprintOverlayLayout.compute(
                    1920, 1080, 20.0f, 180.0f, OrthoViewPreset.ELEVATION_SOUTH, cfg, "Fallback", "Elevation");

            assertEquals(1080.0 / 40.0, layout.pixelsPerBlock(), 1e-6);
            assertTrue(layout.scaleBlocks() >= 1);
            assertEquals(0.0f, layout.northAngleDegrees(), 1e-4f);

            BufferedImage img = BlueprintSheetCompositor.renderOverlayLayer(layout);
            assertEquals(1920, img.getWidth());
            assertEquals(1080, img.getHeight());

            // Verify overlay actually drew non-transparent pixels in border/title regions
            int nonTransparent = 0;
            for (int y = 0; y < img.getHeight(); y += 8) {
                for (int x = 0; x < img.getWidth(); x += 8) {
                    if (((img.getRGB(x, y) >>> 24) & 0xFF) > 0) {
                        nonTransparent++;
                    }
                }
            }
            assertTrue(nonTransparent > 50, "Expected visible blueprint overlay pixels for theme " + theme);
        }
    }

    @Test
    void orthoI18nKeysArePresentAndSymmetricInEnAndZh() throws Exception {
        JsonObject en = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject zh = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();

        assertEquals(en.size(), zh.size(), "EN and ZH lang files must remain symmetric");
        for (String key : List.of(
                "gui.director.camera.ortho.create",
                "gui.director.camera.ortho.mode.true_ortho",
                "gui.director.camera.ortho.mode.telephoto",
                "gui.director.camera.ortho.preset.plan",
                "gui.director.camera.ortho.preset.section",
                "gui.director.camera.ortho.bp.theme.light",
                "gui.director.camera.ortho.bp.theme.dark",
                "gui.director.camera.ortho.export_png")) {
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing EN key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing ZH key: " + key);
        }
    }
}
