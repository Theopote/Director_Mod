package com.director.timeline.playback;

import com.director.actor.query.ActorProjectDiagnostics;
import com.director.client.DirectorClient;
import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.lighting.LightRig;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.LightTimelineSampler;
import com.director.lighting.PointLight;
import com.director.lighting.PreparedLightSnapshot;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-E.3: 分级压力测试、缓存有界性与 Headless CPU 基准回归测试。
 * <p>
 * 仅测量并断言确定性、缓存有界性与无污染，不以脆弱的绝对毫秒阈值作为单元测试失败条件。
 */
class Phase211E3PerformanceAndStabilityTest {

    @Test
    void tieredStressMatrixBasicLargeExtremeSamplesDeterministicallyAndReportsCpuBenchmarks() {
        runTier("BASIC", 8, 4, 50, 60f);
        runTier("LARGE", 32, 16, 200, 180f);
        runTier("EXTREME", 64, 32, 500, 300f);
    }

    private void runTier(String name, int actors, int lights, int totalClips, float durationSec) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(durationSec);

        // Actor tracks
        for (int i = 0; i < actors; i++) {
            model.addTrack(new TimelineTrack(name + "_Actor_" + i, TrackType.ACTOR));
        }

        // Lights & light track
        TimelineTrack lightTrack = new TimelineTrack(name + "_Lights", TrackType.LIGHT);
        for (int i = 0; i < lights; i++) {
            UUID lightId = UUID.randomUUID();
            PointLight pl = new PointLight(lightId, name + "_Light_" + i,
                    i * 3.0, 68.0, 4.0, 12.0f, 14.0f, 1.0f, true)
                    .withRig(new LightRig(i % 2 == 0, 50f, 0.3f, 0.2f, null));
            model.replacePointLight(lightId, pl);
            lightTrack.addClip(new LightTimelineClip(pl.name(), 0f, durationSec, lightId));
        }
        model.addTrack(lightTrack);

        // Container clips to reach requested clip tier
        int remainingClips = Math.max(0, totalClips - lights);
        TimelineTrack containerTrack = new TimelineTrack(name + "_Containers", TrackType.CONTAINER);
        float slot = durationSec / Math.max(1, remainingClips);
        for (int i = 0; i < remainingClips; i++) {
            float s = i * slot;
            containerTrack.addClip(new TimelineClip("Clip_" + i, s, Math.min(durationSec, s + slot * 0.9f), 0xFF4A90D9));
        }
        model.addTrack(containerTrack);

        long revBefore = model.getEditRevision();

        // Warmup (3 passes) + Measured (7 passes) of light sampling + PreparedLightSnapshot build + 1024 spatial queries
        for (int w = 0; w < 3; w++) {
            sampleOnce(model, durationSec * 0.5f);
        }
        long[] nanos = new long[7];
        List<PointLight> refLights = null;
        for (int r = 0; r < nanos.length; r++) {
            long t0 = System.nanoTime();
            List<PointLight> sampled = sampleOnce(model, durationSec * 0.5f);
            nanos[r] = System.nanoTime() - t0;
            if (refLights == null) {
                refLights = sampled;
            } else {
                assertEquals(refLights.size(), sampled.size(), "Deterministic light count at tier " + name);
            }
        }
        Arrays.sort(nanos);
        double medianMs = nanos[nanos.length / 2] / 1_000_000.0;
        double maxMs = nanos[nanos.length - 1] / 1_000_000.0;

        // Verify reverse / forward / repeated sampling never mutates editRevision
        List<PointLight> atHalfA = LightTimelineSampler.sample(model, durationSec * 0.5f);
        LightTimelineSampler.sample(model, durationSec * 0.9f);
        LightTimelineSampler.sample(model, durationSec * 0.1f);
        List<PointLight> atHalfB = LightTimelineSampler.sample(model, durationSec * 0.5f);
        assertEquals(atHalfA.size(), atHalfB.size());
        assertEquals(revBefore, model.getEditRevision(), "Read-only sampling must not mark project dirty");

        System.out.printf("[E3-BENCH] tier=%s actors=%d lights=%d clips=%d median=%.3fms max=%.3fms%n",
                name, actors, lights, totalClips, medianMs, maxMs);
    }

    private static List<PointLight> sampleOnce(TimelineModel model, float timeSec) {
        List<PointLight> active = LightTimelineSampler.sample(model, timeSec);
        PreparedLightSnapshot snap = PreparedLightSnapshot.of(active);
        assertEquals(active.size(), snap.activeCount());
        double sum = 0.0;
        for (int i = 0; i < 1024; i++) {
            sum += com.director.lighting.PointLightSampler.level(snap, (i & 31) * 2.0, 65.0, (i >> 5) * 2.0);
        }
        assertTrue(sum >= 0.0);
        return active;
    }

    @Test
    void actorProjectDiagnosticsLogDedupIsStrictlyBoundedAndClearedOnDisconnect() {
        ActorProjectDiagnostics.clearLogDedup();
        assertEquals(0, ActorProjectDiagnostics.logDedupSize());

        for (int i = 0; i < 700; i++) {
            ActorProjectDiagnostics.logOnce(new ActorProjectDiagnostics.Issue(
                    null,
                    ActorProjectDiagnostics.Reason.MISSING_SKIN,
                    "skin_" + i + ".png"));
        }
        assertTrue(ActorProjectDiagnostics.logDedupSize() <= 512,
                "Log dedup map must remain strictly bounded at <= 512 entries");

        DirectorClient.cleanupSessionOnDisconnect();
        assertEquals(0, ActorProjectDiagnostics.logDedupSize(),
                "Disconnect must clear ActorProjectDiagnostics log dedup map");
    }

    @Test
    void performanceDiagnosticsRingBufferRemainsBoundedUnderLongRunSimulation() {
        DirectorPerformanceDiagnostics diag = DirectorPerformanceDiagnostics.get();
        diag.setEnabled(true);
        try {
            // Simulate 30 minutes @ 60 FPS = 108,000 frames recorded into fixed ring buffer
            for (int i = 0; i < 108_000; i++) {
                diag.recordFrameNanos(16_666_667L + (i % 7) * 500_000L);
            }
            DirectorPerformanceDiagnostics.Snapshot snap = diag.snapshot();
            assertEquals(DirectorPerformanceDiagnostics.FRAME_HISTORY_CAPACITY, snap.sampleCount(),
                    "Ring buffer must stay capped at 120 samples even after 108,000 frames");
            assertTrue(snap.avgFrameMs() > 15.0 && snap.avgFrameMs() < 22.0);
            assertTrue(snap.p99FrameMs() >= snap.p95FrameMs());
        } finally {
            diag.setEnabled(false);
        }
    }
}
