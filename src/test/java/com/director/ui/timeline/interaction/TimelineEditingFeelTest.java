package com.director.ui.timeline.interaction;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.playback.camera.CameraCurveChannels;
import com.director.timeline.playback.camera.TimelineCameraPathManager;
import com.director.ui.timeline.commands.BatchMoveKeyframeTimesCommand;
import com.director.ui.timeline.commands.SetCameraKeyframeChannelCommand;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TimelineEditingFeelTest {
    @Test void groupedClipMoveIsOneUndoAndACollisionMovesNothing() {
        var model = model();
        var track = new TimelineTrack("clips", TrackType.CONTAINER);
        var clip = new TimelineClip("clip", 0, 8, 0);
        var first = new ClipKeyframe(1f);
        var second = new ClipKeyframe(2f);
        clip.addKeyframe(first);
        clip.addKeyframe(second);
        track.addClip(clip);
        model.addTrack(track);
        model.selectItem(first, false);
        model.selectItem(second, true);
        var history = new TimelineCommandHistory();
        var moves = TimelineKeyframeMoves.clipMoves(model, clip, first, 1f, 1.6f);
        assertEquals(TimelineCommand.Result.APPLIED, history.executeCommand(new BatchMoveKeyframeTimesCommand(model, moves, 0.6f)));
        assertEquals(1.6f, first.getTime(), 0.0001f);
        assertEquals(2.6f, second.getTime(), 0.0001f);
        assertEquals("成组移动 2 个关键帧 +12 tick", history.visibleHistory(30).get(0).description());
        assertTrue(history.undo());
        assertEquals(1f, first.getTime(), 0.0001f);
        assertEquals(2f, second.getTime(), 0.0001f);

        var blocked = new ClipKeyframe(2.6f);
        clip.addKeyframe(blocked);
        var rejected = TimelineKeyframeMoves.clipMoves(model, clip, first, 1f, 1.6f);
        assertEquals(TimelineCommand.Result.NO_CHANGE, history.executeCommand(new BatchMoveKeyframeTimesCommand(model, rejected, 0.6f)));
        assertEquals(1f, first.getTime(), 0.0001f);
        assertEquals(2f, second.getTime(), 0.0001f);
        assertEquals(0, history.getUndoSize());
    }

    @Test void singleMoveDescriptionUsesTicks() {
        var model = model();
        var command = new com.director.ui.timeline.commands.MoveClipKeyframeCommand(model, null, null, new ClipKeyframe(1f), 1f, 1.6f);
        assertEquals("移动关键帧 +12 tick", command.getDescription());
    }

    @Test void historyJumpRestoresAnEarlierStepAndGraysTheFuture() {
        var model = model();
        var history = new TimelineCommandHistory();
        int[] value = {0};
        history.executeCommand(new StateChangeCommand(model, "改 FOV 60→75", () -> value[0] = 0, () -> value[0] = 1));
        history.executeCommand(new StateChangeCommand(model, "移动关键帧 +12 tick", () -> value[0] = 1, () -> value[0] = 2));
        history.executeCommand(new StateChangeCommand(model, "删除轨道 B", () -> value[0] = 2, () -> value[0] = 3));
        assertTrue(history.undo());
        var rows = history.visibleHistory(30);
        assertEquals(3, rows.size());
        assertEquals("改 FOV 60→75", rows.get(0).description());
        assertFalse(rows.get(0).current());
        assertFalse(rows.get(0).future());
        assertEquals(-1, rows.get(0).distance());
        assertTrue(rows.get(1).current());
        assertFalse(rows.get(1).future());
        assertEquals(0, rows.get(1).distance());
        assertTrue(rows.get(2).future());
        assertEquals(1, rows.get(2).distance());
        history.jump(0);
        assertEquals(2, value[0]);
        history.jump(rows.get(0).distance());
        assertEquals(1, value[0]);
        assertTrue(history.visibleHistory(30).get(0).current());
        assertTrue(history.visibleHistory(30).get(2).future());
        history.jump(2);
        assertEquals(3, value[0]);
        var done = history.visibleHistory(30);
        assertTrue(done.get(2).current());
        assertFalse(done.get(0).future());
        assertFalse(done.get(2).future());
    }

    @Test void fovChannelDescriptionKeepsTheOldValueUntilExecute() {
        var key = new CameraKeyframe("shot", 1f);
        key.setFov(60f);
        var command = new SetCameraKeyframeChannelCommand(model(), key, CameraCurveChannels.FOV, 75f);
        assertEquals("改 FOV 60→75", command.getDescription());
        assertEquals(60f, key.getFov(), 0.0001f);
    }

    @Test void manualBezierHandlePullsTheSampledPosition() {
        var straight = new CameraKeyframe("a", 0f);
        straight.setPosition(new org.joml.Vector3f(0, 0, 0));
        straight.setKeyType(CameraKeyframe.KeyType.MANUAL_BEZIER);
        straight.setHandleMode(CameraKeyframe.HandleMode.AUTO);
        var end = new CameraKeyframe("b", 2f);
        end.setPosition(new org.joml.Vector3f(4, 0, 0));
        var manager = new TimelineCameraPathManager();
        manager.setKeyframes(java.util.List.of(straight, end));
        double automatic = manager.sample(1f).orElseThrow().position().y;
        straight.setHandleMode(CameraKeyframe.HandleMode.FREE);
        straight.setBezierOutHandle(new org.joml.Vector3f(1, 12, 0));
        manager.setKeyframes(java.util.List.of(straight, end));
        double pulled = manager.sample(1f).orElseThrow().position().y;
        assertTrue(pulled > automatic + 1.0);
    }

    private static TimelineModel model() {
        var model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        model.setDuration(10f);
        return model;
    }
}
