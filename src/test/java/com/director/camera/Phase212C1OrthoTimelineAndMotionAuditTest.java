package com.director.camera;

import com.director.client.renderer.CameraPathRenderer;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraProjectionMode;
import com.director.timeline.model.camera.path.OrthoPathClip;
import com.director.timeline.model.camera.path.OrthoViewPreset;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.camera.CameraSample;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.timeline.playback.camera.TimelineCameraPathManager;
import com.director.ui.camera.path.CameraPathEditController;
import com.director.ui.timeline.commands.BatchDeleteSelectionCommand;
import com.director.ui.timeline.commands.MovePathClipCommand;
import com.director.ui.timeline.commands.ResizePathClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.state.ClipboardManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.12-C.1: Orthographic Camera Timeline, Keyframe & Motion Correctness Audit tests.
 */
class Phase212C1OrthoTimelineAndMotionAuditTest {

    private static TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        return model;
    }

    @Test
    void noSingleAndMultiKeyframeSamplingAndBoundaries() {
        OrthoPathClip clip = new OrthoPathClip("Ortho", 0f, 10f);
        clip.setTargetCenter(new Vec3d(5, 70, -10));
        clip.setYaw(45f);
        clip.setPitch(35.264f);
        clip.setOrthoHalfHeight(20f);

        // 1. No keyframes -> base properties
        OrthoPathClip.SampledState s0 = clip.sampleState(3.5f);
        assertEquals(new Vec3d(5, 70, -10), s0.targetCenter());
        assertEquals(20f, s0.orthoHalfHeight(), 1e-4f);
        assertEquals(45f, s0.yaw(), 1e-4f);

        // 2. Single keyframe -> constant across clip
        clip.upsertKeyframeFromState(4.0f, new Vec3d(12, 80, 6), 90f, 45f, 28f, false, 0.1f, 1000f);
        assertEquals(new Vec3d(12, 80, 6), clip.sampleState(0.0f).targetCenter());
        assertEquals(new Vec3d(12, 80, 6), clip.sampleState(9.9f).targetCenter());
        assertEquals(28f, clip.sampleState(7.0f).orthoHalfHeight(), 1e-4f);

        // 3. Multi-keyframe + first/last boundary clamping + same-time dedup
        clip.upsertKeyframeFromState(8.0f, new Vec3d(32, 100, 26), 180f, 60f, 48f, false, 0.1f, 1000f);
        // Same time (within 0.02s) updates in-place instead of creating duplicate
        clip.upsertKeyframeFromState(8.01f, new Vec3d(32, 100, 26), 180f, 60f, 48f, false, 0.1f, 1000f);
        assertEquals(2, clip.getKeyframes().size());

        assertEquals(new Vec3d(12, 80, 6), clip.sampleState(1.0f).targetCenter(), "Before first KF clamps to first");
        assertEquals(new Vec3d(32, 100, 26), clip.sampleState(9.5f).targetCenter(), "After last KF clamps to last");

        OrthoPathClip.SampledState mid = clip.sampleState(6.0f);
        assertEquals(22.0, mid.targetCenter().x, 1e-3);
        assertEquals(90.0, mid.targetCenter().y, 1e-3);
        assertEquals(38.0f, mid.orthoHalfHeight(), 1e-2f);
    }

    @Test
    void deterministicRandomAccessSamplingAndPullbackScaleInvariance() {
        TimelineTrack track = new TimelineTrack("Cam", TrackType.CAMERA);
        OrthoPathClip clip = new OrthoPathClip("Ortho", 2f, 12f);
        clip.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        clip.upsertKeyframeFromState(3f, new Vec3d(0, 64, 0), 170f, 89.9f, 16f, false, 0.1f, 1000f);
        clip.upsertKeyframeFromState(11f, new Vec3d(50, 84, -30), -170f, 10f, 64f, false, 0.1f, 1000f);
        track.addCameraPathClip(clip);

        CameraTrackSampler sampler = new CameraTrackSampler();

        // Reference forward pass
        float[] times = {2.0f, 3.0f, 5.25f, 7.0f, 9.75f, 11.0f, 11.99f};
        CameraSample[] expected = new CameraSample[times.length];
        for (int i = 0; i < times.length; i++) {
            Optional<CameraSample> opt = sampler.sampleSnapshot(track, List.of(), times[i]);
            assertTrue(opt.isPresent());
            expected[i] = opt.get();
            assertTrue(expected[i].hasValidOrthographic());
            assertTrue(Float.isFinite(expected[i].orthoHalfHeight()) && expected[i].orthoHalfHeight() >= 1.0f);
        }

        // Reverse + random jumps must match bit-for-bit
        Random rng = new Random(20270101L);
        for (int step = 0; step < 50; step++) {
            int idx = rng.nextInt(times.length);
            CameraSample again = sampler.sampleSnapshot(track, List.of(), times[idx]).orElseThrow();
            assertEquals(expected[idx].position(), again.position());
            assertEquals(expected[idx].yaw(), again.yaw(), 1e-6f);
            assertEquals(expected[idx].pitch(), again.pitch(), 1e-6f);
            assertEquals(expected[idx].orthoHalfHeight(), again.orthoHalfHeight(), 1e-6f);
        }

        // NaN time must not throw or emit NaN fields
        OrthoPathClip.SampledState nanSafe = clip.sampleState(Float.NaN);
        assertTrue(Double.isFinite(nanSafe.cameraPosition().x) && Float.isFinite(nanSafe.orthoHalfHeight()));

        // Yaw wraparound: 170° -> -170° midpoint must pass through ±180°, NOT 0°
        OrthoPathClip.SampledState mid = clip.sampleState(7.0f);
        float normalizedAbsYaw = Math.abs((((mid.yaw() % 360f) + 540f) % 360f) - 180f);
        assertTrue(normalizedAbsYaw > 175f, "Yaw wraparound should take 20° shortest path across ±180°, got " + mid.yaw());
        assertTrue(mid.pitch() >= -89.9f && mid.pitch() <= 89.9f, "Pitch must remain clamped without flip");

        // Changing pullbackDistance must NOT change orthographic half-height (projection zoom)
        float halfHBefore = clip.sampleState(7.0f).orthoHalfHeight();
        Vec3d camBefore = clip.sampleState(7.0f).cameraPosition();
        clip.setPullbackDistance(256.0f);
        float halfHAfter = clip.sampleState(7.0f).orthoHalfHeight();
        Vec3d camAfter = clip.sampleState(7.0f).cameraPosition();
        assertEquals(halfHBefore, halfHAfter, 1e-6f, "Pullback distance must not alter ortho projection scale");
        assertTrue(camAfter.distanceTo(camBefore) > 50.0, "Pullback distance moves camera along view axis");
    }

    @Test
    void clipMoveResizeCopyPasteIndependenceAndLockProtection() {
        TimelineModel model = newModel();
        TimelineTrack track = new TimelineTrack("Cam1", TrackType.CAMERA);
        model.addTrack(track);

        OrthoPathClip clip = new OrthoPathClip("OrthoA", 2f, 10f);
        clip.upsertKeyframeFromState(4f, new Vec3d(10, 64, 10), 45f, 35f, 16f, false, 0.1f, 1000f);
        clip.upsertKeyframeFromState(8f, new Vec3d(30, 74, 30), 135f, 45f, 32f, false, 0.1f, 1000f);
        track.addCameraPathClip(clip);

        // Move clip +4s -> keyframes shift to 8s and 12s
        MovePathClipCommand moveCmd = new MovePathClipCommand(model, track, clip, 2f, 10f, 6f, 14f);
        assertEquals(TimelineCommand.Result.APPLIED, moveCmd.executeResult());
        assertEquals(8f, clip.getKeyframes().get(0).getTime(), 1e-4f);
        assertEquals(12f, clip.getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(TimelineCommand.Result.APPLIED, moveCmd.undoResult());
        assertEquals(4f, clip.getKeyframes().get(0).getTime(), 1e-4f);

        // Resize clip 2..10 -> 2..18 (2x duration) -> keyframes remap 4->6, 8->14
        ResizePathClipCommand resizeCmd = new ResizePathClipCommand(model, track, clip, 2f, 10f, 2f, 18f);
        assertEquals(TimelineCommand.Result.APPLIED, resizeCmd.executeResult());
        assertEquals(6f, clip.getKeyframes().get(0).getTime(), 1e-4f);
        assertEquals(14f, clip.getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(TimelineCommand.Result.APPLIED, resizeCmd.undoResult());
        assertEquals(4f, clip.getKeyframes().get(0).getTime(), 1e-4f);

        // Copy / Paste independence (new keyframe UUIDs + shifted times)
        ClipboardManager clipboard = ClipboardManager.getInstance();
        clipboard.copyPathClips(List.of(clip));
        TimelineCommandHistory history = new TimelineCommandHistory();
        var pasted = clipboard.pastePathClipsToTrack(track, model, history, 20f);
        assertEquals(1, pasted.size());
        OrthoPathClip copy = assertInstanceOf(OrthoPathClip.class, pasted.getFirst());
        assertEquals(20f, copy.getStartTime(), 1e-4f);
        assertEquals(28f, copy.getEndTime(), 1e-4f);
        assertEquals(22f, copy.getKeyframes().get(0).getTime(), 1e-4f, "Pasted keyframes must shift into pasted clip window");
        assertEquals(26f, copy.getKeyframes().get(1).getTime(), 1e-4f);
        assertNotEquals(clip.getKeyframes().get(0).getId(), copy.getKeyframes().get(0).getId(),
                "Pasted OrthoKeyframe must get independent UUID");

        // Mutating pasted clip does not mutate original
        copy.getKeyframes().get(0).setTargetCenter(new Vec3d(99, 99, 99));
        assertEquals(new Vec3d(10, 64, 10), clip.getKeyframes().get(0).getTargetCenter());

        // Lock protection rejects move / resize / paste
        track.setLocked(true);
        assertEquals(TimelineCommand.Result.REJECTED, new MovePathClipCommand(model, track, clip, 2f, 10f, 30f, 38f).executeResult());
        assertEquals(TimelineCommand.Result.REJECTED, new ResizePathClipCommand(model, track, clip, 2f, 10f, 2f, 12f).executeResult());
        assertTrue(clipboard.pastePathClipsToTrack(track, model, history, 40f).isEmpty());
        clipboard.clear();
    }

    @Test
    void persistenceRoundTripPreservesOrthoClipAndKeyframes(@TempDir Path tempDir) {
        TimelineModel model = newModel();
        TimelineTrack track = new TimelineTrack("OrthoPersist", TrackType.CAMERA);
        model.addTrack(track);

        OrthoPathClip clip = new OrthoPathClip("BlueprintShot", 1.5f, 11.5f);
        clip.setProjectionMode(CameraProjectionMode.TRUE_ORTHO);
        clip.setViewPreset(OrthoViewPreset.SECTION_FRONT);
        clip.setTargetCenter(new Vec3d(12, 72, -8));
        clip.setPullbackDistance(96f);
        clip.setHideClouds(true);
        clip.setWaterSectionFillEnabled(true);
        clip.setWaterSectionFillOpacity(0.65f);
        clip.upsertKeyframeFromState(2.5f, new Vec3d(12, 72, -8), 0f, 0f, 18f, true, 1.5f, 600f);
        clip.upsertKeyframeFromState(9.5f, new Vec3d(24, 80, -8), 0f, 0f, 36f, true, 2.5f, 900f);
        clip.getKeyframes().get(0).setInterpolation(TimelineInterpolation.LINEAR);
        track.addCameraPathClip(clip);

        Path file = tempDir.resolve("timeline_ortho.json");
        assertTrue(TimelineModelPersistence.saveToFile(model, model.getViewportState(), file));

        TimelineModel loaded = newModel();
        assertNotNull(TimelineModelPersistence.loadFromFile(loaded, loaded.getViewportState(), file));
        TimelineTrack loadedTrack = loaded.getTracks().stream()
                .filter(t -> t.getType() == TrackType.CAMERA).findFirst().orElseThrow();
        OrthoPathClip restored = assertInstanceOf(OrthoPathClip.class, loadedTrack.getCameraPathClips().getFirst());

        assertEquals("BlueprintShot", restored.getName());
        assertEquals(CameraProjectionMode.TRUE_ORTHO, restored.getProjectionMode());
        assertEquals(OrthoViewPreset.SECTION_FRONT, restored.getViewPreset());
        assertEquals(96f, restored.getPullbackDistance(), 1e-4f);
        assertTrue(restored.isHideClouds());
        assertTrue(restored.isWaterSectionFillEnabled());
        assertEquals(0.65f, restored.getWaterSectionFillOpacity(), 1e-4f);
        assertEquals(2, restored.getKeyframes().size());
        assertEquals(TimelineInterpolation.LINEAR, restored.getKeyframes().get(0).getInterpolation());
        assertEquals(clip.sampleState(6.0f).cameraPosition(), restored.sampleState(6.0f).cameraPosition());
    }

    @Test
    void keyframePriorityOverPolylineAndCrossTypeCompetitionAndInactiveTrackOverlay() {
        TimelineModel model = newModel();
        TimelineTrack activeTrack = new TimelineTrack("ActiveCam", TrackType.CAMERA);
        TimelineTrack inactiveTrack = new TimelineTrack("InactiveOrtho", TrackType.CAMERA);
        model.addTrack(activeTrack);
        model.addTrack(inactiveTrack);

        OrthoPathClip ortho = new OrthoPathClip("Ortho", 0f, 10f);
        ortho.upsertKeyframeFromState(1f, new Vec3d(10, 64, 20), 45f, 35f, 16f, false, 0.1f, 1000f);
        ortho.upsertKeyframeFromState(9f, new Vec3d(50, 64, 20), 45f, 35f, 16f, false, 0.1f, 1000f);
        inactiveTrack.addCameraPathClip(ortho);

        // C-R01: Ray passes 0.05 blocks from polyline (at x=10.5) and 0.5 blocks from keyframe (at x=10.0)
        // Strict Tier 1 priority must pick the keyframe instead of letting the closer polyline steal it.
        var hit = CameraPathEditController.pickNearestOrthoInTrack(
                inactiveTrack, new Vec3d(10.5, 64, 0), new Vec3d(0, 0, 1));
        assertNotNull(hit);
        assertNotNull(hit.keyframe(), "C-R01: Keyframe within pick radius must beat overlapping polyline");
        assertEquals(ortho.getKeyframes().get(0).getId(), hit.keyframe().getId());

        // C-R02: Inactive track overlay resolves for both OrthoPathClip and OrthoKeyframe
        CameraPathRenderer renderer = CameraPathRenderer.getInstance();
        assertSame(inactiveTrack, renderer.resolveOverlayTargetTrack(model, ortho));
        assertSame(inactiveTrack, renderer.resolveOverlayTargetTrack(model, ortho.getKeyframes().get(0)));

        // C-R03: Cross-type picking competition
        assertEquals(CameraPathEditController.PickWinner.ORTHO,
                CameraPathEditController.chooseWinningPick(0.2, 0.2, hit, null, false),
                "Direct OrthoKeyframe hit must beat overlapping Orbit/Linear path curves");
        assertEquals(CameraPathEditController.PickWinner.KEYFRAME,
                CameraPathEditController.chooseWinningPick(0.1, 0.1,
                        new CameraPathEditController.OrthoPathHit(ortho, null,
                                CameraPathEditController.OrthoGizmoAnchor.TARGET, 0.15),
                        0.25, true),
                "Direct Custom CameraKeyframe hit must beat overlapping path curves");
        assertEquals(CameraPathEditController.PickWinner.ORTHO,
                CameraPathEditController.chooseWinningPick(0.8, 0.6,
                        new CameraPathEditController.OrthoPathHit(ortho, null,
                                CameraPathEditController.OrthoGizmoAnchor.TARGET, 0.2),
                        null, false),
                "Among curves, closer OrthoPathClip must beat farther Orbit/Linear");

        // C-R04: Deleting selected OrthoKeyframe + Undo restores live instance resolvable by ID
        var kf = ortho.getKeyframes().get(0);
        model.selectItem(kf, false);
        var del = new BatchDeleteSelectionCommand(model, List.of(kf));
        assertEquals(TimelineCommand.Result.APPLIED, del.executeResult());
        assertNull(ortho.findKeyframeById(kf.getId()));
        assertEquals(TimelineCommand.Result.APPLIED, del.undoResult());
        assertNotNull(ortho.findKeyframeById(kf.getId()), "Restored keyframe must be resolvable by ID");
    }

    @Test
    void phase212C1UndoI18nKeysArePresent() throws Exception {
        JsonObject en = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject zh = JsonParser.parseString(
                Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8))
                .getAsJsonObject();
        assertEquals(en.size(), zh.size());
        for (String key : List.of(
                "gui.director.camera.ortho.undo.move_keyframe_target",
                "gui.director.camera.ortho.undo.move_path",
                "gui.director.camera.ortho.undo.reset_param")) {
            assertTrue(en.has(key) && !en.get(key).getAsString().isBlank(), "Missing EN key: " + key);
            assertTrue(zh.has(key) && !zh.get(key).getAsString().isBlank(), "Missing ZH key: " + key);
        }
    }
}
