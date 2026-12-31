package com.director.timeline.model.camera.path;

import com.director.client.camera.CameraProjectionMath;
import com.director.client.camera.CameraRenderOverride;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-A — 正交投影底层数学、运动类型解耦、持久化兼容性与状态生命周期回归测试。
 */
class Phase212AOrthographicFoundationTest {

    @Test
    void orthoProjectionMatrixMathAndInverseRoundTripAreExact() {
        float verticalH = 32.0f; // halfH = 16
        float aspect = 16.0f / 9.0f;
        float near = 0.1f;
        float far = 1000.0f;

        Matrix4f proj = CameraProjectionMath.buildOrthographicProjection(
                new Matrix4f(), verticalH, aspect, near, far);

        // Verify matrix * inverse == identity
        Matrix4f inv = new Matrix4f(proj).invert();
        Matrix4f identity = new Matrix4f(proj).mul(inv);
        assertEquals(1.0f, identity.m00(), 1e-4f);
        assertEquals(1.0f, identity.m11(), 1e-4f);
        assertEquals(1.0f, identity.m22(), 1e-4f);
        assertEquals(1.0f, identity.m33(), 1e-4f);
        assertEquals(0.0f, identity.m30(), 1e-4f);
        assertEquals(0.0f, identity.m31(), 1e-4f);

        // Top-right corner at mid-depth maps to (+1, +1) NDC
        float halfH = verticalH * 0.5f;
        float halfW = halfH * aspect;
        Vector3f topRightNdc = CameraProjectionMath.projectPoint(proj, new Vector3f(halfW, halfH, -50.0f));
        assertEquals(1.0f, topRightNdc.x, 1e-4f);
        assertEquals(1.0f, topRightNdc.y, 1e-4f);

        // Near plane maps to NDC z = -1, far plane maps to NDC z = +1 (OpenGL convention)
        Vector3f nearNdc = CameraProjectionMath.projectPoint(proj, new Vector3f(0.0f, 0.0f, -near));
        Vector3f farNdc = CameraProjectionMath.projectPoint(proj, new Vector3f(0.0f, 0.0f, -far));
        assertEquals(-1.0f, nearNdc.z, 1e-4f);
        assertEquals(1.0f, farNdc.z, 1e-4f);

        // Unproject round-trip restores view-space point accurately
        Vector3f original = new Vector3f(7.5f, -4.25f, -123.4f);
        Vector3f projected = CameraProjectionMath.projectPoint(proj, original);
        Vector3f unprojected = CameraProjectionMath.unprojectNdc(proj, projected.x, projected.y, projected.z);
        assertEquals(original.x, unprojected.x, 1e-3f);
        assertEquals(original.y, unprojected.y, 1e-3f);
        assertEquals(original.z, unprojected.z, 1e-2f);
    }

    @Test
    void identicalObjectsAtDifferentDepthsHaveIdenticalProjectedSize() {
        Matrix4f proj = CameraProjectionMath.buildOrthographicProjection(
                new Matrix4f(), 40.0f, 16.0f / 9.0f, 0.1f, 2000.0f);

        // 10-block cube at z = -10 vs z = -400
        Vector3f nearMin = CameraProjectionMath.projectPoint(proj, new Vector3f(-5f, -5f, -10f));
        Vector3f nearMax = CameraProjectionMath.projectPoint(proj, new Vector3f(5f, 5f, -10f));
        Vector3f farMin = CameraProjectionMath.projectPoint(proj, new Vector3f(-5f, -5f, -400f));
        Vector3f farMax = CameraProjectionMath.projectPoint(proj, new Vector3f(5f, 5f, -400f));

        assertEquals(nearMax.x - nearMin.x, farMax.x - farMin.x, 1e-5f,
                "Projected width must be depth-invariant in true orthographic projection");
        assertEquals(nearMax.y - nearMin.y, farMax.y - farMin.y, 1e-5f,
                "Projected height must be depth-invariant in true orthographic projection");
    }

