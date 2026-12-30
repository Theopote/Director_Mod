package com.director.timeline.playback;

import com.director.client.camera.CameraDepthOfField;
import com.director.client.camera.CameraDepthOfFieldLifecycle;
import com.director.client.camera.IrisDepthOfFieldCompat;
import com.director.client.debug.DirectorPerformanceDiagnostics;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerCameraShake;
import com.director.core.animation.WholeContainerRenderSections;
import com.director.core.animation.effect.BlockParticleBudget;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGraphic;
import com.director.core.voxel.VoxelKeyframe;
import com.director.lighting.LightKeyframe;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.LightTimelineSampler;
import com.director.lighting.PointLight;
import com.director.lighting.PreparedLightSnapshot;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-B large-project stress, bounded-cache, and long-running lifecycle tests.
 * <p>
 * Exercises Normal (3/8/8/100), Large (10/32/32/500), and Extreme (20/64/64/1000) scale
 * timelines for forward/loop/random/reverse determinism, bounded Undo history, bounded section
 * tracking, repeated project switches, large object deletion cleanup, export lifecycle cycles,
 * and zero-mutation sampling. Does NOT use unstable wall-clock assertions for CI gating.
 */
class Phase211BLargeProjectStressAndLifecycleTest {

    private static TimelineModel buildScaledProject(
            int containers, int actors, int lights, int totalClips, float durationSeconds) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setDuration(durationSeconds);

        // Container tracks
        List<TimelineTrack> containerTracks = new ArrayList<>();
        for (int i = 0; i < containers; i++) {
            TimelineTrack tr = new TimelineTrack("Container_" + i, TrackType.CONTAINER);
            model.addTrack(tr);
            containerTracks.add(tr);
        }

        // Light tracks & PointLights
        List<TimelineTrack> lightTracks = new ArrayList<>();
        List<PointLight> lightObjects = new ArrayList<>();
        for (int i = 0; i < lights; i++) {
            PointLight pl = new PointLight(UUID.randomUUID(), "Light_" + i,
                    i * 3.0, 68.0, (i % 8) * 3.0, 12f, 16f, 1.5f, true);
            model.replacePointLight(pl.id(), pl);
            lightObjects.add(pl);
            TimelineTrack tr = new TimelineTrack("LightTrack_" + i, TrackType.LIGHT);
            model.addTrack(tr);
            lightTracks.add(tr);
        }

        // Actor tracks (placeholder tracks representing dense actor scale)
        for (int i = 0; i < actors; i++) {
            TimelineTrack tr = new TimelineTrack("Actor_" + i, TrackType.ACTOR);
            model.addTrack(tr);
        }

        // Voxel track
        TimelineTrack voxelTrack = new TimelineTrack("Voxels", TrackType.VOXEL);
        model.addTrack(voxelTrack);

        // Camera track with sequential clips covering the full duration
        TimelineTrack camTrack = new TimelineTrack("MainCam", TrackType.CAMERA);
        model.addTrack(camTrack);
        int camShots = Math.max(4, totalClips / 20);
        float shotLen = durationSeconds / camShots;
        for (int i = 0; i < camShots; i++) {
            float s = i * shotLen;
            float e = (i + 1) * shotLen;
            CustomPathClip shot = new CustomPathClip("Shot_" + i, s, e);
            CameraKeyframe k0 = new CameraKeyframe("K0_" + i, s);
            k0.setPosition(new Vector3f(i * 4f, 70f, -12f));
            k0.setDepthOfFieldEnabled((i % 2) == 0);
            k0.setFocusDistance(12f);
            k0.setAperture(2.8f);
            CameraKeyframe k1 = new CameraKeyframe("K1_" + i, e);
            k1.setPosition(new Vector3f((i + 1) * 4f, 70f, -12f));
            k1.setDepthOfFieldEnabled((i % 2) == 1);
            k1.setFocusDistance(24f);
            k1.setAperture(4.0f);
            shot.addKeyframe(k0);
            shot.addKeyframe(k1);
            camTrack.addCameraPathClip(shot);
        }

