package com.director.ui.properties.adapters;

import com.director.client.camera.CameraProjectionMath;
import com.director.client.camera.OrthoAutoFraming;
import com.director.client.renderer.CameraPathRenderer;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-B — 正交相机矩形辅助、平行拾取射线、自动构图、视角预设、Undo 快照与编辑保护测试。
 */
class Phase212BOrthoInteractionAndFramingTest {

    @Test
    void orthoHelperGeometryMatchesAspectRollAndDecoupledDepth() {
        float halfH = 16.0f; // H = 32 blocks
        float[] aspects = { 16.0f / 9.0f, 1.0f, 9.0f / 16.0f };
        for (float aspect : aspects) {
            var geom = CameraPathRenderer.computeOrthoHelperCorners(
                    Vec3d.ZERO, 45.0f, 35.26439f, 25.0f, halfH, aspect, 20.0);

            double nearWidth = geom.nearTR().distanceTo(geom.nearTL());
            double nearHeight = geom.nearTL().distanceTo(geom.nearBL());
            double farWidth = geom.farTR().distanceTo(geom.farTL());
            double farHeight = geom.farTL().distanceTo(geom.farBL());
            double depth = geom.centerEnd().distanceTo(geom.centerStart());

            assertEquals(halfH * 2.0, nearHeight, 1e-3, "Near frame height must equal 2*halfH");
            assertEquals(halfH * 2.0 * aspect, nearWidth, 1e-3, "Near frame width must equal 2*halfH*aspect");
            assertEquals(nearWidth, farWidth, 1e-3, "Orthographic far frame width must equal near frame width");
            assertEquals(nearHeight, farHeight, 1e-3, "Orthographic far frame height must equal near frame height");
            assertEquals(20.0, depth, 1e-3, "Helper depth must match decoupled display depth");
        }
    }

    @Test
    void orthoPickRayEmitsParallelRaysWithDistinctNearPlaneOriginsAndRejectsLetterbox() {
        float verticalH = 32.0f; // halfH = 16
        float aspect = 16.0f / 9.0f;
        float halfW = (verticalH * 0.5f) * aspect;
        Matrix4f orthoProj = CameraProjectionMath.buildOrthographicProjection(
                new Matrix4f(), verticalH, aspect, 0.1f, 1000.0f);
        Vec3d camPos = new Vec3d(10, 70, 20);
        Quaternionf identityRot = new Quaternionf();

        var leftRay = CameraProjectionMath.computePickRay(camPos, identityRot, orthoProj, -0.5f, 0.0f, true);
        var rightRay = CameraProjectionMath.computePickRay(camPos, identityRot, orthoProj, 0.5f, 0.0f, true);

        // Parallel directions in true ortho
        assertEquals(leftRay.direction().x, rightRay.direction().x, 1e-5);
        assertEquals(leftRay.direction().y, rightRay.direction().y, 1e-5);
        assertEquals(leftRay.direction().z, rightRay.direction().z, 1e-5);
        // Distinct origins separated by 1.0 * halfW (= 0.5 - (-0.5) of halfW)
        assertEquals(halfW, leftRay.origin().distanceTo(rightRay.origin()), 1e-3,
                "Orthographic pick rays at NDC -0.5 and +0.5 must be separated by halfW");

        // Perspective rays share camera origin and diverge
        Matrix4f perspProj = new Matrix4f().perspective((float) Math.toRadians(70.0), aspect, 0.1f, 1000.0f);
        var pLeft = CameraProjectionMath.computePickRay(camPos, identityRot, perspProj, -0.5f, 0.0f, false);
        var pRight = CameraProjectionMath.computePickRay(camPos, identityRot, perspProj, 0.5f, 0.0f, false);
        assertEquals(0.0, pLeft.origin().distanceTo(pRight.origin()), 1e-6);
        assertTrue(pLeft.direction().distanceTo(pRight.direction()) > 0.1);

        // Letterbox active viewport check (1:1 inside 1920x1080 -> innerX = 420, innerW = 1080)
        assertFalse(CameraProjectionMath.isInsideActiveViewport(100, 540, 420, 0, 1080, 1080));
        assertTrue(CameraProjectionMath.isInsideActiveViewport(960, 540, 420, 0, 1080, 1080));
    }

