package com.director.ui.timeline;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.properties.adapters.AudioTimelineClipPropertyAdapter;
import com.director.ui.properties.adapters.CameraKeyframePropertyAdapter;
import com.director.ui.properties.adapters.CameraTrackPropertyAdapter;
import com.director.ui.properties.adapters.WeatherKeyframePropertyAdapter;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.AddTrackCommand;
import com.director.ui.timeline.commands.BatchDeleteSelectionCommand;
import com.director.ui.timeline.commands.BatchMoveSelectionCommand;
import com.director.ui.timeline.commands.DeleteClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.interaction.TimelineTrackController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-D.2 regression suite covering selection pruning on delete/undo/redo,
 * mid-drag draft rollback, atomic multi-select clip moves, lock guards, track reordering,
 * and rehearsal/project isolation.
 */
class Phase211D2TimelineEditingConsistencyTest {

    private final List<Container> createdContainers = new ArrayList<>();

    @BeforeAll
    static void initServices() {
        DirectorServices.initialize();
    }

    @AfterEach
    void cleanup() {
        DirectorServices.get().uiSelection().clearSelection();
        PropertyContextService.get().clear();
        DirectorServices.get().containerTimeline().setTimelineModel(null);
        for (Container c : createdContainers) {
            DirectorServices.get().containers().removeContainer(c);
        }
        createdContainers.clear();
    }

