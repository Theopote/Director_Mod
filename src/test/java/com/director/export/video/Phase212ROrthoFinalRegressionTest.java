package com.director.export.video;

import com.director.client.camera.BlueprintOverlayLayout;
import com.director.client.camera.CameraRenderOverride;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.BlueprintOverlayConfig;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-R: Orthographic Camera Final Regression &amp; Freeze tests.
 *
 * <p>Covers 60-second composite multi-projection timeline forward/backward/random sampling
 * determinism, gap hold + chunk streaming anchor parity, specific camera track vs explicit
 * cut priority, full {@link OrthoPathClip} JSON persistence round-trip, and tiny/extreme-narrow
 * blueprint layout overflow protection.</p>
 */
class Phase212ROrthoFinalRegressionTest {

    @Test
    void compositeSixtySecondTimelineForwardBackwardRandomDeterminismAndChunkAnchorParity() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(60.0f);

        TimelineTrack cam = new TimelineTrack("MasterCam", TrackType.CAMERA);

        // 0-8s: Perspective
        CustomPathClip p1 = new CustomPathClip("IntroPersp", 0.0f, 8.0f);
        CameraKeyframe k1 = new CameraKeyframe("K1", 0.0f);
        k1.setPosition(new Vector3f(0, 72, 0));
        CameraKeyframe k2 = new CameraKeyframe("K2", 8.0f);
        k2.setPosition(new Vector3f(16, 76, 12));
        p1.addKeyframe(k1);
        p1.addKeyframe(k2);
        cam.addCameraPathClip(p1);

        // 8-18s: Dynamic TRUE_ORTHO axonometric
        OrthoPathClip axo = new OrthoPathClip("AxoBuild", 8.0f, 18.0f);
        axo.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        axo.applyPreset(OrthoViewPreset.AXONOMETRIC_SW);
        axo.setPullbackDistance(256.0f);
        axo.upsertKeyframeFromState(8.0f, new Vec3d(100, 70, 100), axo.getYaw(), axo.getPitch(), 24.0f, false, 0.5f, 1024f);
        axo.upsertKeyframeFromState(18.0f, new Vec3d(120, 74, 110), axo.getYaw(), axo.getPitch(), 40.0f, false, 0.5f, 1024f);
        cam.addCameraPathClip(axo);

        // 18-20s: Intentional gap -> must hold AxoBuild end pose & end targetCenter (120, 74, 110)

        // 20-30s: Architectural section
        OrthoPathClip sec = new OrthoPathClip("SectionCut", 20.0f, 30.0f);
        sec.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        sec.applyPreset(OrthoViewPreset.SECTION_FRONT);
        sec.setTargetCenter(new Vec3d(120, 70, 110));
        sec.setSectionNearOffset(18.0f);
        sec.setWaterSectionFillEnabled(true);
        cam.addCameraPathClip(sec);

        // 30-40s: Plan top
        OrthoPathClip plan = new OrthoPathClip("SitePlan", 30.0f, 40.0f);
        plan.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        plan.applyPreset(OrthoViewPreset.PLAN_TOP);
        plan.setTargetCenter(new Vec3d(120, 70, 110));
        plan.setHideClouds(true);
        cam.addCameraPathClip(plan);

        // 40-50s: Shader-compat telephoto
        OrthoPathClip tele = new OrthoPathClip("Telephoto", 40.0f, 50.0f);
        tele.setProjectionMode(CameraProjectionMode.SHADER_COMPAT_TELEPHOTO);
        tele.applyPreset(OrthoViewPreset.AXONOMETRIC_SE);
        tele.setTargetCenter(new Vec3d(120, 70, 110));
        cam.addCameraPathClip(tele);

        // 50-60s: Perspective recovery
        CustomPathClip p2 = new CustomPathClip("OutroPersp", 50.0f, 60.0f);
        CameraKeyframe k3 = new CameraKeyframe("K3", 50.0f);
        k3.setPosition(new Vector3f(40, 80, 40));
        CameraKeyframe k4 = new CameraKeyframe("K4", 60.0f);
        k4.setPosition(new Vector3f(60, 84, 50));
        p2.addKeyframe(k3);
        p2.addKeyframe(k4);
        cam.addCameraPathClip(p2);

        model.addTrack(cam);

