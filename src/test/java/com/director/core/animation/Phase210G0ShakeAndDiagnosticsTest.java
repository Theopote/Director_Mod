package com.director.core.animation;

import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.core.container.AnimationMode;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.LightTimelineSampler;
import com.director.lighting.PointLight;
import com.director.lighting.PointLightSampler;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import net.minecraft.util.math.BlockPos;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-G.0 tests:
 * <ul>
 *   <li>H.1: Real active whole-container camera shake mutates pose while preserving DoF, FOV,
 *       clipping planes, and keyframes, and leaves zero residual after shake ends;</li>
 *   <li>G0-F: {@link DirectorPerformanceDiagnostics} default-off guarantee, ring-buffer P95/P99
 *       math, reset, and EN/ZH i18n parity;</li>
 *   <li>G0-G: Headless CPU micro-benchmarks for S1 (1,000 / 5,000 blocks) and S3 (16 / 64 / 128 lights).</li>
 * </ul>
 */
class Phase210G0ShakeAndDiagnosticsTest {

    @AfterEach
    void tearDown() {
        DirectorPerformanceDiagnostics.get().setEnabled(false);
        DirectorPerformanceDiagnostics.get().reset();
    }

    @Test
    void activeWholeContainerCameraShakeMovesPoseWhilePreservingDoFAndKeyframes() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);

        // Container clip with REAL bound container UUID & enabled camera shake
        TimelineTrack containerTrack = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("Castle", 2.0f, 10.0f, 0xFF4A90E2);
        UUID boundId = UUID.randomUUID();
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        cfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        cfg.setDuration(2.0f);
        WholeContainerAnimationConfig whole = cfg.getWholeContainer();
        whole.setEffectTrigger(WholeContainerAnimationConfig.EffectTrigger.START);
        whole.setCameraShakeEnabled(true);
        whole.setCameraShakeIntensity(1.5f);
        whole.setCameraShakeDuration(0.6f);
        model.addTrack(containerTrack);
        clip.bindToContainer(boundId, "Castle");
        containerTrack.addClip(clip);

        // Camera track with DoF enabled
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip camClip = new CustomPathClip("Shot", 0f, 10f);
        CameraKeyframe k0 = new CameraKeyframe("K0", 0f);
        k0.setPosition(new Vector3f(0f, 70f, 0f));
        k0.setFov(55f);
        k0.setNearPlane(0.15f);
        k0.setFarPlane(750f);
        k0.setDepthOfFieldEnabled(true);
        k0.setFocusDistance(12f);
        k0.setAperture(2.0f);
        CameraKeyframe k1 = new CameraKeyframe("K1", 10f);
        k1.setPosition(new Vector3f(10f, 70f, 0f));
        k1.setFov(55f);
        k1.setNearPlane(0.15f);
        k1.setFarPlane(750f);
        k1.setDepthOfFieldEnabled(true);
        k1.setFocusDistance(48f);
        k1.setAperture(4.0f);
        camClip.addKeyframe(k0);
        camClip.addKeyframe(k1);
        camTrack.addCameraPathClip(camClip);
        model.addTrack(camTrack);

        CameraTrackSampler sampler = new CameraTrackSampler();
        float shakeTime = 2.10f; // Inside [2.0, 2.6] active shake window
        CameraSample base = sampler.sampleSnapshot(camTrack, List.of(), shakeTime).orElseThrow();
        CameraSample shaken = WholeContainerCameraShake.apply(model, base, shakeTime, id -> boundId.equals(id));

        // 1. Shake MUST actually move camera pose
        boolean poseMoved = base.position().distanceTo(shaken.position()) > 1e-4
                || Math.abs(base.yaw() - shaken.yaw()) > 1e-3f
                || Math.abs(base.pitch() - shaken.pitch()) > 1e-3f
                || Math.abs(base.roll() - shaken.roll()) > 1e-3f;
        assertTrue(poseMoved, "Active shake inside trigger window must actually offset camera pose");

        // 2. Optical & DoF parameters MUST remain 100% unchanged
        assertEquals(base.fov(), shaken.fov(), 1e-6f);
        assertEquals(base.nearPlane(), shaken.nearPlane(), 1e-6f);
        assertEquals(base.farPlane(), shaken.farPlane(), 1e-6f);
        assertEquals(base.depthOfFieldEnabled(), shaken.depthOfFieldEnabled());
        assertEquals(base.focusDistance(), shaken.focusDistance(), 1e-6f);
        assertEquals(base.aperture(), shaken.aperture(), 1e-6f);

        // 3. Original keyframes MUST remain untouched
        assertEquals(12f, k0.getFocusDistance(), 1e-5f);
        assertEquals(48f, k1.getFocusDistance(), 1e-5f);

        // 4. After shake duration ends (t=2.8s), pose returns identically to base
        CameraSample afterBase = sampler.sampleSnapshot(camTrack, List.of(), 2.8f).orElseThrow();
        CameraSample afterShaken = WholeContainerCameraShake.apply(model, afterBase, 2.8f, id -> boundId.equals(id));
        assertEquals(afterBase, afterShaken, "After shake ends, sample must match base with zero residual");
    }

    @Test
    void performanceDiagnosticsDefaultOffRingBufferPercentilesResetAndI18n() throws Exception {
        DirectorPerformanceDiagnostics diag = DirectorPerformanceDiagnostics.get();
        assertFalse(diag.isEnabled(), "Diagnostics must be disabled by default");

        // Recording while disabled must be strict no-op
        diag.recordFrameNanos(16_000_000L);
        diag.recordParticleDecision(true);
        assertEquals(0, diag.snapshot().sampleCount());
        assertEquals(0, diag.snapshot().particleRequested());

        // Enable and push 150 frames (exceeds 120 ring capacity) with known distribution:
        // Last 120 frames: 1..120 ms -> avg = 60.5 ms, P95 = 114 ms, P99 = 119 ms
        diag.setEnabled(true);
        for (int i = 1; i <= 30; i++) {
            diag.recordFrameNanos(500_000_000L); // overwritten by wrap-around
        }
        for (int i = 1; i <= 120; i++) {
            diag.recordFrameNanos(i * 1_000_000L);
        }
        diag.recordContainerStats(2, 5000, 1200, 4_500_000L);
        diag.recordParticleDecision(true);
        diag.recordParticleDecision(false);

        var snap = diag.snapshot();
        assertTrue(snap.enabled());
        assertEquals(120, snap.sampleCount());
        assertEquals(60.5, snap.avgFrameMs(), 0.05);
        assertEquals(114.0, snap.p95FrameMs(), 0.05);
        assertEquals(119.0, snap.p99FrameMs(), 0.05);
        assertEquals(2, snap.activeContainers());
        assertEquals(5000, snap.sampledBlocks());
        assertEquals(1200, snap.virtualBlocks());
        assertEquals(2, snap.particleRequested());
        assertEquals(1, snap.particleAccepted());
        assertEquals(1, snap.particleRejected());
        assertTrue(snap.heapMaxMiB() > 0.0);

        diag.reset();
        var cleared = diag.snapshot();
        assertEquals(0, cleared.sampleCount());
        assertEquals(0, cleared.particleRequested());

        // Verify EN/ZH i18n parity
        String enUs = Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8);
        String zhCn = Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8);
        for (String key : List.of(
                "gui.director.perf.menu_toggle",
                "gui.director.perf.title",
                "gui.director.perf.frame_header",
                "gui.director.perf.scene_header",
                "gui.director.perf.cpu_header",
                "gui.director.perf.resources_header",
                "gui.director.perf.reset")) {
            assertTrue(enUs.contains("\"" + key + "\""), "Missing EN key: " + key);
            assertTrue(zhCn.contains("\"" + key + "\""), "Missing ZH key: " + key);
        }
    }

    @Test
    void headlessCpuMicroBenchmarksForContainersAndLightsCompleteCleanly() {
        // S1 headless CPU simulation: 1,000 and 5,000 blocks sampled via BlockAnimationEngine.samplePreview
        ClipAnimationConfig cfg = new TimelineClip("Bench", 0f, 5f, 0xFF4A90E2).getAnimationConfigForEditing();
        cfg.setMode(AnimationMode.FALL_DOWN);
        cfg.setDuration(0.8f);

        long t1kStart = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            BlockAnimationEngine.samplePreview(new BlockPos(i & 31, 64, i >> 5), null, cfg, null, 0f, 5f, 0.4f, i);
        }
        long t1kNanos = System.nanoTime() - t1kStart;

        long t5kStart = System.nanoTime();
        for (int i = 0; i < 5000; i++) {
            BlockAnimationEngine.samplePreview(new BlockPos(i & 63, 64, i >> 6), null, cfg, null, 0f, 5f, 0.4f, i);
        }
        long t5kNanos = System.nanoTime() - t5kStart;
        assertTrue(t1kNanos > 0 && t5kNanos > 0);

        // S3 headless CPU simulation: 16 / 64 / 128 lights timeline + spatial sampling
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineTrack lightTrack = new TimelineTrack("Lights", TrackType.LIGHT);
        model.addTrack(lightTrack);
        for (int i = 0; i < 128; i++) {
            PointLight pl = new PointLight(UUID.randomUUID(), "L" + i, i * 2.0, 66.0, 0.0, 12.0f, 16.0f, 1.5f, true);
            model.replacePointLight(pl.id(), pl);
            lightTrack.addClip(new LightTimelineClip(pl.name(), 0f, 10f, pl.id()));
        }
        long tLightStart = System.nanoTime();
        List<PointLight> sampled = LightTimelineSampler.sample(model, 5.0f);
        double level = PointLightSampler.level(sampled, 10.0, 66.0, 0.0);
        long tLightNanos = System.nanoTime() - tLightStart;

        assertEquals(128, sampled.size());
        assertTrue(level > 0.0);
        assertTrue(tLightNanos > 0);
    }
}
