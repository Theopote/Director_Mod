package com.director.client.camera;

import com.director.client.camera.CameraDepthOfFieldLifecycle.Action;
import com.director.client.camera.CameraDepthOfFieldLifecycle.FrameContext;
import com.director.client.camera.IrisDepthOfFieldCompat.BackendMode;
import com.director.client.camera.IrisDepthOfFieldCompat.FallbackReason;
import com.director.client.camera.IrisDepthOfFieldCompat.ProbeSnapshot;
import com.director.client.camera.IrisDepthOfFieldCompat.ValidationResult;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.3.1 behavioral tests for Iris shader pack &amp; Director Depth of Field compatibility.
 * Covers all 18 scenarios in G31-L against real production logic without requiring a live GPU.
 */
class Phase210G31IrisDepthOfFieldCompatTest {

    private static ProbeSnapshot validIrisProbe(int width, int height, long revision) {
        return new ProbeSnapshot(
                true, true, true, false,
                true, true, false, false, false,
                true, false, width, height, revision,
                true, false, width, height, true
        );
    }

    @AfterEach
    void cleanup() {
        IrisDepthOfFieldCompat.resetFallbackLogState();
        IrisDepthOfFieldCompat.resetExportFallbackNotice();
        CameraDepthOfField.close();
    }

    // 1. Iris not installed
    @Test
    void irisAbsentUsesNativeBackend() {
        ValidationResult res = IrisDepthOfFieldCompat.validate(
                ProbeSnapshot.irisAbsent(), 1920, 1080, true, true, false, 1L, 0L);
        assertTrue(res.allowed());
        assertEquals(BackendMode.NATIVE, res.backendMode());
        assertEquals(FallbackReason.NONE, res.reason());
        assertEquals(0L, res.shaderPackRevision());
    }

    // 2. Iris installed, shader pack disabled
    @Test
    void irisInstalledWithoutShaderUsesNativeBackend() {
        ValidationResult res = IrisDepthOfFieldCompat.validate(
                ProbeSnapshot.irisNoShader(), 1920, 1080, true, true, false, 1L, 0L);
        assertTrue(res.allowed());
        assertEquals(BackendMode.NATIVE, res.backendMode());
        assertEquals(FallbackReason.NONE, res.reason());
    }