    @Test
    void autoFramingFitsDifferentAspectsRotationsRollAndMergedBoxes() {
        Box buildingA = new Box(0, 64, 0, 20, 84, 10);
        Box buildingB = new Box(20, 64, 0, 40, 74, 10);
        Box merged = OrthoAutoFraming.mergeBounds(Arrays.asList(null, buildingA, buildingB)).orElseThrow();
        assertEquals(0.0, merged.minX, 1e-6);
        assertEquals(40.0, merged.maxX, 1e-6);
        assertEquals(84.0, merged.maxY, 1e-6);

        // Front elevation (yaw=180, pitch=0, roll=0): width=40, height=20
        var fit16x9 = OrthoAutoFraming.computeFit(merged, 180f, 0f, 0f, 16f / 9f, 0.05f).orElseThrow();
        // Required H = max(20, 40 / (16/9)) * 1.10 = 22.5 * 1.10 = 24.75
        assertEquals(24.75f, fit16x9.orthoVerticalHeight(), 1e-2f);
        assertEquals(20.0, fit16x9.targetCenter().x, 1e-3);
        assertEquals(74.0, fit16x9.targetCenter().y, 1e-3);

        // Portrait 9:16 needs much larger vertical height to fit 40m horizontal width
        var fit9x16 = OrthoAutoFraming.computeFit(merged, 180f, 0f, 0f, 9f / 16f, 0.05f).orElseThrow();
        assertTrue(fit9x16.orthoVerticalHeight() > fit16x9.orthoVerticalHeight() * 2.5f);

        // Isometric + Roll 30 deg produces finite centered framing covering all 8 corners
        var fitRolled = OrthoAutoFraming.computeFit(merged, 45f, 35.26439f, 30f, 1.0f, 0.05f).orElseThrow();
        assertTrue(Float.isFinite(fitRolled.orthoVerticalHeight()) && fitRolled.orthoVerticalHeight() >= 20.0f);

        // Degenerate / NaN / null boxes return empty safely
        assertEquals(Optional.empty(), OrthoAutoFraming.computeFit(null, 0f, 0f, 0f, 16f / 9f, 0.05f));
        assertEquals(Optional.empty(), OrthoAutoFraming.computeFit(new Box(5, 5, 5, 5, 5, 5), 0f, 0f, 0f, 16f / 9f, 0.05f));
        assertEquals(Optional.empty(), OrthoAutoFraming.computeFit(
                new Box(Double.NaN, 0, 0, 10, 10, 10), 0f, 0f, 0f, 16f / 9f, 0.05f));
    }

