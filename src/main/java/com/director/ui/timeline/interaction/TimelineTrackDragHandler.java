package com.director.ui.timeline.interaction;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.timeline.commands.MoveTrackCommand;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.dialog.TrackRenameDialog;
import com.director.ui.timeline.interaction.TimelineDragHandles.TrackReorderHandle;
import com.director.ui.timeline.interaction.TimelineInteractionManager.InteractionMode;
import com.director.ui.timeline.render.TimelineColors;
import com.director.ui.timeline.render.TimelineRenderer;
import com.director.ui.timeline.render.TimelineRowLayout;
import com.director.ui.timeline.render.TimelineTrackRenderer;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiMouseCursor;

import java.util.Objects;

/**
 * 轨道头部拖拽上下排序处理器。
 *
 * <p>在轨道头部名称/空白区按住左键上下拖动超过阈值后进入排序模式，
 * 显示源轨道高亮与目标插入线；松手时通过 {@link MoveTrackCommand} 提交一次可撤销的移动。</p>
 */
public final class TimelineTrackDragHandler {

    static final float DRAG_THRESHOLD_PX = 5.0f;
    static final float AUTO_SCROLL_EDGE_PX = 28.0f;
    static final float AUTO_SCROLL_MAX_SPEED_PX_PER_SEC = 360.0f;

    private final TimelineModel model;
    private final TimelineInteractionManager interactionManager;
    private final TimelineCommandHistory commandHistory;
    private final TimelineRenderer renderer;
    private final Runnable onDataChanged;

    public TimelineTrackDragHandler(
            TimelineModel model,
            TimelineInteractionManager interactionManager,
            TimelineCommandHistory commandHistory,
            TimelineRenderer renderer,
            Runnable onDataChanged) {
        this.model = Objects.requireNonNull(model, "model");
        this.interactionManager = Objects.requireNonNull(interactionManager, "interactionManager");
        this.commandHistory = Objects.requireNonNull(commandHistory, "commandHistory");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
        this.onDataChanged = onDataChanged;
    }

    /**
     * 判断鼠标 X 是否位于轨道头部的可拖拽名称区（名称与右侧按钮分割线以左）。
     */
    public static boolean isInDraggableHeaderArea(float mouseX, float contentX) {
        float separatorX = contentX + TimelineTrackRenderer.getNameButtonsSeparatorOffset();
        return mouseX < separatorX;
    }

    /**
     * 根据当前内容坐标 Y 与轨道行布局，计算目标插入缝隙索引 {@code [0, trackCount]}。
     */
    public static int computeInsertionSlot(TimelineRowLayout layout, float contentY) {
        if (layout == null || layout.trackCount() <= 0) {
            return 0;
        }
        int count = layout.trackCount();
        for (int i = 0; i < count; i++) {
            float top = layout.trackTop(i);
            float bottom = (i + 1 < count) ? layout.trackTop(i + 1) : layout.totalHeight();
            float mid = (top + bottom) * 0.5f;
            if (contentY < mid) {
                return i;
            }
        }
        return count;
    }

    /**
     * 将插入缝隙索引 {@code insertSlot} 映射为 {@link TimelineModel#moveTrack(int, int)} 的目标索引。
     */
    public static int insertionSlotToTargetIndex(int sourceIndex, int insertSlot, int trackCount) {
        if (trackCount <= 1 || sourceIndex < 0 || sourceIndex >= trackCount) {
            return sourceIndex;
        }
        int clampedSlot = Math.max(0, Math.min(insertSlot, trackCount));
        int target = clampedSlot > sourceIndex ? clampedSlot - 1 : clampedSlot;
        return Math.max(0, Math.min(target, trackCount - 1));
    }

    /**
     * 计算插入线在内容坐标系中的 Y 位置。
     */
    public static float insertionLineContentY(TimelineRowLayout layout, int insertSlot) {
        if (layout == null || layout.trackCount() <= 0) {
            return 0f;
        }
        if (insertSlot <= 0) {
            return layout.trackTop(0);
        }
        if (insertSlot >= layout.trackCount()) {
            return layout.totalHeight();
        }
        return layout.trackTop(insertSlot);
    }

    /**
     * 计算拖动到视口顶部/底部边缘时的自动滚动增量（像素）。
     */
    public static float computeAutoScrollDelta(float mouseY, float trackAreaTop, float viewportH, float deltaTime) {
        if (viewportH <= 0f || deltaTime <= 0f || !Float.isFinite(deltaTime)) {
            return 0f;
        }
        float dt = Math.min(deltaTime, 0.1f);
        float topDist = mouseY - trackAreaTop;
        if (topDist < AUTO_SCROLL_EDGE_PX) {
            float factor = Math.min(1f, Math.max(0f, (AUTO_SCROLL_EDGE_PX - topDist) / AUTO_SCROLL_EDGE_PX));
            return -factor * AUTO_SCROLL_MAX_SPEED_PX_PER_SEC * dt;
        }
        float bottomDist = (trackAreaTop + viewportH) - mouseY;
        if (bottomDist < AUTO_SCROLL_EDGE_PX) {
            float factor = Math.min(1f, Math.max(0f, (AUTO_SCROLL_EDGE_PX - bottomDist) / AUTO_SCROLL_EDGE_PX));
            return factor * AUTO_SCROLL_MAX_SPEED_PX_PER_SEC * dt;
        }
        return 0f;
    }