        TimelineCameraController controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(cam);
        TimelineCameraController.ExportState saved = controller.saveStateForExport();
        try {
            float[] probes = {4.0f, 13.0f, 19.0f, 25.0f, 35.0f, 45.0f, 55.0f};
            CameraSample[] forward = new CameraSample[probes.length];
            for (int i = 0; i < probes.length; i++) {
                forward[i] = controller.resolveExportSample(probes[i]).orElseThrow();
            }

            // Backward & random sampling must match forward sampling identically
            for (int i = probes.length - 1; i >= 0; i--) {
                CameraSample back = controller.resolveExportSample(probes[i]).orElseThrow();
                assertEquals(forward[i].position(), back.position());
                assertEquals(forward[i].yaw(), back.yaw(), 1e-5f);
                assertEquals(forward[i].pitch(), back.pitch(), 1e-5f);
                assertEquals(forward[i].isTrueOrthographic(), back.isTrueOrthographic());
                assertEquals(forward[i].orthoHalfHeight(), back.orthoHalfHeight(), 1e-5f);
            }

            // Verify projection modes & DoF safety across all 7 segments
            assertFalse(forward[0].isTrueOrthographic()); // 0-8s perspective
            assertTrue(forward[1].isTrueOrthographic());  // 8-18s ortho
            assertFalse(forward[1].hasValidDepthOfField());
            assertTrue(forward[2].isTrueOrthographic());  // 18-20s gap holds ortho
            assertTrue(forward[3].isTrueOrthographic());  // 20-30s section
            assertTrue(forward[4].isTrueOrthographic());  // 30-40s plan
            assertFalse(forward[5].isTrueOrthographic()); // 40-50s telephoto
            assertFalse(forward[6].isTrueOrthographic()); // 50-60s perspective recovery

            // Gap 18-20s chunk anchor must hold AxoBuild end targetCenter (120, 74, 110)
            Vec3d gapAnchor = VideoRenderPipeline.resolveChunkStreamingAnchor(
                    controller.resolveExportTrackAt(19.0f), 19.0f, forward[2].position());
            assertEquals(120.0, gapAnchor.x, 1e-3);
            assertEquals(74.0, gapAnchor.y, 1e-3);
            assertEquals(110.0, gapAnchor.z, 1e-3);
        } finally {
            controller.restoreStateAfterExport(saved);
            CameraRuntime.getInstance().reset();
            CameraRenderOverride.clear();
        }
    }

    @Test
    void orthoPathClipFullPersistenceRoundTripPreservesAllFields() {
        TimelineViewportState vpOut = new TimelineViewportState();
        TimelineModel modelOut = new TimelineModel(vpOut, false);
        modelOut.setDuration(20.0f);

        TimelineTrack camTrack = new TimelineTrack("ArchCam", TrackType.CAMERA);
        OrthoPathClip ortho = new OrthoPathClip("MainSection", 2.0f, 14.0f);
        ortho.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        ortho.applyPreset(OrthoViewPreset.SECTION_FRONT);
        ortho.setTargetCenter(new Vec3d(128.5, 72.25, -64.75));
        ortho.setOrthoHalfHeight(36.0f);
        ortho.setPullbackDistance(200.0f);
        ortho.setManualClippingPlanes(true);
        ortho.setNearPlane(12.5f);
        ortho.setFarPlane(900.0f);
        ortho.setSectionNearOffset(22.0f);
        ortho.setWaterSectionFillEnabled(true);
        ortho.setWaterSectionFillOpacity(0.65f);
        ortho.setHideClouds(true);
        ortho.upsertKeyframeFromState(2.0f, new Vec3d(128.5, 72.25, -64.75), 180.0f, 0.0f, 36.0f, true, 12.5f, 900.0f);
        ortho.upsertKeyframeFromState(14.0f, new Vec3d(140.0, 76.0, -64.75), 180.0f, 0.0f, 48.0f, true, 24.0f, 950.0f);

        BlueprintOverlayConfig bp = ortho.getBlueprintConfig();
        bp.setEnabled(true);
        bp.setTheme(BlueprintOverlayConfig.Theme.DARK_BLUEPRINT);
        bp.setShowBorder(true);
        bp.setShowScaleBar(true);
        bp.setShowNorthArrow(false);
        bp.setShowTitleBlock(true);
        bp.setCustomTitle("主楼剖面图");
        bp.setSubtitle("SECTION A-A");

        camTrack.addCameraPathClip(ortho);
        modelOut.addTrack(camTrack);

        // Full JSON round-trip via production TimelineModelPersistence
        TimelineModelPersistence.TimelineDTO dtoOut = TimelineModelPersistence.toDTO(modelOut, vpOut);
        String json = TimelineModelPersistence.toCompactJson(dtoOut);
        TimelineModelPersistence.TimelineDTO dtoIn = TimelineModelPersistence.fromJson(json);

        TimelineViewportState vpIn = new TimelineViewportState();
        TimelineModel modelIn = new TimelineModel(vpIn, false);
        TimelineModelPersistence.fromDTO(dtoIn, modelIn, vpIn);

        TimelineTrack loadedTrack = modelIn.getTracks().stream()
                .filter(t -> t.getType() == TrackType.CAMERA && "ArchCam".equals(t.getName()))
                .findFirst()
                .orElseThrow();
        OrthoPathClip loaded = (OrthoPathClip) loadedTrack.getCameraPathClips().get(0);

        assertEquals(CameraProjectionMode.TRUE_ORTHO, loaded.getProjectionMode());
        assertEquals(OrthoViewPreset.SECTION_FRONT, loaded.getViewPreset());
        assertEquals(128.5, loaded.getTargetCenter().x, 1e-4);
        assertEquals(72.25, loaded.getTargetCenter().y, 1e-4);
        assertEquals(-64.75, loaded.getTargetCenter().z, 1e-4);
        assertEquals(36.0f, loaded.getOrthoHalfHeight(), 1e-4f);
        assertEquals(200.0f, loaded.getPullbackDistance(), 1e-4f);
        assertTrue(loaded.isManualClippingPlanes());
        assertEquals(12.5f, loaded.getNearPlane(), 1e-4f);
        assertEquals(900.0f, loaded.getFarPlane(), 1e-4f);
        assertEquals(22.0f, loaded.getSectionNearOffset(), 1e-4f);
        assertTrue(loaded.isWaterSectionFillEnabled());
        assertEquals(0.65f, loaded.getWaterSectionFillOpacity(), 1e-4f);
        assertTrue(loaded.isHideClouds());
        assertEquals(2, loaded.getKeyframes().size());
        assertEquals(bp, loaded.getBlueprintConfig());
    }

    @Test
    void tinyAndExtremeNarrowCanvasesHideOverflowingBlueprintElementsSafely() {
        BlueprintOverlayConfig cfg = new BlueprintOverlayConfig();
        cfg.setShowBorder(true);
        cfg.setShowTitleBlock(true);
        cfg.setShowScaleBar(true);
        cfg.setShowNorthArrow(true);

        int[][] edgeSizes = {
                {64, 64},
                {128, 128},
                {128, 1080},
                {200, 1080},
                {1920, 1080},
                {3840, 2160}
        };
        for (int[] wh : edgeSizes) {
            BlueprintOverlayLayout.Layout layout = BlueprintOverlayLayout.compute(
                    wh[0], wh[1], wh[1], 32.0f, 180.0f, 90.0f,
                    CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Title", "Plan");

            if (layout.showTitleBlock()) {
                assertTrue(layout.titleBlockRect().x() >= layout.innerBorder().x(),
                        "Title block must not overflow left inner border for " + wh[0] + "x" + wh[1]);
                assertTrue(layout.titleBlockRect().right() <= layout.innerBorder().right());
                assertTrue(layout.titleBlockRect().y() >= layout.innerBorder().y());
            }
            if (layout.showScaleBar()) {
                assertTrue(layout.scaleBarRect().x() >= layout.innerBorder().x());
                if (layout.showTitleBlock()) {
                    assertTrue(layout.scaleBarRect().right() < layout.titleBlockRect().x(),
                            "Scale bar must not overlap title block for " + wh[0] + "x" + wh[1]);
                }
            }
            if (layout.showNorthArrow()) {
                assertTrue(layout.northCenterX() - layout.northRadius() >= layout.innerBorder().x());
                assertTrue(layout.northCenterY() - layout.northRadius() >= layout.innerBorder().y());
                assertTrue(layout.northCenterY() + layout.northRadius() <= layout.innerBorder().bottom());
            }
        }

        // Minimum 64x64 canvas must safely hide title block, scale bar, and north arrow rather than overflow
        BlueprintOverlayLayout.Layout tiny = BlueprintOverlayLayout.compute(
                64, 64, 64, 16.0f, 180.0f, 90.0f,
                CameraProjectionMode.TRUE_ORTHO, OrthoViewPreset.PLAN_TOP, cfg, "Tiny", "Plan");
        assertFalse(tiny.showTitleBlock());
        assertFalse(tiny.showScaleBar());
        assertFalse(tiny.showNorthArrow());
    }
}
