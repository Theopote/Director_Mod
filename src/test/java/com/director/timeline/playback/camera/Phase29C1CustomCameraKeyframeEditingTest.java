package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.AddCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.BatchMoveKeyframeTimesCommand;
import com.director.ui.timeline.commands.MoveCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.RemoveCameraPathKeyframeCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.interaction.TimelineKeyframeMoves;
import com.director.ui.timeline.ui.CameraGraphEditor;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-C.1 — 自定义路径与关键帧编辑专项自动化回归测试。
 */
class Phase29C1CustomCameraKeyframeEditingTest {

    private final TimelineCameraController controller = TimelineCameraController.getInstance();

    @AfterEach
    void tearDown() {
        controller.init(null);
        CameraRuntime.getInstance().reset();
        CameraRuntime.getInstance().updateCurrentSample(CameraSample.EMPTY);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(duration);
        return model;
    }

    private static CameraKeyframe kf(String name, float time, float x, float y, float z,
                                     float yaw, float pitch, float roll, float fov) {
        CameraKeyframe k = new CameraKeyframe(name, time);
        k.setPosition(new Vector3f(x, y, z));
        k.setRotation(new Vector3f(pitch, yaw, roll)); // Vector3f(pitch, yaw, roll) per TimelineCameraPathManager.toSample
        k.setFov(fov);
        return k;
    }

