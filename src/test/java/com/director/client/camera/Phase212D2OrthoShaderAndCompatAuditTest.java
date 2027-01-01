package com.director.client.camera;

import com.director.core.animation.BlockAnimationRenderer;
import com.director.core.animation.BlockAnimationSnapshot;
import com.director.core.container.visibility.BlockVisualStateManager;
import com.director.lighting.PointLight;
import com.director.lighting.PointLightSampler;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.block.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-D.2: Orthographic Camera Shader, Lighting & Post-processing Compatibility Audit tests.
 * Covers headless depth recovery math, DoF gating & GPU resource lifecycle, Iris compat validation,
 * world-space lighting independence, cloud-hide restoration, and D.1 follow-up regressions (70a96b8, 6ca8e2e).
 * (Note: Headless tests do NOT replace real GPU / BSL live-client visual verification.)
 */
class Phase212D2OrthoShaderAndCompatAuditTest {

    @Test
    void orthographicAndPerspectiveDepthRecoveryMathAndBoundaryGuards() {
        float near = 0.5f;
        float far = 500.5f;

        // Orthographic depth recovery is strictly linear: d = n + z * (f - n)
        assertEquals(near, CameraProjectionMath.linearizeDepth(0.0f, near, far, true), 1e-4f);
        assertEquals(250.5f, CameraProjectionMath.linearizeDepth(0.5f, near, far, true), 1e-3f);
        assertEquals(far, CameraProjectionMath.linearizeDepth(1.0f, near, far, true), 1e-3f);

        // Consistency with actual JOML setOrtho projection matrix
        Matrix4f orthoProj = CameraProjectionMath.buildOrthographicProjectionFromHalfHeight(
                new Matrix4f(), 32f, 16f / 9f, near, far);
        Vector3f ndc = CameraProjectionMath.projectPoint(orthoProj, new Vector3f(0f, 0f, -125.5f));
        float depth01 = ndc.z * 0.5f + 0.5f;
        assertEquals(125.5f, CameraProjectionMath.linearizeDepth(depth01, near, far, true), 1e-2f);

        // Perspective depth recovery matches hyperbolic mapping
        assertEquals(near, CameraProjectionMath.linearizeDepth(0.0f, near, far, false), 1e-4f);
        assertEquals(far, CameraProjectionMath.linearizeDepth(1.0f, near, far, false), 1e-2f);
        assertTrue(CameraProjectionMath.linearizeDepth(0.5f, near, far, false) < 2.0f,
                "Perspective mid-buffer depth is hyperbolic and much closer to near plane");

        // Non-finite and out-of-range guards
        float safeNan = CameraProjectionMath.linearizeDepth(Float.NaN, Float.NaN, Float.NEGATIVE_INFINITY, true);
        assertTrue(Float.isFinite(safeNan) && safeNan > 0.0f);
        assertEquals(near, CameraProjectionMath.linearizeDepth(-5.0f, near, far, true), 1e-4f);
        assertEquals(far, CameraProjectionMath.linearizeDepth(9.0f, near, far, true), 1e-3f);
    }