    @Test
    void aspectRatiosPreserveVerticalHeightWithoutStretching() {
        float verticalH = 32.0f;
        float[] aspects = { 16.0f / 9.0f, 4.0f / 3.0f, 1.0f, 9.0f / 16.0f };
        for (float aspect : aspects) {
            Matrix4f proj = CameraProjectionMath.buildOrthographicProjection(
                    new Matrix4f(), verticalH, aspect, 0.1f, 1000.0f);
            // A 1x1 world square must occupy NDC width / NDC height == 1 / aspect (zero pixel stretching)
            Vector3f p0 = CameraProjectionMath.projectPoint(proj, new Vector3f(0f, 0f, -20f));
            Vector3f px = CameraProjectionMath.projectPoint(proj, new Vector3f(1f, 0f, -20f));
            Vector3f py = CameraProjectionMath.projectPoint(proj, new Vector3f(0f, 1f, -20f));
            float ndcW = px.x - p0.x;
            float ndcH = py.y - p0.y;
            assertEquals(2.0f / verticalH, ndcH, 1e-5f, "Vertical scale must match 2/H for aspect " + aspect);
            assertEquals(ndcH / aspect, ndcW, 1e-5f, "Horizontal scale must preserve 1:1 world aspect for " + aspect);
        }
    }

    @Test
    void invalidProjectionParametersAreSanitizedSafely() {
        assertEquals(CameraProjectionMath.DEFAULT_ORTHO_HALF_HEIGHT,
                CameraProjectionMath.sanitizeHalfHeight(Float.NaN), 1e-5f);
        assertEquals(CameraProjectionMath.DEFAULT_ORTHO_HALF_HEIGHT,
                CameraProjectionMath.sanitizeHalfHeight(Float.POSITIVE_INFINITY), 1e-5f);
        assertEquals(CameraProjectionMath.DEFAULT_ORTHO_HALF_HEIGHT,
                CameraProjectionMath.sanitizeHalfHeight(0.0f), 1e-5f);
        assertEquals(CameraProjectionMath.DEFAULT_ORTHO_HALF_HEIGHT,
                CameraProjectionMath.sanitizeHalfHeight(-25.0f), 1e-5f);

        assertEquals(CameraProjectionMath.DEFAULT_ASPECT,
                CameraProjectionMath.sanitizeAspect(Float.NaN), 1e-5f);
        assertEquals(CameraProjectionMath.DEFAULT_ASPECT,
                CameraProjectionMath.sanitizeAspect(-1.0f), 1e-5f);

        float safeNear = CameraProjectionMath.sanitizeNearPlane(-5.0f);
        assertTrue(safeNear > 0.0f && Float.isFinite(safeNear));
        float safeFar = CameraProjectionMath.sanitizeFarPlane(safeNear - 1.0f, safeNear);
        assertTrue(safeFar > safeNear && Float.isFinite(safeFar));

        Matrix4f m = CameraProjectionMath.buildOrthographicProjection(
                new Matrix4f(), Float.NaN, 0.0f, -1.0f, Float.NEGATIVE_INFINITY);
        assertTrue(Float.isFinite(m.m00()) && Float.isFinite(m.m11()) && Float.isFinite(m.m22()));
    }

    @Test
    void projectionDecouplesFromAllSixMotionTypesPreservingFovAndCopyIndependence() {
        CustomPathClip custom = new CustomPathClip("Custom", 0f, 5f);
        CameraKeyframe kf = new CameraKeyframe("K1", 0f);
        kf.setPosition(new Vector3f(0, 70, 0));
        kf.setDepthOfFieldEnabled(true);
        kf.setFocusDistance(15f);
        kf.setAperture(2.8f);
        custom.addKeyframe(kf);

        DollyPathClip dolly = new DollyPathClip("Dolly", 0f, 5f);
        dolly.setAlignStartToCurrentPosition(false);
        dolly.setStartPosition(new Vec3d(0, 70, 0));
        dolly.setDollyDirection(new Vec3d(0, 0, 1));

        OrbitPathClip orbit = new OrbitPathClip("Orbit", 0f, 5f, new Vec3d(0, 64, 0), 20f, 74f);
        orbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);

