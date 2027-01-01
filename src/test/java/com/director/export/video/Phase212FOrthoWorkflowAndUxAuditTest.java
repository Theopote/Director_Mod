package com.director.export.video;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.client.camera.CameraRenderOverride;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-F: Orthographic Camera Creative Workflow &amp; UX Finalization regression tests.
 *
 * <p>Covers extreme scale bar boundary auto-hide (no clamped distortion), title-block caption
 * hiding when scale bar is off, odd-step midpoint formatting, specific camera track export
 * resolution (index/name/rename/reorder/delete) and active-track restoration, read-only safety,
 * and i18n symmetry.</p>
 */
class Phase212FOrthoWorkflowAndUxAuditTest {

    @Test
    void extremeZoomHidesScaleBarAndCaptionInsteadOfClampingDistortion() {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        cfg.setShowScaleBar(true);

        // Extreme zoom-in: halfH = 0.5 blocks at 3840x2160 -> 1 block = 2160 px > maxBarPx (~915 px)
        BlueprintOverlayLayout.Layout extremeLandscape = BlueprintOverlayLayout.compute(
                3840, 2160, 2160, 0.5f, 180.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Detail", "Plan");
        assertFalse(extremeLandscape.showScaleBar(),
                "When even 1 block exceeds maxBarPx, scale bar must auto-hide instead of distorting");
        assertEquals(0, extremeLandscape.scaleBlocks());
        assertEquals(0, extremeLandscape.scaleBarRect().width());
        assertTrue(extremeLandscape.scaleCaption().isEmpty(),
                "Title block scale caption must also hide when scale bar auto-hides");

        // Narrow portrait 1080x1920 at halfH = 2.0 blocks -> 1 block = 480 px > maxBarPx (~256 px)
        BlueprintOverlayLayout.Layout extremePortrait = BlueprintOverlayLayout.compute(
                1080, 1920, 1920, 2.0f, 180.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Portrait", "Plan");
        assertFalse(extremePortrait.showScaleBar());
        assertEquals(0, extremePortrait.scaleBlocks());
        assertTrue(extremePortrait.scaleCaption().isEmpty());

        // Extreme zoom-out: max halfH = 1024 blocks at 1920x1080 & 1080x1920 -> valid fitting scale bar
        for (int[] wh : new int[][]{{1920, 1080}, {1080, 1920}, {1080, 1080}}) {
            BlueprintOverlayLayout.Layout huge = BlueprintOverlayLayout.compute(
                    wh[0], wh[1], wh[1], 1024.0f, 180.0f, 90.0f,
                    CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "City", "Plan");
            assertTrue(huge.showScaleBar());
            assertTrue(huge.scaleBlocks() >= 1);
            assertTrue(huge.scaleBarRect().right() < huge.titleBlockRect().x(),
                    "Large-extent scale bar must not overlap title block");
        }
    }

    @Test
    void disablingScaleBarHidesTitleBlockScaleCaption() {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        cfg.setShowScaleBar(false);
        cfg.setShowTitleBlock(true);

        BlueprintOverlayLayout.Layout layout = BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 32.0f, 180.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Hall", "Plan");
        assertFalse(layout.showScaleBar());
        assertTrue(layout.scaleCaption().isEmpty(),
                "Disabling scale bar must also clear scaleCaption in title block");
    }

    @Test
    void oddScaleStepMidpointLabelAvoidsIntegerDivisionError() {
        assertEquals("2.5 blk", BlueprintSheetCompositor.formatScaleMidpointLabel(5));
        assertEquals("12.5 blk", BlueprintSheetCompositor.formatScaleMidpointLabel(25));
        assertEquals("5 blk", BlueprintSheetCompositor.formatScaleMidpointLabel(10));
        assertEquals("10 blk", BlueprintSheetCompositor.formatScaleMidpointLabel(20));
        assertEquals("50 blk", BlueprintSheetCompositor.formatScaleMidpointLabel(100));
        assertEquals("", BlueprintSheetCompositor.formatScaleMidpointLabel(0));
    }

    @Test
    void specificCameraTrackExportResolutionRenameReorderDeleteAndRestoration() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(10.0f);

        TimelineTrack cam1 = new TimelineTrack("Cam 1", TrackType.CAMERA);
        TimelineTrack cam2 = new TimelineTrack("Ortho Cam 2", TrackType.CAMERA);
        OrthoPathClip ortho2 = new OrthoPathClip("Iso2", 0.0f, 10.0f);
        ortho2.setTargetCenter(new Vec3d(120, 70, 120));
        cam2.addCameraPathClip(ortho2);
        model.addTrack(cam1);
        model.addTrack(cam2);

        // 1. Select first camera track
        VideoExportSettings s1 = new VideoExportSettings();
        s1.cameraMode = VideoExportSettings.CAMERA_TRACK;
        s1.cameraTrackIndex = 0;
        s1.cameraTrackName = "Cam 1";
        assertSame(cam1, VideoRenderPipeline.requireCameraTrack(model, s1));

        // 2. Select second (non-active) camera track
        VideoExportSettings s2 = new VideoExportSettings();
        s2.cameraMode = VideoExportSettings.CAMERA_TRACK;
        s2.cameraTrackIndex = 1;
        s2.cameraTrackName = "Ortho Cam 2";
        assertSame(cam2, VideoRenderPipeline.requireCameraTrack(model, s2));

        // 3. Rename selected track -> stale settings rejected safely
        cam2.setName("Ortho Cam 2 Renamed");
        assertThrows(IllegalStateException.class, () -> VideoRenderPipeline.requireCameraTrack(model, s2));
        s2.cameraTrackName = "Ortho Cam 2 Renamed";
        assertSame(cam2, VideoRenderPipeline.requireCameraTrack(model, s2));

        // 4. Delete selected track -> rejected safely
        model.removeTrack(cam2);
        assertThrows(IllegalStateException.class, () -> VideoRenderPipeline.requireCameraTrack(model, s2));

        // 5. Export active-track override restores original active track cleanly
        model.addTrack(cam2);
        TimelineCameraController controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(cam1);
        TimelineCameraController.ExportState saved = controller.saveStateForExport();
        try {
            controller.setActiveCameraTrack(cam2);
            assertSame(cam2, controller.resolveExportTrackAt(5.0f));
        } finally {
            controller.restoreStateAfterExport(saved);
            CameraRuntime.getInstance().reset();
            CameraRenderOverride.clear();
        }
        assertSame(cam1, controller.getActiveCameraTrack(),
                "Original active camera track must be restored after exporting another track");
    }

    @Test
    void readOnlyLayoutComputationDoesNotMutateConfigAndI18nIsSymmetric() throws Exception {
        BlueprintOverlayConfig original = new BlueprintOverlayConfig();
        original.setCustomTitle("建筑展示");
        original.setSubtitle("轴测视图");
        BlueprintOverlayConfig snapshot = original.copy();

        BlueprintOverlayLayout.compute(
                1920, 1080, 1080, 0.5f, 45.0f, 35.264f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.AXONOMETRIC_SW, original, "Fallback", "Sub");
        assertEquals(snapshot, original, "Read-only layout computation must never mutate BlueprintOverlayConfig");

        JsonObject en = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject zh = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(en.keySet(), zh.keySet(), "en_us.json and zh_cn.json must contain identical key sets");
    }
}