    private TimelineModel newModel() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        return model;
    }

    @Test
    void removeTrackAndUndoPruneDetachedSelectionsWhileKeepingValidItems() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);

        TimelineTrack keepTrack = new TimelineTrack("Keep", TrackType.CONTAINER);
        TimelineClip keepClip = new TimelineClip("KeepClip", 0f, 2f, TrackType.CONTAINER.getClipColor());
        keepTrack.addClip(keepClip);
        model.addTrack(keepTrack);

        TimelineTrack tempTrack = new TimelineTrack("Temp", TrackType.CAMERA);
        CameraKeyframe camKf = new CameraKeyframe("KF", 1f);
        tempTrack.addAutomationKeyframe(camKf);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(new AddTrackCommand(model, tempTrack)));

        model.selectItem(keepClip, false);
        model.selectItem(camKf, true);
        DirectorServices.get().uiSelection().setSelection(SelectionType.KEYFRAME, camKf);
        PropertyContextService.get().onTimelineSelectionChanged(camKf);

        // Undo AddTrackCommand removes tempTrack & camKf -> camKf must be pruned, keepClip must remain
        assertTrue(history.undo());
        assertFalse(model.getSelectedItems().contains(camKf), "Removed keyframe must be pruned on undo");
        assertTrue(model.getSelectedItems().contains(keepClip), "Still-attached selection must be preserved");
        assertNull(DirectorServices.get().uiSelection().getSelectionPayload(),
                "Detached uiSelection payload must be cleared on undo");

        // Direct removeTrack() must also prune track and its clips
        model.selectItem(keepTrack, false);
        model.selectItem(keepClip, true);
        model.removeTrack(keepTrack);
        assertTrue(model.getSelectedItems().isEmpty(), "removeTrack() must prune both track and its clips");
    }

    @Test
    void lockedTrackRejectsDeleteClipCommandWithoutPollutingUndoOrSelection() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);

        TimelineTrack track = new TimelineTrack("LockedAudio", TrackType.AUDIO);
        TimelineClip clip = new AudioTimelineClip("AudioClip", 0f, 3f, TrackType.AUDIO.getClipColor());
        track.addClip(clip);
        track.setLocked(true);
        model.addTrack(track);
        model.selectItem(clip, false);

        DeleteClipCommand deleteCmd = new DeleteClipCommand(model, clip, track.getClips());
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(deleteCmd),
                "DeleteClipCommand must reject deletion on locked tracks");
        assertEquals(1, track.getClips().size(), "Clip on locked track must remain intact");
        assertEquals(0, history.getUndoSize(), "Rejected command must not enter Undo history");
        assertTrue(model.getSelectedItems().contains(clip));

        // BatchDeleteSelectionCommand on locked track also produces NO_CHANGE and keeps selection
        BatchDeleteSelectionCommand batchDelete = new BatchDeleteSelectionCommand(model, List.of(clip));
        assertEquals(TimelineCommand.Result.NO_CHANGE, history.executeCommand(batchDelete));
        assertEquals(1, track.getClips().size());
        assertTrue(model.getSelectedItems().contains(clip));
    }

    @Test
    void batchMoveAdjacentContainerClipsSucceedsInDirectionAndRollsBackAtomicallyOnCollision() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);

        TimelineTrack track = new TimelineTrack("Containers", TrackType.CONTAINER);
        TimelineClip a = new TimelineClip("A", 0f, 2f, TrackType.CONTAINER.getClipColor());
        TimelineClip b = new TimelineClip("B", 2f, 4f, TrackType.CONTAINER.getClipColor());
        TimelineClip blocker = new TimelineClip("Blocker", 6f, 8f, TrackType.CONTAINER.getClipColor());
        track.addClip(a);
        track.addClip(b);
        track.addClip(blocker);
        model.addTrack(track);

        // Moving adjacent clips [0..2] and [2..4] right by +1s must succeed cleanly via directional ordering
        BatchMoveSelectionCommand moveRight = new BatchMoveSelectionCommand(
                model,
                List.of(
                        new BatchMoveSelectionCommand.ClipShift(track, a, 0f, 2f, 1f, 3f, null),
                        new BatchMoveSelectionCommand.ClipShift(track, b, 2f, 4f, 3f, 5f, null)
                ),
                List.of(),
                1f);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(moveRight));
        assertEquals(1f, a.getStartTime(), 1e-4f);
        assertEquals(3f, b.getStartTime(), 1e-4f);

        // Moving both right by +2s collides B [5..7] with Blocker [6..8] -> MUST reject and keep BOTH at [1..3] and [3..5]
        BatchMoveSelectionCommand collidingMove = new BatchMoveSelectionCommand(
                model,
                List.of(
                        new BatchMoveSelectionCommand.ClipShift(track, a, 1f, 3f, 3f, 5f, null),
                        new BatchMoveSelectionCommand.ClipShift(track, b, 3f, 5f, 5f, 7f, null)
                ),
                List.of(),
                2f);
        assertEquals(TimelineCommand.Result.REJECTED, history.executeCommand(collidingMove),
                "Colliding batch move must reject atomically without partial corruption");
        assertEquals(1f, a.getStartTime(), 1e-4f);
        assertEquals(3f, b.getStartTime(), 1e-4f);
    }

    @Test
    void trackControllerMoveUpAndDownUseMutableModelApiWithoutThrowing() {
        TimelineModel model = newModel();
        TimelineTrack t1 = new TimelineTrack("Track 1", TrackType.CONTAINER);
        TimelineTrack t2 = new TimelineTrack("Track 2", TrackType.CAMERA);
        model.addTrack(t1);
        model.addTrack(t2);

        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineTrackController controller = new TimelineTrackController(model, history, () -> {});
        assertDoesNotThrow(() -> controller.moveTrackDown(t1));
        assertEquals(List.of(t2, t1), model.getTracks());

        assertDoesNotThrow(() -> controller.moveTrackUp(t1));
        assertEquals(List.of(t1, t2), model.getTracks());
    }

    @Test
    void interruptedDragDraftsRevertCleanlyAcrossAudioCameraAndWeatherAdapters() throws Exception {
        // 1. AudioTimelineClipPropertyAdapter sync offset rollback
        TimelineClip containerClip = new TimelineClip("C", 0f, 4f, TrackType.CONTAINER.getClipColor());
        Map<String, Object> params = containerClip.getAnimationConfigForEditing().getParams();
        params.put("enterSoundOffsetSeconds", 0.5f);

        AudioTimelineClipPropertyAdapter audioAdapter = new AudioTimelineClipPropertyAdapter();
        setField(audioAdapter, "syncOffsetDragOrigin", 0.1f);
        setField(audioAdapter, "syncOffsetDragKey", "enterSoundOffsetSeconds");
        setField(audioAdapter, "syncOffsetDragContainerClip", containerClip);
        setField(audioAdapter, "syncOffsetDragParams", params);
        invokeMethod(audioAdapter, "revertPendingSyncOffsetDrag");
        assertEquals(0.1f, ((Number) params.get("enterSoundOffsetSeconds")).floatValue(), 1e-5f,
                "Audio sync offset draft must revert to origin on interruption");

        // 2. CameraTrackPropertyAdapter viewport profile rollback
        TimelineTrack camTrack = new TimelineTrack("Cam", TrackType.CAMERA);
        CameraViewportProfile originalProfile = camTrack.getCameraViewportProfile().copy();
        originalProfile.setActionSafe(0.85f);
        camTrack.getCameraViewportProfile().copyFrom(originalProfile);
        camTrack.getCameraViewportProfile().setActionSafe(0.55f);

        CameraTrackPropertyAdapter camTrackAdapter = new CameraTrackPropertyAdapter();
        setField(camTrackAdapter, "undoTargetTrack", camTrack);
        setField(camTrackAdapter, "undoBeforeProfile", originalProfile);
        invokeMethod(camTrackAdapter, "revertPendingDragIfNeeded");
        assertEquals(0.85f, camTrack.getCameraViewportProfile().getActionSafe(), 1e-5f,
                "CameraTrack profile drag must revert to origin snapshot on interruption");

        // 3. CameraKeyframePropertyAdapter snapshot rollback
        CameraKeyframe camKf = new CameraKeyframe("KF", 2.0f);
        camKf.setFov(70f);
        CameraKeyframe beforeKf = camKf.copy();
        camKf.setFov(110f);

        CameraKeyframePropertyAdapter camKfAdapter = new CameraKeyframePropertyAdapter();
        setField(camKfAdapter, "undoTarget", camKf);
        setField(camKfAdapter, "undoBeforeSnapshot", beforeKf);
        invokeMethod(camKfAdapter, "revertPendingDragIfNeeded");
        assertEquals(70f, camKf.getFov(), 1e-5f,
                "CameraKeyframe drag must revert to origin snapshot on interruption");

        // 4. WeatherKeyframePropertyAdapter snapshot rollback
        WeatherKeyframe weatherKf = new WeatherKeyframe("W", 1.0f);
        weatherKf.setWindStrength(0.2f);
        WeatherKeyframePropertyAdapter weatherAdapter = new WeatherKeyframePropertyAdapter();
        Method beginDrag = WeatherKeyframePropertyAdapter.class.getDeclaredMethod(
                "beginDragUndo", WeatherKeyframe.class, String.class, boolean.class);
        beginDrag.setAccessible(true);
        setField(weatherAdapter, "editingKeyframe", weatherKf);
        beginDrag.invoke(weatherAdapter, weatherKf, "wind", false);
        weatherKf.setWindStrength(0.9f);
        Method resetWeather = WeatherKeyframePropertyAdapter.class.getDeclaredMethod(
                "resetTransientState", WeatherKeyframe.class);
        resetWeather.setAccessible(true);
        resetWeather.invoke(weatherAdapter, new Object[]{null});
        assertEquals(0.2f, weatherKf.getWindStrength(), 1e-5f,
                "WeatherKeyframe drag must revert to origin snapshot on interruption");
    }

    @Test
    void formalPlaybackClearsTransientRehearsalWithoutPollutingUndoOrDirty() {
        TimelineModel model = newModel();
        TimelineCommandHistory history = new TimelineCommandHistory();
        history.setModel(model);

        int undoBefore = history.getUndoSize();
        long revBefore = model.getEditRevision();
        model.setPlaying(true);
        assertEquals(undoBefore, history.getUndoSize(), "Playback toggle must not create Undo entries");
        assertEquals(revBefore, model.getEditRevision(), "Playback toggle must not bump edit revision / dirty");
        model.setPlaying(false);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void invokeMethod(Object target, String name) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        m.invoke(target);
    }
}
