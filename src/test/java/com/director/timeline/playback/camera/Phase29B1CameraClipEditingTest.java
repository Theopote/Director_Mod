package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.camera.TimelineCameraController.CameraWorkMode;
import com.director.ui.timeline.commands.AddPathClipCommand;
import com.director.ui.timeline.commands.BatchMoveSelectionCommand;
import com.director.ui.timeline.commands.DeletePathClipCommand;
import com.director.ui.timeline.commands.MovePathClipCommand;
import com.director.ui.timeline.commands.ResizePathClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.state.ClipboardManager;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-B.1 Camera Clip Editing & Transaction Safety Regression Suite.
 */
class Phase29B1CameraClipEditingTest {

    private final TimelineCameraController controller = TimelineCameraController.getInstance();

    @AfterEach
    void tearDown() {
        ClipboardManager.getInstance().clear();
        controller.onTimelineUiClosed();
        controller.init(null);
        CameraRuntime.getInstance().reset();
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setDuration(duration);
        return m;
    }

    private static CustomPathClip customClip(String name, float start, float end,
                                             Vector3f p0, Vector3f p1, float fov) {
        CustomPathClip clip = new CustomPathClip(name, start, end);
        CameraKeyframe k0 = new CameraKeyframe(name + "_0", start);
        k0.setPosition(p0);
        k0.setRotation(new Vector3f(0f, 0f, 0f));
        k0.setFov(fov);
        k0.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);

