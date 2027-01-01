package com.director.export.video;

import com.director.client.camera.CameraProjectionMath;
import com.director.client.camera.CameraRenderOverride;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-E.1: Orthographic Camera Video Export &amp; Offscreen Rendering Consistency Audit.
 *
 * <p>Covers production export projection aspect &amp; resolution invariance, chunk streaming anchor
 * parity with {@link ExportCameraCoverage} and multi-track camera cuts, fixed-FPS frame timing
 * determinism, projection/DoF safety, and export state restoration.
 * (Actual GPU FBO rendering, Vanilla/Sodium/Iris+BSL visual parity, and encoded MP4 inspection
 * require live-client verification.)</p>
 */
class Phase212E1OrthoExportConsistencyAuditTest {

    @Test
    void outputAspectRatioAndResolutionInvarianceThroughExportRenderDimensions() {
        assertNull(ExportRenderDimensions.current());

        // Same aspect (16:9) across 1080p, 1440p, 4K must produce identical orthographic projection matrices
        int[][] sizes16x9 = {{1920, 1080}, {2560, 1440}, {3840, 2160}};
        Matrix4f reference = null;
        for (int[] wh : sizes16x9) {
            float aspect = wh[0] / (float) wh[1];
            try (ExportRenderDimensions.Scope ignored = ExportRenderDimensions.enter(wh[0], wh[1], aspect)) {
                ExportRenderDimensions.Size dims = ExportRenderDimensions.current();
                assertNotNull(dims);
                assertEquals(wh[0], dims.width());
                assertEquals(wh[1], dims.height());
                assertEquals(16f / 9f, dims.projectionAspect(), 1e-5f);

                Matrix4f proj = CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(
                        new Matrix4f(), 32.0f, dims.projectionAspect(), 0.5f, 1024.0f);
                if (reference == null) {
                    reference = proj;
                } else {
                    assertEquals(reference.m00(), proj.m00(), 1e-6f);
                    assertEquals(reference.m11(), proj.m11(), 1e-6f);
                    assertEquals(reference.m22(), proj.m22(), 1e-6f);
                    assertEquals(reference.m32(), proj.m32(), 1e-6f);
                }
            }
        }
        assertNull(ExportRenderDimensions.current(), "Scope exit must restore ExportRenderDimensions");

        // Different aspect ratios (1:1, 9:16, 4:3) must scale horizontal half-width strictly by output aspect
        int[][] aspectCases = {{1080, 1080}, {1080, 1920}, {1600, 1200}};
        for (int[] wh : aspectCases) {
            float expectedAspect = wh[0] / (float) wh[1];
            try (ExportRenderDimensions.Scope ignored = ExportRenderDimensions.enter(wh[0], wh[1], expectedAspect)) {
                ExportRenderDimensions.Size dims = ExportRenderDimensions.current();
                assertNotNull(dims);
                Matrix4f proj = CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(
                        new Matrix4f(), 24.0f, dims.projectionAspect(), 1.0f, 512.0f);
                // m00 = 1 / halfW, m11 = 1 / halfH => m11 / m00 == aspect
                assertEquals(expectedAspect, proj.m11() / proj.m00(), 1e-5f);
            }
        }

        // Exception inside offscreen scope must still restore ExportRenderDimensions
        assertThrows(IllegalStateException.class, () -> {
            try (ExportRenderDimensions.Scope ignored = ExportRenderDimensions.enter(3840, 2160, 16f / 9f)) {
                assertNotNull(ExportRenderDimensions.current());
                throw new IllegalStateException("simulated offscreen failure");
            }
        });
        assertNull(ExportRenderDimensions.current(), "Scope must clean up after exception");
    }

    @Test
    void resolveChunkStreamingAnchorCoversActiveLeadingMidGapAndTrailingHolds() {
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);

        // OrthoPathClip [3.0, 8.0] with animated targetCenter from (100, 70, 100) to (140, 70, 120)
        OrthoPathClip ortho = new OrthoPathClip("OrthoShot", 3.0f, 8.0f);
        ortho.applyPreset(OrthoViewPreset.AXONOMETRIC_SW);
        ortho.setPullbackDistance(512.0f);
        ortho.setTargetCenter(new Vec3d(100, 70, 100));
        ortho.upsertKeyframeFromState(
                3.0f, new Vec3d(100, 70, 100), ortho.getYaw(), ortho.getPitch(), 24.0f, false, 0.5f, 1024f);
        ortho.upsertKeyframeFromState(
                8.0f, new Vec3d(140, 70, 120), ortho.getYaw(), ortho.getPitch(), 24.0f, false, 0.5f, 1024f);
        track.addCameraPathClip(ortho);

        // Perspective clip [12.0, 16.0] leaving a mid-gap [8.0, 12.0)
        CustomPathClip persp = new CustomPathClip("PerspShot", 12.0f, 16.0f);
        CameraKeyframe kf1 = new CameraKeyframe("KF1", 0.0f);
        kf1.setPosition(new Vector3f(10, 80, 10));
        CameraKeyframe kf2 = new CameraKeyframe("KF2", 4.0f);
        kf2.setPosition(new Vector3f(20, 80, 10));
        persp.addKeyframe(kf1);
        persp.addKeyframe(kf2);
        track.addCameraPathClip(persp);