        CranePathClip crane = new CranePathClip("Crane", 0f, 5f);
        crane.setAlignStartToCurrentPosition(false);
        crane.setStartPosition(new Vec3d(0, 70, 0));

        FollowPathClip follow = new FollowPathClip("Follow", 0f, 5f);
        follow.bindEntity(java.util.UUID.randomUUID());
        follow.record(0f, new FollowPathClip.Target(new Vec3d(0, 64, 0), new Vec3d(0, 65.6, 0), 0f));
        follow.record(1f, new FollowPathClip.Target(new Vec3d(10, 64, 0), new Vec3d(10, 65.6, 0), 0f));
        RecordedPathClip recorded = new RecordedPathClip("Rec", 0f, List.of(
                new RecordedPathClip.Frame(0f, new Vec3d(0, 70, 0), 0f, 0f, 65f),
                new RecordedPathClip.Frame(5f, new Vec3d(10, 70, 0), 0f, 0f, 65f)));

        for (CameraPathClip clip : List.of(custom, dolly, orbit, crane, follow, recorded)) {
            assertEquals(CameraProjectionMode.PERSPECTIVE, clip.getProjectionMode());
            clip.setFovOverride(55.0f);
            clip.setOrthoVerticalHeight(48.0f);
            clip.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);

            // Toggling projection mode must not destroy FOV or ortho size
            assertEquals(55.0f, clip.getFovOverride(), 1e-4f);
            assertEquals(24.0f, clip.getOrthoHalfHeight(), 1e-4f);
            assertEquals(48.0f, clip.getOrthoVerticalHeight(), 1e-4f);

            // Copy independence
            CameraPathClip copy = clip.copy();
            assertEquals(CameraProjectionMode.TRUE_ORTHO, copy.getProjectionMode());
            assertEquals(24.0f, copy.getOrthoHalfHeight(), 1e-4f);
            copy.setProjectionMode(CameraProjectionMode.PERSPECTIVE);
            copy.setOrthoVerticalHeight(100.0f);
            assertEquals(CameraProjectionMode.TRUE_ORTHO, clip.getProjectionMode(),
                    "Mutating copy must not affect original clip " + clip.getClass().getSimpleName());
            assertEquals(48.0f, clip.getOrthoVerticalHeight(), 1e-4f);