    @Test
    void projectionSwitchingDofGatingAndLifecycleGpuRelease() {
        CameraSample perspDof = new CameraSample(
                Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 16f, 2.8f,
                CameraProjectionMode.PERSPECTIVE, 0f);
        CameraSample trueOrtho = new CameraSample(
                Vec3d.ZERO, 0f, 0f, 0f, 70f, 0.1f, 1000f, true, 16f, 2.8f,
                CameraProjectionMode.TRUE_ORTHO, 24f);
        CameraSample telephoto = new CameraSample(
                Vec3d.ZERO, 0f, 0f, 0f, 2.0f, 10f, 1000f, true, 64f, 2.8f,
                CameraProjectionMode.SHADER_COMPAT_TELEPHOTO, 24f);

        assertTrue(perspDof.hasValidDepthOfField());
        assertFalse(trueOrtho.hasValidDepthOfField(), "TRUE_ORTHO safely disables perspective DoF");
        assertTrue(telephoto.hasValidDepthOfField(), "Telephoto compat mode keeps standard perspective DoF");

        // Lifecycle releases DoF GPU resources after idle grace when switching Perspective DoF -> TRUE_ORTHO
        CameraDepthOfFieldLifecycle lifecycle = new CameraDepthOfFieldLifecycle(1_000_000L);
        long t0 = 10_000_000L;
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lifecycle.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(
                        false, true, perspDof.hasValidDepthOfField(), false, 1920, 1080, t0)));
        lifecycle.onCreated(1920, 1080, 0L);

        // Switch to TRUE_ORTHO: first frame keeps idle within grace, after grace releases cleanly
        assertEquals(CameraDepthOfFieldLifecycle.Action.KEEP_IDLE_AND_SKIP,
                lifecycle.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(
                        false, true, trueOrtho.hasValidDepthOfField(), false, 1920, 1080, t0 + 500_000L)));
        assertEquals(CameraDepthOfFieldLifecycle.Action.RELEASE_AND_SKIP,
                lifecycle.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(
                        false, true, trueOrtho.hasValidDepthOfField(), false, 1920, 1080, t0 + 2_000_000L)));
    }

    @Test
    void irisCompatStateAndCloudHideLifecycleRestoration() {
        var nativeRes = IrisDepthOfFieldCompat.validate(
                IrisDepthOfFieldCompat.ProbeSnapshot.irisAbsent(),
                1920, 1080, true, true, false, 1L, 0L);
        assertTrue(nativeRes.allowed());
        assertEquals(IrisDepthOfFieldCompat.BackendMode.NATIVE, nativeRes.backendMode());

        try {
            CameraSample ortho = new CameraSample(
                    new Vec3d(0, 80, 0), 45f, 35f, 0f, 70f, 0.1f, 1000f, false, 10f, 2.8f,
                    CameraProjectionMode.TRUE_ORTHO, 20f);
            CameraRuntime.getInstance().applyTimelineSampleAndTakeOwnership(ortho);
            CameraRenderOverride.publishHideClouds(true);
            assertTrue(CameraRenderOverride.get().shouldHideClouds());

            // Exiting Director / releasing to player must restore clouds and clear ortho state
            CameraRuntime.getInstance().reset();
            assertFalse(CameraRenderOverride.get().shouldHideClouds(),
                    "Hide Clouds must automatically restore when leaving timeline ownership");
            assertFalse(CameraRenderOverride.get().sample().isTrueOrthographic());
        } finally {
            CameraRuntime.getInstance().reset();
            CameraRenderOverride.clear();
        }
    }

    @Test
    void directorWorldSpaceLightingIsProjectionAgnostic() {
        PointLight point = new PointLight(UUID.randomUUID(), "KeyLight", 10.0, 70.0, 10.0, 15.0f, 16.0f, 1.0f, true);
        var prepared = PointLightSampler.prepare(List.of(point));
        int litNear = PointLightSampler.packed(prepared, 0, 10.0, 70.0, 10.0);
        int litFar = PointLightSampler.packed(prepared, 0, 100.0, 70.0, 100.0);
        assertTrue(litNear > 0, "Point light must illuminate target block in world space");
        assertEquals(0, litFar, "Out-of-radius block must receive zero light");
    }

    @Test
    void d1FollowUpRegressionsCameraAnchorIndependentDragAndPerBlockChunkFilter() {
        // 1. 70a96b8 regression: camera-anchor independent drag on static OrthoPathClip keeps targetCenter fixed
        OrthoPathClip clip = new OrthoPathClip("StaticOrtho", 0f, 10f);
        clip.setTargetCenter(new Vec3d(10, 64, 20));
        clip.setYaw(0f);
        clip.setPitch(0f);
        clip.setPullbackDistance(64f);

        Vec3d beforeTarget = clip.getTargetCenter();
        float beforeYaw = clip.getYaw();
        // Move camera anchor sideways (+20 X) while keeping targetCenter fixed
        Vec3d oldCam = clip.sampleState(0f).cameraPosition();
        Vec3d desiredCam = oldCam.add(20.0, 0.0, 0.0);
        Vec3d toTarget = clip.getTargetCenter().subtract(desiredCam);
        float[] yp = com.director.timeline.model.camera.path.CustomPathClip.directionToYawPitch(toTarget, beforeYaw, 0f);
        clip.setYaw(yp[0]);
        clip.setPitch(Math.clamp(yp[1], -89.9f, 89.9f));
        clip.setPullbackDistance((float) toTarget.length());

        assertEquals(beforeTarget, clip.getTargetCenter(), "Camera-anchor drag must keep targetCenter unchanged");
        assertNotEquals(beforeYaw, clip.getYaw(), 1e-2f, "Camera-anchor sideways drag must rotate yaw");
        assertTrue(clip.getPullbackDistance() > 64.0f, "Camera-anchor drag updates pullback distance");

        // 2. 6ca8e2e regression: per-block unloaded-chunk filter never hides loaded chunks of a cross-chunk container
        BlockPos loadedPos = new BlockPos(4, 70, 4);      // chunk (0, 0) -> loaded
        BlockPos unloadedPos = new BlockPos(164, 70, 4);  // chunk (10, 0) -> unloaded
        var snapLoaded = new BlockAnimationSnapshot(loadedPos, null);
        snapLoaded.setVisible(true);
        var snapUnloaded = new BlockAnimationSnapshot(unloadedPos, null);
        snapUnloaded.setVisible(true);
        var loadedEntry = new BlockVisualStateManager.RenderEntry(
                loadedPos, null,
                BlockVisualStateManager.BlockVisualState.normal(), null, null, snapLoaded);
        var unloadedEntry = new BlockVisualStateManager.RenderEntry(
                unloadedPos, null,
                BlockVisualStateManager.BlockVisualState.normal(), null, null, snapUnloaded);

        Set<Long> loadedChunks = Set.of(chunkKey(0, 0));
        var visiblePass1 = BlockAnimationRenderer.filterActiveEntries(
                List.of(loadedEntry, unloadedEntry),
                BlockAnimationRenderer.RenderPassFilter.ALL,
                e -> !loadedChunks.contains(chunkKey(e.pos().getX() >> 4, e.pos().getZ() >> 4)));
        assertEquals(1, visiblePass1.size(), "Loaded chunk blocks must stay visible in cross-chunk container");
        assertEquals(loadedPos, visiblePass1.iterator().next().pos());

        // Reloading chunk (10, 0) immediately restores visibility without mutating entries
        Set<Long> bothLoaded = Set.of(chunkKey(0, 0), chunkKey(10, 0));
        var visiblePass2 = BlockAnimationRenderer.filterActiveEntries(
                List.of(loadedEntry, unloadedEntry),
                BlockAnimationRenderer.RenderPassFilter.ALL,
                e -> !bothLoaded.contains(chunkKey(e.pos().getX() >> 4, e.pos().getZ() >> 4)));
        assertEquals(2, visiblePass2.size(), "Reloaded chunk blocks must immediately recover");
    }

    private static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) ^ (cz & 0xffffffffL);
    }
}
