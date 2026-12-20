package com.director.ui.timeline.interaction;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.interaction.TimelineDragHandles.TrackReorderHandle;
import com.director.ui.timeline.interaction.TimelineInteractionManager.InteractionMode;
import com.director.ui.timeline.render.TimelineRenderer;
import com.director.ui.timeline.render.TimelineRowLayout;
import com.director.ui.timeline.render.TimelineTrackRenderer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class TimelineTrackDragHandlerTest {

    @Test
    void computeInsertionSlotHandlesUniformAndVariableRowHeights() {
        // 3 tracks: track 0 height=30, track 1 height=30 + 2 child rows (2*20=40), track 2 height=30; gap=2
        // track 0: [0, 32)   mid=16
        // track 1: [32, 104) mid=68
        // track 2: [104, 134) mid=119
        TimelineRowLayout layout = new TimelineRowLayout(
                new float[]{30f, 30f, 30f}, 2f, 20f, 0, 2, 0);

        assertEquals(0, TimelineTrackDragHandler.computeInsertionSlot(layout, -10f));
        assertEquals(0, TimelineTrackDragHandler.computeInsertionSlot(layout, 15.9f));
        assertEquals(1, TimelineTrackDragHandler.computeInsertionSlot(layout, 16.1f));
        assertEquals(1, TimelineTrackDragHandler.computeInsertionSlot(layout, 67.9f));
        assertEquals(2, TimelineTrackDragHandler.computeInsertionSlot(layout, 68.1f));
        assertEquals(2, TimelineTrackDragHandler.computeInsertionSlot(layout, 118.9f));
        assertEquals(3, TimelineTrackDragHandler.computeInsertionSlot(layout, 119.1f));
        assertEquals(3, TimelineTrackDragHandler.computeInsertionSlot(layout, 500f));
    }

    @Test
    void insertionSlotToTargetIndexMatchesMoveTrackSemantics() {
        // 3 tracks: [A(0), B(1), C(2)]
        assertEquals(0, TimelineTrackDragHandler.insertionSlotToTargetIndex(0, 0, 3));
        assertEquals(0, TimelineTrackDragHandler.insertionSlotToTargetIndex(0, 1, 3));
        assertEquals(1, TimelineTrackDragHandler.insertionSlotToTargetIndex(0, 2, 3));
        assertEquals(2, TimelineTrackDragHandler.insertionSlotToTargetIndex(0, 3, 3));

        assertEquals(0, TimelineTrackDragHandler.insertionSlotToTargetIndex(1, 0, 3));
        assertEquals(1, TimelineTrackDragHandler.insertionSlotToTargetIndex(1, 1, 3));
        assertEquals(1, TimelineTrackDragHandler.insertionSlotToTargetIndex(1, 2, 3));
        assertEquals(2, TimelineTrackDragHandler.insertionSlotToTargetIndex(1, 3, 3));

        assertEquals(0, TimelineTrackDragHandler.insertionSlotToTargetIndex(2, 0, 3));
        assertEquals(1, TimelineTrackDragHandler.insertionSlotToTargetIndex(2, 1, 3));
        assertEquals(2, TimelineTrackDragHandler.insertionSlotToTargetIndex(2, 2, 3));
        assertEquals(2, TimelineTrackDragHandler.insertionSlotToTargetIndex(2, 3, 3));
    }

    @Test
    void insertionLineContentYAlignsWithTrackBoundaries() {
        TimelineRowLayout layout = new TimelineRowLayout(30f, 2f, 20f, 0, 1, 0);
        assertEquals(0f, TimelineTrackDragHandler.insertionLineContentY(layout, 0), 0.001f);
        assertEquals(layout.trackTop(1), TimelineTrackDragHandler.insertionLineContentY(layout, 1), 0.001f);
        assertEquals(layout.trackTop(2), TimelineTrackDragHandler.insertionLineContentY(layout, 2), 0.001f);
        assertEquals(layout.totalHeight(), TimelineTrackDragHandler.insertionLineContentY(layout, 3), 0.001f);
    }

    @Test
    void draggableHeaderAreaExcludesRightControlButtons() {
        float contentX = 200f;
        float separatorX = contentX + TimelineTrackRenderer.getNameButtonsSeparatorOffset();
        assertTrue(TimelineTrackDragHandler.isInDraggableHeaderArea(separatorX - 1f, contentX));
        assertFalse(TimelineTrackDragHandler.isInDraggableHeaderArea(separatorX, contentX));
        assertFalse(TimelineTrackDragHandler.isInDraggableHeaderArea(contentX - 10f, contentX));
    }

    @Test
    void autoScrollDeltaTriggersOnlyNearTopAndBottomEdges() {
        float trackAreaTop = 100f;
        float viewportH = 200f;
        assertTrue(TimelineTrackDragHandler.computeAutoScrollDelta(105f, trackAreaTop, viewportH, 0.016f) < 0f);
        assertEquals(0f, TimelineTrackDragHandler.computeAutoScrollDelta(200f, trackAreaTop, viewportH, 0.016f), 0.0001f);
        assertTrue(TimelineTrackDragHandler.computeAutoScrollDelta(295f, trackAreaTop, viewportH, 0.016f) > 0f);
    }

    @Test
    void finishInteractionExecutesUndoableMoveAndPreservesHiddenState() {
        TimelineViewportState viewportState = new TimelineViewportState();
        TimelineModel model = new TimelineModel(viewportState, false);
        TimelineTrack t0 = new TimelineTrack("Container 1", TrackType.CONTAINER);
        TimelineTrack t1 = new TimelineTrack("Camera 1", TrackType.CAMERA);
        TimelineTrack t2 = new TimelineTrack("Season 1", TrackType.SEASON);
        t0.setVisible(false);
        model.addTrack(t0);
        model.addTrack(t1);
        model.addTrack(t2);

        TimelineInteractionManager interactionManager = new TimelineInteractionManager();
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelineRenderer renderer = new TimelineRenderer(model, viewportState);
        AtomicInteger dataChanges = new AtomicInteger();

        TimelineTrackDragHandler handler = new TimelineTrackDragHandler(
                model, interactionManager, history, renderer, dataChanges::incrementAndGet);

        // 1) 未超过阈值的点击不触发移动
        TrackReorderHandle inactive = new TrackReorderHandle(t0, 0, 100f);
        inactive.targetIndex = 2;
        inactive.active = false;
        assertTrue(handler.finishInteraction(InteractionMode.DRAG_TRACK_REORDER, inactive));
        assertEquals(List.of(t0, t1, t2), model.getTracks());
        assertEquals(0, dataChanges.get());
        assertFalse(history.canUndo());

        // 2) 超过阈值后松手提交 MoveTrackCommand，隐藏状态保持不变
        TrackReorderHandle active = new TrackReorderHandle(t0, 0, 100f);
        active.active = true;
        active.insertSlot = 3;
        active.targetIndex = 2;
        assertTrue(handler.finishInteraction(InteractionMode.DRAG_TRACK_REORDER, active));
        assertEquals(List.of(t1, t2, t0), model.getTracks());
        assertEquals(1, dataChanges.get());
        assertFalse(t0.isVisible());

        // 3) 支持撤销与重做
        assertTrue(history.canUndo());
        history.undo();
        assertEquals(List.of(t0, t1, t2), model.getTracks());
        assertTrue(history.canRedo());
        history.redo();
        assertEquals(List.of(t1, t2, t0), model.getTracks());
    }

    @Test
    void lockedTrackRejectsDragMoveAndRename() {
        TimelineViewportState viewportState = new TimelineViewportState();
        TimelineModel model = new TimelineModel(viewportState, false);
        TimelineTrack locked = new TimelineTrack("Locked Track", TrackType.CONTAINER);
        TimelineTrack other = new TimelineTrack("Other Track", TrackType.CAMERA);
        locked.setLocked(true);
        model.addTrack(locked);
        model.addTrack(other);

        TimelineInteractionManager interactionManager = new TimelineInteractionManager();
        TimelineCommandHistory history = new TimelineCommandHistory();
        TimelineRenderer renderer = new TimelineRenderer(model, viewportState);
        AtomicInteger dataChanges = new AtomicInteger();
        TimelineTrackDragHandler handler = new TimelineTrackDragHandler(
                model, interactionManager, history, renderer, dataChanges::incrementAndGet);

        // 1) 拖拽启动被拒绝
        assertFalse(handler.startCandidate(TimelineHitResult.track(locked, 0), 40f, 10f, 200f));
        assertFalse(interactionManager.isInteracting());

        // 2) 即使直接提交手柄也不会移动
        TrackReorderHandle handle = new TrackReorderHandle(locked, 0, 10f);
        handle.active = true;
        handle.targetIndex = 1;
        assertTrue(handler.finishInteraction(InteractionMode.DRAG_TRACK_REORDER, handle));
        assertEquals(List.of(locked, other), model.getTracks());
        assertEquals(0, dataChanges.get());

        // 3) MoveTrackCommand 拒绝移动锁定轨道
        var moveResult = history.executeCommand(new com.director.ui.timeline.commands.MoveTrackCommand(model, 0, 1));
        assertEquals(com.director.ui.timeline.commands.TimelineCommand.Result.REJECTED, moveResult);
        assertEquals(List.of(locked, other), model.getTracks());

        // 4) RenameTrackCommand 拒绝重命名锁定轨道
        var renameResult = history.executeCommand(new com.director.ui.timeline.commands.RenameTrackCommand(model, locked, "Renamed"));
        assertEquals(com.director.ui.timeline.commands.TimelineCommand.Result.REJECTED, renameResult);
        assertEquals("Locked Track", locked.getName());
    }
}
