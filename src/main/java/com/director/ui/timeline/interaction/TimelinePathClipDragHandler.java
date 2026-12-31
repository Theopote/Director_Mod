package com.director.ui.timeline.interaction;

import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.interaction.TimelineDragHandles.PathClipHandle;
import com.director.ui.timeline.interaction.TimelineInteractionManager.InteractionMode;
import com.director.timeline.layout.TimelineClipLayoutResolver;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.ui.timeline.render.TimelineRenderer;
import com.director.timeline.snapping.TimelineSnapping;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.flag.ImGuiMouseCursor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 摄像机路径片段（CameraPathClip）的点击、拖动与缩放逻辑。
 */
public final class TimelinePathClipDragHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelinePathClipDragHandler.class);

    public interface Callbacks {
        void onDataChanged();
    }

    public interface SelectionSync {
        void syncPropertiesSelection(Object target);
    }

    private final TimelineModel model;
    private final TimelineInteractionManager interactionManager;
    private final TimelineCommandHistory commandHistory;
    private final TimelineRenderer renderer;
    private final TimelineSnapGuideState snapGuideState;
    private final Callbacks callbacks;
    private final SelectionSync selectionSync;

    public TimelinePathClipDragHandler(
            TimelineModel model,
            TimelineInteractionManager interactionManager,
            TimelineCommandHistory commandHistory,
            TimelineRenderer renderer,
            TimelineSnapGuideState snapGuideState,
            Callbacks callbacks,
            SelectionSync selectionSync) {
        this.model = model;
        this.interactionManager = interactionManager;
        this.commandHistory = commandHistory;
        this.renderer = renderer;
        this.snapGuideState = snapGuideState;
        this.callbacks = callbacks;
        this.selectionSync = selectionSync;
    }

    public float getDraggedPathClipStartTime(CameraPathClip clip) {
        return getDraggedPathClipTime(clip, true);
    }

    public float getDraggedPathClipEndTime(CameraPathClip clip) {
        return getDraggedPathClipTime(clip, false);
    }

    private record MultiPathItem(TimelineTrack track, CameraPathClip clip, float oldStart, float oldEnd) {}

    private static final class MultiPathDragSession {
        final java.util.List<MultiPathItem> items;
        final java.util.Set<CameraPathClip> itemSet;
        final float minDelta;
        float currentDelta;

        MultiPathDragSession(java.util.List<MultiPathItem> items, float minDelta) {
            this.items = java.util.List.copyOf(items);
            this.itemSet = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (MultiPathItem item : items) {
                this.itemSet.add(item.clip());
            }
            this.minDelta = minDelta;
            this.currentDelta = 0f;
        }
    }

    private MultiPathDragSession multiPathDrag;
    private boolean crossTrackRejected;

    /** 纯逻辑判定：摄像机路径片段不允许跨轨道拖动（B.1-R1）。 */
    static boolean isCrossTrackTarget(TimelineTrack sourceTrack, TimelineTrack hoveredTrack) {
        return sourceTrack != null && hoveredTrack != null && sourceTrack != hoveredTrack;
    }

    private float getDraggedPathClipTime(CameraPathClip clip, boolean start) {
        if (clip == null) {
            return -1f;
        }
        InteractionMode mode = interactionManager.getCurrentMode();
        if (mode != InteractionMode.DRAG_PATH_CLIP
                && mode != InteractionMode.RESIZE_PATH_CLIP_LEFT
                && mode != InteractionMode.RESIZE_PATH_CLIP_RIGHT) {
            return -1f;
        }
        if (mode == InteractionMode.DRAG_PATH_CLIP && multiPathDrag != null) {
            for (MultiPathItem item : multiPathDrag.items) {
                if (item.clip() == clip || item.clip().getId().equals(clip.getId())) {
                    return start ? (item.oldStart() + multiPathDrag.currentDelta)
                            : (item.oldEnd() + multiPathDrag.currentDelta);
                }
            }
        }
        Object active = interactionManager.getActiveObject();
        if (active instanceof PathClipHandle handle
                && (handle.clip == clip || handle.clip.getId().equals(clip.getId()))) {
            return start ? handle.tempStart : handle.tempEnd;
        }
        return -1f;
    }

    public void onPathClipClicked(TimelineHitResult hit, float mouseX, float contentX, boolean isDoubleClick) {
        PathClipHit pathClipHit = hit.pathClipHit();
        if (pathClipHit == null) {
            return;
        }

        TimelineTrack track = pathClipHit.track();
        CameraPathClip clip = pathClipHit.clip();
        if (track == null || clip == null) {
            return;
        }

        if (track.isLocked()) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 轨道已锁定，禁止操作 Path Clip (轨道: {})", track.getName());
            }
            return;
        }

        if (isDoubleClick) {
            model.selectItem(clip, false);
            selectionSync.syncPropertiesSelection(clip);
            callbacks.onDataChanged();
            return;
        }

        ImGuiIO io = ImGui.getIO();
        PathClipHit.HitZone zone = pathClipHit.zone();
        boolean preserveMultiSelection = !io.getKeyCtrl()
                && zone != PathClipHit.HitZone.RESIZE_L
                && zone != PathClipHit.HitZone.RESIZE_R
                && model.isSelected(clip)
                && countSelectedCameraPathClips() > 1;
        if (!preserveMultiSelection) {
            model.selectItem(clip, io.getKeyCtrl());
        }
        selectionSync.syncPropertiesSelection(clip);

        PathClipHandle handle = new PathClipHandle(track, clip);

        InteractionMode mode = switch (zone) {
            case RESIZE_L -> InteractionMode.RESIZE_PATH_CLIP_LEFT;
            case RESIZE_R -> InteractionMode.RESIZE_PATH_CLIP_RIGHT;
            default -> InteractionMode.DRAG_PATH_CLIP;
        };

        multiPathDrag = (mode == InteractionMode.DRAG_PATH_CLIP) ? buildMultiPathDragSession() : null;
        crossTrackRejected = false;

        interactionManager.startInteraction(
                mode, handle, mouseX, ImGui.getMousePosY(), clip.getStartTime(), clip.getEndTime());

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Timeline] 开始 {} Path Clip: {} (时间: {}s - {}s)",
                    mode, clip.getName(), clip.getStartTime(), clip.getEndTime());
        }
        callbacks.onDataChanged();
    }

    public void updateResizeCursor(TimelineHitResult hit, float contentX, float mouseX) {
        if (hit == null || hit.type() != TimelineHitResult.HitType.PATH_CLIP) {
            return;
        }

        PathClipHit pathClipHit = hit.pathClipHit();
        if (pathClipHit == null) {
            return;
        }

        CameraPathClip clip = pathClipHit.clip();
        TimelineTrack track = pathClipHit.track();
        if (clip == null || track == null || track.isLocked()) {
            return;
        }

        float startX = renderer.timeToX(clip.getStartTime(), contentX);
        float endX = renderer.timeToX(clip.getEndTime(), contentX);
        boolean nearLeft = Math.abs(mouseX - startX) <= TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL;
        boolean nearRight = Math.abs(mouseX - endX) <= TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL;
        float clipWidth = endX - startX;
        if (clipWidth < TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL * 3) {
            nearLeft = mouseX <= startX + TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL * 1.5f;
            nearRight = mouseX >= endX - TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL * 1.5f;
        }
        if (nearLeft || nearRight) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
        }
    }

    public void dragPathClip(float mouseX, float contentX) {
        dragPathClip(mouseX, contentX, Float.NaN, Float.NaN, 0f);
    }

    public void dragPathClip(float mouseX, float contentX, float mouseY, float trackAreaTop, float scrollY) {
        Object active = interactionManager.getActiveObject();
        if (!(active instanceof PathClipHandle handle)) {
            return;
        }

        if (handle.track != null && handle.track.isLocked()) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 轨道已锁定，禁止拖动 Path Clip (轨道: {})", handle.track.getName());
            }
            snapGuideState.clear();
            return;
        }

        float originalStart = interactionManager.getDragStartValue();
        float originalEnd = interactionManager.getDragStartValue2();

        // B.1-R1: 摄像机片段禁止跨轨道拖动 — 鼠标移入其他轨道时撤销预览并提示使用复制粘贴
        TimelineTrack hoveredTrack = resolveHoveredTrack(mouseY, trackAreaTop, scrollY);
        if (isCrossTrackTarget(handle.track, hoveredTrack)) {
            crossTrackRejected = true;
            handle.tempStart = originalStart;
            handle.tempEnd = originalEnd;
            if (multiPathDrag != null) {
                multiPathDrag.currentDelta = 0f;
            }
            snapGuideState.clear();
            showCrossTrackBlockedHint();
            callbacks.onDataChanged();
            return;
        }
        crossTrackRejected = false;

        float length = originalEnd - originalStart;

        float delta = renderer.xToTime(mouseX, contentX)
                - renderer.xToTime(interactionManager.getDragStartMouseX(), contentX);

        if (multiPathDrag != null) {
            float candidateStart = Math.max(0f, originalStart + delta);
            java.util.Set<Object> excluded = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            excluded.add(handle.clip);
            for (MultiPathItem item : multiPathDrag.items) {
                excluded.add(item.clip);
            }
            TimelineSnapping.Result snap = TimelineSnapping.snapTime(
                    model, candidateStart, handle.track, null, 0f, excluded);
            float snappedDelta = Math.max(multiPathDrag.minDelta, snap.snappedTime - originalStart);
            if (hasMultiPathExternalOverlap(multiPathDrag, snappedDelta)) {
                showOverlapHint();
            } else {
                multiPathDrag.currentDelta = snappedDelta;
                handle.tempStart = originalStart + snappedDelta;
                handle.tempEnd = originalEnd + snappedDelta;
            }
            snapGuideState.update(snap);
            callbacks.onDataChanged();
            return;
        }

        float candidateStart = Math.max(0f, originalStart + delta);

        TimelineSnapping.Result snap = TimelineSnapping.snapTime(
                model, candidateStart, handle.track, null, 0f, handle.clip);
        float snappedStart = Math.max(0f, snap.snappedTime);
        float snappedEnd = snappedStart + length;

        if (handle.track != null) {
            if (handle.track.hasCameraPathOverlap(snappedStart, snappedEnd, handle.clip)) {
                showOverlapHint();
                snappedStart = handle.track.resolvePathClipStartTime(snappedStart, length, handle.clip);
            }
            snappedEnd = snappedStart + length;
        }
        snapGuideState.update(snap);

        handle.tempStart = snappedStart;
        handle.tempEnd = snappedEnd;
        callbacks.onDataChanged();
    }

    public void resizePathClipLeft(float mouseX, float contentX) {
        resizePathClipEdge(mouseX, contentX, true);
    }

    public void resizePathClipRight(float mouseX, float contentX) {
        resizePathClipEdge(mouseX, contentX, false);
    }

    private void resizePathClipEdge(float mouseX, float contentX, boolean leftEdge) {
        Object active = interactionManager.getActiveObject();
        if (!(active instanceof PathClipHandle handle)) {
            return;
        }

        if (handle.track != null && handle.track.isLocked()) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 轨道已锁定，禁止调整 Path Clip (轨道: {})", handle.track.getName());
            }
            snapGuideState.clear();
            return;
        }

        float originalStart = interactionManager.getDragStartValue();
        float originalEnd = interactionManager.getDragStartValue2();
        float minLength = TimelineInteractionConstants.MIN_PATH_CLIP_LENGTH;
        float delta = renderer.xToTime(mouseX, contentX)
                - renderer.xToTime(interactionManager.getDragStartMouseX(), contentX);

        if (leftEdge) {
            float candidateStart = Math.max(0f, Math.min(originalStart + delta, originalEnd - minLength));
            TimelineSnapping.Result snap = TimelineSnapping.snapTime(
                    model, candidateStart, handle.track, null, 0f, handle.clip);
            float snappedStart = Math.max(0f, Math.min(snap.snappedTime, originalEnd - minLength));
            if (handle.track != null) {
                if (handle.track.hasCameraPathOverlap(snappedStart, originalEnd, handle.clip)) {
                    showOverlapHint();
                }
                var occupied = TimelineClipLayoutResolver.pathClipIntervalsOnTrack(handle.track, handle.clip);
                snappedStart = TimelineClipLayoutResolver.clampResizeStart(
                        occupied, snappedStart, originalEnd, minLength, 0f);
            }
            snapGuideState.update(snap);
            handle.tempStart = snappedStart;
            handle.tempEnd = originalEnd;
        } else {
            float candidateEnd = Math.max(originalStart + minLength, originalEnd + delta);
            TimelineSnapping.Result snap = TimelineSnapping.snapTime(
                    model, candidateEnd, handle.track, null, 0f, handle.clip);
            float snappedEnd = Math.max(snap.snappedTime, originalStart + minLength);
            if (handle.track != null) {
                if (handle.track.hasCameraPathOverlap(originalStart, snappedEnd, handle.clip)) {
                    showOverlapHint();
                }
                var occupied = TimelineClipLayoutResolver.pathClipIntervalsOnTrack(handle.track, handle.clip);
                snappedEnd = TimelineClipLayoutResolver.clampResizeEnd(
                        occupied, originalStart, snappedEnd, minLength);
            }
            snapGuideState.update(snap);
            handle.tempStart = originalStart;
            handle.tempEnd = snappedEnd;
        }

        model.markDurationDirty();
        callbacks.onDataChanged();
    }

    public boolean finishInteraction(InteractionMode mode, Object obj) {
        if (!(obj instanceof PathClipHandle handle)) {
            return false;
        }

        float originalStart = interactionManager.getDragStartValue();
        float originalEnd = interactionManager.getDragStartValue2();
        float finalStart = handle.tempStart;
        float finalEnd = handle.tempEnd;

        return switch (mode) {
            case DRAG_PATH_CLIP -> {
                boolean rejected = crossTrackRejected;
                crossTrackRejected = false;
                MultiPathDragSession batch = multiPathDrag;
                multiPathDrag = null;
                if (rejected) {
                    cancelSilently(handle);
                    callbacks.onDataChanged();
                    yield true;
                }
                if (batch != null) {
                    float d = batch.currentDelta;
                    if (Math.abs(d) > 0.001f) {
                        java.util.List<com.director.ui.timeline.commands.BatchMoveSelectionCommand.PathClipShift> shifts =
                                new java.util.ArrayList<>(batch.items.size());
                        for (MultiPathItem item : batch.items) {
                            float ns = Math.max(0f, item.oldStart() + d);
                            float ne = ns + (item.oldEnd() - item.oldStart());
                            shifts.add(new com.director.ui.timeline.commands.BatchMoveSelectionCommand.PathClipShift(
                                    item.track(), item.track(), item.clip(), item.oldStart(), item.oldEnd(), ns, ne));
                        }
                        commandHistory.executeCommand(
                                new com.director.ui.timeline.commands.BatchMoveSelectionCommand(
                                        model, java.util.List.of(), shifts, java.util.List.of(), d));
                    }
                    callbacks.onDataChanged();
                    yield true;
                }
                if (Math.abs(finalStart - originalStart) > 0.001f || Math.abs(finalEnd - originalEnd) > 0.001f) {
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.MovePathClipCommand(
                                    model, handle.track, handle.clip,
                                    originalStart, originalEnd, finalStart, finalEnd));
                    if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("[Timeline] Path Clip 拖动完成: {}s-{}s -> {}s-{}s",
                                originalStart, originalEnd, finalStart, finalEnd);
                    }
                }
                callbacks.onDataChanged();
                yield true;
            }
            case RESIZE_PATH_CLIP_LEFT -> {
                if (Math.abs(finalStart - originalStart) > 0.001f) {
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.ResizePathClipCommand(
                                    model, handle.track, handle.clip,
                                    originalStart, originalEnd, finalStart, finalEnd));
                    if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("[Timeline] Path Clip 左边缘调整完成: {}s -> {}s", originalStart, finalStart);
                    }
                }
                callbacks.onDataChanged();
                yield true;
            }
            case RESIZE_PATH_CLIP_RIGHT -> {
                if (Math.abs(finalEnd - originalEnd) > 0.001f) {
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.ResizePathClipCommand(
                                    model, handle.track, handle.clip,
                                    originalStart, originalEnd, finalStart, finalEnd));
                    if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("[Timeline] Path Clip 右边缘调整完成: {}s -> {}s", originalEnd, finalEnd);
                    }
                }
                callbacks.onDataChanged();
                yield true;
            }
            default -> false;
        };
    }

    public void cancelSilently(PathClipHandle handle) {
        multiPathDrag = null;
        crossTrackRejected = false;
        handle.clip.setStartTime(interactionManager.getDragStartValue());
        handle.clip.setEndTime(interactionManager.getDragStartValue2());
        handle.tempStart = handle.clip.getStartTime();
        handle.tempEnd = handle.clip.getEndTime();
        model.markDurationDirty();
    }

    private TimelineTrack resolveHoveredTrack(float mouseY, float trackAreaTop, float scrollY) {
        if (!Float.isFinite(mouseY) || !Float.isFinite(trackAreaTop) || renderer == null) {
            return null;
        }
        var layout = renderer.getMath().getRowLayout();
        int idx;
        if (layout != null && layout.totalHeight() > 0f) {
            float relY = mouseY - trackAreaTop + scrollY;
            if (relY < 0f || relY >= layout.totalHeight()) {
                return null;
            }
            idx = layout.ownerAt(relY);
        } else {
            idx = renderer.yToTrackIndex(mouseY - trackAreaTop, scrollY);
        }
        if (idx < 0 || idx >= model.getTrackCount()) {
            return null;
        }
        return model.getTrackAt(idx);
    }

    private static void showCrossTrackBlockedHint() {
        if (!com.director.core.DirectorServices.isInitialized()) return;
        var imgui = com.director.core.DirectorServices.get().imguiOrNull();
        if (imgui != null && imgui.isInitialized()) {
            ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.camera.cross_track_drag_blocked"));
        }
    }

    private int countSelectedCameraPathClips() {
        int count = 0;
        for (Object item : model.getSelectedItems()) {
            if (item instanceof CameraPathClip) {
                count++;
            }
        }
        return count;
    }

    private MultiPathDragSession buildMultiPathDragSession() {
        java.util.List<MultiPathItem> items = new java.util.ArrayList<>();
        java.util.Set<CameraPathClip> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        float minDelta = Float.NEGATIVE_INFINITY;
        for (Object obj : model.getSelectedItems()) {
            if (obj instanceof CameraPathClip c && seen.add(c)) {
                TimelineTrack owner = findTrackForPathClip(c);
                if (owner == null || owner.isLocked()) continue;
                items.add(new MultiPathItem(owner, c, c.getStartTime(), c.getEndTime()));
                minDelta = Math.max(minDelta, -c.getStartTime());
            }
        }
        if (items.size() < 2) {
            return null;
        }
        if (!Float.isFinite(minDelta)) minDelta = 0f;
        return new MultiPathDragSession(items, minDelta);
    }

    private TimelineTrack findTrackForPathClip(CameraPathClip clip) {
        for (TimelineTrack t : model.getTracks()) {
            if (t != null && t.getType() == TrackType.CAMERA && t.getCameraPathClips().contains(clip)) {
                return t;
            }
        }
        return null;
    }

    private static boolean hasMultiPathExternalOverlap(MultiPathDragSession session, float delta) {
        for (MultiPathItem item : session.items) {
            float ns = Math.max(0f, item.oldStart() + delta);
            float ne = ns + (item.oldEnd() - item.oldStart());
            for (CameraPathClip other : item.track().getCameraPathClips()) {
                if (other == null || !other.isEnabled() || session.itemSet.contains(other)) {
                    continue;
                }
                if (ns < other.getEndTime() - 1e-4f && ne > other.getStartTime() + 1e-4f) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void showOverlapHint() {
        if (!com.director.core.DirectorServices.isInitialized()) return;
        var imgui = com.director.core.DirectorServices.get().imguiOrNull();
        if (imgui != null && imgui.isInitialized()) {
            ImGui.setTooltip(com.director.i18n.DirectorI18n.translate("gui.director.camera.path_overlap"));
        }
    }
}
