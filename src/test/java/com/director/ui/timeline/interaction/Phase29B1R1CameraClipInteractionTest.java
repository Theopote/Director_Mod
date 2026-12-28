package com.director.ui.timeline.interaction;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.FollowPathClip;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.timeline.playback.camera.CameraTrackSampler;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.ui.timeline.commands.MoveClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.render.TimelineRenderer;
import com.director.ui.timeline.state.ClipboardManager;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.9-B.1-R1 Regression Suite:
 * Cross-track drag prohibition, inactive camera track copy/paste, FollowPathClip copy/persistence,
 * and non-regression for other track types.
 */
class Phase29B1R1CameraClipInteractionTest {

    private final TimelineCameraController controller = TimelineCameraController.getInstance();

    @AfterEach
    void tearDown() {
        ClipboardManager.getInstance().clear();
        controller.onTimelineUiClosed();
        controller.init(null);
    }

    private static TimelineModel newModel(float duration) {
        TimelineModel m = new TimelineModel(new TimelineViewportState(), false);
        m.setDuration(duration);
        return m;
    }

    private static TimelinePathClipDragHandler newHandler(TimelineModel model,
                                                          TimelineRenderer renderer,
                                                          TimelineInteractionManager interaction,
                                                          TimelineCommandHistory history) {
        return new TimelinePathClipDragHandler(
                model, renderer.getMath() != null ? interaction : interaction, history, renderer,
                new TimelineSnapGuideState(), () -> {}, ignored -> {});
    }