            // Sampler propagates TRUE_ORTHO and disables perspective DoF
            TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
            track.addCameraPathClip(clip);
            CameraTrackSampler sampler = new CameraTrackSampler();
            CameraSample sample = sampler.sampleSnapshot(track, List.of(), 2.5f).orElseThrow();
            assertTrue(sample.isTrueOrthographic(), "Sampler must emit TRUE_ORTHO for " + clip.getClass().getSimpleName());
            assertEquals(24.0f, sample.orthoHalfHeight(), 1e-4f);
            assertFalse(sample.hasValidDepthOfField(), "TRUE_ORTHO must disable perspective DoF");
        }
    }

    @Test
    void adjacentOrthoAndPerspectiveClipsSwitchCleanlyAndResetClearsState() {
        TimelineTrack track = new TimelineTrack("MainCam", TrackType.CAMERA);
        OrbitPathClip orthoOrbit = new OrbitPathClip("Ortho Orbit", 0f, 4f, new Vec3d(0, 64, 0), 20f, 74f);
        orthoOrbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        orthoOrbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        orthoOrbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        orthoOrbit.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        orthoOrbit.setOrthoVerticalHeight(64.0f);

        OrbitPathClip perspOrbit = new OrbitPathClip("Persp Orbit", 4f, 8f, new Vec3d(0, 64, 0), 20f, 74f);
        perspOrbit.setRadiusMode(OrbitPathClip.RadiusMode.ABSOLUTE);
        perspOrbit.setHeightMode(OrbitPathClip.HeightMode.ABSOLUTE);
        perspOrbit.setStartAngleMode(OrbitPathClip.StartAngleMode.CUSTOM);
        perspOrbit.setProjectionMode(CameraProjectionMode.PERSPECTIVE);

        track.addCameraPathClip(orthoOrbit);
        track.addCameraPathClip(perspOrbit);

        CameraTrackSampler sampler = new CameraTrackSampler();
        CameraSample sOrtho1 = sampler.sampleSnapshot(track, List.of(), 2.0f).orElseThrow();
        CameraSample sPersp = sampler.sampleSnapshot(track, List.of(), 6.0f).orElseThrow();
        CameraSample sOrtho2 = sampler.sampleSnapshot(track, List.of(), 2.0f).orElseThrow();

        assertTrue(sOrtho1.isTrueOrthographic());
        assertEquals(32.0f, sOrtho1.orthoHalfHeight(), 1e-4f);
        assertFalse(sPersp.isTrueOrthographic(), "Switching to perspective clip must clear orthographic mode");
        assertEquals(CameraProjectionMode.PERSPECTIVE, sPersp.projectionMode());
        // Reverse/repeated sampling determinism
        assertEquals(sOrtho1.orthoHalfHeight(), sOrtho2.orthoHalfHeight(), 1e-5f);
        assertEquals(sOrtho1.position().x, sOrtho2.position().x, 1e-5);

        // Runtime ownership & reset lifecycle recovery (no ortho residue)
        CameraRuntime runtime = CameraRuntime.getInstance();
        try {
            runtime.applyTimelineSampleAndTakeOwnership(sOrtho1);
            assertTrue(CameraRenderOverride.get().isTimelineOwner());
            assertTrue(CameraRenderOverride.get().sample().isTrueOrthographic());

            runtime.reset();
            assertTrue(CameraRenderOverride.get().isPlayerOwner());
            assertFalse(CameraRenderOverride.get().sample().isTrueOrthographic(),
                    "CameraRuntime.reset() must clear orthographic projection state");
        } finally {
            runtime.reset();
        }
    }

    @Test
    void persistenceRoundTripsDecoupledProjectionAndPreservesLegacyDefaults() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack camTrack = new TimelineTrack("MainCam", TrackType.CAMERA);

        OrbitPathClip orthoOrbit = new OrbitPathClip("Ortho Orbit", 0f, 5f, new Vec3d(0, 64, 0), 18f, 72f);
        orthoOrbit.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        orthoOrbit.setOrthoVerticalHeight(72.0f);
        orthoOrbit.setFovOverride(50.0f);

        DollyPathClip legacyDolly = new DollyPathClip("Legacy Dolly", 5f, 10f);
        camTrack.addCameraPathClip(orthoOrbit);
        camTrack.addCameraPathClip(legacyDolly);
        model.addTrack(camTrack);

        var dto = TimelineModelPersistence.toDTO(model, new TimelineViewportState());
        // Simulate legacy project where dolly DTO lacks orthoProjectionMode / orthoHalfHeight
        dto.tracks.get(0).pathClips.get(1).orthoProjectionMode = null;
        dto.tracks.get(0).pathClips.get(1).orthoHalfHeight = null;

        TimelineModel restored = new TimelineModel(new TimelineViewportState(), false);
        restored.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(dto, restored, new TimelineViewportState());

        var restoredClips = restored.getTracks().get(0).getCameraPathClips();
        assertEquals(2, restoredClips.size());
        assertEquals(CameraProjectionMode.TRUE_ORTHO, restoredClips.get(0).getProjectionMode());
        assertEquals(72.0f, restoredClips.get(0).getOrthoVerticalHeight(), 1e-4f);
        assertEquals(50.0f, restoredClips.get(0).getFovOverride(), 1e-4f);

        assertEquals(CameraProjectionMode.PERSPECTIVE, restoredClips.get(1).getProjectionMode(),
                "Legacy project clips without projection fields must default to PERSPECTIVE");
        assertEquals(CameraProjectionMath.DEFAULT_ORTHO_VERTICAL_HEIGHT,
                restoredClips.get(1).getOrthoVerticalHeight(), 1e-4f);
    }
}
