package com.director.export.video;

import com.director.client.camera.CameraProjectionMath;
import com.director.client.camera.CameraRenderOverride;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.math.Vec3d;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-D.1: Orthographic Camera Frustum, Chunk Visibility & Clipping Audit tests.
 * Covers pure projection/frustum math, clipping planes, chunk streaming anchor, and lifecycle state.
 * (Actual GPU rasterization & Vanilla/Sodium/Iris visual checks require live-client verification.)
 */
class Phase212D1OrthoFrustumAndChunkAuditTest {

    @Test
    void orthographicProjectionAccuracyAspectRatiosDistanceInvarianceAndInverse() {
        float[] aspects = {16f / 9f, 4f / 3f, 1f, 9f / 16f};
        for (float aspect : aspects) {
            float halfH = 32.0f;
            float halfW = halfH * aspect;
            Matrix4f proj = CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(
                    new Matrix4f(), halfH, aspect, 0.5f, 2000.0f);

            // Observation distance invariance: z=-10 and z=-1500 project to identical (ndcX, ndcY)
            Vector3f nearPt = CameraProjectionMath.projectPoint(proj, new Vector3f(halfW * 0.5f, -halfH * 0.5f, -10.0f));
            Vector3f farPt = CameraProjectionMath.projectPoint(proj, new Vector3f(halfW * 0.5f, -halfH * 0.5f, -1500.0f));
            assertEquals(0.5f, nearPt.x, 1e-5f);
            assertEquals(-0.5f, nearPt.y, 1e-5f);
            assertEquals(nearPt.x, farPt.x, 1e-5f);
            assertEquals(nearPt.y, farPt.y, 1e-5f);
            assertTrue(nearPt.z < farPt.z, "Nearer point must map to smaller OpenGL NDC Z");

            // Inverse projection round-trip
            Vector3f recovered = CameraProjectionMath.unprojectNdc(proj, nearPt.x, nearPt.y, nearPt.z);
            assertEquals(halfW * 0.5f, recovered.x, 1e-3f);
            assertEquals(-halfH * 0.5f, recovered.y, 1e-3f);
            assertEquals(-10.0f, recovered.z, 1e-2f);
        }
    }

    @Test
    void orthographicFrustumBoundaryCrossChunkAndRotatedVisibility() {
        float halfH = 24.0f;
        float aspect = 16.0f / 9.0f;
        float halfW = halfH * aspect;
        Matrix4f proj = CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(
                new Matrix4f(), halfH, aspect, 2.0f, 500.0f);

        // View-space frustum (camera at origin looking down -Z)
        FrustumIntersection frustum = new FrustumIntersection(proj);
        // Inside center
        assertTrue(frustum.testAab(-4f, -4f, -100f, 4f, 4f, -92f));
        // Straddling right edge (cross-chunk boundary) must remain visible
        assertTrue(frustum.testAab(halfW - 1f, -2f, -100f, halfW + 15f, 2f, -84f));
        // Completely outside right edge must be culled
        assertFalse(frustum.testAab(halfW + 1f, -2f, -100f, halfW + 10f, 2f, -90f));
        // In front of near plane (z > -2) must be culled
        assertFalse(frustum.testAab(-2f, -2f, -1.5f, 2f, 2f, -0.5f));
        // Beyond far plane (z < -500) must be culled
        assertFalse(frustum.testAab(-2f, -2f, -520f, 2f, 2f, -510f));

        // Rotated isometric camera looking at target (100, 70, 100) from pullback=128
        OrthoPathClip clip = new OrthoPathClip("Iso", 0f, 10f);
        clip.applyPreset(OrthoViewPreset.AXONOMETRIC_SW);
        clip.setTargetCenter(new Vec3d(100, 70, 100));
        clip.setOrthoHalfHeight(32f);
        clip.setPullbackDistance(128f);
        OrthoPathClip.SampledState state = clip.sampleState(5.0f);

        Matrix4f isoProj = CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(
                new Matrix4f(), state.orthoHalfHeight(), aspect, state.nearPlane(), state.farPlane());
        Matrix4f view = new Matrix4f().lookAt(
                (float) state.cameraPosition().x, (float) state.cameraPosition().y, (float) state.cameraPosition().z,
                (float) state.targetCenter().x, (float) state.targetCenter().y, (float) state.targetCenter().z,
                0f, 1f, 0f);
        FrustumIntersection worldFrustum = new FrustumIntersection(new Matrix4f(isoProj).mul(view));
        // Target building box around (100, 70, 100) must be visible in rotated ortho frustum
        assertTrue(worldFrustum.testAab(92f, 62f, 92f, 108f, 86f, 108f));
        // Far away unrelated box must be culled
        assertFalse(worldFrustum.testAab(400f, 60f, 400f, 416f, 80f, 416f));
    }