    public boolean startCandidate(TimelineHitResult hit, float mouseX, float mouseY, float contentX) {
        if (hit == null || hit.type() != TimelineHitResult.HitType.TRACK_HEADER || hit.track() == null) {
            return false;
        }
        if (hit.track().isLocked() || model.getTrackCount() <= 1 || TrackRenameDialog.isEditingAny()) {
            return false;
        }
        if (!isInDraggableHeaderArea(mouseX, contentX)) {
            return false;
        }
        int sourceIndex = model.getTrackIndex(hit.track());
        if (sourceIndex < 0) {
            return false;
        }
        TrackReorderHandle handle = new TrackReorderHandle(hit.track(), sourceIndex, mouseY);
        interactionManager.startInteraction(
                InteractionMode.DRAG_TRACK_REORDER,
                handle,
                mouseX,
                mouseY,
                sourceIndex,
                sourceIndex);
        return true;
    }

    public void updateDrag(float mouseY, float trackAreaTop, float scrollY) {
        if (!interactionManager.isInteracting(InteractionMode.DRAG_TRACK_REORDER)) {
            return;
        }
        if (!(interactionManager.getActiveObject() instanceof TrackReorderHandle handle)) {
            interactionManager.cancelInteraction();
            return;
        }
        if (ImGui.isKeyPressed(ImGuiKey.Escape) || ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
            interactionManager.cancelInteraction();
            return;
        }

        if (!handle.active) {
            if (Math.abs(mouseY - handle.startMouseY) < DRAG_THRESHOLD_PX) {
                return;
            }
            handle.active = true;
        }

        TimelineRowLayout layout = renderer.getMath().getRowLayout();
        float contentY = (mouseY - trackAreaTop) + scrollY;
        int currentSource = model.getTrackIndex(handle.track);
        int effectiveSource = currentSource >= 0 ? currentSource : handle.sourceIndex;
        handle.insertSlot = computeInsertionSlot(layout, contentY);
        handle.targetIndex = insertionSlotToTargetIndex(effectiveSource, handle.insertSlot, model.getTrackCount());
        ImGui.setMouseCursor(ImGuiMouseCursor.ResizeNS);
    }

    public boolean finishInteraction(InteractionMode mode, Object activeObj) {
        if (mode != InteractionMode.DRAG_TRACK_REORDER || !(activeObj instanceof TrackReorderHandle handle)) {
            return false;
        }
        if (!handle.active || handle.track.isLocked()) {
            return true;
        }
        int currentIndex = model.getTrackIndex(handle.track);
        int trackCount = model.getTrackCount();
        if (currentIndex >= 0 && handle.targetIndex >= 0 && handle.targetIndex < trackCount
                && currentIndex != handle.targetIndex) {
            MoveTrackCommand cmd = new MoveTrackCommand(model, currentIndex, handle.targetIndex);
            TimelineCommand.Result result = commandHistory.executeCommand(cmd);
            if (result == TimelineCommand.Result.APPLIED && onDataChanged != null) {
                onDataChanged.run();
            }
        }
        return true;
    }

    public boolean isDraggingActive() {
        return interactionManager.isInteracting(InteractionMode.DRAG_TRACK_REORDER)
                && interactionManager.getActiveObject() instanceof TrackReorderHandle handle
                && handle.active;
    }

    public void updateHoverCursor(TimelineHitResult hit, float mouseX, float contentX) {
        if (hit == null || hit.type() != TimelineHitResult.HitType.TRACK_HEADER || hit.track() == null) {
            return;
        }
        if (hit.track().isLocked() || model.getTrackCount() <= 1 || TrackRenameDialog.isEditingAny()) {
            return;
        }
        if (isInDraggableHeaderArea(mouseX, contentX)) {
            ImGui.setMouseCursor(ImGuiMouseCursor.Hand);
        }
    }

    public void renderOverlay(
            ImDrawList drawList,
            float winX,
            float winW,
            float trackAreaTop,
            float viewportH,
            float scrollY) {
        if (!isDraggingActive() || drawList == null) {
            return;
        }
        TrackReorderHandle handle = (TrackReorderHandle) interactionManager.getActiveObject();
        TimelineRowLayout layout = renderer.getMath().getRowLayout();
        if (layout == null || layout.trackCount() <= 0) {
            return;
        }

        int currentSource = model.getTrackIndex(handle.track);
        int sourceIdx = currentSource >= 0 ? currentSource : handle.sourceIndex;
        if (sourceIdx >= 0 && sourceIdx < layout.trackCount()) {
            float srcTop = trackAreaTop + layout.trackTop(sourceIdx) - scrollY;
            float srcBottom = srcTop + layout.headerHeight(sourceIdx);
            drawList.addRectFilled(winX, srcTop, winX + winW, srcBottom, TimelineColors.rgba(100, 180, 255, 42));
            drawList.addRect(winX + 0.5f, srcTop + 0.5f, winX + winW - 0.5f, srcBottom - 0.5f,
                    TimelineColors.rgba(110, 195, 255, 165), 0f, 0, 1.0f);
        }

        if (handle.targetIndex != sourceIdx) {
            float rawLineY = trackAreaTop + insertionLineContentY(layout, handle.insertSlot) - scrollY;
            float lineY = Math.max(trackAreaTop + 1.5f, Math.min(trackAreaTop + viewportH - 1.5f, rawLineY));
            int glowColor = TimelineColors.rgba(0, 0, 0, 110);
            int lineColor = TimelineColors.rgba(90, 195, 255, 255);

            // 阴影 + 主插入线（横贯轨道头与内容区）
            drawList.addRectFilled(winX, lineY - 2.0f, winX + winW, lineY + 2.0f, glowColor);
            drawList.addRectFilled(winX, lineY - 1.0f, winX + winW, lineY + 1.0f, lineColor);

            // 左侧小三角指示箭头
            drawList.addTriangleFilled(
                    winX + 1.0f, lineY - 4.5f,
                    winX + 1.0f, lineY + 4.5f,
                    winX + 7.5f, lineY,
                    lineColor);
        }
    }
}
