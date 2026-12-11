package com.director.timeline;

import com.director.lighting.LightKeyframe;
import com.director.lighting.LightTimelineClip;
import com.director.lighting.PointLight;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.entity.EntityStateClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.navigation.TimelineNavigationPoints;
import com.director.timeline.navigation.TimelineViewRange;
import com.director.ui.timeline.commands.MoveTrackCommand;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimelineInteractionSuggestionsTest {
    @Test void tickStepsAreOneTwentiethAndOtherUnitsUseTheFrameRate() {
        assertEquals(0.05f, TimelineNavigationPoints.stepSeconds(24f, TimelineNavigationPoints.TIME_UNIT_TICKS), 1e-6f);
        assertEquals(1f / 30f, TimelineNavigationPoints.stepSeconds(30f, 0), 1e-6f);
        assertEquals(1f / 20f, TimelineNavigationPoints.stepSeconds(0f, 1), 1e-6f);
    }

    @Test void frameStepClampsAtBothEnds() {
        assertEquals(0f, TimelineNavigationPoints.shift(0f, 10f, 0.05f, false), 1e-6f);
        assertEquals(10f, TimelineNavigationPoints.shift(10f, 10f, 0.05f, true), 1e-6f);
        assertEquals(1.05f, TimelineNavigationPoints.shift(1f, 10f, 0.05f, true), 1e-6f);
    }

    @Test void neighborSkipsThePointUnderThePlayhead() {
        assertNull(TimelineNavigationPoints.neighbor(1f, List.of(1f), true));
        assertNull(TimelineNavigationPoints.neighbor(1f, List.of(1.00005f), true));
        assertEquals(1.0002f, TimelineNavigationPoints.neighbor(1f, List.of(1f, 1.0002f), true), 1e-6f);
        assertEquals(0.5f, TimelineNavigationPoints.neighbor(1f, List.of(0.5f, 1f), false), 1e-6f);
        assertNull(TimelineNavigationPoints.neighbor(1f, List.of(0.99995f), false));
    }

    @Test void editPointsStayOnTheSelectedTrackAndAlwaysIncludeMarkers() {
        TimelineModel model = model();
        TimelineTrack selected = new TimelineTrack("selected", TrackType.TIME);
        TimelineClip clip = new TimelineClip("clip", 1f, 3f, 0);
        clip.addKeyframe(1.5f);
        assertTrue(selected.addClip(clip));
        TimelineTrack other = new TimelineTrack("other", TrackType.TIME);
        assertTrue(other.addClip(new TimelineClip("other", 6f, 7f, 0)));
        TimelineTrack camera = new TimelineTrack("camera", TrackType.CAMERA);
        CustomPathClip path = new CustomPathClip("path", 2f, 5f);
        path.addKeyframe(new CameraKeyframe("path-key", 2.5f));
        camera.addCameraPathClip(path);
        camera.addAutomationKeyframe(new CameraKeyframe("auto", 8f));
        model.addTrack(selected);
        model.addTrack(other);
        model.addTrack(camera);
        model.addMarker(new TimelineMarker("mark", 4f));

        List<Float> points = TimelineNavigationPoints.editPoints(model, selected);
        assertTrue(points.contains(1f));
        assertTrue(points.contains(3f));
        assertTrue(points.contains(1.5f));
        assertTrue(points.contains(4f));
        assertFalse(points.contains(6f));
        assertFalse(points.contains(7f));
        assertFalse(points.contains(2.5f));
        assertFalse(points.contains(8f));

        List<Float> cameraPoints = TimelineNavigationPoints.editPoints(model, camera);
        assertTrue(cameraPoints.contains(2f));
        assertTrue(cameraPoints.contains(5f));
        assertTrue(cameraPoints.contains(2.5f));
        assertTrue(cameraPoints.contains(8f));
        assertTrue(cameraPoints.contains(4f));
        assertFalse(cameraPoints.contains(1.5f));
    }

    @Test void selectedClipChoosesTheTrackThatMoves() {
        TimelineModel model = model();
        TimelineTrack first = new TimelineTrack("first", TrackType.TIME);
        TimelineTrack second = new TimelineTrack("second", TrackType.TIME);
        TimelineClip clip = new TimelineClip("clip", 0f, 1f, 0);
        assertTrue(second.addClip(clip));
        model.addTrack(first);
        model.addTrack(second);
        model.selectItem(clip, false);
        assertSame(second, TimelineNavigationPoints.trackForSelection(model));
        int index = model.getTracks().indexOf(second);
        new MoveTrackCommand(model, index, index - 1).execute();
        assertSame(second, model.getTracks().getFirst());
    }

    @Test void visibleRangeFollowsTheScrollWindowPastTheDuration() {
        assertEquals(0f, TimelineViewRange.start(0f, 80f), 1e-6f);
        assertEquals(5f, TimelineViewRange.end(0f, 400f, 80f, 10f), 1e-4f);
        assertEquals(10f, TimelineViewRange.start(800f, 80f), 1e-4f);
        assertEquals(15f, TimelineViewRange.end(800f, 400f, 80f, 10f), 1e-4f);
    }

    @Test void splitKeepsEachSideAndUndoRestoresTheOriginalClip() {
        TimelineModel model = model();
        TimelineTrack track = new TimelineTrack("time", TrackType.TIME);
        TimelineClip clip = new TimelineClip("clip", 0f, 4f, 0);
        clip.addKeyframe(1f);
        clip.addKeyframe(3f);
        assertTrue(track.addClip(clip));
        model.addTrack(track);

        SplitClipCommand command = new SplitClipCommand(model, track, clip, 2f);
        assertEquals(TimelineCommand.Result.APPLIED, command.executeResult());
        assertEquals(2f, clip.getEndTime(), 1e-4f);
        assertTrue(hasKey(clip, 1f));
        assertFalse(hasKey(clip, 3f));
        TimelineClip right = command.rightClip();
        assertEquals(2f, right.getStartTime(), 1e-4f);
        assertEquals(4f, right.getEndTime(), 1e-4f);
        assertFalse(hasKey(right, 1f));
        assertTrue(hasKey(right, 3f));
        assertEquals(2, track.getClips().size());

        command.undo();
        assertEquals(1, track.getClips().size());
        assertSame(clip, track.getClips().getFirst());
        assertEquals(4f, clip.getEndTime(), 1e-4f);
        assertTrue(hasKey(clip, 1f));
        assertTrue(hasKey(clip, 3f));

        assertEquals(TimelineCommand.Result.APPLIED, command.executeResult());
        assertEquals(2, track.getClips().size());
        assertSame(right, command.rightClip());
    }

    @Test void audioAndLightClipsCanSplit() {
        TimelineModel model = model();
        TimelineTrack audioTrack = new TimelineTrack("audio", TrackType.AUDIO);
        AudioTimelineClip audio = new AudioTimelineClip("voice", 0f, 4f, 0);
        assertTrue(audioTrack.addClip(audio));
        assertTrue(SplitClipCommand.canSplit(audio, 2f));
        assertEquals(TimelineCommand.Result.APPLIED, new SplitClipCommand(model, audioTrack, audio, 2f).executeResult());
        assertEquals(2, audioTrack.getClips().size());

        PointLight light = PointLight.create(0, 0, 0);
        TimelineTrack lightTrack = new TimelineTrack("light", TrackType.LIGHT);
        LightTimelineClip clip = new LightTimelineClip(light.name(), 0f, 4f, light.id());
        clip.addKeyframe(new LightKeyframe(1f, light));
        clip.addKeyframe(new LightKeyframe(3f, light));
        assertTrue(lightTrack.addClip(clip));
        SplitClipCommand command = new SplitClipCommand(model, lightTrack, clip, 2f);
        assertEquals(TimelineCommand.Result.APPLIED, command.executeResult());
        assertEquals(light.id(), ((LightTimelineClip) command.rightClip()).lightId());
        assertTrue(hasKey(clip, 1f));
        assertTrue(hasKey(command.rightClip(), 3f));
    }

    @Test void refusedSplitsLeaveTheModelUntouched() {
        TimelineModel model = model();
        assertRefused(model, entityClip(model), 2f);
        assertRefused(model, boundClip(model), 2f);
        assertRefused(model, placed(model, new TimelineClip("actor", 0f, 4f, 0), TrackType.ACTOR), 2f);
        assertRefused(model, placed(model, new TimelineClip("blocks", 0f, 4f, 0), TrackType.CONTAINER), 2f);
        TimelineClip locked = placed(model, new TimelineClip("locked", 0f, 4f, 0), TrackType.TIME);
        locked.getParentTrack().setLocked(true);
        assertRefused(model, locked, 2f);
        TimelineClip margin = placed(model, new TimelineClip("margin", 0f, 4f, 0), TrackType.TIME);
        assertFalse(SplitClipCommand.canSplit(margin, 0.04f));
        assertFalse(SplitClipCommand.canSplit(margin, 3.96f));
        assertEquals(TimelineCommand.Result.NO_CHANGE, new SplitClipCommand(model, margin.getParentTrack(), margin, 0.04f).executeResult());
        assertEquals(4f, margin.getEndTime(), 1e-4f);
        assertEquals(1, margin.getParentTrack().getClips().size());
    }

    private static void assertRefused(TimelineModel model, TimelineClip clip, float time) {
        assertFalse(SplitClipCommand.canSplit(clip, time));
        float end = clip.getEndTime();
        int count = clip.getParentTrack().getClips().size();
        assertEquals(TimelineCommand.Result.NO_CHANGE,
                new SplitClipCommand(model, clip.getParentTrack(), clip, time).executeResult());
        assertEquals(end, clip.getEndTime(), 1e-4f);
        assertEquals(count, clip.getParentTrack().getClips().size());
    }

    private static TimelineClip entityClip(TimelineModel model) {
        EntityTimelineClip clip = new EntityTimelineClip(new EntityStateClip("state", 0f, 4f), 0);
        TimelineTrack track = new TimelineTrack("entity", TrackType.TIME);
        assertTrue(track.addClip(clip));
        model.addTrack(track);
        return clip;
    }

    private static TimelineClip boundClip(TimelineModel model) {
        TimelineClip clip = placed(model, new TimelineClip("bound", 0f, 4f, 0), TrackType.TIME);
        clip.setBoundContainerId(UUID.randomUUID());
        return clip;
    }

    private static TimelineClip placed(TimelineModel model, TimelineClip clip, TrackType type) {
        TimelineTrack track = new TimelineTrack(type.name(), type);
        assertTrue(track.addClip(clip));
        model.addTrack(track);
        return clip;
    }

    private static boolean hasKey(TimelineClip clip, float time) {
        return clip.getClipKeyframes().stream().anyMatch(key -> Math.abs(key.getTime() - time) < 0.0001f);
    }

    private static TimelineModel model() {
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(10f);
        return model;
    }
}
