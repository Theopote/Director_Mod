package com.director.timeline.playback.camera;

import com.director.export.video.ExportCameraEntryPreflight;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-A.1 Camera Core Architecture & Sampling Consistency Regression Suite.
 *
 * <p>Covers:
 * <ul>
 *   <li>Gap behavior matrix (live play vs export hold)</li>
 *   <li>Stop-playback last-frame retention boundaries (A-02)</li>
 *   <li>Multi-track cuts, same-timestamp priority, and muting</li>
 *   <li>Export preflight vs actual export sampling consistency</li>
 *   <li>Zero side-effect offline queries (A-05)</li>
 *   <li>Project switch cache cleanup (A-06)</li>
 *   <li>Sequential / reverse / repeated / random-time determinism</li>
 *   <li>10 / 100 / 500 multi-track cut benchmark (A-03)</li>
 * </ul>
 */
class Phase29A1CameraCoreAuditTest {

    private final TimelineCameraController controller = TimelineCameraController.getInstance();

    @AfterEach
    void tearDown() {
        controller.onTimelineUiClosed();
        controller.init(null);
        CameraRuntime.getInstance().reset();
    }

    private static CustomPathClip linearCustomClip(String name, float start, float end,
                                                   Vector3f p0, Vector3f p1, float fov) {
        CustomPathClip clip = new CustomPathClip(name, start, end);
        CameraKeyframe k0 = new CameraKeyframe(name + "_0", start);
        k0.setPosition(p0);
        k0.setRotation(new Vector3f(0f, 90f, 0f));
        k0.setFov(fov);
        k0.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);

