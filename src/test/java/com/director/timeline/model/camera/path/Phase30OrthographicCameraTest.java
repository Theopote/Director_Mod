package com.director.timeline.model.camera.path;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.export.video.ActorEffectExportDiagnostics;
import com.director.export.video.BlueprintSheetCompositor;
import com.director.export.video.VideoExportSettings;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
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
import java.util.UUID;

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
        ortho.setWaterSectionFillEnabled(true);
        ortho.setWaterSectionFillOpacity(0.55f);
        ortho.setHideClouds(true);
        ortho.setManualClippingPlanes(true);
        ortho.setNearPlane(2.5f);
        ortho.setFarPlane(1200.0f);
        ortho.addOrUpdateKeyframe(new OrthoPathClip.OrthoKeyframe(2.0f, new Vec3d(10, 65, 0), 170.0f, 30.0f, 16.0f, true, 1.5f, 900.0f, TimelineInterpolation.LINEAR));
        ortho.addOrUpdateKeyframe(new OrthoPathClip.OrthoKeyframe(8.0f, new Vec3d(30, 75, 20), -170.0f, 45.0f, 32.0f, true, 5.0f, 1500.0f, TimelineInterpolation.SMOOTH));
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
        assertTrue(loaded.isWaterSectionFillEnabled());
        assertEquals(0.55f, loaded.getWaterSectionFillOpacity(), 1e-4f);
        assertTrue(loaded.isHideClouds());
        assertTrue(loaded.isManualClippingPlanes());
        assertEquals(2.5f, loaded.getNearPlane(), 1e-4f);
        assertEquals(1200.0f, loaded.getFarPlane(), 1e-4f);
        assertEquals(2, loaded.getKeyframes().size());
        assertEquals(TimelineInterpolation.LINEAR, loaded.getKeyframes().get(0).getInterpolation());
        assertEquals(170.0f, loaded.getKeyframes().get(0).getYaw(), 1e-4f);
        assertEquals(-170.0f, loaded.getKeyframes().get(1).getYaw(), 1e-4f);
        assertEquals(32.0f, loaded.getKeyframes().get(1).getOrthoHalfHeight(), 1e-4f);
        assertEquals(BlueprintOverlayConfig.Theme.DARK_BLUEPRINT, loaded.getBlueprintConfig().getTheme());
        assertEquals("CLOCK TOWER", loaded.getBlueprintConfig().getCustomTitle());
        assertEquals("LEVEL 1 PLAN", loaded.getBlueprintConfig().getSubtitle());
    }

    @Test
    void orthoKeyframesInterpolatePositionShortestArcYawViewportAndClippingPlanes() {
        OrthoPathClip clip = new OrthoPathClip("Animated Ortho", 0.0f, 10.0f);
        clip.setManualClippingPlanes(true);
        clip.addOrUpdateKeyframe(new OrthoPathClip.OrthoKeyframe(0.0f, new Vec3d(0, 64, 0), 170.0f, 20.0f, 10.0f, true, 1.0f, 500.0f, TimelineInterpolation.LINEAR));
        clip.addOrUpdateKeyframe(new OrthoPathClip.OrthoKeyframe(4.0f, new Vec3d(20, 84, 40), -170.0f, 40.0f, 30.0f, true, 9.0f, 1500.0f, TimelineInterpolation.STEP));
        clip.addOrUpdateKeyframe(new OrthoPathClip.OrthoKeyframe(8.0f, new Vec3d(60, 100, 80), 0.0f, 60.0f, 50.0f, true, 15.0f, 2500.0f, TimelineInterpolation.SMOOTH));

        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        camTrack.addCameraPathClip(clip);
        CameraTrackSampler sampler = new CameraTrackSampler();

        // Midpoint of LINEAR segment (t=2s): shortest arc from 170° to -170° crosses 180°
        CameraSample midLinear = sampler.sampleSnapshot(camTrack, List.of(), 2.0f).orElseThrow();
        assertTrue(midLinear.isTrueOrthographic());
        assertEquals(20.0f, midLinear.orthoHalfHeight(), 1e-4f);
        assertEquals(5.0f, midLinear.nearPlane(), 1e-4f);
        assertEquals(1000.0f, midLinear.farPlane(), 1e-4f);
        assertEquals(30.0f, midLinear.pitch(), 1e-4f);
        assertEquals(180.0f, Math.abs(midLinear.yaw()), 1e-3f, "Yaw must interpolate via shortest arc across 180 deg");

        // STEP segment (t=6s holds t=4s keyframe values)
        CameraSample midStep = sampler.sampleSnapshot(camTrack, List.of(), 6.0f).orElseThrow();
        assertEquals(30.0f, midStep.orthoHalfHeight(), 1e-4f);
        assertEquals(9.0f, midStep.nearPlane(), 1e-4f);
        assertEquals(1500.0f, midStep.farPlane(), 1e-4f);

        // Reverse sampling determinism: re-sampling t=2s yields identical values
        CameraSample revLinear = sampler.sampleSnapshot(camTrack, List.of(), 2.0f).orElseThrow();
        assertEquals(midLinear.position().x, revLinear.position().x, 1e-5);
        assertEquals(midLinear.orthoHalfHeight(), revLinear.orthoHalfHeight(), 1e-5f);
        assertEquals(midLinear.nearPlane(), revLinear.nearPlane(), 1e-5f);
    }

    @Test
    void blueprintPngExportBypassesBlockParticleRejectionWhileRegularStillStillRejects() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack containerTrack = new TimelineTrack("Container Track 1", TrackType.CONTAINER);
        model.addTrack(containerTrack);
        TimelineClip containerClip = new TimelineClip("Building", 0.0f, 10.0f, 0xFF4A90D9);
        containerClip.setBoundContainerId(UUID.randomUUID());
        containerTrack.addClip(containerClip);
        EffectInstance particleEffect = new EffectInstance(EffectType.DUST_BURST);
        particleEffect.setEnabled(true);
        containerClip.getAnimationConfigForEditing().addEffect(particleEffect);

        VideoExportSettings regularStill = new VideoExportSettings();
        regularStill.format = VideoExportSettings.FORMAT_PNG_STILL;
        regularStill.stillTime = 5.0f;
        assertThrows(IllegalStateException.class,
                () -> ActorEffectExportDiagnostics.requireSupported(model, regularStill),
                "Regular PNG still without blueprint overlay must still report unsupported block particles");

        VideoExportSettings blueprintStill = new VideoExportSettings();
        blueprintStill.format = VideoExportSettings.FORMAT_PNG_STILL;
        blueprintStill.stillTime = 5.0f;
        blueprintStill.blueprintOverlayLayout = BlueprintOverlayLayout.compute(
                1920, 1080, 16.0f, 0.0f, OrthoViewPreset.PLAN_TOP,
                new BlueprintOverlayConfig(), "Building", "Plan");
        assertDoesNotThrow(() -> ActorEffectExportDiagnostics.requireSupported(model, blueprintStill),
                "Architectural blueprint PNG still export must not be blocked by live container block particles");

        // Also allow PNG still without blueprint overlay when skipBlockParticleDiagnostics is set or an OrthoPathClip is active
        VideoExportSettings plainOrthoButtonStill = new VideoExportSettings();
        plainOrthoButtonStill.format = VideoExportSettings.FORMAT_PNG_STILL;
        plainOrthoButtonStill.stillTime = 5.0f;
        plainOrthoButtonStill.skipBlockParticleDiagnostics = true;
        assertDoesNotThrow(() -> ActorEffectExportDiagnostics.requireSupported(model, plainOrthoButtonStill));

        TimelineTrack camTrack = new TimelineTrack("Ortho Cam", TrackType.CAMERA);
        model.addTrack(camTrack);
        camTrack.addCameraPathClip(new OrthoPathClip("Plan", 0.0f, 10.0f));
        assertDoesNotThrow(() -> ActorEffectExportDiagnostics.requireSupported(model, regularStill),
                "Active OrthoPathClip at stillTime must allow PNG still export from main dialog too");
    }

    @Test
    void screenPanAndLargeViewportAutoPullbackWorkAccurately() {
        OrthoPathClip clip = new OrthoPathClip("Huge City", 0.0f, 10.0f);
        clip.applyPreset(OrthoViewPreset.PLAN_TOP);
        clip.setTargetCenter(new Vec3d(100, 64, 200));
        clip.setOrthoHalfHeight(400.0f);

        OrthoPathClip.SampledState largeState = clip.sampleState(5.0f);
        assertEquals(400.0f, largeState.orthoHalfHeight(), 1e-4f);
        assertTrue(largeState.cameraPosition().distanceTo(clip.getTargetCenter()) >= 600.0 - 1e-3,
                "Large viewport must auto-increase pullback distance (>= 1.5x halfH)");
        assertTrue(largeState.farPlane() >= 2000.0f,
                "Large viewport must auto-expand farPlane so distant terrain is not clipped");

        // Screen pan in PLAN_TOP (yaw=180, looking down): right = +X, up = -Z (North)
        Vec3d before = clip.getTargetCenter();
        clip.panByScreenOffset(25.0f, 10.0f);
        Vec3d delta = clip.getTargetCenter().subtract(before);
        assertTrue(delta.length() > 26.0, "Screen pan must translate targetCenter by combined right/up distance");
        assertEquals(0.0, delta.y, 0.2, "Plan view screen pan must stay horizontal");

        // Max half-height up to 1024m
        clip.setOrthoHalfHeight(1024.0f);
        assertEquals(1024.0f, clip.getOrthoHalfHeight(), 1e-4f);

        // Keyframe offset, remap, and upsert preserve animation contract
        clip.upsertKeyframeFromState(2.0f, new Vec3d(0, 64, 0), 180.0f, 89.9f, 40.0f, false, 0.1f, 1000.0f);
        clip.upsertKeyframeFromState(6.0f, new Vec3d(50, 64, 0), 180.0f, 89.9f, 80.0f, false, 0.1f, 1000.0f);
        assertEquals(2, clip.getKeyframes().size());
        clip.offsetKeyframes(3.0f);
        assertEquals(5.0f, clip.getKeyframes().get(0).getTime(), 1e-4f);
        assertEquals(9.0f, clip.getKeyframes().get(1).getTime(), 1e-4f);
        clip.remapKeyframes(3.0f, 13.0f, 0.0f, 20.0f);
        assertEquals(4.0f, clip.getKeyframes().get(0).getTime(), 1e-4f);
        assertEquals(12.0f, clip.getKeyframes().get(1).getTime(), 1e-4f);

        // Upsert within 0.02s updates in-place instead of creating duplicate jitter keyframes
        clip.upsertKeyframeFromState(4.01f, new Vec3d(10, 64, 0), 180.0f, 89.9f, 50.0f, false, 0.1f, 1000.0f);
        assertEquals(2, clip.getKeyframes().size(), "Upsert within 0.02s must update existing keyframe in-place");

        // Pure zoom in TRUE_ORTHO must keep camera pullback constant (no view-axis drift/jitter)
        OrthoPathClip zoomClip = new OrthoPathClip("Zoom", 0.0f, 10.0f);
        zoomClip.applyPreset(OrthoViewPreset.PLAN_TOP);
        zoomClip.upsertKeyframeFromState(0.0f, new Vec3d(0, 64, 0), 0.0f, 89.9f, 20.0f, false, 0.1f, 1000.0f);
        zoomClip.upsertKeyframeFromState(10.0f, new Vec3d(0, 64, 0), 0.0f, 89.9f, 200.0f, false, 0.1f, 1000.0f);
        Vec3d pos0 = zoomClip.sampleState(0.0f).cameraPosition();
        Vec3d pos5 = zoomClip.sampleState(5.0f).cameraPosition();
        Vec3d pos10 = zoomClip.sampleState(10.0f).cameraPosition();
        assertEquals(0.0, pos0.distanceTo(pos5), 1e-4, "True ortho pure zoom must keep camera position constant");
        assertEquals(0.0, pos5.distanceTo(pos10), 1e-4, "True ortho pure zoom must keep camera position constant");

        // TimelineTrack resolves owner OrthoPathClip for TimelineSelectable OrthoKeyframe
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        camTrack.addCameraPathClip(zoomClip);
        assertSame(zoomClip, camTrack.findOrthoPathClipForKeyframe(zoomClip.getKeyframes().get(0)));
        // OrthoKeyframe equality by UUID preserves timeline selection across copy/undo
        OrthoPathClip copiedZoom = zoomClip.copy();
        assertEquals(zoomClip.getKeyframes().get(0), copiedZoom.getKeyframes().get(0));
        assertEquals(zoomClip.getKeyframes().get(0).hashCode(), copiedZoom.getKeyframes().get(0).hashCode());

        // Aspect-aware blueprint export dimensions (16:9, 9:16, 1:1, 4:3)
        assertArrayEquals(new int[] { 1920, 1080 }, BlueprintOverlayLayout.computeExportDimensions(16f / 9f, 1080));
        assertArrayEquals(new int[] { 3840, 2160 }, BlueprintOverlayLayout.computeExportDimensions(16f / 9f, 2160));
        assertArrayEquals(new int[] { 1080, 1920 }, BlueprintOverlayLayout.computeExportDimensions(9f / 16f, 1080));
        assertArrayEquals(new int[] { 2160, 3840 }, BlueprintOverlayLayout.computeExportDimensions(9f / 16f, 2160));
        assertArrayEquals(new int[] { 1080, 1080 }, BlueprintOverlayLayout.computeExportDimensions(1.0f, 1080));
        assertArrayEquals(new int[] { 2880, 2160 }, BlueprintOverlayLayout.computeExportDimensions(4f / 3f, 2160));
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
                "gui.director.camera.ortho.manual_clipping",
                "gui.director.camera.ortho.section.keyframes",
                "gui.director.camera.ortho.kf.capture_view",
                "gui.director.camera.ortho.export_resolution",
                "gui.director.camera.ortho.quick_zoom",
                "gui.director.camera.ortho.screen_pan",
                "gui.director.camera.ortho.pullback_distance",
                "gui.director.camera.ortho.camera_world_pos",
                "gui.director.camera.ortho.warn.below_world",
                "gui.director.camera.ortho.warn.inside_block",
                "gui.director.camera.ortho.warn.near_past_target",
                "gui.director.camera.ortho.water_fill",
                "gui.director.camera.ortho.water_fill_opacity",
                "gui.director.camera.ortho.hide_clouds",
                "gui.director.camera.ortho.export_png")) {
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing EN key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing ZH key: " + key);
        }
    }
}