    @Test
    void clippingPlanesNonFiniteProtectionSectionOffsetAndKeyframedClipping() {
        // Non-finite and inverted near/far sanitization
        float safeNear = CameraProjectionMath.sanitizeNearPlane(Float.NaN);
        float safeFar = CameraProjectionMath.sanitizeFarPlane(Float.NEGATIVE_INFINITY, safeNear);
        assertTrue(safeNear >= CameraProjectionMath.MIN_NEAR_PLANE);
        assertTrue(safeFar >= safeNear + 1.0f);

        Matrix4f safeProj = CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(
                new Matrix4f(), Float.NaN, Float.POSITIVE_INFINITY, -5f, 0.01f);
        assertTrue(Float.isFinite(safeProj.m00()) && Float.isFinite(safeProj.m11()) && Float.isFinite(safeProj.m22()));

        // Section offset increases auto near plane monotonically
        OrthoPathClip sec = new OrthoPathClip("Sec", 0f, 10f);
        sec.applyPreset(OrthoViewPreset.SECTION_FRONT);
        float baseNear = sec.sampleState(0f).nearPlane();
        sec.setSectionNearOffset(24f);
        assertEquals(baseNear + 24f, sec.sampleState(0f).nearPlane(), 1e-3f);

        // Keyframed manual clipping planes interpolate deterministically
        sec.setManualClippingPlanes(true);
        sec.upsertKeyframeFromState(0f, new Vec3d(0, 64, 0), 0f, 0f, 20f, true, 10f, 400f);
        sec.upsertKeyframeFromState(10f, new Vec3d(0, 64, 0), 0f, 0f, 20f, true, 50f, 800f);
        OrthoPathClip.SampledState mid = sec.sampleState(5f);
        assertEquals(30f, mid.nearPlane(), 1e-2f);
        assertEquals(600f, mid.farPlane(), 1e-1f);
    }

    @Test
    void exportChunkStreamingAnchorTracksOrthoTargetCenterInsteadOfPulledBackCamera() {
        TimelineTrack orthoTrack = new TimelineTrack("OrthoCam", TrackType.CAMERA);
        OrthoPathClip ortho = new OrthoPathClip("CityShot", 0f, 10f);
        ortho.setTargetCenter(new Vec3d(100, 70, 200));
        ortho.setPullbackDistance(512f);
        orthoTrack.addCameraPathClip(ortho);

        Vec3d pulledBackCam = ortho.sampleState(5f).cameraPosition();
        assertTrue(pulledBackCam.distanceTo(new Vec3d(100, 70, 200)) > 400.0);

        Vec3d anchor = VideoRenderPipeline.resolveChunkStreamingAnchor(orthoTrack, 5f, pulledBackCam);
        assertEquals(new Vec3d(100, 70, 200), anchor,
                "D.1.2: Export chunk streaming anchor for OrthoPathClip must follow targetCenter, not pulled-back camera");

        // Perspective / Orbit clips continue using camera position directly
        TimelineTrack orbitTrack = new TimelineTrack("OrbitCam", TrackType.CAMERA);
        OrbitPathClip orbit = new OrbitPathClip("Orbit", 0f, 10f, Vec3d.ZERO, 16f, 0f);
        orbitTrack.addCameraPathClip(orbit);
        Vec3d fallback = new Vec3d(12, 80, -34);
        assertEquals(fallback, VideoRenderPipeline.resolveChunkStreamingAnchor(orbitTrack, 5f, fallback));
        assertEquals(fallback, VideoRenderPipeline.resolveChunkStreamingAnchor(null, 5f, fallback));
    }

    @Test
    void projectionLifecycleStateRestorationAndCustomClipInvalidClippingSanitization() {
        try {
            // CustomPathClip switched to TRUE_ORTHO with invalid keyframe near/far must still produce valid ortho sample
            TimelineTrack track = new TimelineTrack("CustomOrtho", TrackType.CAMERA);
            CustomPathClip custom = new CustomPathClip("Custom", 0f, 6f);
            custom.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
            custom.setOrthoHalfHeight(24f);
            CameraKeyframe kf = new CameraKeyframe("KF1", 1f);
            kf.setPosition(new org.joml.Vector3f(0, 70, 0));
            kf.setNearPlane(0.1f);
            kf.setFarPlane(0.05f);
            custom.addKeyframe(kf);
            track.addCameraPathClip(custom);

            CameraTrackSampler sampler = new CameraTrackSampler();
            CameraSample sampled = sampler.sampleSnapshot(track, List.of(), 2f).orElseThrow();
            assertTrue(sampled.hasValidOrthographic(), "Invalid keyframe near/far must be sanitized to keep TRUE_ORTHO valid");
            assertFalse(sampled.hasValidDepthOfField(), "Perspective DoF must be disabled under TRUE_ORTHO");

            // Lifecycle: TIMELINE TRUE_ORTHO -> reset() -> PLAYER PERSPECTIVE (no ortho leakage)
            CameraRuntime.getInstance().applyTimelineSampleAndTakeOwnership(sampled);
            assertTrue(CameraRenderOverride.get().isTimelineOwner());
            assertTrue(CameraRenderOverride.get().sample().hasValidOrthographic());

            CameraRuntime.getInstance().reset();
            assertFalse(CameraRenderOverride.get().isTimelineOwner());
            assertFalse(CameraRenderOverride.get().sample().isTrueOrthographic());
        } finally {
            CameraRuntime.getInstance().reset();
            CameraRenderOverride.clear();
        }
    }

    @Test
    void phase212D1I18nKeysArePresentAndSymmetric() throws Exception {
        JsonObject en = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject zh = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(en.size(), zh.size());
        assertTrue(en.has("gui.director.camera.ortho.warn.exceeds_render_distance"));
        assertTrue(zh.has("gui.director.camera.ortho.warn.exceeds_render_distance"));
    }
}