    @Test
    void t01_createAndOwnershipBoundsAndNonFiniteGuard() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 2f, 10f);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        TimelineCommandHistory history = new TimelineCommandHistory();
        CameraKeyframe kStart = kf("Start", 2f, 0, 5, 0, 0, 0, 0, 70);
        CameraKeyframe kMid = kf("Mid", 6f, 10, 5, 0, 45, 0, 0, 60);
        CameraKeyframe kEnd = kf("End", 10f, 20, 5, 0, 90, 0, 0, 50);

        history.executeCommand(new AddCameraPathKeyframeCommand(model, clip, kStart));
        history.executeCommand(new AddCameraPathKeyframeCommand(model, clip, kMid));
        history.executeCommand(new AddCameraPathKeyframeCommand(model, clip, kEnd));
        assertEquals(3, clip.getKeyframes().size());
        assertSame(clip, camA.findCustomPathClipForKeyframe(kMid));

        // Out-of-range and non-finite keyframes are rejected
        CameraKeyframe kOut = kf("Out", 12f, 0, 0, 0, 0, 0, 0, 70);
        CameraKeyframe kNan = kf("NaN", Float.NaN, 0, 0, 0, 0, 0, 0, 70);
        history.executeCommand(new AddCameraPathKeyframeCommand(model, clip, kOut));
        history.executeCommand(new AddCameraPathKeyframeCommand(model, clip, kNan));
        assertEquals(3, clip.getKeyframes().size());
        assertFalse(clip.containsKeyframe(kOut));
        assertFalse(clip.containsKeyframe(kNan));
    }

    @Test
    void t02_duplicateTimestampHandledConsistently() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 0f, 10f);
        CameraKeyframe k1 = kf("K1", 2f, 0, 5, 0, 0, 0, 0, 70);
        CameraKeyframe k2 = kf("K2", 5f, 10, 5, 0, 0, 0, 0, 70);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        TimelineCommandHistory history = new TimelineCommandHistory();
        // Moving k2 onto k1's exact timestamp must NOT overwrite k1 (NO_CHANGE)
        history.executeCommand(new MoveCameraPathKeyframeCommand(model, clip, k2, 5f, 2f));
        assertEquals(5f, k2.getTime(), 1e-4f);
        assertEquals(2, clip.getKeyframes().size());
        assertFalse(history.canUndo());
    }

    @Test
    void t03_singleAndBatchKeyframeMovePreservesRelativeSpacing() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 0f, 12f);
        CameraKeyframe k1 = kf("K1", 2f, 0, 5, 0, 0, 0, 0, 70);
        CameraKeyframe k2 = kf("K2", 5f, 10, 5, 0, 0, 0, 0, 70);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        TimelineCommandHistory history = new TimelineCommandHistory();
        // Single move to exact clip start boundary (0f) is valid
        history.executeCommand(new MoveCameraPathKeyframeCommand(model, clip, k1, 2f, 0f));
        assertEquals(0f, k1.getTime(), 1e-4f);

        // Batch move both keyframes by +3s -> relative spacing (5s) preserved in 1 Undo step
        var moves = List.of(
                new TimelineKeyframeMoves.Move(TimelineKeyframeMoves.Kind.CAMERA_PATH, camA, null, clip, k1, 0f, 3f),
                new TimelineKeyframeMoves.Move(TimelineKeyframeMoves.Kind.CAMERA_PATH, camA, null, clip, k2, 5f, 8f));
        history.executeCommand(new BatchMoveKeyframeTimesCommand(model, moves, 3f));
        assertEquals(3f, k1.getTime(), 1e-4f);
        assertEquals(8f, k2.getTime(), 1e-4f);
        assertEquals(5f, k2.getTime() - k1.getTime(), 1e-4f);

        history.undo();
        assertEquals(0f, k1.getTime(), 1e-4f);
        assertEquals(5f, k2.getTime(), 1e-4f);
    }

    @Test
    void t04_invalidOperationsProduceZeroUndoAndZeroDirty() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 2f, 10f);
        CameraKeyframe k1 = kf("K1", 4f, 0, 5, 0, 0, 0, 0, 70);
        clip.addKeyframe(k1);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        AtomicInteger changes = new AtomicInteger();
        model.addModelChangeListener(r -> changes.incrementAndGet());
        TimelineCommandHistory history = new TimelineCommandHistory();

        // Out-of-bounds move, NaN move, and no-op move must produce 0 Undo and 0 model changes
        history.executeCommand(new MoveCameraPathKeyframeCommand(model, clip, k1, 4f, 12f));
        history.executeCommand(new MoveCameraPathKeyframeCommand(model, clip, k1, 4f, Float.NaN));
        history.executeCommand(new MoveCameraPathKeyframeCommand(model, clip, k1, 4f, 4f));
        assertEquals(4f, k1.getTime(), 1e-4f);
        assertFalse(history.canUndo());
        assertEquals(0, changes.get());
    }

    @Test
    void t05_lockedTrackRejectsAddMoveBatchMoveAndRemove() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 0f, 10f);
        CameraKeyframe k1 = kf("K1", 2f, 0, 5, 0, 0, 0, 0, 70);
        clip.addKeyframe(k1);
        camA.addCameraPathClip(clip);
        camA.setLocked(true);
        model.addTrack(camA);
        controller.init(model);

        TimelineCommandHistory history = new TimelineCommandHistory();
        CameraKeyframe k2 = kf("K2", 5f, 10, 5, 0, 0, 0, 0, 70);
        history.executeCommand(new AddCameraPathKeyframeCommand(model, clip, k2));
        history.executeCommand(new MoveCameraPathKeyframeCommand(model, clip, k1, 2f, 6f));
        history.executeCommand(new BatchMoveKeyframeTimesCommand(model,
                List.of(new TimelineKeyframeMoves.Move(TimelineKeyframeMoves.Kind.CAMERA_PATH, camA, null, clip, k1, 2f, 6f)), 4f));
        history.executeCommand(new RemoveCameraPathKeyframeCommand(model, clip, k1));

        assertEquals(1, clip.getKeyframes().size());
        assertEquals(2f, k1.getTime(), 1e-4f);
        assertFalse(history.canUndo());
    }

    @Test
    void t06_deleteCopyIndependenceAndUndoRedo() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 0f, 10f);
        CameraKeyframe k1 = kf("K1", 1f, 0, 5, 0, 10, 0, 0, 70);
        CameraKeyframe k2 = kf("K2", 8f, 20, 5, 0, 50, 0, 0, 55);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        // Copy clip -> independent keyframe UUIDs and isolated mutations
        CustomPathClip copy = assertInstanceOf(CustomPathClip.class, clip.copy());
        assertEquals(2, copy.getKeyframes().size());
        assertNotEquals(k1.getId(), copy.getKeyframes().getFirst().getId());
        copy.getKeyframes().getFirst().setFov(110f);
        assertEquals(70f, k1.getFov(), 1e-4f);

        // Delete all keyframes + Undo/Redo
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.executeCommand(new RemoveCameraPathKeyframeCommand(model, clip, k1));
        history.executeCommand(new RemoveCameraPathKeyframeCommand(model, clip, k2));
        assertTrue(clip.getKeyframes().isEmpty());

        history.undo();
        history.undo();
        assertEquals(2, clip.getKeyframes().size());
        assertTrue(clip.containsKeyframe(k1));
        assertTrue(clip.containsKeyframe(k2));

        history.redo();
        assertEquals(1, clip.getKeyframes().size());
    }

    @Test
    void t07_singleKeyframeEndpointsAndTinyIntervalSampling() {
        TimelineCameraPathManager mgr = new TimelineCameraPathManager();
        CameraKeyframe solo = kf("Solo", 3f, 5, 10, 15, 30, 5, 0, 65);
        mgr.setKeyframes(List.of(solo));

        // Single keyframe holds steady before, at, and after its timestamp
        assertEquals(5.0, mgr.sample(0f).orElseThrow().position().x, 1e-4);
        assertEquals(5.0, mgr.sample(3f).orElseThrow().position().x, 1e-4);
        assertEquals(5.0, mgr.sample(9f).orElseThrow().position().x, 1e-4);

        // Tiny interval (1e-5s) and coincident positions produce finite samples without NaN
        CameraKeyframe kA = kf("A", 2.0f, 10, 5, 10, 0, 0, 0, 70);
        CameraKeyframe kB = kf("B", 2.00001f, 10, 5, 10, 90, 0, 0, 50);
        mgr.setKeyframes(List.of(kA, kB));
        CameraSample s = mgr.sample(2.000005f).orElseThrow();
        assertTrue(Double.isFinite(s.position().lengthSquared()));
        assertTrue(Float.isFinite(s.yaw()) && Float.isFinite(s.pitch()) && Float.isFinite(s.fov()));
    }

    @Test
    void t08_rotationWrapAcrossPlusMinus180AndRollContinuity() {
        TimelineCameraPathManager mgr = new TimelineCameraPathManager();
        CameraKeyframe k0 = kf("K0", 0f, 0, 5, 0, 170f, 0f, 170f, 70f);
        k0.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k1 = kf("K1", 2f, 10, 5, 0, -170f, 0f, -170f, 70f);
        mgr.setKeyframes(List.of(k0, k1));

        // Midpoint between +170° and -170° must cross ±180° (shortest arc = 180°), NOT 0°!
        CameraSample mid = mgr.sample(1f).orElseThrow();
        assertTrue(Math.abs(Math.abs(mid.yaw()) - 180f) < 1.5f,
                "Expected yaw near ±180°, got " + mid.yaw());
        assertTrue(Math.abs(Math.abs(mid.roll()) - 180f) < 1.5f,
                "Expected roll near ±180°, got " + mid.roll());
    }

    @Test
    void t09_interpolationModesHoldStepAndDegenerateBezier() {
        TimelineCameraPathManager mgr = new TimelineCameraPathManager();
        CameraKeyframe kHold = kf("Hold", 0f, 0, 5, 0, 0, 0, 0, 70);
        kHold.setKeyType(CameraKeyframe.KeyType.HOLD);
        CameraKeyframe kLin = kf("Lin", 2f, 10, 5, 0, 0, 0, 0, 60);
        kLin.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe kBez = kf("Bez", 4f, 20, 5, 0, 0, 0, 0, 50);
        kBez.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        kBez.setBezierOutHandle(new Vector3f(0, 0, 0)); // degenerate zero handle
        kBez.setFocusDistance(Float.NaN);
        CameraKeyframe kEnd = kf("End", 6f, 30, 5, 0, 0, 0, 0, 80);
        mgr.setKeyframes(List.of(kHold, kLin, kBez, kEnd));

        // HOLD stays at kHold until t=2f
        assertEquals(0.0, mgr.sample(1.9f).orElseThrow().position().x, 1e-4);
        // LINEAR at midpoint t=3f -> x=15
        assertEquals(15.0, mgr.sample(3.0f).orElseThrow().position().x, 1e-3);
        // Degenerate BEZIER + NaN focusDistance produces finite safe values
        CameraSample bezSample = mgr.sample(5.0f).orElseThrow();
        assertTrue(Double.isFinite(bezSample.position().lengthSquared()));
        assertTrue(Float.isFinite(bezSample.focusDistance()) && bezSample.focusDistance() >= 0f);
        assertTrue(Float.isFinite(bezSample.aperture()) && bezSample.aperture() >= 0.01f);
    }

    @Test
    void t10_graphEditorResolvesSelectedInactiveTrackWithoutChangingActive() {
        TimelineModel model = newModel(15f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        CustomPathClip clipB = new CustomPathClip("ShotB", 0f, 8f);
        CameraKeyframe kfB = kf("KB", 2f, 50, 10, 0, 0, 0, 0, 60);
        clipB.addKeyframe(kfB);
        camB.addCameraPathClip(clipB);
        model.addTrack(camA);
        model.addTrack(camB);
        controller.init(model);

        assertSame(camA, controller.getActiveCameraTrack());
        assertSame(camA, CameraGraphEditor.resolveTargetTrack(model));

        // Selecting inactive keyframe -> GraphEditor targets CamB while active output stays CamA
        model.selectItem(kfB, false);
        assertSame(camB, CameraGraphEditor.resolveTargetTrack(model));
        assertSame(camA, controller.getActiveCameraTrack());
    }

    @Test
    void t11_editingKeyframeInvalidatesSamplingCacheImmediately() {
        TimelineModel model = newModel(10f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 0f, 10f);
        CameraKeyframe k0 = kf("K0", 0f, 0, 5, 0, 0, 0, 0, 70);
        CameraKeyframe k1 = kf("K1", 10f, 20, 5, 0, 0, 0, 0, 70);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        assertEquals(10.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-2);
        k1.setPosition(new Vector3f(60, 5, 0));
        controller.onKeyframeChanged();
        assertEquals(30.0, controller.sampleSnapshot(5f).orElseThrow().position().x, 1e-2);
    }

    @Test
    void t12_persistenceSaveAndReloadPreservesAllCustomKeyframes(@TempDir Path tempDir) {
        TimelineModel model = newModel(12f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("ShotPersist", 1f, 11f);
        CameraKeyframe k0 = kf("K0", 1f, 0, 5, 0, 15, -10, 5, 65);
        k0.setSegmentPathType(CameraKeyframe.SegmentPathType.BEZIER);
        k0.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        k0.setBezierOutHandle(new Vector3f(2, 1, 0));
        CameraKeyframe k1 = kf("K1", 11f, 30, 15, -10, 120, 5, -5, 45);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);

        Path file = tempDir.resolve("custom_c1.json");
        assertTrue(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));

        TimelineModel reloaded = newModel(12f);
        assertNotNull(TimelineModelPersistence.loadFromFile(reloaded, reloaded.getViewportState(), file));
        CustomPathClip loadedClip = assertInstanceOf(CustomPathClip.class,
                reloaded.getTrackAt(0).getCameraPathClips().getFirst());
        assertEquals(2, loadedClip.getKeyframes().size());
        CameraKeyframe r0 = loadedClip.getKeyframes().get(0);
        CameraKeyframe r1 = loadedClip.getKeyframes().get(1);
        assertEquals(CameraKeyframe.SegmentPathType.BEZIER, r0.getSegmentPathType());
        assertEquals(CameraKeyframe.KeyType.MANUAL_BEZIER, r0.getKeyType());
        assertEquals(65f, r0.getFov(), 1e-3f);
        assertEquals(45f, r1.getFov(), 1e-3f);
    }

    @Test
    void t13_fiveKeyframePathConsistencyAcrossAllEntriesAndPerfBaseline() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("FiveKeyShot", 0f, 16f);

        CameraKeyframe k0 = kf("K0", 0f, 0, 5, 0, 0, 0, 0, 70);
        k0.setSegmentPathType(CameraKeyframe.SegmentPathType.LINEAR);
        CameraKeyframe k1 = kf("K1", 3f, 12, 8, 4, 45, -5, 2, 60);
        k1.setSegmentPathType(CameraKeyframe.SegmentPathType.CATMULL_ROM);
        CameraKeyframe k2 = kf("K2", 8f, 24, 14, -6, 130, 10, -4, 48);
        k2.setSegmentPathType(CameraKeyframe.SegmentPathType.BEZIER);
        CameraKeyframe k3 = kf("K3", 12f, 18, 9, -18, -160, -8, 0, 82);
        k3.setKeyType(CameraKeyframe.KeyType.HOLD);
        CameraKeyframe k4 = kf("K4", 16f, 4, 6, -24, -90, 0, 0, 70);

        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        clip.addKeyframe(k3);
        clip.addKeyframe(k4);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        float[] probes = {0f, 1.5f, 5.5f, 10f, 14f, 15.9f};
        // Forward, reverse, pause preview, Program Preview, and offline export must match identically
        for (float t : probes) {
            CameraSample liveForward = controller.sampleSnapshot(t).orElseThrow();
            CameraSample program = controller.resolveExportSample(t).orElseThrow();
            controller.applySampleForExport(t);
            CameraSample exported = CameraRuntime.getInstance().getCurrentSample();
            assertEquals(liveForward.position().x, program.position().x, 1e-3);
            assertEquals(liveForward.position().y, program.position().y, 1e-3);
            assertEquals(liveForward.position().z, program.position().z, 1e-3);
            assertEquals(liveForward.yaw(), program.yaw(), 1e-2f);
            assertEquals(liveForward.fov(), program.fov(), 1e-3f);
            assertEquals(program.position(), exported.position());
            assertEquals(program.fov(), exported.fov(), 1e-3f);
        }
        // Reverse order check
        for (int i = probes.length - 1; i >= 0; i--) {
            float t = probes[i];
            CameraSample rev = controller.sampleSnapshot(t).orElseThrow();
            CameraSample exp = controller.resolveExportSample(t).orElseThrow();
            assertEquals(exp.position(), rev.position());
            assertEquals(exp.fov(), rev.fov(), 1e-3f);
        }

        // Reproducible headless sampling micro-baseline (1,000 samples)
        long startNs = System.nanoTime();
        for (int i = 0; i < 1000; i++) {
            float t = (i % 160) * 0.1f;
            assertTrue(controller.sampleSnapshot(t).isPresent());
        }
        double avgMs = (System.nanoTime() - startNs) / 1_000_000.0 / 1000.0;
        System.out.printf("[Phase29C1] 5-keyframe Custom path 1000-sample avg = %.5f ms/sample%n", avgMs);
        assertTrue(avgMs < 2.0, "Sampling regressed unexpectedly: " + avgMs + " ms");
    }

    @Test
    void t14_graphSamplerIsolatesClipsRespectsFovOverrideAndLiveDragPreview() {
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip1 = new CustomPathClip("Shot1", 0f, 4f);
        CameraKeyframe c1k0 = kf("C1K0", 0f, 0, 5, 0, 0, 0, 0, 70);
        CameraKeyframe c1k1 = kf("C1K1", 4f, 10, 5, 0, 0, 0, 0, 70);
        clip1.addKeyframe(c1k0);
        clip1.addKeyframe(c1k1);
        clip1.setFovOverride(42f);

        CustomPathClip clip2 = new CustomPathClip("Shot2", 8f, 12f);
        CameraKeyframe c2k0 = kf("C2K0", 8f, 50, 15, 0, 0, 0, 0, 85);
        CameraKeyframe c2k1 = kf("C2K1", 12f, 60, 15, 0, 0, 0, 0, 85);
        clip2.addKeyframe(c2k0);
        clip2.addKeyframe(c2k1);

        camA.addCameraPathClip(clip1);
        camA.addCameraPathClip(clip2);

        // No cross-clip curve in the [4, 8] gap; clip1 respects fovOverride=42°
        var sampler = new com.director.ui.timeline.ui.CameraGraphEditor.GraphSampler(camA, null);
        assertTrue(sampler.hasActiveCurveAt(2f));
        assertFalse(sampler.hasActiveCurveAt(6f), "Gap between CustomPathClips must NOT draw a fake curve");
        assertTrue(sampler.hasActiveCurveAt(10f));
        assertEquals(42f, sampler.sample(2f).orElseThrow().fov(), 1e-3f);
        assertEquals(85f, sampler.sample(10f).orElseThrow().fov(), 1e-3f);

        // Live drag preview override deforms curve without mutating original keyframe
        CameraKeyframe dragged = c1k1.copy();
        dragged.setPosition(new Vector3f(40, 5, 0));
        var previewSampler = new com.director.ui.timeline.ui.CameraGraphEditor.GraphSampler(
                camA, java.util.Map.of(c1k1, dragged));
        assertEquals(20.0, previewSampler.sample(2f).orElseThrow().position().x, 1e-2);
        assertEquals(10.0, c1k1.getPosition().x, 1e-4, "Original keyframe must stay untouched during preview drag");
    }

    @Test
    void t15_graphEditorBatchDeleteIsSingleAtomicUndoStep() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("Shot1", 0f, 10f);
        CameraKeyframe k0 = kf("K0", 1f, 0, 5, 0, 0, 0, 0, 70);
        CameraKeyframe k1 = kf("K1", 5f, 10, 5, 0, 0, 0, 0, 70);
        CameraKeyframe k2 = kf("K2", 9f, 20, 5, 0, 0, 0, 0, 70);
        clip.addKeyframe(k0);
        clip.addKeyframe(k1);
        clip.addKeyframe(k2);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        controller.init(model);

        TimelineCommandHistory history = new TimelineCommandHistory();
        com.director.ui.timeline.ui.CameraGraphEditor.removeBatch(history, model, camA, List.of(k0, k1, k2));
        assertTrue(clip.getKeyframes().isEmpty());

        // Single Undo restores all 3 keyframes atomically
        assertTrue(history.canUndo());
        history.undo();
        assertEquals(3, clip.getKeyframes().size());
        assertFalse(history.canUndo(), "Batch delete must only create 1 Undo entry");
    }
}