        Vec3d pulledBackFallback = new Vec3d(-300, 420, -300);

        // 1. Leading gap before first clip -> anchors at first OrthoPathClip's start targetCenter
        Vec3d leadingAnchor = VideoRenderPipeline.resolveChunkStreamingAnchor(track, 1.0f, pulledBackFallback);
        assertEquals(100.0, leadingAnchor.x, 1e-3);
        assertEquals(70.0, leadingAnchor.y, 1e-3);
        assertEquals(100.0, leadingAnchor.z, 1e-3);

        // 2. Active interior (t = 5.5s, midpoint of [3, 8]) -> anchors at interpolated targetCenter (120, 70, 110)
        Vec3d activeAnchor = VideoRenderPipeline.resolveChunkStreamingAnchor(track, 5.5f, pulledBackFallback);
        assertEquals(120.0, activeAnchor.x, 1e-3);
        assertEquals(70.0, activeAnchor.y, 1e-3);
        assertEquals(110.0, activeAnchor.z, 1e-3);

        // 3. Mid-gap [8.0, 12.0) after OrthoPathClip -> holds predecessor end targetCenter (140, 70, 120)
        Vec3d midGapAnchor = VideoRenderPipeline.resolveChunkStreamingAnchor(track, 10.0f, pulledBackFallback);
        assertEquals(140.0, midGapAnchor.x, 1e-3);
        assertEquals(70.0, midGapAnchor.y, 1e-3);
        assertEquals(120.0, midGapAnchor.z, 1e-3);

        // 4. Active perspective clip -> returns fallback camera position
        assertSame(pulledBackFallback,
                VideoRenderPipeline.resolveChunkStreamingAnchor(track, 14.0f, pulledBackFallback));

        // 5. Trailing gap after perspective clip -> returns fallback camera position
        assertSame(pulledBackFallback,
                VideoRenderPipeline.resolveChunkStreamingAnchor(track, 18.0f, pulledBackFallback));

        // 6. Trailing gap after OrthoPathClip on an ortho-only track -> holds end targetCenter
        TimelineTrack orthoOnly = new TimelineTrack("OrthoOnly", TrackType.CAMERA);
        orthoOnly.addCameraPathClip(ortho);
        Vec3d trailingOrthoAnchor = VideoRenderPipeline.resolveChunkStreamingAnchor(orthoOnly, 20.0f, pulledBackFallback);
        assertEquals(140.0, trailingOrthoAnchor.x, 1e-3);
        assertEquals(120.0, trailingOrthoAnchor.z, 1e-3);

