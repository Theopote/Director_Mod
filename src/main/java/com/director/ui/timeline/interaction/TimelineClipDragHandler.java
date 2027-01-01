package com.director.ui.timeline.interaction;

import com.director.ui.timeline.commands.ResizeClipCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.interaction.TimelineDragHandles.ClipHandle;
import com.director.ui.timeline.interaction.TimelineInteractionManager.InteractionMode;
import com.director.timeline.layout.TimelineClipLayoutResolver;
import com.director.timeline.layout.TimelineClipLayoutResolver.Interval;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.ui.timeline.render.TimelineRenderer;
import com.director.timeline.snapping.TimelineSnapping;
import imgui.ImGui;
import imgui.flag.ImGuiMouseCursor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 容器片段（TimelineClip）的点击、拖动与缩放逻辑。
 */
public final class TimelineClipDragHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineClipDragHandler.class);

    public interface Callbacks {
        void onDataChanged();

        void onClipInteractionFinished(TimelineClip clip, float originalStartTime, float originalEndTime);

        void onKeyframeDoubleClick(TimelineClip clip, float mouseX, float contentX);
    }

    public interface SelectionSync {
        void syncClipSelection(TimelineClip clip);
    }

    public record ContainerDragPreview(
            TimelineClip clip,
            TimelineTrack originTrack,
            TimelineTrack candidateTrack,
            float originStart,
            float originEnd,
            float candidateStart,
            float candidateEnd,
            boolean valid,
            String conflictReason
    ) {}

    private final TimelineModel model;
    private final TimelineInteractionManager interactionManager;
    private final TimelineCommandHistory commandHistory;
    private final TimelineRenderer renderer;
    private final TimelineSnapGuideState snapGuideState;
    private final Callbacks callbacks;
    private final SelectionSync selectionSync;
    private record MultiClipItem(
            TimelineTrack track,
            TimelineClip clip,
            float oldStart,
            float oldEnd,
            TimelineClip beforeState
    ) {}

    private record MultiDragSession(
            TimelineClip anchorClip,
            List<MultiClipItem> clips,
            List<TimelineKeyframeMoves.Move> keyframes,
            float minDelta
    ) {}

    private final Map<TimelineTrack, List<Interval>> gestureIntervals = new IdentityHashMap<>();
    private TimelineSnapping.Cache gestureSnapCache;
    private ContainerDragPreview containerDragPreview;
    private float containerDragGrabOffsetSeconds;
    private MultiDragSession multiDrag;
    private float multiDragCurrentDelta;

    public TimelineClipDragHandler(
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

    public void onClipClicked(TimelineHitResult hit, float mouseX, float contentX, boolean isDoubleClick) {
        TimelineTrack track = hit.track();
        TimelineClip clip = hit.clip();
        if (track == null || clip == null) {
            return;
        }

        if (track.isLocked()) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 轨道已锁定，禁止操作片段: {} (轨道: {})",
                        clip.getLabel(), track.getName());
            }
            return;
        }

        boolean keepMultiSelection = !isDoubleClick
                && model.getSelectedItems().size() > 1
                && model.getSelectedItems().contains(clip)
                && !ImGui.getIO().getKeyCtrl();
        if (!keepMultiSelection) {
            model.setSelectedClip(clip);
            selectionSync.syncClipSelection(clip);
            callbacks.onDataChanged();
        }

        boolean isAudioTrack = track.getType() == TrackType.AUDIO;
        if ((isAudioTrack || track.getType()==TrackType.LIGHT) && isDoubleClick) {
            callbacks.onKeyframeDoubleClick(clip, mouseX, contentX);return;
        }

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Timeline] 点击片段: {} (时间: {}s - {}s)",
                    clip.getLabel(), clip.getStartTime(), clip.getEndTime());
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

        if (isAudioTrack) {
            nearLeft = false;
            nearRight = false;
        }

        clearGestureCaches();
        multiDrag = null;
        multiDragCurrentDelta = 0f;
        if (keepMultiSelection && !nearLeft && !nearRight && !isAudioTrack) {
            MultiDragSession session = buildMultiDragSession(clip);
            if (session != null) {
                multiDrag = session;
                interactionManager.startInteraction(
                        InteractionMode.DRAG_CLIP,
                        new ClipHandle(track, clip),
                        mouseX, ImGui.getMousePosY(),
                        clip.getStartTime(), clip.getEndTime());
                return;
            }
        }
        boolean isContainerClipDrag = !nearLeft && !nearRight && isContainerTrackClip(track, clip);
        if (!isContainerClipDrag) {
            var audioService = com.director.ui.timeline.audio.TimelineAudioService.getInstance();
            audioService.beginClipTimeRangePreview(clip, clip.getStartTime(), clip.getEndTime());
        }

        if (nearLeft) {
            interactionManager.startInteraction(
                    InteractionMode.RESIZE_CLIP_LEFT,
                    new ClipHandle(track, clip),
                    mouseX, ImGui.getMousePosY(),
                    clip.getStartTime(), clip.getEndTime());
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 开始调整片段左边缘: {}", clip.getLabel());
            }
        } else if (nearRight) {
            interactionManager.startInteraction(
                    InteractionMode.RESIZE_CLIP_RIGHT,
                    new ClipHandle(track, clip),
                    mouseX, ImGui.getMousePosY(),
                    clip.getStartTime(), clip.getEndTime());
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 开始调整片段右边缘: {}", clip.getLabel());
            }
        } else if (isContainerClipDrag) {
            beginContainerClipDrag(track, clip, mouseX, contentX, ImGui.getMousePosY());
        } else {
            interactionManager.startInteraction(
                    InteractionMode.DRAG_CLIP,
                    new ClipHandle(track, clip),
                    mouseX, ImGui.getMousePosY(),
                    clip.getStartTime(), clip.getEndTime());
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 开始拖动片段: {} (@{}s)", clip.getLabel(), clip.getStartTime());
            }
        }
    }

    public static boolean isContainerTrackClip(TimelineTrack track, TimelineClip clip) {
        return track != null
                && track.getType() == TrackType.CONTAINER
                && clip != null
                && !(clip instanceof com.director.timeline.model.audio.AudioTimelineClip);
    }

    /**
     * 启动容器片段的轻量级自由二维拖拽预览（不修改正式工程模型，不触发音频或方块刷新）。
     */
    public void beginContainerClipDrag(TimelineTrack track, TimelineClip clip,
                                       float mouseX, float contentX, float mouseY) {
        if (!isContainerTrackClip(track, clip) || track.isLocked()) {
            return;
        }
        clearGestureCaches();
        float clickTime = renderer.xToTime(mouseX, contentX);
        this.containerDragGrabOffsetSeconds = clickTime - clip.getStartTime();
        this.containerDragPreview = new ContainerDragPreview(
                clip, track, track,
                clip.getStartTime(), clip.getEndTime(),
                clip.getStartTime(), clip.getEndTime(),
                true, null);
        interactionManager.startInteraction(
                InteractionMode.DRAG_CLIP,
                new ClipHandle(track, clip),
                mouseX, mouseY,
                clip.getStartTime(), clip.getEndTime());
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[Timeline] 开始自由二维拖动容器片段: {} (@{}s)", clip.getLabel(), clip.getStartTime());
        }
    }

    public ContainerDragPreview getContainerDragPreview() {
        return containerDragPreview;
    }

    public void updateResizeCursor(TimelineHitResult hit, float contentX, float mouseX) {
        if (hit == null || hit.type() != TimelineHitResult.HitType.CLIP) {
            return;
        }

        TimelineClip clip = hit.clip();
        if (clip == null) {
            return;
        }

        TimelineTrack track = hit.track();
        if (track != null) {
            if (track.getType() == TrackType.AUDIO || track.isLocked()) {
                return;
            }
        }

        if (isNearClipEdge(clip, contentX, mouseX)) {
            ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
        }
    }

    public void dragClip(float mouseX, float contentX, float mouseY, float trackAreaTop) {
        Object active = interactionManager.getActiveObject();
        if (!(active instanceof ClipHandle handle)) {
            return;
        }

        if (multiDrag != null && multiDrag.anchorClip() == handle.clip) {
            updateMultiSelectionDrag(handle, mouseX, contentX);
            return;
        }

        if (containerDragPreview != null && containerDragPreview.clip() == handle.clip) {
            updateContainerClipDragPreview(handle, mouseX, contentX, mouseY, trackAreaTop);
            return;
        }

        TimelineTrack currentTrack = handle.clip.getParentTrack();
        if (currentTrack == null) {
            currentTrack = model.findTrackForClip(handle.clip);
        }
        if (currentTrack == null) {
            currentTrack = handle.track;
        }
        if (currentTrack != null && currentTrack.isLocked()) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 轨道已锁定，禁止拖动片段 (轨道: {})", currentTrack.getName());
            }
            snapGuideState.clear();
            return;
        }

        if (model.getSelectedClip() != handle.clip) {
            model.setSelectedClip(handle.clip);
        }

        float start0 = interactionManager.getDragStartValue();
        float end0 = interactionManager.getDragStartValue2();
        float length = end0 - start0;

        float startMouseX = interactionManager.getDragStartMouseX();
        float delta = renderer.xToTime(mouseX, contentX) - renderer.xToTime(startMouseX, contentX);

        boolean isBoundAudioClip = handle.clip instanceof com.director.timeline.model.audio.AudioTimelineClip
                && com.director.ui.timeline.audio.TimelineAudioService.getInstance().isAudioClipBound(handle.clip);
        if (isBoundAudioClip) {
            delta = 0f;
        }

        float candidateStart = Math.max(0f, start0 + delta);
        TimelineTrack targetTrack = currentTrack;

        if (mouseY > 0 && trackAreaTop > 0) {
            float scrollY = model.getViewportState().getScrollY();
            int newTrackIndex = renderer.yToTrackIndex(mouseY - trackAreaTop, scrollY);
            if (newTrackIndex >= 0 && newTrackIndex < model.getTrackCount()) {
                TimelineTrack newTrack = model.getTrackAt(newTrackIndex);
                if (newTrack != null && newTrack != currentTrack && !newTrack.isLocked()) {
                    if (!isClipAllowedOnTrack(handle.clip, newTrack)
                            || !newTrack.canAddClip(handle.clip)) {
                        newTrack = null;
                    }
                    if (newTrack == null) {
                        targetTrack = currentTrack;
                    } else {
                        if (currentTrack != null) {
                            currentTrack.removeClip(handle.clip);
                        }
                        if (!newTrack.addClip(handle.clip)) {
                            if (currentTrack != null) {
                                currentTrack.addClip(handle.clip);
                            }
                            snapGuideState.clear();
                            return;
                        }
                        targetTrack = newTrack;
                        if (newTrack.getType() == TrackType.AUDIO) {
                            com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                                    .moveLinkedEventsToTrack(handle.clip, newTrack);
                        }
                        clearGestureCaches();
                        if (LOGGER.isDebugEnabled()) {
                            LOGGER.debug("[Timeline] 片段跨轨道移动: {} -> {} (片段: {})",
                                    currentTrack != null ? currentTrack.getName() : "null",
                                    newTrack.getName(), handle.clip.getLabel());
                        }
                    }
                }
            }
        }

        float snappedStart;
        if (isBoundAudioClip) {
            snapGuideState.clear();
            snappedStart = Math.max(0f, start0);
        } else {
            TimelineSnapping.Result snap = TimelineSnapping.snapTimeCached(
                    model, candidateStart, targetTrack, snappingCache(handle.clip), 0f);
            snapGuideState.update(snap);
            snappedStart = Math.max(0f, snap.snappedTime);
        }

        if (targetTrack != null && !isBoundAudioClip) {
            var occupied = clipIntervals(targetTrack, handle.clip);
            if (com.director.ui.actor.track.ActorEventTimeBounds.isSoundEvent(handle.clip)) {
                var actorPayload = com.director.ui.actor.track.ActorEventTimeBounds.resolveActorTrack(targetTrack);
                float resolved = com.director.ui.actor.track.ActorEventTimeBounds
                        .resolveSoundDragStart(actorPayload, occupied, snappedStart, length, 0f);
                if (!Float.isFinite(resolved)) {
                    // No legal position satisfies both Spawn and collision constraints: keep original position.
                    snappedStart = start0;
                } else {
                    snappedStart = resolved;
                }
            } else {
                snappedStart = TimelineClipLayoutResolver.resolveNearestStartSorted(
                        occupied, snappedStart, length, 0f);
                var spawnBounds = enclosingSpawnBounds(targetTrack, handle.clip, start0, end0);
                if (spawnBounds != null) {
                    float maxStart = Math.max(spawnBounds.getStartTime(), spawnBounds.getEndTime() - length);
                    snappedStart = Math.clamp(snappedStart, spawnBounds.getStartTime(), maxStart);
                }
            }
        }

        handle.clip.offsetTime(snappedStart - handle.clip.getStartTime());
        model.markDurationDirty();

        com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                .updateClipTimeRangePreview(handle.clip, handle.clip.getStartTime(), handle.clip.getEndTime());
        callbacks.onDataChanged();
    }

    /**
     * 轻量级自由二维拖拽预览更新：同时更新候选轨道与候选时间位置，
     * 绝不在预览帧修改正式 TimelineModel、生成音频事件或重建动画计划。
     */
    private void updateContainerClipDragPreview(ClipHandle handle, float mouseX, float contentX,
                                                float mouseY, float trackAreaTop) {
        ContainerDragPreview prev = this.containerDragPreview;
        if (prev == null || prev.originTrack() == null || prev.originTrack().isLocked()) {
            snapGuideState.clear();
            return;
        }

        float length = prev.originEnd() - prev.originStart();
        float rawStart = Math.max(0f, renderer.xToTime(mouseX, contentX) - containerDragGrabOffsetSeconds);

        TimelineTrack candidateTrack;
        if (trackAreaTop >= 0f && mouseY >= trackAreaTop) {
            float scrollY = model.getViewportState().getScrollY();
            int trackIndex = renderer.yToTrackIndex(mouseY - trackAreaTop, scrollY);
            if (trackIndex >= 0 && trackIndex < model.getTrackCount()) {
                candidateTrack = model.getTrackAt(trackIndex);
            } else {
                candidateTrack = null;
            }
        } else {
            candidateTrack = prev.originTrack();
        }

        boolean trackCompatible = candidateTrack != null
                && candidateTrack.getType() == TrackType.CONTAINER
                && !candidateTrack.isLocked();

        float candidateStart;
        if (trackCompatible) {
            TimelineSnapping.Result snap = TimelineSnapping.snapTimeCached(
                    model, rawStart, candidateTrack, snappingCache(handle.clip), 0f);
            snapGuideState.update(snap);
            candidateStart = Math.max(0f, snap.snappedTime);
        } else {
            snapGuideState.clear();
            candidateStart = rawStart;
        }
        float candidateEnd = candidateStart + length;

        boolean valid;
        String conflictReason = null;
        if (candidateTrack == null) {
            valid = false;
            conflictReason = "目标位置超出轨道范围";
        } else if (candidateTrack.getType() != TrackType.CONTAINER) {
            valid = false;
            conflictReason = "目标轨道不是容器轨道";
        } else if (candidateTrack.isLocked()) {
            valid = false;
            conflictReason = "目标轨道已锁定";
        } else if (candidateTrack.hasTimeOverlap(candidateStart, candidateEnd, handle.clip)) {
            valid = false;
            conflictReason = "与目标轨道已有片段时间重叠";
        } else {
            valid = true;
        }

        this.containerDragPreview = new ContainerDragPreview(
                handle.clip,
                prev.originTrack(),
                candidateTrack,
                prev.originStart(),
                prev.originEnd(),
                candidateStart,
                candidateEnd,
                valid,
                conflictReason);
    }

    public void resizeClipLeft(float mouseX, float contentX) {
        resizeClipEdge(mouseX, contentX, true);
    }

    public void resizeClipRight(float mouseX, float contentX) {
        resizeClipEdge(mouseX, contentX, false);
    }

    private void resizeClipEdge(float mouseX, float contentX, boolean leftEdge) {
        Object active = interactionManager.getActiveObject();
        if (!(active instanceof ClipHandle handle)) {
            return;
        }

        if (handle.track != null && handle.track.isLocked()) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[Timeline] 轨道已锁定，禁止调整片段宽度 (轨道: {})", handle.track.getName());
            }
            snapGuideState.clear();
            return;
        }

        if (model.getSelectedClip() != handle.clip) {
            model.setSelectedClip(handle.clip);
        }

        if(handle.lightState!=null && handle.clip instanceof com.director.lighting.LightTimelineClip light) {
            light.restoreState(handle.lightState);
            com.director.lighting.PointLightRuntime.invalidateLogicCache();
            com.director.lighting.PointLightRuntime.update(model);
        } else if (handle.gestureState != null && handle.clip instanceof com.director.timeline.model.entity.EntityTimelineClip) {
            handle.clip.restoreStateFrom(handle.gestureState);
        }
        float originalStart = interactionManager.getDragStartValue();
        float originalEnd = interactionManager.getDragStartValue2();
        float minLength = TimelineInteractionConstants.MIN_CLIP_LENGTH;

        float delta = renderer.xToTime(mouseX, contentX)
                - renderer.xToTime(interactionManager.getDragStartMouseX(), contentX);

        if (leftEdge) {
            float candidateStart = Math.max(0f, Math.min(originalStart + delta, originalEnd - minLength));
            TimelineSnapping.Result snap = TimelineSnapping.snapTime(
                    model, candidateStart, handle.track, handle.clip, 0f);
            snapGuideState.update(snap);
            float snappedStart = Math.max(0f, Math.min(snap.snappedTime, handle.clip.getEndTime() - minLength));
            if (handle.track != null) {
                var occupied = clipIntervals(handle.track, handle.clip);
                float layoutMinStart = TimelineClipLayoutResolver.clampResizeStart(
                        occupied, 0f, originalEnd, minLength, 0f);
                snappedStart = TimelineClipLayoutResolver.clampResizeStart(
                        occupied, snappedStart, originalEnd, minLength, 0f);
                if (com.director.ui.actor.track.ActorEventTimeBounds.isSoundEvent(handle.clip)) {
                    var actorPayload = com.director.ui.actor.track.ActorEventTimeBounds.resolveActorTrack(handle.track);
                    float maxAllowedStart = originalEnd - minLength;
                    float resolved = com.director.ui.actor.track.ActorEventTimeBounds
                            .resolveSoundResizeStart(actorPayload, snappedStart, layoutMinStart, maxAllowedStart);
                    if (!Float.isFinite(resolved)) {
                        // No active Spawn intersects the legal resize interval: preserve original start safely.
                        return;
                    }
                    snappedStart = resolved;
                } else {
                    var spawnBounds = enclosingSpawnBounds(handle.track, handle.clip, originalStart, originalEnd);
                    if (spawnBounds != null) {
                        snappedStart = Math.max(snappedStart, spawnBounds.getStartTime());
                    }
                }
            }
            if (handle.clip instanceof com.director.timeline.model.entity.EntityTimelineClip entity
                    && (entity.getEntityClip() instanceof com.director.timeline.model.entity.EntitySpawnClip
                        || entity.getEntityClip() instanceof com.director.timeline.model.entity.EntityAnimationClip)) {
                float minTrimStart = handle.clip.getStartTime() - entity.getEntityClip().getSourceOffset();
                if (snappedStart >= minTrimStart - 1e-5f) {
                    entity.trimTimeRange(Math.max(snappedStart, minTrimStart), originalEnd);
                } else if (entity.getEntityClip() instanceof com.director.timeline.model.entity.EntitySpawnClip spawn) {
                    // Extending an actor Spawn clip earlier than its current start (sourceOffset==0)
                    // should move the spawn start earlier cleanly instead of blocking the left edge.
                    spawn.restoreSourceRange(snappedStart, originalEnd, 0f, null);
                } else {
                    entity.trimTimeRange(minTrimStart, originalEnd);
                }
            } else handle.clip.setStartTime(snappedStart);
        } else {
            float candidateEnd = Math.max(originalStart + minLength, originalEnd + delta);
            TimelineSnapping.Result snap = TimelineSnapping.snapTime(
                    model, candidateEnd, handle.track, handle.clip, 0f);
            snapGuideState.update(snap);
            float snappedEnd = Math.max(snap.snappedTime, handle.clip.getStartTime() + minLength);
            if (handle.track != null) {
                var occupied = clipIntervals(handle.track, handle.clip);
                snappedEnd = TimelineClipLayoutResolver.clampResizeEnd(
                        occupied, originalStart, snappedEnd, minLength);
                var spawnBounds = enclosingSpawnBounds(handle.track, handle.clip, originalStart, originalEnd);
                if (spawnBounds != null) {
                    snappedEnd = Math.min(snappedEnd, spawnBounds.getEndTime());
                }
            }
            handle.clip.setEndTime(snappedEnd);
        }

        model.markDurationDirty();
        com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                .updateClipTimeRangePreview(handle.clip, handle.clip.getStartTime(), handle.clip.getEndTime());
        callbacks.onDataChanged();
    }

    /**
     * Relation and prop-event sub-clips only take effect inside an active actor Spawn clip.
     * Returns the enclosing Spawn when one exists so drag/resize stays inside the actor's presence.
     */
    private static com.director.timeline.model.entity.EntitySpawnClip enclosingSpawnBounds(
            TimelineTrack track, TimelineClip clip, float originStart, float originEnd) {
        if (track == null || track.getType() != TrackType.ACTOR
                || !(clip instanceof com.director.timeline.model.entity.EntityTimelineClip entity)) {
            return null;
        }
        var inner = entity.getEntityClip();
        if (!(inner instanceof com.director.timeline.model.entity.ActorRelationClip)
                && !(inner instanceof com.director.timeline.model.entity.EntityActionClip)) {
            return null;
        }
        var payload = track.getActorTrackPayload();
        if (payload == null) return null;
        float mid = (originStart + originEnd) * 0.5f;
        var spawn = payload.findSpawnClipAt(mid);
        if (spawn == null) spawn = payload.findSpawnClipAt(originStart);
        return spawn;
    }

    public boolean finishInteraction(InteractionMode mode, Object obj) {
        if (!(obj instanceof ClipHandle handle)) {
            return false;
        }

        clearGestureCaches();
        return switch (mode) {
            case DRAG_CLIP -> {
                if (multiDrag != null && multiDrag.anchorClip() == handle.clip) {
                    finishMultiSelectionDrag();
                    yield true;
                }
                if (containerDragPreview != null && containerDragPreview.clip() == handle.clip) {
                    ContainerDragPreview preview = containerDragPreview;
                    containerDragPreview = null;
                    containerDragGrabOffsetSeconds = 0f;
                    if (!preview.valid()) {
                        if (preview.conflictReason() != null) {
                            com.director.core.container.ContainerStatusFeedback.show(
                                    "无法放置容器片段：" + preview.conflictReason());
                        }
                        yield true;
                    }
                    boolean trackChanged = preview.candidateTrack() != preview.originTrack();
                    boolean timeChanged = Math.abs(preview.originStart() - preview.candidateStart()) > 0.001f
                            || Math.abs(preview.originEnd() - preview.candidateEnd()) > 0.001f;
                    if (trackChanged || timeChanged) {
                        commandHistory.executeCommand(new com.director.ui.timeline.commands.MoveClipCommand(
                                model, preview.clip(),
                                preview.originTrack(), preview.candidateTrack(),
                                preview.originStart(), preview.originEnd(),
                                preview.candidateStart(), preview.candidateEnd()));
                        callbacks.onDataChanged();
                    }
                    yield true;
                }
                float oldStart = interactionManager.getDragStartValue();
                float oldEnd = interactionManager.getDragStartValue2();
                var target = model.findTrackForClip(handle.clip);
                if (target != handle.track || Math.abs(oldStart - handle.clip.getStartTime()) > 0.001f
                        || Math.abs(oldEnd - handle.clip.getEndTime()) > 0.001f) {
                    commandHistory.executeCommand(new com.director.ui.timeline.commands.MoveClipCommand(
                            model, handle.clip, handle.track, target, oldStart, oldEnd,
                            handle.clip.getStartTime(), handle.clip.getEndTime(), handle.gestureState));
                    callbacks.onDataChanged();
                }
                com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                        .endClipTimeRangePreview(handle.clip);
                yield true;
            }
            case RESIZE_CLIP_LEFT -> {
                finishResize(handle, true);
                yield true;
            }
            case RESIZE_CLIP_RIGHT -> {
                finishResize(handle, false);
                yield true;
            }
            default -> false;
        };
    }

    public void cancelSilently(ClipHandle handle) {
        clearGestureCaches();
        if (multiDrag != null) {
            restoreMultiSelectionPreview(multiDrag);
            multiDrag = null;
            multiDragCurrentDelta = 0f;
            model.markDurationDirty();
            return;
        }
        if (containerDragPreview != null && (handle == null || containerDragPreview.clip() == handle.clip)) {
            containerDragPreview = null;
            containerDragGrabOffsetSeconds = 0f;
            return;
        }
        TimelineTrack currentTrack = model.findTrackForClip(handle.clip);
        if (currentTrack != handle.track) {
            if (handle.track != null && !handle.track.canAddClip(handle.clip)) {
                throw new IllegalStateException("Cannot restore clip to its original track: " + handle.clip.getLabel());
            }
            if (currentTrack != null) {
                currentTrack.removeClip(handle.clip);
            }
            if (handle.track != null && !handle.track.addClip(handle.clip)) {
                if (currentTrack != null && !currentTrack.addClip(handle.clip)) {
                    throw new IllegalStateException("Cannot restore clip after rejected cross-track move");
                }
                throw new IllegalStateException("Cannot restore clip to its original track: " + handle.clip.getLabel());
            }
        }
        com.director.ui.timeline.audio.TimelineAudioService.getInstance().moveLinkedEventsToTrack(handle.clip, handle.track);
        if(handle.lightState!=null && handle.clip instanceof com.director.lighting.LightTimelineClip light) {
            light.restoreState(handle.lightState);
            com.director.lighting.PointLightRuntime.invalidateLogicCache();
            com.director.lighting.PointLightRuntime.update(model);
        }
        else handle.clip.restoreStateFrom(handle.gestureState);
        model.markDurationDirty();
    }

    private void finishResize(ClipHandle handle, boolean leftEdge) {
        float originalStart = interactionManager.getDragStartValue();
        float originalEnd = interactionManager.getDragStartValue2();
        float currentStart = handle.clip.getStartTime();
        float currentEnd = handle.clip.getEndTime();

        boolean changed = leftEdge
                ? Math.abs(currentStart - originalStart) > 0.001f
                : Math.abs(currentEnd - originalEnd) > 0.001f;

        if (changed) {
            if(handle.lightState!=null && handle.clip instanceof com.director.lighting.LightTimelineClip light) {
                var after=light.captureState();
                commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(model,"Resize light clip",
                    () -> { light.restoreState(handle.lightState); com.director.lighting.PointLightRuntime.invalidateLogicCache(); com.director.lighting.PointLightRuntime.update(model); },
                    () -> { light.restoreState(after); com.director.lighting.PointLightRuntime.invalidateLogicCache(); com.director.lighting.PointLightRuntime.update(model); }));
            } else commandHistory.executeCommand(
                    new ResizeClipCommand(model, handle.clip, originalStart, originalEnd,
                            currentStart, currentEnd, handle.gestureState));
            if (LOGGER.isDebugEnabled()) {
                if (leftEdge) {
                    LOGGER.debug("[Timeline] 调整片段左边缘: {}s -> {}s (片段: {})",
                            originalStart, currentStart, handle.clip.getLabel());
                } else {
                    LOGGER.debug("[Timeline] 调整片段右边缘: {}s -> {}s (片段: {})",
                            originalEnd, currentEnd, handle.clip.getLabel());
                }
            }
        }

        com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                .endClipTimeRangePreview(handle.clip);
        callbacks.onDataChanged();
    }

    private TimelineSnapping.Cache snappingCache(TimelineClip clip) {
        if (gestureSnapCache == null || !gestureSnapCache.isCompatible(model)) {
            gestureSnapCache = TimelineSnapping.createCache(model, clip);
        }
        return gestureSnapCache;
    }

    private List<Interval> clipIntervals(TimelineTrack track, TimelineClip clip) {
        if (track == null) {
            return List.of();
        }
        return gestureIntervals.computeIfAbsent(track,
                item -> TimelineClipLayoutResolver.clipIntervalsOnTrack(item, clip));
    }

    private void clearGestureCaches() {
        gestureSnapCache = null;
        gestureIntervals.clear();
    }

    private boolean isNearClipEdge(TimelineClip clip, float contentX, float mouseX) {
        float startX = renderer.timeToX(clip.getStartTime(), contentX);
        float endX = renderer.timeToX(clip.getEndTime(), contentX);
        boolean nearLeft = Math.abs(mouseX - startX) <= TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL;
        boolean nearRight = Math.abs(mouseX - endX) <= TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL;
        float clipWidth = endX - startX;
        if (clipWidth < TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL * 3) {
            nearLeft = mouseX <= startX + TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL * 1.5f;
            nearRight = mouseX >= endX - TimelineInteractionConstants.CLIP_EDGE_RESIZE_PIXEL * 1.5f;
        }
        return nearLeft || nearRight;
    }

    static boolean isClipAllowedOnTrack(TimelineClip clip, TimelineTrack track) {
        if (clip == null || track == null) {
            return false;
        }
        TrackType tt = track.getType();
        if ((clip instanceof com.director.core.voxel.VoxelClip) != (track.getType() == TrackType.VOXEL)) return false;
        if ((clip instanceof com.director.atmosphere.ParticleEmitterClip) != (tt == TrackType.PARTICLE)) return false;
        if ((clip instanceof com.director.dialogue.DialogueClip) != (tt == TrackType.DIALOGUE)) return false;
        if(clip instanceof com.director.lighting.LightTimelineClip) return tt==TrackType.LIGHT;
        if(tt==TrackType.LIGHT) return false;
        if (clip instanceof com.director.timeline.model.entity.EntityTimelineClip entity) {
            if (tt != TrackType.ACTOR || track.getActorTrackPayload() == null) return false;
            // Payload ownership is not transferred by this generic clip drag handler.
            // Keep instance clips on their owning actor track; reuse assets via Attach instead.
            if (!track.getActorTrackPayload().getClips().contains(entity.getEntityClip())) return false;
        }
        if (tt == null) {
            return true;
        }
        if (clip instanceof com.director.timeline.model.audio.AudioTimelineClip) return tt == TrackType.AUDIO;
        if (clip.getBoundContainerId() == null) {
            return true;
        }
        if (clip instanceof com.director.timeline.model.audio.AudioTimelineClip) {
            return tt == TrackType.AUDIO;
        }
        return tt == TrackType.CONTAINER;
    }

    // ==================== Multi-Selection Horizontal Drag ====================

    private MultiDragSession buildMultiDragSession(TimelineClip anchor) {
        List<MultiClipItem> clips = new java.util.ArrayList<>();
        java.util.Set<TimelineClip> seenClips = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        List<TimelineKeyframeMoves.Move> keyframes = new java.util.ArrayList<>();
        float minDelta = Float.NEGATIVE_INFINITY;

        for (Object item : model.getSelectedItems()) {
            if (item instanceof TimelineClip c && seenClips.add(c)) {
                TimelineTrack t = c.getParentTrack() != null ? c.getParentTrack() : model.findTrackForClip(c);
                if (t == null || t.isLocked()) continue;
                if (c instanceof com.director.timeline.model.audio.AudioTimelineClip
                        && com.director.ui.timeline.audio.TimelineAudioService.getInstance().isAudioClipBound(c)) {
                    continue;
                }
                clips.add(new MultiClipItem(t, c, c.getStartTime(), c.getEndTime(), c.snapshot()));
                minDelta = Math.max(minDelta, -c.getStartTime());
            }
        }
        for (Object item : model.getSelectedItems()) {
            if (item instanceof com.director.timeline.model.TimelineSelectable sel
                    && !(sel instanceof TimelineClip)
                    && !(sel instanceof com.director.timeline.model.TimelineMarker)
                    && !(sel instanceof com.director.timeline.model.camera.path.CameraPathClip)
                    && !(sel instanceof com.director.timeline.model.audio.AudioEvent)) {
                for (TimelineTrack t : model.getTracks()) {
                    if (t == null || t.isLocked()) continue;
                    if (t.getAutomationKeyframes().contains(sel)) {
                        float ot = sel.getStartTime();
                        keyframes.add(new TimelineKeyframeMoves.Move(
                                TimelineKeyframeMoves.Kind.AUTOMATION, t, null, null, sel, ot, ot));
                        minDelta = Math.max(minDelta, -ot);
                        break;
                    }
                }
            }
        }
        if (clips.size() + keyframes.size() < 2) {
            return null;
        }
        if (!Float.isFinite(minDelta)) minDelta = 0f;
        return new MultiDragSession(anchor, List.copyOf(clips), List.copyOf(keyframes), minDelta);
    }

    private void updateMultiSelectionDrag(ClipHandle handle, float mouseX, float contentX) {
        MultiDragSession session = multiDrag;
        if (session == null) return;
        float start0 = interactionManager.getDragStartValue();
        float startMouseX = interactionManager.getDragStartMouseX();
        float rawDelta = renderer.xToTime(mouseX, contentX) - renderer.xToTime(startMouseX, contentX);
        float candidateStart = Math.max(0f, start0 + rawDelta);
        java.util.Set<Object> excluded = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        excluded.add(handle.clip);
        for (MultiClipItem item : session.clips()) {
            excluded.add(item.clip());
        }
        for (TimelineKeyframeMoves.Move kf : session.keyframes()) {
            excluded.add(kf.key());
        }
        TimelineSnapping.Result snap = TimelineSnapping.snapTimeCached(
                model, candidateStart, handle.track, TimelineSnapping.createCache(model, excluded), 0f);
        snapGuideState.update(snap);
        float delta = Math.max(session.minDelta(), snap.snappedTime - start0);
        multiDragCurrentDelta = delta;

        for (MultiClipItem item : session.clips()) {
            float targetStart = Math.max(0f, item.oldStart() + delta);
            item.clip().offsetTime(targetStart - item.clip().getStartTime());
        }
        for (TimelineKeyframeMoves.Move kf : session.keyframes()) {
            setAutomationKeyframePreviewTime(kf.key(), Math.max(0f, kf.oldTime() + delta));
        }
        model.markDurationDirty();
        callbacks.onDataChanged();
    }

    private void finishMultiSelectionDrag() {
        MultiDragSession session = multiDrag;
        float delta = multiDragCurrentDelta;
        multiDrag = null;
        multiDragCurrentDelta = 0f;
        snapGuideState.clear();
        if (session == null) return;

        restoreMultiSelectionPreview(session);
        if (Math.abs(delta) < 1e-4f) {
            model.markDurationDirty();
            callbacks.onDataChanged();
            return;
        }

        List<com.director.ui.timeline.commands.BatchMoveSelectionCommand.ClipShift> clipShifts = new java.util.ArrayList<>(session.clips().size());
        for (MultiClipItem item : session.clips()) {
            float ns = Math.max(0f, item.oldStart() + delta);
            float ne = ns + (item.oldEnd() - item.oldStart());
            clipShifts.add(new com.director.ui.timeline.commands.BatchMoveSelectionCommand.ClipShift(
                    item.track(), item.clip(), item.oldStart(), item.oldEnd(), ns, ne, item.beforeState()));
        }
        List<TimelineKeyframeMoves.Move> kfMoves = new java.util.ArrayList<>(session.keyframes().size());
        for (TimelineKeyframeMoves.Move kf : session.keyframes()) {
            kfMoves.add(new TimelineKeyframeMoves.Move(
                    kf.kind(), kf.track(), kf.clip(), kf.path(), kf.key(), kf.oldTime(), Math.max(0f, kf.oldTime() + delta)));
        }
        commandHistory.executeCommand(new com.director.ui.timeline.commands.BatchMoveSelectionCommand(
                model, clipShifts, kfMoves, delta));
        callbacks.onDataChanged();
    }

    private static void restoreMultiSelectionPreview(MultiDragSession session) {
        for (MultiClipItem item : session.clips()) {
            item.clip().restoreStateFrom(item.beforeState());
        }
        for (TimelineKeyframeMoves.Move kf : session.keyframes()) {
            setAutomationKeyframePreviewTime(kf.key(), kf.oldTime());
        }
    }

    private static void setAutomationKeyframePreviewTime(Object key, float time) {
        if (key instanceof com.director.timeline.model.camera.CameraKeyframe c) c.setTime(time);
        else if (key instanceof com.director.timeline.model.weather.WeatherKeyframe w) w.setTime(time);
        else if (key instanceof com.director.timeline.model.time.TimeKeyframe t) t.setTime(time);
        else if (key instanceof com.director.timeline.model.season.SeasonKeyframe s) s.setTime(time);
    }
}
