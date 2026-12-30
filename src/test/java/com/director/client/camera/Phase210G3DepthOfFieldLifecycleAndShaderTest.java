package com.director.client.camera;

import com.director.export.video.VideoRenderPipeline;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.3 behavioral tests for DoF GPU resource lifecycle, async-close epoch race protection,
 * theoretical capacity accounting, export cleanup idempotency, and shader mathematical parity (G3-B..G3-H).
 */
class Phase210G3DepthOfFieldLifecycleAndShaderTest {

    private static final float[][] PRECOMPUTED_VOGEL = {
            {  0.2041241f,  0.0000000f },
            { -0.2606992f,  0.2388219f },
            {  0.0399040f, -0.4546878f },
            {  0.3285948f,  0.4285932f },
            { -0.6030115f, -0.1066637f },
            {  0.5712246f, -0.3633673f },
            { -0.1910626f,  0.7107473f },
            { -0.3643801f, -0.7015890f },
            {  0.7905572f,  0.2887086f },
            { -0.8224418f,  0.3394940f },
            {  0.3964697f, -0.8472377f },
            {  0.2929848f,  0.9340735f }
    };

    @Test
    void lifecycleCoversDisabledReuseResizeUboIdleIrisAuxiliaryAndIdempotentRelease() {
        var lc = new CameraDepthOfFieldLifecycle(3_000_000_000L);
        long t = 1_000_000_000L;

        // 1. Disabled DoF skips with zero resource allocation
        assertEquals(CameraDepthOfFieldLifecycle.Action.SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, false, false, 1920, 1080, t)));
        assertFalse(lc.isAllocated());
        assertEquals(0L, lc.stats().theoreticalColorCopyBytes());

        // 2. First active 1080p frame -> CREATE_AND_RENDER
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, t)));
        lc.onCreated(1920, 1080);
        assertTrue(lc.needsLensUpload(0.05f, 256f, 15f, 2.8f));
        lc.markLensUploaded(0.05f, 256f, 15f, 2.8f);
        lc.onColorCopied();
        lc.onRendered(150_000L);
        assertEquals(1920L * 1080L * 4L, lc.stats().theoreticalColorCopyBytes());
        assertEquals(0.15, lc.stats().lastCpuSubmitMillis(), 1e-6);

        // 3. Same resolution + unchanged lens -> REUSE_AND_RENDER, no UBO upload
        assertEquals(CameraDepthOfFieldLifecycle.Action.REUSE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, t + 16_000_000L)));
        assertFalse(lc.needsLensUpload(0.05f, 256f, 15f, 2.8f));
        // 4. Changed aperture -> needs UBO upload
        assertTrue(lc.needsLensUpload(0.05f, 256f, 15f, 4.0f));
        lc.markLensUploaded(0.05f, 256f, 15f, 4.0f);
        lc.onColorCopied();
        lc.onRendered(120_000L);

        // 5. Resolution changes: 1080p -> 1440p -> 4K -> 1080p
        assertEquals(CameraDepthOfFieldLifecycle.Action.RESIZE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 2560, 1440, t + 32_000_000L)));
        lc.onResized(2560, 1440);
        assertEquals(2560L * 1440L * 4L, lc.stats().theoreticalColorCopyBytes());

        assertEquals(CameraDepthOfFieldLifecycle.Action.RESIZE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 3840, 2160, t + 48_000_000L)));
        lc.onResized(3840, 2160);
        assertEquals(3840L * 2160L * 4L, lc.stats().theoreticalColorCopyBytes());

        // 10. Auxiliary pass must NEVER disturb main-pass lifecycle or trigger release/resize
        assertEquals(CameraDepthOfFieldLifecycle.Action.SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, true, 640, 360, t + 50_000_000L)));
        assertTrue(lc.isAllocated());
        assertEquals(3840, lc.stats().allocatedWidth());

        // 7. Idle grace boundary: 2.999s keeps idle, 3.000s releases
        long idleStart = t + 100_000_000L;
        assertEquals(CameraDepthOfFieldLifecycle.Action.KEEP_IDLE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, false, false, 3840, 2160, idleStart)));
        assertEquals(CameraDepthOfFieldLifecycle.Action.KEEP_IDLE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, false, false, 3840, 2160, idleStart + 2_999_999_999L)));
        assertEquals(CameraDepthOfFieldLifecycle.Action.RELEASE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, false, false, 3840, 2160, idleStart + 3_000_000_000L)));
        lc.onReleased();
        assertFalse(lc.isAllocated());
        assertEquals(0L, lc.stats().theoreticalColorCopyBytes());

        // 11. Repeated release is strictly idempotent
        int releasesAfterFirst = lc.stats().releaseCount();
        lc.onReleased();
        lc.onReleased();
        assertEquals(releasesAfterFirst, lc.stats().releaseCount(), "Idempotent release must not double-count");

        // 6. Recreate after release forces fresh Lens UBO upload
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, idleStart + 4_000_000_000L)));
        lc.onCreated(1920, 1080);
        assertTrue(lc.needsLensUpload(0.05f, 256f, 15f, 4.0f), "Recreated resources must re-upload Lens UBO");
        lc.markLensUploaded(0.05f, 256f, 15f, 4.0f);

        // 8 & 9. Iris enabled -> immediate RELEASE_AND_SKIP; Iris disabled -> CREATE_AND_RENDER
        assertEquals(CameraDepthOfFieldLifecycle.Action.RELEASE_AND_SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(true, true, true, false, 1920, 1080, idleStart + 4_100_000_000L)));
        lc.onReleased();
        assertEquals(CameraDepthOfFieldLifecycle.Action.SKIP,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(true, true, true, false, 1920, 1080, idleStart + 4_200_000_000L)));
        assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                lc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(false, true, true, false, 1920, 1080, idleStart + 4_300_000_000L)));
        lc.onCreated(1920, 1080);
        assertTrue(lc.isAllocated());
    }

    @Test
    void asyncCloseEpochGuardsAgainstStaleReleaseAndExportCleanupIsIdempotent() {
        var lc = new CameraDepthOfFieldLifecycle();
        lc.onCreated(1920, 1080);
        long oldEpoch = lc.lifecycleEpoch();
        assertTrue(lc.matchesEpoch(oldEpoch));

        // Simulate a new 4K export resizing/recreating resources BEFORE the stale off-thread close runs
        lc.onResized(3840, 2160);
        assertFalse(lc.matchesEpoch(oldEpoch),
                "Stale async close captured before resize/recreate must NOT match new epoch");

        // Current epoch still matches and allows clean release
        long currentEpoch = lc.lifecycleEpoch();
        assertTrue(lc.matchesEpoch(currentEpoch));
        lc.onReleased();
        assertFalse(lc.matchesEpoch(currentEpoch), "Released epoch must advance");

        // Static close is idempotent; releaseRenderTargets() executes CameraDepthOfField.close() even if
        // offscreen.close() rejects a non-render thread in headless JUnit.
        assertDoesNotThrow(CameraDepthOfField::close);
        assertDoesNotThrow(CameraDepthOfField::close);
        assertThrows(IllegalStateException.class, () -> VideoRenderPipeline.getInstance().releaseRenderTargets());
        assertFalse(CameraDepthOfField.diagnostics().allocated());
    }

    @Test
    void precomputedVogelDiskAndHoistedShaderMathMatchOriginalFormulas() {
        // Verify all 12 precomputed Vogel Disk offsets match cos(i*2.399963)*sqrt((i+0.5)/12)
        float maxOffsetErr = 0f;
        for (int i = 0; i < 12; i++) {
            float angle = i * 2.399963f;
            float ring = (float) Math.sqrt((i + 0.5) / 12.0);
            float origX = (float) Math.cos(angle) * ring;
            float origY = (float) Math.sin(angle) * ring;
            maxOffsetErr = Math.max(maxOffsetErr, Math.abs(origX - PRECOMPUTED_VOGEL[i][0]));
            maxOffsetErr = Math.max(maxOffsetErr, Math.abs(origY - PRECOMPUTED_VOGEL[i][1]));
        }

        // Verify hoisted depth & sample UV math across 1080p, 1440p, 4K, 8K
        int[][] resolutions = { {1920, 1080}, {2560, 1440}, {3840, 2160}, {7680, 4320} };
        float near = 0.05f, far = 256.0f, focus = 18.0f, aperture = 2.8f;
        float nearTimesFar = near * far;
        float depthRange = far - near;
        float maxUvErr = 0f;
        float maxDepthErr = 0f;

        for (int[] res : resolutions) {
            float w = res[0], h = res[1];
            float invW = 1.0f / w, invH = 1.0f / h;
            float halfX = 0.5f / w, halfY = 0.5f / h;
            float optHalfX = 0.5f * invW, optHalfY = 0.5f * invH;
            float uvMaxX = 1.0f - optHalfX, uvMaxY = 1.0f - optHalfY;

            for (float d = 0.0f; d <= 1.0f; d += 0.1f) {
                float origDepth = near * far / Math.max(far - d * (far - near), 1e-5f);
                float optDepth = nearTimesFar / Math.max(far - d * depthRange, 1e-5f);
                assertTrue(Float.isFinite(optDepth));
                maxDepthErr = Math.max(maxDepthErr, Math.abs(origDepth - optDepth));

                float dist = Math.max(origDepth, 1e-5f);
                float radius = Math.min(Math.abs(dist - focus) / Math.max(dist, near) * 12.0f / aperture, 16.0f);
                float origPrX = (radius * h / 1080.0f) / w;
                float origPrY = (radius * h / 1080.0f) / h;
                float optPrX = (radius * h * (1.0f / 1080.0f)) * invW;
                float optPrY = (radius * h * (1.0f / 1080.0f)) * invH;

                for (int i = 0; i < 12; i++) {
                    float angle = i * 2.399963f;
                    float ring = (float) Math.sqrt((i + 0.5) / 12.0);
                    float origU = Math.clamp(0.5f + (float) Math.cos(angle) * ring * origPrX, halfX, 1.0f - halfX);
                    float origV = Math.clamp(0.5f + (float) Math.sin(angle) * ring * origPrY, halfY, 1.0f - halfY);
                    float optU = Math.clamp(0.5f + PRECOMPUTED_VOGEL[i][0] * optPrX, optHalfX, uvMaxX);
                    float optV = Math.clamp(0.5f + PRECOMPUTED_VOGEL[i][1] * optPrY, optHalfY, uvMaxY);
                    maxUvErr = Math.max(maxUvErr, Math.abs(origU - optU));
                    maxUvErr = Math.max(maxUvErr, Math.abs(origV - optV));
                }
            }
        }

        System.out.printf(Locale.ROOT,
                "[G3-D Shader Parity] maxOffsetErr=%.3e | maxUvErr=%.3e | maxDepthErr=%.3e%n",
                maxOffsetErr, maxUvErr, maxDepthErr);
        assertTrue(maxOffsetErr < 2e-6f, "Vogel offset error too large: " + maxOffsetErr);
        assertTrue(maxUvErr < 1e-6f, "Sample UV error too large: " + maxUvErr);
        assertTrue(maxDepthErr < 1e-5f, "Linearized depth error too large: " + maxDepthErr);
    }
}