        // 7. Muted track / null / non-finite time -> returns fallback
        orthoOnly.setMuted(true);
        assertSame(pulledBackFallback,
                VideoRenderPipeline.resolveChunkStreamingAnchor(orthoOnly, 5.0f, pulledBackFallback));
        assertSame(pulledBackFallback,
                VideoRenderPipeline.resolveChunkStreamingAnchor(null, 5.0f, pulledBackFallback));
        assertSame(pulledBackFallback,
                VideoRenderPipeline.resolveChunkStreamingAnchor(track, Float.NaN, pulledBackFallback));
    }

    @Test
    void multiTrackCameraCutResolvesOrthoTrackAndChunkAnchorConsistently() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(12.0f);

        TimelineTrack trackA = new TimelineTrack("MainCam", TrackType.CAMERA);
        CustomPathClip persp = new CustomPathClip("PerspA", 0.0f, 12.0f);
        CameraKeyframe kfA1 = new CameraKeyframe("A1", 0.0f);
        kfA1.setPosition(new Vector3f(0, 70, 0));
        CameraKeyframe kfA2 = new CameraKeyframe("A2", 12.0f);
        kfA2.setPosition(new Vector3f(20, 70, 0));
        persp.addKeyframe(kfA1);
        persp.addKeyframe(kfA2);
        trackA.addCameraPathClip(persp);
        model.addTrack(trackA);

        TimelineTrack trackB = new TimelineTrack("OrthoCam", TrackType.CAMERA);
        OrthoPathClip ortho = new OrthoPathClip("OrthoB", 4.0f, 10.0f);
        ortho.applyPreset(OrthoViewPreset.PLAN_TOP);
        ortho.setTargetCenter(new Vec3d(250, 64, -180));
        ortho.setPullbackDistance(300.0f);
        trackB.addCameraPathClip(ortho);
        trackB.setCameraCutTimes(List.of(5.0f));
        model.addTrack(trackB);

        TimelineCameraController controller = TimelineCameraController.getInstance();
        controller.init(model);
        controller.setActiveCameraTrack(trackA);
        TimelineCameraController.ExportState saved = controller.saveStateForExport();
        try {
            // Before cut (t = 2.0s): active track is trackA (perspective)
            TimelineTrack resolvedBefore = controller.resolveExportTrackAt(2.0f);
            assertSame(trackA, resolvedBefore);
            Vec3d fallback = new Vec3d(10, 70, 0);
            assertSame(fallback, VideoRenderPipeline.resolveChunkStreamingAnchor(resolvedBefore, 2.0f, fallback));

            // After cut (t = 6.0s): resolved track switches to trackB (ortho), even though activeTrack is trackA
            TimelineTrack resolvedAfter = controller.resolveExportTrackAt(6.0f);
            assertSame(trackB, resolvedAfter);
            CameraSample sampleAfter = controller.resolveExportSample(6.0f).orElseThrow();
            assertTrue(sampleAfter.isTrueOrthographic());

            Vec3d anchorAfter = VideoRenderPipeline.resolveChunkStreamingAnchor(
                    resolvedAfter, 6.0f, sampleAfter.position());
            assertEquals(250.0, anchorAfter.x, 1e-3);
            assertEquals(64.0, anchorAfter.y, 1e-3);
            assertEquals(-180.0, anchorAfter.z, 1e-3);

            // Trailing gap on trackB (t = 11.0s): still resolves trackB and holds OrthoB's targetCenter
            TimelineTrack resolvedTail = controller.resolveExportTrackAt(11.0f);
            assertSame(trackB, resolvedTail);
            CameraSample sampleTail = controller.resolveExportSample(11.0f).orElseThrow();
            assertTrue(sampleTail.isTrueOrthographic());
            Vec3d anchorTail = VideoRenderPipeline.resolveChunkStreamingAnchor(
                    resolvedTail, 11.0f, sampleTail.position());
            assertEquals(250.0, anchorTail.x, 1e-3);
            assertEquals(-180.0, anchorTail.z, 1e-3);
        } finally {
            controller.restoreStateAfterExport(saved);
            CameraRuntime.getInstance().reset();
            CameraRenderOverride.clear();
        }
    }

    @Test
    void fixedFpsFrameSequenceDeterminismAndNonZeroStartRange() throws Exception {
        for (int fps : new int[]{30, 60}) {
            float start = 5.25f;
            float end = 8.25f;
            int count = VideoExportSettings.frameCount(start, end, fps);
            assertEquals(3 * fps, count);

            List<Float> times = new ArrayList<>(count);
            ExportFrameSequence.render(start, count, fps, (index, time) -> {
                assertEquals((float) (start + index / (double) fps), time, 0.0f);
                times.add(time);
            });
            assertEquals(count, times.size());
            for (int i = 1; i < times.size(); i++) {
                assertTrue(times.get(i) > times.get(i - 1), "Export timestamps must be strictly increasing");
            }
        }
    }

    @Test
    void orthoExportProjectionModesDofSafetyAndStateCleanup() {
        TimelineTrack track = new TimelineTrack("OrthoModes", TrackType.CAMERA);
        OrthoPathClip trueOrtho = new OrthoPathClip("TrueOrtho", 0.0f, 5.0f);
        trueOrtho.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        trueOrtho.applyPreset(OrthoViewPreset.SECTION_FRONT);
        trueOrtho.setTargetCenter(new Vec3d(50, 70, 50));
        track.addCameraPathClip(trueOrtho);

        OrthoPathClip telephoto = new OrthoPathClip("Telephoto", 5.0f, 10.0f);
        telephoto.setProjectionMode(CameraProjectionMode.SHADER_COMPAT_TELEPHOTO);
        telephoto.applyPreset(OrthoViewPreset.AXONOMETRIC_NE);
        telephoto.setTargetCenter(new Vec3d(50, 70, 50));
        track.addCameraPathClip(telephoto);

        CameraTrackSampler sampler = new CameraTrackSampler();
        CameraSample sTrue = sampler.sampleSnapshot(track, List.of(), 2.5f).orElseThrow();
        assertTrue(sTrue.isTrueOrthographic());
        assertTrue(sTrue.hasValidOrthographic());
        assertFalse(sTrue.hasValidDepthOfField(), "TRUE_ORTHO must safely disable built-in DoF during export");

        CameraSample sTele = sampler.sampleSnapshot(track, List.of(), 7.5f).orElseThrow();
        assertFalse(sTele.isTrueOrthographic());
        assertTrue(Float.isFinite(sTele.fov()) && sTele.fov() > 0f && sTele.fov() < 20f);

        // Verify CameraRuntime & CameraRenderOverride clean reset after export completion/cancellation
        CameraRuntime runtime = CameraRuntime.getInstance();
        try {
            runtime.applyTimelineSampleAndTakeOwnership(sTrue);
            CameraRenderOverride.publishTimelineActive(true);
            assertTrue(runtime.isTimelineOwner());
            assertTrue(runtime.getCurrentSample().isTrueOrthographic());
        } finally {
            runtime.reset();
            CameraRenderOverride.clear();
        }
        assertFalse(runtime.isTimelineOwner());
        assertFalse(CameraRenderOverride.get().isTimelineOwner());
        assertFalse(CameraRenderOverride.get().sample().isTrueOrthographic());
    }
}