    @Test
    void t01_sameTrackHorizontalDragValid() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("ShotA", 2f, 6f);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);

        TimelineRenderer renderer = new TimelineRenderer(model, new TimelineViewportState());
        TimelineInteractionManager interaction = new TimelineInteractionManager();
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelinePathClipDragHandler handler = new TimelinePathClipDragHandler(
                model, interaction, history, renderer, new TimelineSnapGuideState(), () -> {}, ignored -> {});

        var handle = new TimelineDragHandles.PathClipHandle(camA, clip);
        interaction.startInteraction(TimelineInteractionManager.InteractionMode.DRAG_PATH_CLIP,
                handle, 200f, 10f, 2f, 6f);

        // Horizontal drag staying on track 0 (trackAreaTop=0, mouseY=10 -> track 0 = camA)
        float pps = model.getPixelsPerSecond();
        handler.dragPathClip(200f + 3f * pps, 0f, 10f, 0f, 0f);
        assertEquals(5f, handle.tempStart, 0.05f);
        assertTrue(handler.finishInteraction(TimelineInteractionManager.InteractionMode.DRAG_PATH_CLIP, handle));
        interaction.endInteraction();

        assertEquals(5f, clip.getStartTime(), 0.05f);
        assertEquals(9f, clip.getEndTime(), 0.05f);
        assertTrue(camA.getCameraPathClips().contains(clip));
        assertTrue(history.canUndo());
    }

    @Test
    void t02_crossTrackDragRejectedWithZeroSideEffects() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        CustomPathClip clip = new CustomPathClip("ShotA", 2f, 6f);
        camA.addCameraPathClip(clip);
        model.addTrack(camA);
        model.addTrack(camB);

        assertTrue(TimelinePathClipDragHandler.isCrossTrackTarget(camA, camB));
        assertFalse(TimelinePathClipDragHandler.isCrossTrackTarget(camA, camA));

        TimelineRenderer renderer = new TimelineRenderer(model, new TimelineViewportState());
        TimelineInteractionManager interaction = new TimelineInteractionManager();
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelinePathClipDragHandler handler = new TimelinePathClipDragHandler(
                model, interaction, history, renderer, new TimelineSnapGuideState(), () -> {}, ignored -> {});

        AtomicInteger modelChanges = new AtomicInteger();
        model.addModelChangeListener(r -> modelChanges.incrementAndGet());

        var handle = new TimelineDragHandles.PathClipHandle(camA, clip);
        interaction.startInteraction(TimelineInteractionManager.InteractionMode.DRAG_PATH_CLIP,
                handle, 200f, 10f, 2f, 6f);

        // Drag vertically into track 1 (camB): mouseY = TRACK_HEIGHT + 10
        float pps = model.getPixelsPerSecond();
        float track1Y = renderer.trackHeight(0) + 10f;
        handler.dragPathClip(200f + 4f * pps, 0f, track1Y, 0f, 0f);

        // Preview must snap back to original position (no valid cross-track preview)
        assertEquals(2f, handle.tempStart, 1e-4f);
        assertEquals(6f, handle.tempEnd, 1e-4f);

        // Releasing on track 1 cancels cleanly with zero Undo and zero model/dirty mutations
        assertTrue(handler.finishInteraction(TimelineInteractionManager.InteractionMode.DRAG_PATH_CLIP, handle));
        interaction.endInteraction();

        assertEquals(2f, clip.getStartTime(), 1e-4f);
        assertEquals(6f, clip.getEndTime(), 1e-4f);
        assertTrue(camA.getCameraPathClips().contains(clip));
        assertFalse(camB.getCameraPathClips().contains(clip));
        assertFalse(history.canUndo(), "Rejected cross-track drag must not create Undo entry");
        assertEquals(0, modelChanges.get(), "Rejected cross-track drag must not trigger model change / dirty");
    }

    @Test
    void t03_multiSelectDragCannotBypassCrossTrackRestriction() {
        TimelineModel model = newModel(25f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);
        CustomPathClip c1 = new CustomPathClip("C1", 0f, 4f);
        CustomPathClip c2 = new CustomPathClip("C2", 5f, 9f);
        camA.addCameraPathClip(c1);
        camA.addCameraPathClip(c2);
        model.addTrack(camA);
        model.addTrack(camB);
        model.selectItem(c1, false);
        model.selectItem(c2, true);

        TimelineRenderer renderer = new TimelineRenderer(model, new TimelineViewportState());
        TimelineInteractionManager interaction = new TimelineInteractionManager();
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelinePathClipDragHandler handler = new TimelinePathClipDragHandler(
                model, interaction, history, renderer, new TimelineSnapGuideState(), () -> {}, ignored -> {});

        AtomicInteger modelChanges = new AtomicInteger();
        model.addModelChangeListener(r -> modelChanges.incrementAndGet());

        var handle = new TimelineDragHandles.PathClipHandle(camA, c1);
        interaction.startInteraction(TimelineInteractionManager.InteractionMode.DRAG_PATH_CLIP,
                handle, 100f, 10f, 0f, 4f);

        // Drag into track 1 (camB) -> must cancel without moving either clip
        float track1Y = renderer.trackHeight(0) + 10f;
        handler.dragPathClip(100f + 3f * model.getPixelsPerSecond(), 0f, track1Y, 0f, 0f);
        handler.finishInteraction(TimelineInteractionManager.InteractionMode.DRAG_PATH_CLIP, handle);
        interaction.endInteraction();

        assertEquals(0f, c1.getStartTime(), 1e-4f);
        assertEquals(5f, c2.getStartTime(), 1e-4f);
        assertTrue(camB.getCameraPathClips().isEmpty());
        assertFalse(history.canUndo());
        assertEquals(0, modelChanges.get());
    }

    @Test
    void t04_crossTrackCopyPasteOntoInactiveUnlockedCameraTrack() {
        TimelineModel model = newModel(25f);
        TimelineTrack camActive = new TimelineTrack("CamActive", TrackType.CAMERA);
        TimelineTrack camInactive = new TimelineTrack("CamInactive", TrackType.CAMERA);
        CustomPathClip src = new CustomPathClip("Src", 1f, 5f);
        src.setFovOverride(88f);
        camActive.addCameraPathClip(src);
        model.addTrack(camActive);
        model.addTrack(camInactive);

        controller.init(model);
        controller.setActiveCameraTrack(camActive);
        assertSame(camActive, controller.getActiveCameraTrack());

        // Copy from active track and paste onto INACTIVE (but unlocked) camera track
        TimelineCommandHistory history = new TimelineCommandHistory();
        ClipboardManager clipboard = ClipboardManager.getInstance();
        clipboard.copyPathClip(src);
        List<CameraPathClip> pasted = clipboard.pastePathClipsToTrack(camInactive, model, history, 6f);

        assertEquals(1, pasted.size());
        assertNotEquals(src.getId(), pasted.getFirst().getId());
        assertEquals(6f, pasted.getFirst().getStartTime(), 1e-4f);
        assertEquals(88f, pasted.getFirst().getFovOverride(), 1e-4f);
        // Active camera track remains unchanged (untouched activation mechanism)
        assertSame(camActive, controller.getActiveCameraTrack());
        assertEquals(1, camActive.getCameraPathClips().size());
        assertEquals(1, camInactive.getCameraPathClips().size());
    }

    @Test
    void t05_followClipCopyPastePersistenceUndoAndMissingTargetFallback(@TempDir Path tempDir) {
        TimelineModel model = newModel(30f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camB = new TimelineTrack("CamB", TrackType.CAMERA);

        UUID actorId = UUID.randomUUID();
        UUID aimActorId = UUID.randomUUID();

        FollowPathClip follow = new FollowPathClip("FollowHero", 1f, 6f);
        follow.setLookAtActorId(actorId);
        follow.setAimActorId(aimActorId);
        FollowPathClip.Easing customEasing = FollowPathClip.Easing.values()[FollowPathClip.Easing.values().length - 1];
        follow.anchor = FollowPathClip.Anchor.EYES;
        follow.aim = FollowPathClip.Anchor.BODY;
        follow.positionBone = "head";
        follow.aimBone = "body";
        follow.setSmoothing(0.45f);
        follow.easing = customEasing;
        follow.local = false;
        follow.offset = new Vec3d(1.5, 2.5, -5.0);
        follow.fallback = new Vec3d(10.0, 68.0, 12.0);
        follow.setFovOverride(78f);
        follow.put(0.5f, new Vec3d(2.0, 3.0, -6.0));
        camA.addCameraPathClip(follow);
        model.addTrack(camA);
        model.addTrack(camB);

        TimelineCommandHistory history = new TimelineCommandHistory();
        ClipboardManager clipboard = ClipboardManager.getInstance();
        clipboard.copyPathClip(follow);

        // Paste onto CamB at t=8s
        List<CameraPathClip> pasted = clipboard.pastePathClipsToTrack(camB, model, history, 8f);
        assertEquals(1, pasted.size());
        FollowPathClip copy = assertInstanceOf(FollowPathClip.class, pasted.getFirst());

        // 1. Independent ID + preserved actor references & all parameters
        assertNotEquals(follow.getId(), copy.getId());
        assertEquals(actorId, copy.getLookAtActorId());
        assertEquals(aimActorId, copy.aimActorId());
        assertEquals(FollowPathClip.Anchor.EYES, copy.anchor);
        assertEquals(FollowPathClip.Anchor.BODY, copy.aim);
        assertEquals("head", copy.positionBone);
        assertEquals("body", copy.aimBone);
        assertEquals(0.45f, copy.smoothing(), 1e-4f);
        assertEquals(customEasing, copy.easing);
        assertFalse(copy.local);
        assertEquals(new Vec3d(1.5, 2.5, -5.0), copy.offset);
        assertEquals(new Vec3d(10.0, 68.0, 12.0), copy.fallback);
        assertEquals(78f, copy.getFovOverride(), 1e-4f);
        assertEquals(new Vec3d(2.0, 3.0, -6.0), copy.keys().get(0.5f));

        // 2. Mutating copy does NOT affect original
        copy.setSmoothing(0.9f);
        copy.offset = new Vec3d(9.0, 9.0, 9.0);
        copy.put(0.5f, new Vec3d(50.0, 50.0, 50.0));
        copy.setFovOverride(110f);
        assertEquals(0.45f, follow.smoothing(), 1e-4f);
        assertEquals(new Vec3d(1.5, 2.5, -5.0), follow.offset);
        assertEquals(new Vec3d(2.0, 3.0, -6.0), follow.keys().get(0.5f));
        assertEquals(78f, follow.getFovOverride(), 1e-4f);

        // 3. Undo/Redo preserves actor references cleanly
        history.undo();
        assertTrue(camB.getCameraPathClips().isEmpty());
        history.redo();
        assertEquals(1, camB.getCameraPathClips().size());
        FollowPathClip redone = assertInstanceOf(FollowPathClip.class, camB.getCameraPathClips().getFirst());
        assertEquals(actorId, redone.getLookAtActorId());
        assertEquals(aimActorId, redone.aimActorId());

        // 4. Persistence save & reload preserves Follow copy & actor references
        Path file = tempDir.resolve("follow_b1r1.json");
        assertTrue(TimelineModelPersistence.saveToFile(model, new TimelineViewportState(), file));
        TimelineModel loaded = newModel(30f);
        assertNotNull(TimelineModelPersistence.loadFromFile(loaded, new TimelineViewportState(), file));
        FollowPathClip loadedCopy = assertInstanceOf(FollowPathClip.class,
                loaded.getTracks().get(1).getCameraPathClips().getFirst());
        assertEquals(actorId, loadedCopy.getLookAtActorId());
        assertEquals(aimActorId, loadedCopy.aimActorId());
        assertEquals(110f, loadedCopy.getFovOverride(), 1e-4f);
        assertEquals(0.9f, loadedCopy.smoothing(), 1e-4f);

        // 5. Missing actor target falls back safely without throwing
        var sampler = new CameraTrackSampler();
        var fallbackSample = sampler.sampleSnapshot(loaded.getTracks().get(1), List.of(), 10f).orElseThrow();
        assertTrue(Double.isFinite(fallbackSample.position().lengthSquared()));
        assertEquals(110f, fallbackSample.fov(), 1e-2f);
    }

    @Test
    void t06_lockedTrackStillBlocksEditingAndPaste() {
        TimelineModel model = newModel(20f);
        TimelineTrack camA = new TimelineTrack("CamA", TrackType.CAMERA);
        TimelineTrack camLocked = new TimelineTrack("CamLocked", TrackType.CAMERA);
        CustomPathClip src = new CustomPathClip("Src", 0f, 4f);
        camA.addCameraPathClip(src);
        camLocked.setLocked(true);
        model.addTrack(camA);
        model.addTrack(camLocked);

        TimelineCommandHistory history = new TimelineCommandHistory();
        ClipboardManager clipboard = ClipboardManager.getInstance();
        clipboard.copyPathClip(src);
        assertTrue(clipboard.pastePathClipsToTrack(camLocked, model, history, 2f).isEmpty());
        assertTrue(camLocked.getCameraPathClips().isEmpty());
        assertFalse(history.canUndo());
    }

    @Test
    void t07_nonCameraClipCrossTrackMoveUnaffected() {
        TimelineModel model = newModel(20f);
        TimelineTrack t1 = new TimelineTrack("Container1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Container2", TrackType.CONTAINER);
        TimelineClip clip = new TimelineClip("BlockClip", 1f, 5f, 0xFF66CCFF);
        t1.addClip(clip);
        model.addTrack(t1);
        model.addTrack(t2);

        TimelineCommandHistory history = new TimelineCommandHistory();
        assertEquals(TimelineCommand.Result.APPLIED,
                history.executeCommand(new MoveClipCommand(model, clip, t1, t2, 1f, 5f, 3f, 7f)));
        assertFalse(t1.getClips().contains(clip));
        assertTrue(t2.getClips().contains(clip));
        assertEquals(3f, clip.getStartTime(), 1e-4f);
    }
}