        CameraKeyframe k1 = new CameraKeyframe(name + "_1", end);
        k1.setPosition(p1);
        k1.setRotation(new Vector3f(0f, 90f, 0f));
        k1.setFov(fov);
        k1.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);

        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        return clip;
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setDuration(duration);
        return m;
    }

    @Test
    void t01_gapBehaviorMatrixBetweenLiveAndExport() {
        TimelineModel model = newModel(15f);
        TimelineTrack cam = new TimelineTrack("Cam1", TrackType.CAMERA);
        cam.addCameraPathClip(linearCustomClip("A", 2f, 5f,
                new Vector3f(0f, 64f, 0f), new Vector3f(10f, 64f, 0f), 65f));
        cam.addCameraPathClip(linearCustomClip("B", 8f, 11f,
                new Vector3f(20f, 64f, 0f), new Vector3f(30f, 64f, 0f), 85f));
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);

        // Live playback matrix
        model.setPlaying(true);

        // Leading gap (0..2s) -> PLAYER
        model.setCurrentTime(1.0f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(), "Leading gap in live play releases to PLAYER");

        // Clip A (2..5s) -> TIMELINE
        model.setCurrentTime(3.5f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(5.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
        assertEquals(65f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-3f);

        // Mid gap (5..8s) -> CameraTrackSampler.sampleGap holds Clip A end
        model.setCurrentTime(6.5f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner(), "Mid gap between clips holds predecessor end");
        assertEquals(10.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);

        // Clip B (8..11s) -> TIMELINE
        model.setCurrentTime(9.5f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(25.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
        assertEquals(85f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-3f);

        // Trailing gap (11..15s) -> holds Clip B's deterministic end frame (never snaps back to leading player view)
        model.setCurrentTime(12.5f);
        controller.updateOwnerAndSample();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner(), "Trailing gap holds last clip end frame");
        assertEquals(30.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
        assertEquals(85f, CameraRuntime.getInstance().getCurrentSample().fov(), 1e-3f);
        model.setPlaying(false);

        // Export coverage matrix: leading, mid, trailing gaps ALL hold deterministically
        CameraSample leadExport = controller.resolveExportSample(1.0f).orElseThrow();
        assertEquals(0.0, leadExport.position().x, 1e-2, "Leading export gap holds Clip A start");
        assertEquals(65f, leadExport.fov(), 1e-3f);

        CameraSample midExport = controller.resolveExportSample(6.5f).orElseThrow();
        assertEquals(10.0, midExport.position().x, 1e-2, "Mid export gap holds Clip A end");

        CameraSample trailExport = controller.resolveExportSample(12.5f).orElseThrow();
        assertEquals(30.0, trailExport.position().x, 1e-2, "Trailing export gap holds Clip B end");
        assertEquals(85f, trailExport.fov(), 1e-3f);
    }

    @Test
    void t02_stopPlaybackRetentionBoundaries() {
        TimelineModel model = newModel(15f);
        TimelineTrack cam = new TimelineTrack("Cam1", TrackType.CAMERA);
        CustomPathClip clip = linearCustomClip("ShotA", 0f, 5f,
                new Vector3f(0f, 64f, 0f), new Vector3f(10f, 64f, 0f), 70f);
        cam.addCameraPathClip(clip);
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);

        // Case 1: Stop right on clip end (5.0s) -> retains last live frame
        model.setPlaying(true);
        model.setCurrentTime(4.95f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        model.setCurrentTime(5.0f);
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner(), "Stopping right at clip end must retain frame");

        // Case 2: Stop when clip is disabled -> MUST NOT retain stale frame (A-02)
        model.setPlaying(true);
        model.setCurrentTime(2.5f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        clip.setEnabled(false);
        controller.onKeyframeChanged();
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(),
                "Disabled clip must NOT retain stale fallbackLiveSample");
        clip.setEnabled(true);
        controller.onKeyframeChanged();

        // Case 3: Stop when track is muted -> MUST NOT retain stale frame (A-02)
        model.setPlaying(true);
        model.setCurrentTime(2.5f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        cam.setMuted(true);
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(),
                "Muted camera track must NOT retain stale fallbackLiveSample");
        cam.setMuted(false);

        // Case 4: Stop far into trailing gap (10.0s) -> holds Clip A's deterministic end pose (x=10), not stale mid-clip frame (x=5)
        model.setPlaying(true);
        model.setCurrentTime(2.5f);
        controller.startPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(5.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
        model.setCurrentTime(10.0f);
        model.setPlaying(false);
        controller.stopPlayback();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner(),
                "Trailing gap holds deterministic last clip end pose until user takes over");
        assertEquals(10.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2,
                "Trailing gap must hold exact clip end (x=10), never stale 2.5s sample (x=5)");
    }

    @Test
    void t03_multiTrackCutsSameTimestampPriorityAndMute() {
        TimelineModel model = newModel(12f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(linearCustomClip("A", 0f, 12f,
                new Vector3f(10f, 64f, 0f), new Vector3f(10f, 64f, 0f), 60f));
        camA.setCameraCutTimes(java.util.List.of(5.0f));

        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        camB.addCameraPathClip(linearCustomClip("B", 0f, 12f,
                new Vector3f(50f, 64f, 0f), new Vector3f(50f, 64f, 0f), 90f));
        camB.setCameraCutTimes(java.util.List.of(5.0f));

        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);
        controller.setActiveCameraTrack(camA);

        // Same timestamp 5.0s: uppermost track (camA) deterministically wins
        CameraSample atCut = controller.sampleSnapshot(6.0f).orElseThrow();
        assertEquals(10.0, atCut.position().x, 1e-3);
        assertEquals(60f, atCut.fov(), 1e-3f);

        // Muting camA hands the cut at 5.0s cleanly to camB
        camA.setMuted(true);
        CameraSample mutedCut = controller.sampleSnapshot(6.0f).orElseThrow();
        assertEquals(50.0, mutedCut.position().x, 1e-3);
        assertEquals(90f, mutedCut.fov(), 1e-3f);

        // Removing active track camA cleanly falls back to camB without NPE
        camA.setMuted(false);
        model.removeTrack(camA);
        CameraSample afterRemove = controller.sampleSnapshot(6.0f).orElseThrow();
        assertEquals(50.0, afterRemove.position().x, 1e-3);
    }

    @Test
    void t04_exportPreflightMatchesApplySampleForExport() {
        TimelineModel model = newModel(10f);
        TimelineTrack cam = new TimelineTrack("Cam1", TrackType.CAMERA);
        cam.addCameraPathClip(linearCustomClip("A", 1f, 4f,
                new Vector3f(0f, 64f, 0f), new Vector3f(6f, 64f, 0f), 55f));
        cam.addCameraPathClip(linearCustomClip("B", 6f, 9f,
                new Vector3f(12f, 64f, 0f), new Vector3f(18f, 64f, 0f), 100f));
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);

        assertTrue(ExportCameraEntryPreflight.blockingIssue(cam, 0f, 10f, 30).isEmpty());

        float[] probes = {0f, 0.5f, 1f, 2.5f, 4f, 5f, 6f, 7.5f, 9f, 10f};
        for (float t : probes) {
            CameraSample preflightSample = controller.resolveExportSample(t).orElseThrow();
            controller.applySampleForExport(t);
            CameraSample applied = CameraRuntime.getInstance().getCurrentSample();
            assertEquals(preflightSample.position().x, applied.position().x, 1e-3, "pos.x mismatch @" + t);
            assertEquals(preflightSample.position().y, applied.position().y, 1e-3, "pos.y mismatch @" + t);
            assertEquals(preflightSample.position().z, applied.position().z, 1e-3, "pos.z mismatch @" + t);
            assertEquals(preflightSample.yaw(), applied.yaw(), 1e-3f, "yaw mismatch @" + t);
            assertEquals(preflightSample.pitch(), applied.pitch(), 1e-3f, "pitch mismatch @" + t);
            assertEquals(preflightSample.fov(), applied.fov(), 1e-3f, "fov mismatch @" + t);
        }
    }

    @Test
    void t05_offlineQueriesDoNotPolluteLivePlaybackState() {
        TimelineModel model = newModel(10f);
        TimelineTrack cam = new TimelineTrack("Cam1", TrackType.CAMERA);
        cam.addCameraPathClip(linearCustomClip("A", 0f, 10f,
                new Vector3f(0f, 64f, 0f), new Vector3f(100f, 64f, 0f), 70f));
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);

        model.setPlaying(true);
        model.setCurrentTime(2.0f);
        controller.startPlayback();

        boolean allowRuntimeBefore = controller.sampler().allowsRuntimeSeed();
        CameraSample liveBefore = CameraRuntime.getInstance().getCurrentSample();
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(20.0, liveBefore.position().x, 1e-2);

        // Offline queries at distant time must NOT alter live runtime or sampler flags (A-05)
        CameraSample snap = controller.sampleSnapshot(8.0f).orElseThrow();
        CameraSample exp = controller.resolveExportSample(9.0f).orElseThrow();
        assertEquals(80.0, snap.position().x, 1e-2);
        assertEquals(90.0, exp.position().x, 1e-2);

        assertEquals(allowRuntimeBefore, controller.sampler().allowsRuntimeSeed(),
                "resolveExportSample must not mutate sampler.allowRuntimeSeed");
        assertEquals(liveBefore.position().x, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-4,
                "Offline queries must not mutate live CameraRuntime sample");
    }

    @Test
    void t06_projectSwitchClearsCutAndSeedCaches() {
        TimelineModel projectA = newModel(10f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        camA.addCameraPathClip(linearCustomClip("A", 0f, 10f,
                new Vector3f(100f, 64f, 0f), new Vector3f(100f, 64f, 0f), 50f));
        camA.setCameraCutTimes(java.util.List.of(2.0f));
        projectA.addTrack(camA);

        controller.init(projectA);
        controller.setActiveCameraTrack(camA);
        controller.previewAt(3.0f);
        assertTrue(CameraRuntime.getInstance().isTimelineOwner());
        assertEquals(100.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-3);

        // Switch to empty Project B
        TimelineModel projectB = newModel(10f);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        camB.addCameraPathClip(linearCustomClip("B", 0f, 10f,
                new Vector3f(-25f, 70f, 0f), new Vector3f(-25f, 70f, 0f), 95f));
        projectB.addTrack(camB);

        controller.init(projectB);
        assertTrue(CameraRuntime.getInstance().isPlayerOwner(), "Switching project must release previous ownership");
        controller.setActiveCameraTrack(camB);
        CameraSample bSample = controller.sampleSnapshot(3.0f).orElseThrow();
        assertEquals(-25.0, bSample.position().x, 1e-3);
        assertEquals(95f, bSample.fov(), 1e-3f);
    }

    @Test
    void t07_deterministicSequentialReverseAndRandomSampling() {
        TimelineModel model = newModel(12f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        cam.addCameraPathClip(linearCustomClip("Custom", 0f, 4f,
                new Vector3f(0f, 64f, 0f), new Vector3f(4f, 64f, 0f), 60f));

        DollyPathClip dolly = new DollyPathClip("Dolly", 4f, 8f);
        dolly.setDistance(8f);
        dolly.setAlignStartToCurrentPosition(true);
        dolly.setFovOverride(80f);
        cam.addCameraPathClip(dolly);

        CranePathClip crane = new CranePathClip("Crane", 8f, 12f);
        crane.setHeightDelta(6f);
        crane.setAlignStartToCurrentPosition(true);
        crane.setFovOverride(100f);
        cam.addCameraPathClip(crane);

        model.addTrack(cam);
        controller.init(model);
        controller.setActiveCameraTrack(cam);

        float[] times = new float[24];
        CameraSample[] forward = new CameraSample[times.length];
        for (int i = 0; i < times.length; i++) {
            times[i] = i * 0.5f;
            forward[i] = controller.sampleSnapshot(times[i]).orElseThrow();
        }
        // Reverse order
        for (int i = times.length - 1; i >= 0; i--) {
            CameraSample rev = controller.sampleSnapshot(times[i]).orElseThrow();
            assertEquals(forward[i].position().x, rev.position().x, 1e-3, "rev x @" + times[i]);
            assertEquals(forward[i].position().y, rev.position().y, 1e-3, "rev y @" + times[i]);
            assertEquals(forward[i].position().z, rev.position().z, 1e-3, "rev z @" + times[i]);
            assertEquals(forward[i].fov(), rev.fov(), 1e-3f, "rev fov @" + times[i]);
        }
        // Seeded random order
        Random rng = new Random(20260209L);
        for (int k = 0; k < 50; k++) {
            int idx = rng.nextInt(times.length);
            CameraSample rnd = controller.sampleSnapshot(times[idx]).orElseThrow();
            assertEquals(forward[idx].position().x, rnd.position().x, 1e-3);
            assertEquals(forward[idx].position().y, rnd.position().y, 1e-3);
            assertEquals(forward[idx].fov(), rnd.fov(), 1e-3f);
        }
    }

    @Test
    void t08_multiTrackCutBenchmark10_100_500() {
        int[] cutCounts = {10, 100, 500};
        for (int cuts : cutCounts) {
            float totalDuration = cuts + 2f;
            TimelineModel model = newModel(totalDuration);
            TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
            TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
            camA.addCameraPathClip(linearCustomClip("A", 0f, totalDuration,
                    new Vector3f(0f, 64f, 0f), new Vector3f(10f, 64f, 0f), 60f));
            camB.addCameraPathClip(linearCustomClip("B", 0f, totalDuration,
                    new Vector3f(20f, 64f, 0f), new Vector3f(30f, 64f, 0f), 90f));
            java.util.List<Float> cutsA = new java.util.ArrayList<>();
            java.util.List<Float> cutsB = new java.util.ArrayList<>();
            for (int i = 0; i < cuts; i++) {
                float cutTime = i + 0.5f;
                if ((i & 1) == 0) cutsA.add(cutTime);
                else cutsB.add(cutTime);
            }
            camA.setCameraCutTimes(cutsA);
            camB.setCameraCutTimes(cutsB);
            model.addTrack(camA);
            model.addTrack(camB);

            controller.init(model);
            controller.setActiveCameraTrack(camA);

            float tailTime = cuts - 0.25f;
            long coldStart = System.nanoTime();
            CameraSample tailSample = controller.sampleSnapshot(tailTime).orElseThrow();
            long coldNs = System.nanoTime() - coldStart;

            // Warm playback sampling across 60 frames inside the final cut
            model.setPlaying(true);
            model.setCurrentTime(tailTime);
            controller.startPlayback();
            long warmStart = System.nanoTime();
            for (int f = 0; f < 60; f++) {
                model.setCurrentTime(tailTime + f * 0.002f);
                controller.updateOwnerAndSample();
            }
            long warmNs = System.nanoTime() - warmStart;
            model.setPlaying(false);

            double coldMs = coldNs / 1_000_000.0;
            double warmPerFrameMs = (warmNs / 60.0) / 1_000_000.0;
            System.out.printf(java.util.Locale.ROOT,
                    "[Phase29A1Benchmark] cuts=%d | coldTailResolve=%.3f ms | warmPerFrame=%.4f ms | tailFov=%.1f%n",
                    cuts, coldMs, warmPerFrameMs, tailSample.fov());

            assertTrue(Double.isFinite(tailSample.position().lengthSquared()));
            assertTrue(warmPerFrameMs < 5.0, "Warm per-frame sampling must stay well under 5 ms");
        }
    }
}