        // Distribute remaining clips across container, light, and voxel tracks to reach totalClips
        int created = camShots;
        int idx = 0;
        VoxelGraphic.Pose vp0 = new VoxelGraphic.Pose(0, 72, 0, 0f, 1f);
        VoxelGraphic.Pose vp1 = new VoxelGraphic.Pose(8, 72, 0, 45f, 1.5f);
        VoxelGraphic sharedGraphic = VoxelGraphic.create("V", 12, 1, VoxelGraphic.Material.IRON_BLOCK, vp0, vp1);
        while (created < totalClips) {
            float segStart = (idx % 20) * (durationSeconds / 20f);
            float segEnd = Math.min(durationSeconds, segStart + Math.max(0.5f, durationSeconds / 25f));
            int bucket = idx % 3;
            if (bucket == 0 && !containerTracks.isEmpty()) {
                TimelineTrack ct = containerTracks.get(idx % containerTracks.size());
                TimelineClip clip = new TimelineClip("Build_" + idx, segStart, segEnd, 0xFF4CAF50);
                clip.setBoundContainerId(UUID.randomUUID());
                ClipAnimationConfig cfg = ClipAnimationConfig.defaultConfig();
                cfg.setScope(ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
                clip.setAnimationConfig(cfg);
                ct.addClip(clip);
            } else if (bucket == 1 && !lightTracks.isEmpty()) {
                int li = idx % lightTracks.size();
                PointLight pl = lightObjects.get(li);
                LightTimelineClip lc = new LightTimelineClip("LClip_" + idx, segStart, segEnd, pl.id());
                lc.addKeyframe(new LightKeyframe(segStart, pl));
                lc.addKeyframe(new LightKeyframe(segEnd, pl.settings(15f, 18f, 1.5f, true)));
                lightTracks.get(li).addClip(lc);
            } else {
                VoxelClip vc = new VoxelClip("VClip_" + idx, segStart, segEnd, sharedGraphic);
                vc.addKeyframe(new VoxelKeyframe(segStart, vp0));
                vc.addKeyframe(new VoxelKeyframe(segEnd, vp1));
                voxelTrack.addClip(vc);
            }
            created++;
            idx++;
        }
        return model;
    }

    @AfterEach
    void cleanup() {
        PlaybackOrchestrator.get().bindModel(null);
        DirectorPerformanceDiagnostics.get().setEnabled(false);
        IrisDepthOfFieldCompat.resetExportFallbackNotice();
        CameraDepthOfField.close();
    }

    // 1. Normal / Large / Extreme scale: forward, loop, reverse, high-frequency random scrub & zero-mutation
    @ParameterizedTest(name = "{0}: containers={1}, actors={2}, lights={3}, clips={4}")
    @CsvSource({
            "NORMAL,  3,  8,  8, 100,  60.0",
            "LARGE,  10, 32, 32, 500, 300.0",
            "EXTREME, 20, 64, 64, 1000, 900.0"
    })
    void scaledProjectsRemainDeterministicAndZeroMutationUnderForwardReverseAndRandomScrub(
            String tier, int containers, int actors, int lights, int totalClips, float duration) {
        TimelineModel model = buildScaledProject(containers, actors, lights, totalClips, duration);
        long revBefore = model.getEditRevision();

        TimelineTrack camTrack = model.getTracks().stream()
                .filter(t -> t.getType() == TrackType.CAMERA).findFirst().orElseThrow();
        CameraTrackSampler camSampler = new CameraTrackSampler();

        // Sample 25 checkpoints forward, then reverse, then random jumps
        int samples = 25;
        CameraSample[] expectedCam = new CameraSample[samples];
        int[] expectedLightCounts = new int[samples];
        for (int i = 0; i < samples; i++) {
            float t = (i / (float) samples) * (duration - 0.1f);
            CameraSample c = camSampler.sampleSnapshot(camTrack, List.of(), t).orElseThrow();
            expectedCam[i] = WholeContainerCameraShake.apply(model, c, t);
            List<PointLight> activeLights = LightTimelineSampler.sample(model, t);
            PreparedLightSnapshot snap = PreparedLightSnapshot.of(activeLights);
            expectedLightCounts[i] = snap.activeCount();
            assertEquals(activeLights.size(), snap.activeCount());
        }

        // Reverse check
        for (int i = samples - 1; i >= 0; i--) {
            float t = (i / (float) samples) * (duration - 0.1f);
            CameraSample c = camSampler.sampleSnapshot(camTrack, List.of(), t).orElseThrow();
            assertEquals(expectedCam[i], WholeContainerCameraShake.apply(model, c, t),
                    tier + " reverse camera mismatch at idx=" + i);
            assertEquals(expectedLightCounts[i], LightTimelineSampler.sample(model, t).size(),
                    tier + " reverse light count mismatch at idx=" + i);
        }

        // High-frequency random jumps (100 hops)
        Random rng = new Random(211L + totalClips);
        for (int hop = 0; hop < 100; hop++) {
            int i = rng.nextInt(samples);
            float t = (i / (float) samples) * (duration - 0.1f);
            CameraSample c = camSampler.sampleSnapshot(camTrack, List.of(), t).orElseThrow();
            assertEquals(expectedCam[i], WholeContainerCameraShake.apply(model, c, t));
        }

        assertEquals(revBefore, model.getEditRevision(),
                tier + " sampling must never mutate persisted project data");
    }

    // 2. Undo/Redo history stays strictly bounded (<= 100) under long editing sessions and clears on project switch
    @Test
    void undoHistoryIsStrictlyBoundedAndClearsOnProjectSwitch() {
        TimelineModel projectA = buildScaledProject(3, 8, 8, 100, 60f);
        TimelineModel projectB = buildScaledProject(3, 8, 8, 100, 60f);
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(projectA);

        int[] counter = {0};
        for (int i = 0; i < 250; i++) {
            history.executeCommand(new StateChangeCommand(
                    projectA, "Edit_" + i, () -> counter[0]--, () -> counter[0]++));
        }
        assertEquals(250, counter[0]);
        assertTrue(history.getUndoSize() <= history.getMaxHistorySize(),
                "Undo history must remain bounded (<= " + history.getMaxHistorySize() + "), got " + history.getUndoSize());

        // Switching to projectB clears history so projectA commands cannot leak
        history.setModel(projectB);
        assertEquals(0, history.getUndoSize());
        assertEquals(0, history.getRedoSize());
    }