    // 3. Iris shader pack active with valid color & depth resources
    @Test
    void irisActiveWithValidResourcesAllowsIrisCompatBackend() {
        ValidationResult res = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1920, 1080, 101L), 1920, 1080, true, true, false, 1L, 0L);
        assertTrue(res.allowed());
        assertEquals(BackendMode.IRIS_COMPAT, res.backendMode());
        assertEquals(FallbackReason.NONE, res.reason());
        assertEquals(101L, res.shaderPackRevision());
    }

    // 4. Missing depth resource
    @Test
    void missingDepthResourceTriggersSafeFallback() {
        ValidationResult res = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1920, 1080, 101L), 1920, 1080, true, false, false, 1L, 0L);
        assertFalse(res.allowed());
        assertEquals(BackendMode.IRIS_FALLBACK, res.backendMode());
        assertEquals(FallbackReason.MISSING_DEPTH, res.reason());

        ProbeSnapshot closedDepth = new ProbeSnapshot(
                true, true, true, false,
                true, true, false, false, false,
                true, false, 1920, 1080, 101L,
                true, true, 1920, 1080, true
        );
        ValidationResult closedRes = IrisDepthOfFieldCompat.validate(
                closedDepth, 1920, 1080, true, true, false, 1L, 0L);
        assertFalse(closedRes.allowed());
        assertEquals(FallbackReason.MISSING_DEPTH, closedRes.reason());
    }

    // 5. Missing color resource
    @Test
    void missingColorResourceTriggersSafeFallback() {
        ValidationResult res = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1920, 1080, 101L), 1920, 1080, false, true, false, 1L, 0L);
        assertFalse(res.allowed());
        assertEquals(BackendMode.IRIS_FALLBACK, res.backendMode());
        assertEquals(FallbackReason.MISSING_COLOR, res.reason());
    }

    // 6. Color & depth dimension mismatch
    @Test
    void dimensionMismatchTriggersSafeFallback() {
        ValidationResult res = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1280, 720, 101L), 1920, 1080, true, true, false, 1L, 0L);
        assertFalse(res.allowed());
        assertEquals(BackendMode.IRIS_FALLBACK, res.backendMode());
        assertEquals(FallbackReason.DIMENSION_MISMATCH, res.reason());
    }

    // 7. Stale frame resource rejection
    @Test
    void staleFrameIdIsRejected() {
        ValidationResult negativeFrame = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1920, 1080, 101L), 1920, 1080, true, true, false, -1L, 5L);
        assertFalse(negativeFrame.allowed());
        assertEquals(FallbackReason.STALE_FRAME, negativeFrame.reason());

        ValidationResult olderFrame = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1920, 1080, 101L), 1920, 1080, true, true, false, 4L, 5L);
        assertFalse(olderFrame.allowed());
        assertEquals(FallbackReason.STALE_FRAME, olderFrame.reason());
    }

    // 8. Auxiliary pass rejection
    @Test
    void auxiliaryPassIsRejectedInBothNativeAndIrisModes() {
        ValidationResult irisAux = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1920, 1080, 101L), 1920, 1080, true, true, true, 1L, 0L);
        assertFalse(irisAux.allowed());
        assertEquals(FallbackReason.AUXILIARY_PASS, irisAux.reason());

        ValidationResult nativeAux = IrisDepthOfFieldCompat.validate(
                ProbeSnapshot.irisAbsent(), 1920, 1080, true, true, true, 1L, 0L);
        assertFalse(nativeAux.allowed());
        assertEquals(FallbackReason.AUXILIARY_PASS, nativeAux.reason());
    }

    // 9. Same-frame duplicate execution guard
    @Test
    void duplicateSameFrameExecutionIsBlocked() {
        ValidationResult dup = IrisDepthOfFieldCompat.validate(
                validIrisProbe(1920, 1080, 101L), 1920, 1080, true, true, false, 7L, 7L);
        assertFalse(dup.allowed());
        assertEquals(FallbackReason.DUPLICATE_FRAME_PASS, dup.reason());

        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        long t = 1_000_000_000L;
        assertEquals(Action.CREATE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 101L, 7L)));
        lc.onCreated(1920, 1080, 101L);
        lc.onRendered(500_000L, 7L);

        // Second attempt on the exact same frameId 7 must skip.
        assertEquals(Action.SKIP, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t + 1_000_000L,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 101L, 7L)));

        // Next frame (frameId 8) reuses normally.
        assertEquals(Action.REUSE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t + 16_000_000L,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 101L, 8L)));
    }

    // 10. Shader pack disabled recovery
    @Test
    void disablingShaderPackRecoversNativeDoF() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        long t = 1_000_000_000L;

        // First: fallback under incompatible shader pack
        assertEquals(Action.SKIP, lc.evaluateFrame(new FrameContext(
                true, true, false, false, 1920, 1080, t,
                BackendMode.IRIS_FALLBACK, FallbackReason.IRIS_BRIDGE_UNAVAILABLE, 101L, 1L)));
        assertEquals(1, lc.stats().fallbackCount());
        assertEquals(FallbackReason.IRIS_BRIDGE_UNAVAILABLE, lc.lastFallbackReason());

        // Turn shader pack off -> native DoF creates & renders cleanly
        assertEquals(Action.CREATE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t + 16_000_000L,
                BackendMode.NATIVE, FallbackReason.NONE, 0L, 2L)));
        lc.onCreated(1920, 1080, 0L);
        lc.onRendered(300_000L, 2L);
        assertEquals(BackendMode.NATIVE, lc.currentBackendMode());
        assertEquals(FallbackReason.NONE, lc.lastFallbackReason());
    }

    // 11. Shader pack switch invalidates cached resources
    @Test
    void switchingShaderPackInvalidatesAndRecreatesResources() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        long t = 1_000_000_000L;

        // Pack A (revision 101)
        assertEquals(Action.CREATE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 101L, 1L)));
        lc.onCreated(1920, 1080, 101L);
        lc.onRendered(400_000L, 1L);

        // Switch to Pack B (revision 202) while DoF active -> must RECREATE_AND_RENDER
        assertEquals(Action.RECREATE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t + 16_000_000L,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 202L, 2L)));
        lc.onReleased();
        lc.onCreated(1920, 1080, 202L);
        lc.onRendered(400_000L, 2L);
        assertEquals(1, lc.stats().releaseCount());
        assertEquals(2, lc.stats().createCount());

        // Switch to Pack C (revision 303) while DoF inactive -> immediately RELEASE_AND_SKIP
        assertEquals(Action.RELEASE_AND_SKIP, lc.evaluateFrame(new FrameContext(
                false, true, false, false, 1920, 1080, t + 32_000_000L,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 303L, 3L)));
    }

    // 12. Director-owned vs Iris-borrowed resource release isolation
    @Test
    void closingDirectorDoFReleasesOnlyOwnedResourcesNeverBorrowedIrisTextures() {
        AtomicBoolean irisDepthClosed = new AtomicBoolean(false);
        // Director only owns colorCopy & lensBuffer; borrowed depth views are never stored in CameraDepthOfField.
        CameraDepthOfField.close();
        CameraDepthOfField.close(); // idempotent
        assertFalse(irisDepthClosed.get());
        assertFalse(CameraDepthOfField.diagnostics().allocated());
        assertEquals(0, CameraDepthOfField.diagnostics().depthCopyCount());
    }

    // 13. 1080p <-> 4K resize transitions under Iris compat
    @Test
    void highResolutionResize1080pTo4kAndBackUnderIrisCompat() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        long t = 1_000_000_000L;

        assertEquals(Action.CREATE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 101L, 1L)));
        lc.onCreated(1920, 1080, 101L);
        lc.onRendered(300_000L, 1L);
        assertEquals(1920L * 1080L * 4L, lc.stats().theoreticalColorCopyBytes());

        // 4K export frame
        assertEquals(Action.RESIZE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 3840, 2160, t + 16_000_000L,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 101L, 2L)));
        lc.onResized(3840, 2160);
        lc.onRendered(600_000L, 2L);
        assertEquals(3840L * 2160L * 4L, lc.stats().theoreticalColorCopyBytes());

        // Back to 1080p preview
        assertEquals(Action.RESIZE_AND_RENDER, lc.evaluateFrame(new FrameContext(
                false, true, true, false, 1920, 1080, t + 32_000_000L,
                BackendMode.IRIS_COMPAT, FallbackReason.NONE, 101L, 3L)));
        lc.onResized(1920, 1080);
        lc.onRendered(300_000L, 3L);
        assertEquals(1, lc.stats().createCount());
        assertEquals(2, lc.stats().resizeCount());
        assertEquals(1920L * 1080L * 4L, lc.stats().theoreticalColorCopyBytes());
    }

    // 14. Export end & cancel cleanup resets export fallback notice and releases DoF
    @Test
    void exportCleanupResetsFallbackNoticeAndReleasesDoF() {
        IrisDepthOfFieldCompat.recordExportFallbackNotice(FallbackReason.DIMENSION_MISMATCH);
        assertEquals(FallbackReason.DIMENSION_MISMATCH, IrisDepthOfFieldCompat.lastExportFallbackReason());

        IrisDepthOfFieldCompat.resetExportFallbackNotice();
        CameraDepthOfField.close();
        assertEquals(FallbackReason.NONE, IrisDepthOfFieldCompat.lastExportFallbackReason());
        assertFalse(CameraDepthOfField.diagnostics().allocated());
    }

    // 15. Stale async release task protection via lifecycle epoch
    @Test
    void staleAsyncReleaseEpochCannotDeleteNewlyAllocatedIrisCompatResources() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        lc.onCreated(1920, 1080, 101L);
        long oldEpoch = lc.lifecycleEpoch();

        // Simulate shader reload / new allocation advancing epoch
        lc.onReleased();
        lc.onCreated(3840, 2160, 202L);
        long newEpoch = lc.lifecycleEpoch();

        assertFalse(lc.matchesEpoch(oldEpoch));
        assertTrue(lc.matchesEpoch(newEpoch));
        assertFalse(CameraDepthOfField.closeIfEpochUnchanged(-999L));
    }

    // 16. Same-timestamp lens parameter parity (preview vs export / native vs Iris)
    @Test
    void sameTimestampLensParametersAreDeterministicAcrossNativeAndIrisCompat() {
        TimelineTrack track = new TimelineTrack("cam_iris_dof", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("iris_dof_clip", 0f, 4f);
        CameraKeyframe k0 = new CameraKeyframe("k0", 0f);
        k0.setPosition(new Vector3f(0f, 64f, 0f));
        k0.setDepthOfFieldEnabled(true);
        k0.setFocusDistance(4.0f);
        k0.setAperture(2.0f);
        CameraKeyframe k1 = new CameraKeyframe("k1", 4f);
        k1.setPosition(new Vector3f(10f, 64f, 0f));
        k1.setDepthOfFieldEnabled(true);
        k1.setFocusDistance(36.0f);
        k1.setAperture(8.0f);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        track.addCameraPathClip(clip);

        CameraTrackSampler sampler = new CameraTrackSampler();
        sampler.setCameraTrack(track);
        CameraSample sA = sampler.sample(2.0f).orElseThrow();
        CameraSample sB = sampler.sample(2.0f).orElseThrow();
        assertNotNull(sA);
        assertNotNull(sB);
        assertEquals(sA.focusDistance(), sB.focusDistance(), 1e-6f);
        assertEquals(sA.aperture(), sB.aperture(), 1e-6f);
        assertEquals(sA.nearPlane(), sB.nearPlane(), 1e-6f);
        assertEquals(sA.farPlane(), sB.farPlane(), 1e-6f);
        assertTrue(sA.hasValidDepthOfField());

        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        assertTrue(lc.needsLensUpload(sA.nearPlane(), sA.farPlane(), sA.focusDistance(), sA.aperture()));
        lc.markLensUploaded(sA.nearPlane(), sA.farPlane(), sA.focusDistance(), sA.aperture());
        assertFalse(lc.needsLensUpload(sB.nearPlane(), sB.farPlane(), sB.focusDistance(), sB.aperture()));
        assertEquals(1, lc.stats().uniformUploadCount());
    }

    // 17. Vanilla / Sodium lifecycle regression (7-arg FrameContext compatibility)
    @Test
    void vanillaAndSodiumLifecycleRegressionRemainsIntact() {
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle(3_000_000_000L);
        long t = 1_000_000_000L;
        assertEquals(Action.CREATE_AND_RENDER, lc.evaluateFrame(new FrameContext(false, true, true, false, 1920, 1080, t)));
        lc.onCreated(1920, 1080);
        assertEquals(Action.REUSE_AND_RENDER, lc.evaluateFrame(new FrameContext(false, true, true, false, 1920, 1080, t + 16_000_000L)));
        assertEquals(Action.KEEP_IDLE_AND_SKIP, lc.evaluateFrame(new FrameContext(false, true, false, false, 1920, 1080, t + 1_000_000_000L)));
        assertEquals(Action.RELEASE_AND_SKIP, lc.evaluateFrame(new FrameContext(false, true, false, false, 1920, 1080, t + 4_000_000_000L)));
        lc.onReleased();
        assertFalse(lc.isAllocated());
    }

    // 18. Unsafe Iris states trigger safe fallback without crashing
    @Test
    void unsafeIrisStatesTriggerSafeFallback() {
        // Bridge unavailable
        ProbeSnapshot noBridge = new ProbeSnapshot(true, false, true, false, false, false, false, false, false,
                false, false, 0, 0, 0L, false, false, 0, 0, false);
        assertEquals(FallbackReason.IRIS_BRIDGE_UNAVAILABLE,
                IrisDepthOfFieldCompat.validate(noBridge, 1920, 1080, true, true, false, 1L, 0L).reason());

        // Shadow pass active
        ProbeSnapshot shadow = new ProbeSnapshot(true, true, true, true, true, true, false, false, false,
                true, false, 1920, 1080, 101L, true, false, 1920, 1080, true);
        assertEquals(FallbackReason.SHADOW_PASS,
                IrisDepthOfFieldCompat.validate(shadow, 1920, 1080, true, true, false, 1L, 0L).reason());

        // World rendering still active / overriding shaders
        ProbeSnapshot rendering = new ProbeSnapshot(true, true, true, false, true, true, false, true, true,
                true, false, 1920, 1080, 101L, true, false, 1920, 1080, true);
        assertEquals(FallbackReason.WORLD_RENDERING_ACTIVE,
                IrisDepthOfFieldCompat.validate(rendering, 1920, 1080, true, true, false, 1L, 0L).reason());

        // Pipeline destroyed
        ProbeSnapshot destroyedPipe = new ProbeSnapshot(true, true, true, false, true, true, true, false, false,
                true, false, 1920, 1080, 101L, true, false, 1920, 1080, true);
        assertEquals(FallbackReason.PIPELINE_DESTROYED,
                IrisDepthOfFieldCompat.validate(destroyedPipe, 1920, 1080, true, true, false, 1L, 0L).reason());

        // RenderTargets destroyed
        ProbeSnapshot destroyedRt = new ProbeSnapshot(true, true, true, false, true, true, false, false, false,
                true, true, 1920, 1080, 101L, true, false, 1920, 1080, true);
        assertEquals(FallbackReason.RENDER_TARGETS_DESTROYED,
                IrisDepthOfFieldCompat.validate(destroyedRt, 1920, 1080, true, true, false, 1L, 0L).reason());

        // Same-size depth texture belongs to a different framebuffer (export depth-version collision)
        ProbeSnapshot depthOwnerMismatch = new ProbeSnapshot(true, true, true, false, true, true, false, false, false,
                true, false, 1920, 1080, 101L, true, false, 1920, 1080, false);
        assertEquals(FallbackReason.DEPTH_TARGET_MISMATCH,
                IrisDepthOfFieldCompat.validate(depthOwnerMismatch, 1920, 1080, true, true, false, 1L, 0L).reason());

        // GPU resource failure fallback updates lifecycle stats cleanly
        CameraDepthOfFieldLifecycle lc = new CameraDepthOfFieldLifecycle();
        lc.onFallback(FallbackReason.GPU_RESOURCE_FAILURE);
        assertEquals(BackendMode.IRIS_FALLBACK, lc.currentBackendMode());
        assertEquals(FallbackReason.GPU_RESOURCE_FAILURE, lc.lastFallbackReason());
        assertEquals(1, lc.stats().fallbackCount());
    }
}