    @Test
    void orientationPresetsModifyOnlyOrientationAndRespectDynamicModeAndUndo() {
        // Verify standard 7 presets exist with exact Minecraft angles
        assertEquals(45.0f, OrthoViewPreset.AXONOMETRIC_SW.defaultYaw(), 1e-4f);
        assertEquals(35.26439f, OrthoViewPreset.AXONOMETRIC_SW.defaultPitch(), 1e-4f);
        assertEquals(45.0f, OrthoViewPreset.TOP_45.defaultPitch(), 1e-4f);
        assertEquals(89.9f, OrthoViewPreset.PLAN_TOP.defaultPitch(), 1e-4f);
        assertEquals(180.0f, OrthoViewPreset.ELEVATION_SOUTH.defaultYaw(), 1e-4f);
        assertEquals(0.0f, OrthoViewPreset.ELEVATION_NORTH.defaultYaw(), 1e-4f);
        assertEquals(-90.0f, OrthoViewPreset.ELEVATION_WEST.defaultYaw(), 1e-4f);
        assertEquals(90.0f, OrthoViewPreset.ELEVATION_EAST.defaultYaw(), 1e-4f);

        // Dolly clip: preset changes only entryYaw/entryPitch, never position, ortho size, or duration
        DollyPathClip dolly = new DollyPathClip("Dolly", 1.0f, 6.0f);
        dolly.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        dolly.setOrthoVerticalHeight(48.0f);
        dolly.setStartPosition(new Vec3d(10, 70, 20));
        dolly.setEntryYaw(0f);
        dolly.setEntryPitch(0f);

        var before = CameraInspectorSupport.PathClipSnapshot.capture(dolly);
        assertTrue(CameraInspectorSupport.applyOrientationPresetToClip(dolly, OrthoViewPreset.AXONOMETRIC_SW));
        assertEquals(45.0f, dolly.getEntryYaw(), 1e-4f);
        assertEquals(35.26439f, dolly.getEntryPitch(), 1e-4f);
        assertEquals(48.0f, dolly.getOrthoVerticalHeight(), 1e-4f);
        assertEquals(10.0, dolly.getStartPosition().x, 1e-4);
        assertEquals(5.0f, dolly.getEndTime() - dolly.getStartTime(), 1e-4f);

        // Undo via PathClipSnapshot restores projection, size, and orientation cleanly
        before.restoreTo(dolly);
        assertEquals(0.0f, dolly.getEntryYaw(), 1e-4f);
        assertEquals(0.0f, dolly.getEntryPitch(), 1e-4f);
        assertEquals(48.0f, dolly.getOrthoVerticalHeight(), 1e-4f);

        // Dynamic orientation mode blocks static orientation preset
        CustomPathClip custom = new CustomPathClip("Custom", 0f, 5f);
        CameraKeyframe kf = new CameraKeyframe("K1", 0f);
        kf.setPosition(new Vector3f(0, 70, 0));
        custom.addKeyframe(kf);
        custom.setOrientationMode(CustomPathClip.OrientationMode.ALONG_PATH);
        assertNotNull(CameraInspectorSupport.orthoOrientationPresetDisabledReason(custom));
        assertFalse(CameraInspectorSupport.applyOrientationPresetToClip(custom, OrthoViewPreset.TOP_45));

        // Track lock protection
        TimelineTrack lockedTrack = new TimelineTrack("LockedCam", TrackType.CAMERA);
        lockedTrack.setLocked(true);
        assertTrue(CameraInspectorSupport.isEditingDisabled(lockedTrack));

        // Delete key (BatchDeleteSelectionCommand) removes selected OrthoKeyframe and restores on Undo
        var model = new com.director.timeline.model.TimelineModel(new com.director.timeline.model.TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack orthoTrack = new TimelineTrack("OrthoCam", TrackType.CAMERA);
        model.addTrack(orthoTrack);
        var orthoClip = new com.director.timeline.model.camera.path.OrthoPathClip("Ortho", 0f, 10f);
        orthoClip.upsertKeyframeFromState(2.0f, Vec3d.ZERO, 45f, 35f, 16f, false, 0.1f, 1000f);
        orthoClip.upsertKeyframeFromState(6.0f, new Vec3d(10, 0, 0), 45f, 35f, 24f, false, 0.1f, 1000f);
        orthoTrack.addCameraPathClip(orthoClip);
        var kfToDelete = orthoClip.getKeyframes().get(0);
        model.selectItem(kfToDelete, false);

        var delCmd = new com.director.ui.timeline.commands.BatchDeleteSelectionCommand(model, List.of(kfToDelete));
        assertEquals(com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED, delCmd.executeResult());
        assertEquals(1, orthoClip.getKeyframes().size(), "Delete command must remove selected OrthoKeyframe");
        assertEquals(com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED, delCmd.undoResult());
        assertEquals(2, orthoClip.getKeyframes().size(), "Undo must restore deleted OrthoKeyframe");
    }

    @Test
    void orthoPathClipIsRenderableAndSamplesCameraAndTargetTrajectories() {
        TimelineTrack track = new TimelineTrack("OrthoOnly", TrackType.CAMERA);
        assertFalse(CameraPathRenderer.hasRenderableProceduralPath(track));

        var orthoClip = new com.director.timeline.model.camera.path.OrthoPathClip("Ortho", 0f, 8f);
        orthoClip.setTargetCenter(new Vec3d(10, 64, 20));
        track.addCameraPathClip(orthoClip);
        assertTrue(CameraPathRenderer.hasRenderableProceduralPath(track),
                "Track with enabled OrthoPathClip must pass procedural path visibility check");

        var staticPreview = CameraPathRenderer.sampleOrthoPath(orthoClip);
        assertEquals(1, staticPreview.cameraPoints().size());
        assertEquals(1, staticPreview.targetPoints().size());
        assertTrue(staticPreview.anchorCameraPos().distanceTo(staticPreview.anchorTargetPos()) > 1.0);

        orthoClip.upsertKeyframeFromState(1.0f, new Vec3d(10, 64, 20), 45f, 35.264f, 16f, false, 0.1f, 1000f);
        orthoClip.upsertKeyframeFromState(7.0f, new Vec3d(40, 74, 50), 135f, 45f, 32f, false, 0.1f, 1000f);
        var animPreview = CameraPathRenderer.sampleOrthoPath(orthoClip);
        assertTrue(animPreview.cameraPoints().size() >= 16, "Animated OrthoPathClip must sample smooth camera path");
        assertTrue(animPreview.targetPoints().size() >= 16, "Animated OrthoPathClip must sample target center path");
        assertEquals(2, animPreview.keyframeCameraPoints().size());
        assertEquals(2, animPreview.keyframeTargetPoints().size());

        orthoClip.setEnabled(false);
        assertFalse(CameraPathRenderer.hasRenderableProceduralPath(track),
                "Disabled OrthoPathClip must not trigger trajectory overlay");

        String fmt = OrthoPathClipPropertyAdapter.blocksFormat("%.1f");
        assertTrue(fmt.startsWith("%.1f "), "ImGui format must keep numeric printf specifier");
        assertFalse(fmt.contains("%s"), "ImGui dragFloat format must never contain %s");

        // Target center Y clamping (model fallback + world-scoped bounds)
        orthoClip.setTargetCenter(new Vec3d(10, 50_000, 20));
        assertEquals(com.director.timeline.model.camera.path.OrthoPathClip.MAX_TARGET_Y,
                orthoClip.getTargetCenter().y, 1e-6);
        orthoClip.setTargetCenter(new Vec3d(10, -50_000, 20));
        assertEquals(com.director.timeline.model.camera.path.OrthoPathClip.MIN_TARGET_Y,
                orthoClip.getTargetCenter().y, 1e-6);
        assertEquals(576.0, com.director.timeline.model.camera.path.OrthoPathClip.clampTargetYForWorld(900.0, -64, 320), 1e-6);
        assertEquals(-128.0, com.director.timeline.model.camera.path.OrthoPathClip.clampTargetYForWorld(-300.0, -64, 320), 1e-6);

        // PNG save dialog path normalization
        assertNull(OrthoPathClipPropertyAdapter.normalizePngOutputPath(null));
        assertNull(OrthoPathClipPropertyAdapter.normalizePngOutputPath("   "));
        assertEquals("C:/out/plan.png", OrthoPathClipPropertyAdapter.normalizePngOutputPath(" C:/out/plan "));
        assertEquals("C:/out/plan.PNG", OrthoPathClipPropertyAdapter.normalizePngOutputPath("C:/out/plan.PNG"));

        // Camera path tool ray picking for OrthoPathClip trajectory & keyframes
        orthoClip.setEnabled(true);
        var kfHit = com.director.ui.camera.path.CameraPathEditController.pickNearestOrthoInTrack(
                track, new Vec3d(10, 64, 0), new Vec3d(0, 0, 1));
        assertNotNull(kfHit, "Ray aimed at OrthoKeyframe targetCenter must hit");
        assertSame(orthoClip, kfHit.clip());
        assertNotNull(kfHit.keyframe(), "Direct hit on OrthoKeyframe point should select that keyframe");

        // Midpoint along target trajectory (between (10,64,20) and (40,74,50) -> ~(25,69,35))
        var pathHit = com.director.ui.camera.path.CameraPathEditController.pickNearestOrthoInTrack(
                track, new Vec3d(25, 69, 0), new Vec3d(0, 0, 1));
        assertNotNull(pathHit, "Ray aimed at OrthoPathClip trajectory must hit the clip");
        assertSame(orthoClip, pathHit.clip());
        assertNull(pathHit.keyframe(), "Clicking trajectory segment should select the whole OrthoPathClip");

        // Distant camera-side keyframe picking (~150 blocks away with small angular offset)
        Vec3d distantKfCam = orthoClip.sampleState(1.0f).cameraPosition();
        Vec3d viewer = distantKfCam.add(0, 0, -150);
        Vec3d slightlyOffDir = distantKfCam.add(2.0, 0, 0).subtract(viewer).normalize();
        var distantCamHit = com.director.ui.camera.path.CameraPathEditController.pickNearestOrthoInTrack(
                track, viewer, slightlyOffDir);
        assertNotNull(distantCamHit, "Distant ortho camera keyframe in the sky must be pickable");
        assertEquals(com.director.ui.camera.path.CameraPathEditController.OrthoGizmoAnchor.CAMERA,
                distantCamHit.anchor());
    }

    @Test
    void phase212BI18nKeysArePresentAndSymmetric() throws Exception {
        JsonObject en = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject zh = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(en.size(), zh.size());
        for (String key : List.of(
                "gui.director.camera.projection_section",
                "gui.director.camera.projection.type",
                "gui.director.camera.projection.perspective",
                "gui.director.camera.projection.orthographic",
                "gui.director.camera.ortho.vertical_height",
                "gui.director.camera.ortho.world_extent",
                "gui.director.camera.ortho.preset.top_45",
                "gui.director.camera.ortho.fit_object",
                "gui.director.camera.ortho.unit.blocks",
                "gui.director.camera.ortho.warn.above_world")) {
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing EN key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing ZH key: " + key);
        }
    }
}