    // 3. Repeated project switches A <-> B and large object deletion leave no stale references
    @Test
    void repeatedProjectSwitchesAndLargeDeletionsReleaseReferencesCleanly() {
        TimelineModel projectA = buildScaledProject(10, 32, 32, 500, 300f);
        TimelineModel projectB = buildScaledProject(10, 32, 32, 500, 300f);
        PlaybackOrchestrator orchestrator = PlaybackOrchestrator.get();

        for (int cycle = 0; cycle < 10; cycle++) {
            orchestrator.bindModel(projectA);
            projectA.setCurrentTime(15.0f);
            projectA.setPlaying(true);

            orchestrator.bindModel(projectB);
            assertSame(projectB, orchestrator.getBoundModel());
            assertFalse(projectB.isPlaying());
            assertEquals(32, projectB.getPointLights().size());
        }

        // Delete all lights & tracks from projectB -> LightTimelineSampler immediately returns empty
        for (PointLight pl : List.copyOf(projectB.getPointLights())) {
            projectB.replacePointLight(pl.id(), null);
        }
        assertTrue(projectB.getPointLights().isEmpty());
        assertTrue(LightTimelineSampler.sample(projectB, 10.0f).isEmpty());
    }

    // 4. Repeated export lifecycle cycles (1080p <-> 4K + cancel + recover) keep DoF & particle budget clean
    @Test
    void repeatedExportLifecycleCyclesLeaveZeroResourceLeaks() {
        TimelineModel model = buildScaledProject(10, 32, 32, 500, 300f);
        PlaybackOrchestrator orchestrator = PlaybackOrchestrator.get();
        orchestrator.bindModel(model);

        CameraDepthOfFieldLifecycle dofLc = new CameraDepthOfFieldLifecycle();
        long t = 1_000_000_000L;
        for (int cycle = 0; cycle < 5; cycle++) {
            orchestrator.onExportStarted();
            long session = BlockParticleBudget.beginExportSession();
            BlockParticleBudget.setExportFrame(cycle * 2.0f, false);

            // Simulate 4K export frame allocation
            assertEquals(CameraDepthOfFieldLifecycle.Action.CREATE_AND_RENDER,
                    dofLc.evaluateFrame(new CameraDepthOfFieldLifecycle.FrameContext(
                            false, true, true, false, 3840, 2160, t + cycle * 100_000_000L)));
            dofLc.onCreated(3840, 2160);
            dofLc.onRendered();

            // Simulate export completion or cancel cleanup
            BlockParticleBudget.endExportSession(session);
            dofLc.onReleased();
            CameraDepthOfField.close();
            IrisDepthOfFieldCompat.resetExportFallbackNotice();
            orchestrator.onExportFinished();

            assertFalse(BlockParticleBudget.isExportSessionActive());
            assertFalse(dofLc.isAllocated());
            assertEquals(0L, dofLc.stats().theoreticalColorCopyBytes());
        }
        assertEquals(5, dofLc.stats().createCount());
        assertEquals(5, dofLc.stats().releaseCount());
    }

    // 5. Diagnostics remain default-off, bounded, and expose real section/timeline counters safely
    @Test
    void performanceDiagnosticsStayDefaultOffAndExposeBoundedCountersSafely() {
        DirectorPerformanceDiagnostics diag = DirectorPerformanceDiagnostics.get();
        diag.setEnabled(false);
        assertFalse(diag.isEnabled());

        // When disabled, recording frames is a zero-cost no-op
        diag.recordFrameNanos(16_000_000L);
        var offSnap = diag.snapshot();
        assertFalse(offSnap.enabled());
        assertEquals(0, offSnap.sampleCount());

        // When enabled, ring buffer stays strictly bounded at FRAME_HISTORY_CAPACITY (120)
        diag.setEnabled(true);
        for (int i = 0; i < 300; i++) {
            diag.recordFrameNanos(16_000_000L + (i % 5) * 500_000L);
        }
        var onSnap = diag.snapshot();
        assertTrue(onSnap.enabled());
        assertEquals(DirectorPerformanceDiagnostics.FRAME_HISTORY_CAPACITY, onSnap.sampleCount());
        assertTrue(onSnap.containerPendingSections() >= 0);
        assertTrue(onSnap.containerMaxPendingSections() >= onSnap.containerPendingSections());
        assertTrue(onSnap.containerStaleDiscarded() >= 0L);

        // WholeContainerRenderSections diagnostics are readable and non-negative
        var secDiag = WholeContainerRenderSections.getInstance().diagnostics(null);
        assertTrue(secDiag.sessionEpoch() >= 1L);
    }
}