        CameraKeyframe kMid = new CameraKeyframe(name + "_mid", start + (end - start) * 0.25f);
        kMid.setPosition(new Vector3f((p0.x + p1.x) * 0.5f, p0.y, p0.z));
        kMid.setRotation(new Vector3f(0f, 0f, 0f));
        kMid.setFov(fov);
        kMid.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);

        CameraKeyframe k1 = new CameraKeyframe(name + "_1", end);
        k1.setPosition(p1);
        k1.setRotation(new Vector3f(0f, 0f, 0f));
        k1.setFov(fov);
        k1.setSegmentType(CameraKeyframe.SegmentPathType.LINEAR);

        clip.addKeyframe(k0);
        clip.addKeyframe(kMid);
        clip.addKeyframe(k1);
        return clip;
    }

    @Test
    void t01_sameTrackMoveAndKeyframeRelativeTiming() {
        TimelineModel model = newModel(20f);
        TimelineTrack cam = new TimelineTrack("Cam1", TrackType.CAMERA);
        CustomPathClip clip = customClip("ShotA", 2f, 6f,
                new Vector3f(0f, 64f, 0f), new Vector3f(10f, 64f, 0f), 70f);
        cam.addCameraPathClip(clip);
        model.addTrack(cam);

        TimelineCommandHistory history = new TimelineCommandHistory();
        var cmd = new MovePathClipCommand(model, cam, clip, 2f, 6f, 8f, 12f);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(cmd));

        assertEquals(8f, clip.getStartTime(), 1e-4f);
        assertEquals(12f, clip.getEndTime(), 1e-4f);
        assertEquals(8f, clip.getKeyframes().get(0).getTime(), 1e-4f);
        assertEquals(9f, clip.getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(12f, clip.getKeyframes().get(2).getTime(), 1e-4f);

        // Undo restores exact times
        history.undo();
        assertEquals(2f, clip.getStartTime(), 1e-4f);
        assertEquals(3f, clip.getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(6f, clip.getEndTime(), 1e-4f);

        // Redo reapplies
        history.redo();
        assertEquals(8f, clip.getStartTime(), 1e-4f);
        assertEquals(9f, clip.getKeyframes().get(1).getTime(), 1e-4f);
    }

    @Test
    void t02_crossTrackMovePreservesIdentityAndPreventsDuplicates() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        TimelineTrack containerTrack = new TimelineTrack("Container1", TrackType.CONTAINER);

        CustomPathClip clip = customClip("MoveMe", 1f, 5f,
                new Vector3f(0f, 64f, 0f), new Vector3f(4f, 64f, 0f), 75f);
        UUID originalId = clip.getId();
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        model.addTrack(camB);
        model.addTrack(containerTrack);

        TimelineCommandHistory history = new TimelineCommandHistory();

        // Reject moving to non-camera track (no model mutation, no undo pollution)
        AtomicInteger changes = new AtomicInteger();
        model.addModelChangeListener(r -> changes.incrementAndGet());
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, camA, containerTrack, clip, 1f, 5f, 3f, 7f)));
        assertFalse(history.canUndo());
        assertEquals(0, changes.get());
        assertTrue(camA.getCameraPathClips().contains(clip));

        // Cross-track move CamA -> CamB
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new MovePathClipCommand(model, camA, camB, clip, 1f, 5f, 4f, 8f)));
        assertEquals(originalId, clip.getId(), "Cross-track move must preserve clip UUID");
        assertFalse(camA.getCameraPathClips().contains(clip), "Source track must not keep moved clip");
        assertTrue(camB.getCameraPathClips().contains(clip), "Target track must contain moved clip");
        assertEquals(4f, clip.getStartTime(), 1e-4f);
        assertEquals(5f, clip.getKeyframes().get(1).getTime(), 1e-4f);

        // Undo moves back to CamA without duplication
        history.undo();
        assertTrue(camA.getCameraPathClips().contains(clip));
        assertFalse(camB.getCameraPathClips().contains(clip));
        assertEquals(1f, clip.getStartTime(), 1e-4f);

        // Redo moves to CamB again
        history.redo();
        assertFalse(camA.getCameraPathClips().contains(clip));
        assertTrue(camB.getCameraPathClips().contains(clip));
        assertEquals(4f, clip.getStartTime(), 1e-4f);
    }

    @Test
    void t03_adjacentAllowedOverlapRejectedAndInvalidNoSideEffect() {
        TimelineModel model = newModel(20f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip a = customClip("A", 0f, 5f, new Vector3f(0, 64, 0), new Vector3f(5, 64, 0), 70f);
        CustomPathClip b = customClip("B", 8f, 12f, new Vector3f(10, 64, 0), new Vector3f(15, 64, 0), 70f);
        cam.addCameraPathClip(a);
        cam.addCameraPathClip(b);
        model.addTrack(cam);

        TimelineCommandHistory history = new TimelineCommandHistory();
        AtomicInteger changes = new AtomicInteger();
        model.addModelChangeListener(r -> changes.incrementAndGet());

        // Overlap rejected with zero side effects & no undo entry
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, cam, b, 8f, 12f, 4f, 8f)));
        // Negative / NaN / inverted rejected
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, cam, b, 8f, 12f, -1f, 3f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, cam, b, 8f, 12f, Float.NaN, 12f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, cam, b, 8f, 12f, 10f, 10f)));
        assertFalse(history.canUndo());
        assertEquals(0, changes.get());
        assertEquals(8f, b.getStartTime(), 1e-4f);

        // Seamlessly adjacent [5, 9) right against A [0, 5) is allowed!
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new MovePathClipCommand(model, cam, b, 8f, 12f, 5f, 9f)));
        assertEquals(5f, b.getStartTime(), 1e-4f);
        assertEquals(9f, b.getEndTime(), 1e-4f);
    }

    @Test
    void t04_lockedSourceAndTargetTrackRejected() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        CustomPathClip clip = customClip("Shot", 2f, 6f, new Vector3f(0, 64, 0), new Vector3f(4, 64, 0), 70f);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        model.addTrack(camB);

        TimelineCommandHistory history = new TimelineCommandHistory();
        AtomicInteger changes = new AtomicInteger();
        model.addModelChangeListener(r -> changes.incrementAndGet());

        // Locked source rejects move, resize, delete
        camA.setLocked(true);
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, camA, camA, clip, 2f, 6f, 4f, 8f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, camA, camB, clip, 2f, 6f, 4f, 8f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new ResizePathClipCommand(model, camA, clip, 2f, 6f, 2f, 8f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new DeletePathClipCommand(model, camA, clip)));
        camA.setLocked(false);

        // Locked target rejects cross-track move and add
        camB.setLocked(true);
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new MovePathClipCommand(model, camA, camB, clip, 2f, 6f, 4f, 8f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new AddPathClipCommand(model, camB, clip.copy(), true)));
        assertFalse(history.canUndo());
        assertEquals(0, changes.get());
    }

    @Test
    void t05_leftRightResizeBoundariesAndCustomKeyframeUndoPrecision() {
        TimelineModel model = newModel(25f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip clip = customClip("Custom", 4f, 8f,
                new Vector3f(0, 64, 0), new Vector3f(10, 64, 0), 70f);
        CustomPathClip blocker = customClip("Blocker", 10f, 14f,
                new Vector3f(20, 64, 0), new Vector3f(25, 64, 0), 70f);
        cam.addCameraPathClip(clip);
        cam.addCameraPathClip(blocker);
        model.addTrack(cam);

        float origMid = clip.getKeyframes().get(1).getTime(); // 5.0f exactly
        TimelineCommandHistory history = new TimelineCommandHistory();

        // Reject invalid / overlapping resizes
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new ResizePathClipCommand(model, cam, clip, 4f, 8f, 4f, 11f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new ResizePathClipCommand(model, cam, clip, 4f, 8f, -1f, 8f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new ResizePathClipCommand(model, cam, clip, 4f, 8f, 8f, 8f)));
        assertEquals(TimelineCommand.Result.REJECTED,
                history.executeCommand(new ResizePathClipCommand(model, cam, clip, 4f, 8f, 4f, Float.POSITIVE_INFINITY)));

        // Right resize to seamless boundary 10.0f ([4, 10) -> mid at 4 + 0.25*6 = 5.5)
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new ResizePathClipCommand(model, cam, clip, 4f, 8f, 4f, 10f)));
        assertEquals(5.5f, clip.getKeyframes().get(1).getTime(), 1e-4f);

        // Left resize to [2, 10) -> mid at 2 + 0.25*8 = 4.0
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new ResizePathClipCommand(model, cam, clip, 4f, 10f, 2f, 10f)));
        assertEquals(4.0f, clip.getKeyframes().get(1).getTime(), 1e-4f);

        // Undo both -> exact bit-for-bit restoration of original keyframe timestamp (no float drift)
        history.undo();
        assertEquals(5.5f, clip.getKeyframes().get(1).getTime(), 1e-6f);
        history.undo();
        assertEquals(origMid, clip.getKeyframes().get(1).getTime(), 0f);
    }

    @Test
    void t06_recordedClipResizeAndCopyIndependence() {
        TimelineModel model = newModel(20f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        RecordedPathClip rec = new RecordedPathClip("Take1", 0f, List.of(
                new RecordedPathClip.Frame(0f, new Vec3d(0, 64, 0), 0f, 0f, 70f),
                new RecordedPathClip.Frame(2f, new Vec3d(10, 64, 0), 45f, 0f, 80f),
                new RecordedPathClip.Frame(4f, new Vec3d(20, 64, 0), 90f, 0f, 90f)));
        cam.addCameraPathClip(rec);
        model.addTrack(cam);

        TimelineCommandHistory history = new TimelineCommandHistory();
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new ResizePathClipCommand(model, cam, rec, 0f, 4f, 0f, 8f)));
        assertEquals(8f, rec.getEndTime(), 1e-4f);
        assertEquals(3, rec.size(), "Resizing RecordedPathClip stretches playback speed without losing source frames");

        RecordedPathClip copy = (RecordedPathClip) rec.copy();
        assertNotEquals(rec.getId(), copy.getId());
        copy.reverse = true;
        copy.dynamicFov = false;
        copy.trim(1f, 3f);
        assertFalse(rec.reverse, "Mutating copy must not affect original RecordedPathClip");
        assertTrue(rec.dynamicFov);
        assertEquals(0f, rec.inPoint(), 1e-4f);
    }

    @Test
    void t07_copyPasteIndependenceFollowRefAndConflictRejection() {
        TimelineModel model = newModel(30f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        UUID actorId = UUID.randomUUID();
        UUID aimId = UUID.randomUUID();

        CustomPathClip custom = customClip("C1", 0f, 4f,
                new Vector3f(0, 64, 0), new Vector3f(10, 64, 0), 65f);
        FollowPathClip follow = new FollowPathClip("F1", 5f, 9f);
        follow.setLookAtActorId(actorId);
        follow.setAimActorId(aimId);
        follow.fallback = new Vec3d(3, 66, 3);
        follow.put(0.5f, new Vec3d(1, 2, -3));

        camA.addCameraPathClip(custom);
        camA.addCameraPathClip(follow);
        model.addTrack(camA);
        model.addTrack(camB);

        TimelineCommandHistory history = new TimelineCommandHistory();
        ClipboardManager clipboard = ClipboardManager.getInstance();

        // Multi-clip copy -> paste to CamB at t=10s (preserves 1s relative gap: [10,14) & [15,19))
        clipboard.copyPathClips(List.of(custom, follow));
        List<CameraPathClip> pasted = clipboard.pastePathClipsToTrack(camB, model, history, 10f);
        assertEquals(2, pasted.size());
        CustomPathClip pastedCustom = (CustomPathClip) pasted.get(0);
        FollowPathClip pastedFollow = (FollowPathClip) pasted.get(1);

        assertNotEquals(custom.getId(), pastedCustom.getId());
        assertNotEquals(follow.getId(), pastedFollow.getId());
        assertEquals(10f, pastedCustom.getStartTime(), 1e-4f);
        assertEquals(14f, pastedCustom.getEndTime(), 1e-4f);
        assertEquals(11f, pastedCustom.getKeyframes().get(1).getTime(), 1e-4f);
        assertEquals(15f, pastedFollow.getStartTime(), 1e-4f);
        assertEquals(19f, pastedFollow.getEndTime(), 1e-4f);

        // Deep-copy independence: mutating pasted keyframe & follow offset does not touch originals
        pastedCustom.getKeyframes().get(0).setFov(120f);
        assertEquals(65f, custom.getKeyframes().get(0).getFov(), 1e-4f);
        pastedFollow.put(0.5f, new Vec3d(99, 99, 99));
        assertEquals(1.0, follow.keys().get(0.5f).x, 1e-4);

        // Follow actor references preserved
        assertEquals(actorId, pastedFollow.getLookAtActorId());
        assertEquals(aimId, pastedFollow.aimActorId());

        // Single Undo removes the entire pasted batch atomically
        history.undo();
        assertTrue(camB.getCameraPathClips().isEmpty());
        history.redo();
        assertEquals(2, camB.getCameraPathClips().size());

        // Conflict at target time rejects paste with zero mutation
        int countBefore = camB.getCameraPathClips().size();
        assertTrue(clipboard.pastePathClipsToTrack(camB, model, history, 12f).isEmpty());
        assertEquals(countBefore, camB.getCameraPathClips().size());
    }

    @Test
    void t08_batchMovePathClipsAtomicityAndUndo() {
        TimelineModel model = newModel(30f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip a = customClip("A", 0f, 4f, new Vector3f(0, 64, 0), new Vector3f(4, 64, 0), 70f);
        CustomPathClip b = customClip("B", 4f, 8f, new Vector3f(4, 64, 0), new Vector3f(8, 64, 0), 70f);
        CustomPathClip obstacle = customClip("Obs", 12f, 16f, new Vector3f(20, 64, 0), new Vector3f(24, 64, 0), 70f);
        cam.addCameraPathClip(a);
        cam.addCameraPathClip(b);
        cam.addCameraPathClip(obstacle);
        model.addTrack(cam);

        TimelineCommandHistory history = new TimelineCommandHistory();

        // Batch move A & B by +2s -> succeeds atomically (sorted B then A so no self-collision!)
        var batchOk = new BatchMoveSelectionCommand(model, List.of(), List.of(
                new BatchMoveSelectionCommand.PathClipShift(cam, cam, a, 0f, 4f, 2f, 6f),
                new BatchMoveSelectionCommand.PathClipShift(cam, cam, b, 4f, 8f, 6f, 10f)
        ), List.of(), 2f);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(batchOk));
        assertEquals(2f, a.getStartTime(), 1e-4f);
        assertEquals(6f, b.getStartTime(), 1e-4f);

        // Single Undo restores both
        history.undo();
        assertEquals(0f, a.getStartTime(), 1e-4f);
        assertEquals(4f, b.getStartTime(), 1e-4f);

        // Batch move where B collides with obstacle -> ENTIRE batch rolled back atomically!
        var batchConflict = new BatchMoveSelectionCommand(model, List.of(), List.of(
                new BatchMoveSelectionCommand.PathClipShift(cam, cam, a, 0f, 4f, 5f, 9f),
                new BatchMoveSelectionCommand.PathClipShift(cam, cam, b, 4f, 8f, 9f, 13f)
        ), List.of(), 5f);
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(batchConflict));
        assertEquals(0f, a.getStartTime(), 1e-4f, "Atomic rollback must keep A at 0s");
        assertEquals(4f, b.getStartTime(), 1e-4f, "Atomic rollback must keep B at 4s");
    }

    @Test
    void t09_editingInvalidatesCameraCacheAndUpdatesProgramPreview() {
        TimelineModel model = newModel(20f);
        TimelineTrack cam = new TimelineTrack("Cam", TrackType.CAMERA);
        CustomPathClip clip = customClip("Shot", 0f, 5f,
                new Vector3f(0, 64, 0), new Vector3f(10, 64, 0), 60f);
        cam.addCameraPathClip(clip);
        model.addTrack(cam);

        controller.init(model);
        controller.setActiveCameraTrack(cam);
        model.setCurrentTime(2.5f);
        controller.setWorkMode(CameraWorkMode.PROGRAM_PREVIEW);

        // At 2.5s inside [0, 5) (k0@0=0, kMid@1.25=5, k1@5=10): x = 5 + (1.25/3.75)*5 = 6.6667
        double expectedMid = 5.0 + (1.25 / 3.75) * 5.0;
        assertEquals(expectedMid, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);

        // Move clip to [5, 10) -> paused Program Preview immediately updates to leading hold (clip start x=0.0)!
        TimelineCommandHistory history = new TimelineCommandHistory();
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new MovePathClipCommand(model, cam, clip, 0f, 5f, 5f, 10f)));
        assertEquals(0.0, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2,
                "Moving clip must invalidate cache and refresh paused Program Preview immediately");

        // Undo immediately restores expectedMid
        history.undo();
        assertEquals(expectedMid, CameraRuntime.getInstance().getCurrentSample().position().x, 1e-2);
    }

    @Test
    void t10_persistenceRoundTripPreservesEditedClips(@TempDir Path tempDir) {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);

        CustomPathClip c = customClip("C", 1f, 5f, new Vector3f(1, 65, 2), new Vector3f(9, 68, 4), 82f);
        DollyPathClip d = new DollyPathClip("D", 5f, 9f);
        d.setDistance(7f);
        d.setFovOverride(95f);
        CranePathClip cr = new CranePathClip("Cr", 9f, 13f);
        cr.setHeightDelta(4f);
        OrbitPathClip o = new OrbitPathClip("O", 0f, 10f, new Vec3d(0, 64, 0), 6f, 68f);
        o.setFovOverride(55f);

        camA.addCameraPathClip(c);
        camA.addCameraPathClip(d);
        camA.addCameraPathClip(cr);
        camB.addCameraPathClip(o); // Cross-track overlap allowed
        model.addTrack(camA);
        model.addTrack(camB);

        Path file = tempDir.resolve("timeline_b1.json");
        var vp = new TimelineViewportState();
        assertTrue(TimelineModelPersistence.saveToFile(model, vp, file));

        TimelineModel loaded = newModel(20f);
        assertNotNull(TimelineModelPersistence.loadFromFile(loaded, new TimelineViewportState(), file));
        assertEquals(2, loaded.getTracks().size());
        assertEquals(3, loaded.getTracks().get(0).getCameraPathClips().size());
        assertEquals(1, loaded.getTracks().get(1).getCameraPathClips().size());
        assertEquals(95f, loaded.getTracks().get(0).getCameraPathClips().get(1).getFovOverride(), 1e-3f);
        assertEquals(55f, loaded.getTracks().get(1).getCameraPathClips().get(0).getFovOverride(), 1e-3f);
    }
}
