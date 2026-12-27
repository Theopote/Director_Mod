package com.director.ui.timeline.render;

import com.director.actor.ActorGroup;
import com.director.actor.ActorRegistryManager;
import com.director.core.DirectorServices;
import com.director.i18n.DirectorI18n;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.ui.actor.group.ActorGroupSubClipService;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import java.util.HashSet;
import java.util.Set;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.theme.Icons;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiMouseCursor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Compound-row & drill-in isolation view controller for {@link ActorGroup}s on the Timeline.
 *
 * <ul>
 *   <li><b>Main Timeline (default):</b> Every {@link ActorGroup} with member tracks appears as a
 *       single compound row with whole-group summary bar, mute/lock, drag-shift, and drag-resize.</li>
 *   <li><b>Drill-In Isolation (double-click / Enter Group):</b> Switches the Timeline panel scope
 *       to show ONLY that group's member tracks as normal, full-featured actor tracks, with a
 *       breadcrumb bar at the top to return to the Main Timeline.</li>
 * </ul>
 */
public final class ActorGroupTimelineFolders {

    private static final String CONTEXT_POPUP_ID = "##ActorGroupTimelineContextMenu";
    private static final String KEYFRAME_POPUP_ID = "##ActorGroupKeyframeContextMenu";
    private static final String DELETE_CONFIRM_POPUP_ID = "##ActorGroupDeleteConfirmModal";
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(ActorGroupTimelineFolders.class);
    private static final int GROUP_ACCENT_COLOR = TimelineColors.rgba(56, 189, 248, 255);
    private static final int GROUP_LABEL_BG = TimelineColors.rgba(30, 44, 56, 255);
    private static final int GROUP_CANVAS_BG = TimelineColors.rgba(24, 34, 44, 220);
    private static final int GROUP_BAR_FILL = TimelineColors.rgba(40, 114, 162, 225);
    private static final int GROUP_BAR_FILL_LOCKED = TimelineColors.rgba(96, 108, 120, 180);
    private static final int GROUP_BAR_FILL_MUTED = TimelineColors.rgba(60, 74, 86, 140);
    private static final int GROUP_BAR_BORDER = TimelineColors.rgba(125, 211, 252, 235);
    private static final int GROUP_BAR_STRIP_BG = TimelineColors.rgba(16, 42, 62, 185);
    private static final int GROUP_BAR_TICK = TimelineColors.rgba(186, 230, 253, 215);
    private static final float EDGE_HIT_WIDTH = 8f;
    private static final float KEYFRAME_HIT_RADIUS = 7f;
    private static final float DRAG_THRESHOLD_PX = 3f;

    public record GroupMembership(
            ActorGroup group,
            List<TimelineTrack> memberTracks,
            int memberIndex
    ) {
        public boolean isAnchor() { return memberIndex == 0; }
    }

    private record KeyframeHit(ActorGroup group, float time, float x, float y,
                               com.director.timeline.model.TimelineInterpolation interpolation) {
        boolean contains(float mx, float my) {
            return Math.abs(mx - x) <= KEYFRAME_HIT_RADIUS && Math.abs(my - y) <= KEYFRAME_HIT_RADIUS;
        }
    }

    private record FolderHit(
            ActorGroup group,
            List<TimelineTrack> memberTracks,
            float winX, float contentX, float rightX,
            float topY, float bottomY,
            float barLeftX, float barRightX,
            boolean hasRange,
            float keyframeX1, float keyframeX2,
            float lockX1, float lockX2,
            float muteX1, float muteX2,
            float chevronX2
    ) {
        boolean containsRow(float x, float y) { return x >= winX && x <= rightX && y >= topY && y <= bottomY; }
        boolean containsBar(float x, float y) { return hasRange && x >= barLeftX && x <= barRightX && y >= topY + 2f && y <= bottomY - 2f; }
        boolean containsBarRightEdge(float x, float y) {
            return hasRange && Math.abs(x - barRightX) <= EDGE_HIT_WIDTH && y >= topY + 2f && y <= bottomY - 2f;
        }
    }

    private enum DragMode { SHIFT, RESIZE_END, MOVE_KEYFRAME, SUB_SHIFT, SUB_RESIZE_START, SUB_RESIZE_END }

    private record ActiveDrag(
            UUID groupId,
            UUID subClipBatchId,
            DragMode mode,
            float startMouseX,
            float originalStart,
            float originalEnd,
            boolean moved
    ) {}

    private record SubClipHit(
            ActorGroup group,
            ActorGroupSubClipService.GroupSubClip subClip,
            float winX, float contentX, float rightX,
            float topY, float bottomY,
            float barLeftX, float barRightX
    ) {
        boolean containsRow(float x, float y) { return x >= winX && x <= rightX && y >= topY && y <= bottomY; }
        boolean containsBar(float x, float y) { return x >= Math.max(contentX, barLeftX) && x <= Math.min(rightX, barRightX) && y >= topY + 2f && y <= bottomY - 2f; }
        boolean containsLeftEdge(float x, float y) {
            return x >= contentX && x <= rightX && Math.abs(x - barLeftX) <= EDGE_HIT_WIDTH && y >= topY + 2f && y <= bottomY - 2f;
        }
        boolean containsRightEdge(float x, float y) {
            return x >= contentX && x <= rightX && Math.abs(x - barRightX) <= EDGE_HIT_WIDTH && y >= topY + 2f && y <= bottomY - 2f;
        }
    }

    public static final float SUB_LANE_HEIGHT = 24.0f;

    /** Shared active group sub-clip selection (read by ActorProjectPropertyAdapter for inline editing). */
    private static volatile UUID activeSelectedSubClipGroupId;
    private static volatile UUID activeSelectedSubClipBatchId;

    public static UUID getSelectedSubClipGroupId() { return activeSelectedSubClipGroupId; }
    public static UUID getSelectedSubClipBatchId() { return activeSelectedSubClipBatchId; }

    public static void selectGroupSubClip(UUID groupId, UUID batchId) {
        activeSelectedSubClipGroupId = groupId;
        activeSelectedSubClipBatchId = batchId;
    }

    public static void clearSelectedGroupSubClip() {
        activeSelectedSubClipGroupId = null;
        activeSelectedSubClipBatchId = null;
    }

    /** Null = Main Timeline (groups rendered as single compound rows); non-null = Drill-In Isolation view. */
    private UUID isolatedGroupId;
    private final Set<UUID> expandedSubLaneGroups = new HashSet<>();
    private final Map<TimelineTrack, GroupMembership> memberships = new IdentityHashMap<>();
    private final List<FolderHit> compoundRowHits = new ArrayList<>();
    private final List<KeyframeHit> keyframeHits = new ArrayList<>();
    private final List<SubClipHit> subClipHits = new ArrayList<>();

    private ActiveDrag activeDrag;
    private UUID selectedGroupId;
    private UUID contextMenuGroupId;
    private UUID pendingDeleteGroupId;
    private boolean openDeleteConfirmPopup;
    private String lastDeleteError = "";
    private UUID selectedKeyframeGroupId;
    private float selectedKeyframeTime = Float.NaN;
    private UUID keyframeMenuGroupId;
    private float keyframeMenuTime = Float.NaN;

    /** Explicit timeline-owned group selection (never inferred solely from PropertyContextService). */
    public UUID getSelectedGroupId() {
        return selectedGroupId;
    }

    public void selectGroupOnTimeline(UUID groupId) {
        this.selectedGroupId = groupId;
        this.selectedKeyframeGroupId = null;
        this.selectedKeyframeTime = Float.NaN;
    }

    public void selectGroupKeyframeOnTimeline(UUID groupId, float time) {
        this.selectedGroupId = groupId;
        this.selectedKeyframeGroupId = groupId;
        this.selectedKeyframeTime = time;
    }

    public void clearGroupSelection() {
        this.selectedGroupId = null;
        this.selectedKeyframeGroupId = null;
        this.selectedKeyframeTime = Float.NaN;
    }

    public UUID getPendingDeleteGroupId() {
        return pendingDeleteGroupId;
    }

    public String getLastDeleteError() {
        return lastDeleteError;
    }

    public void cancelDeleteConfirmation() {
        pendingDeleteGroupId = null;
        openDeleteConfirmPopup = false;
        lastDeleteError = "";
    }

    public void requestDeleteConfirmation(UUID groupId) {
        if (groupId == null) return;
        pendingDeleteGroupId = groupId;
        openDeleteConfirmPopup = true;
        lastDeleteError = "";
    }

    /**
     * Authoritative Delete-shortcut entry routed from {@code TimelinePanel.deleteSelected()}
     * (via {@code TimelineRenderer.handleActorKeyCommand("delete")}).
     * Never executes destructive group deletion directly without confirmation.
     */
    public boolean handleDeleteCommand(TimelineModel model) {
        boolean wantText = false;
        boolean modalOpen = false;
        try {
            wantText = ImGui.getIO().getWantTextInput();
            modalOpen = ImGui.isPopupOpen("", imgui.flag.ImGuiPopupFlags.AnyPopupId);
        } catch (Throwable ignored) {
            // Headless unit test without active ImGui context.
        }
        return handleDeleteCommand(model, true, wantText, modalOpen);
    }

    /**
     * Package/public testable Delete command entry validating all Phase 2.8-G.3.1 context guards:
     * timeline focus, text input, modal popup, playback, scrubbing, and video export.
     */
    public boolean handleDeleteCommand(TimelineModel model, boolean timelineFocused,
                                       boolean wantTextInput, boolean modalOpen) {
        if (model == null || !timelineFocused || wantTextInput || modalOpen) {
            return false;
        }
        if (model.isPlaying() || model.isScrubbing()
                || com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            return false;
        }
        // Priority 1: Selected single group keyframe deletes immediately (no confirmation modal)
        if (selectedKeyframeGroupId != null && Float.isFinite(selectedKeyframeTime)) {
            ActorGroup g = ActorRegistryManager.getInstance().getGroup(selectedKeyframeGroupId).orElse(null);
            selectedKeyframeGroupId = null;
            float kfTime = selectedKeyframeTime;
            selectedKeyframeTime = Float.NaN;
            if (g != null) {
                ActorGroupTimelineCommandService.getInstance().deleteGroupKeyframe(model, g, kfTime);
                return true;
            }
            return false;
        }
        // Priority 1.5: Selected group sub-clip deletes the whole sub-clip batch in one Undo (never deletes the group)
        if (activeSelectedSubClipGroupId != null && activeSelectedSubClipBatchId != null) {
            ActorGroup g = ActorRegistryManager.getInstance().getGroup(activeSelectedSubClipGroupId).orElse(null);
            if (g != null) {
                var subOpt = ActorGroupSubClipService.findSubClip(model, g, activeSelectedSubClipBatchId);
                if (subOpt.isPresent()) {
                    if (ActorGroupSubClipService.deleteGroupSubClip(model, subOpt.get())) {
                        clearSelectedGroupSubClip();
                    }
                    return true;
                }
            }
            clearSelectedGroupSubClip();
        }
        // Priority 2: If normal timeline clips/tracks are selected, yield to BatchDeleteSelectionCommand
        if (!model.getSelectedItems().isEmpty()) {
            selectedGroupId = null;
            return false;
        }
        // Priority 3: Explicit timeline-selected ActorGroup -> open confirmation modal (never silent delete, blocked when locked)
        if (selectedGroupId != null) {
            ActorGroup live = ActorRegistryManager.getInstance().getGroup(selectedGroupId).orElse(null);
            if (live == null) {
                selectedGroupId = null;
                return false;
            }
            if (com.director.ui.actor.ActorProjectEditing.hasAnyLockedMemberTrack(model, live)) {
                return true;
            }
            requestDeleteConfirmation(live.getGroupId());
            return true;
        }
        return false;
    }

    public boolean isInGroupIsolation() {
        return isolatedGroupId != null;
    }

    public UUID getIsolatedGroupId() {
        return isolatedGroupId;
    }

    public ActorGroup getIsolatedGroup() {
        if (isolatedGroupId == null) return null;
        return ActorRegistryManager.getInstance().getGroup(isolatedGroupId).orElse(null);
    }

    public void enterGroup(UUID groupId) {
        if (groupId == null) return;
        this.isolatedGroupId = groupId;
        this.activeDrag = null;
    }

    public void exitGroup() {
        this.isolatedGroupId = null;
        this.activeDrag = null;
    }

    public void clearState() {
        isolatedGroupId = null;
        expandedSubLaneGroups.clear();
        memberships.clear();
        compoundRowHits.clear();
        keyframeHits.clear();
        subClipHits.clear();
        activeDrag = null;
        selectedGroupId = null;
        selectedKeyframeGroupId = null;
        selectedKeyframeTime = Float.NaN;
        contextMenuGroupId = null;
        cancelDeleteConfirmation();
        clearSelectedGroupSubClip();
    }

    public boolean isSubLanesExpanded(UUID groupId) {
        return groupId != null && expandedSubLaneGroups.contains(groupId);
    }

    public void setSubLanesExpanded(UUID groupId, boolean expanded) {
        if (groupId == null) return;
        if (expanded) expandedSubLaneGroups.add(groupId);
        else expandedSubLaneGroups.remove(groupId);
    }

    public double compoundRowHeight(TimelineModel model, TimelineTrack anchorTrack, float baseTrackHeight) {
        GroupMembership m = membershipOf(anchorTrack);
        if (m == null || !isCompoundGroupAnchor(anchorTrack)) return baseTrackHeight;
        UUID groupId = m.group().getGroupId();
        if (!expandedSubLaneGroups.contains(groupId)) return baseTrackHeight;
        int laneCount = ActorGroupSubClipService.groupSubClipsByKind(model, m.group()).size();
        return baseTrackHeight + laneCount * SUB_LANE_HEIGHT;
    }

    public boolean isDragging() {
        return activeDrag != null;
    }

    public void cancelActiveDrag() {
        activeDrag = null;
    }

    private static float clampSafe(float val, float min, float max) {
        if (min > max) return min;
        return Math.clamp(val, min, max);
    }

    /** Rebuilds per-frame group-to-track membership lookup for {@code model}. */
    public void prepare(TimelineModel model) {
        memberships.clear();
        if (model == null) {
            isolatedGroupId = null;
            return;
        }
        var groups = ActorRegistryManager.getInstance().getAllGroups();
        if (groups.isEmpty()) {
            isolatedGroupId = null;
            return;
        }

        // Map actorId -> first ActorGroup containing it (deterministic order)
        Map<UUID, ActorGroup> actorToGroup = new HashMap<>();
        for (ActorGroup group : groups) {
            if (group == null || group.getGroupId() == null) continue;
            for (UUID actorId : group.getActorIds()) {
                actorToGroup.putIfAbsent(actorId, group);
            }
        }

        // Collect member tracks in TimelineModel track order so anchor is always the topmost row.
        Map<UUID, List<TimelineTrack>> groupTracks = new HashMap<>();
        Map<UUID, ActorGroup> groupById = new HashMap<>();
        for (TimelineTrack track : model.getAllTracks()) {
            if (track == null || track.getType() != TrackType.ACTOR) continue;
            var payload = track.getActorTrackPayload();
            if (payload == null || payload.getActorRef() == null) continue;
            ActorGroup group = actorToGroup.get(payload.getActorRef().getActorId());
            if (group == null) continue;
            groupById.putIfAbsent(group.getGroupId(), group);
            groupTracks.computeIfAbsent(group.getGroupId(), k -> new ArrayList<>()).add(track);
        }

        // Auto-exit isolation & prune stale selection/popup IDs if groups no longer exist in this model.
        if (isolatedGroupId != null && !groupTracks.containsKey(isolatedGroupId)) {
            isolatedGroupId = null;
        }
        expandedSubLaneGroups.retainAll(groupTracks.keySet());
        if (selectedGroupId != null && !groupTracks.containsKey(selectedGroupId)) {
            selectedGroupId = null;
        }
        if (selectedKeyframeGroupId != null && !groupTracks.containsKey(selectedKeyframeGroupId)) {
            selectedKeyframeGroupId = null;
            selectedKeyframeTime = Float.NaN;
        }
        if (pendingDeleteGroupId != null && !groupTracks.containsKey(pendingDeleteGroupId)) {
            cancelDeleteConfirmation();
        }
        if (activeSelectedSubClipGroupId != null && !groupTracks.containsKey(activeSelectedSubClipGroupId)) {
            clearSelectedGroupSubClip();
        }

        for (var entry : groupTracks.entrySet()) {
            UUID groupId = entry.getKey();
            ActorGroup group = groupById.get(groupId);
            List<TimelineTrack> tracks = List.copyOf(entry.getValue());
            for (int i = 0; i < tracks.size(); i++) {
                memberships.put(tracks.get(i), new GroupMembership(group, tracks, i));
            }
        }
    }

    public GroupMembership membershipOf(TimelineTrack track) {
        return track == null ? null : memberships.get(track);
    }

    /**
     * Returns {@code true} if {@code track} should be hidden (height = 0) in the current view scope:
     * <ul>
     *   <li>In Main Timeline: hides non-anchor member tracks (indices &gt; 0) of every group.</li>
     *   <li>In Drill-In Isolation: hides every track that does NOT belong to {@code isolatedGroupId}.</li>
     * </ul>
     */
    public boolean isTrackHidden(TimelineTrack track) {
        if (track == null) return false;
        GroupMembership m = membershipOf(track);
        if (isolatedGroupId != null) {
            return m == null || !isolatedGroupId.equals(m.group().getGroupId());
        }
        return m != null && !m.isAnchor();
    }

    /**
     * Returns {@code true} if {@code track} is rendered as a single compound ActorGroup row
     * (only in Main Timeline view, for the first member track of each group).
     */
    public boolean isCompoundGroupAnchor(TimelineTrack track) {
        if (isolatedGroupId != null || track == null) return false;
        GroupMembership m = membershipOf(track);
        return m != null && m.isAnchor();
    }

    public void beginFrameRender() {
        compoundRowHits.clear();
        keyframeHits.clear();
        subClipHits.clear();
    }

    /**
     * Renders subtle cyan group rail on member tracks inside Drill-In Isolation view
     * (never overlaps track name or buttons).
     */
    public void renderIsolatedMemberRail(
            ImDrawList drawList,
            TimelineTrack track,
            float winX,
            float trackY,
            float headerHeight
    ) {
        if (isolatedGroupId == null) return;
        GroupMembership m = membershipOf(track);
        if (m == null || !isolatedGroupId.equals(m.group().getGroupId())) return;
        drawList.addRectFilled(winX, trackY, winX + 3.5f, trackY + headerHeight, GROUP_ACCENT_COLOR);
    }

    /**
     * Renders an {@link ActorGroup} as a single compound row in the Main Timeline:
     * left label with {@code > GroupName (N)}, whole-group Lock/Mute buttons, and right
     * summary bar with a clear upper label zone and a dedicated bottom micro-strip for member timing.
     */
    public void renderCompoundGroupRow(
            ImDrawList drawList,
            TimelineModel model,
            TimelineRenderMath math,
            TimelineTrack anchorTrack,
            float winX,
            float contentX,
            float contentW,
            float trackY,
            float rowHeight
    ) {
        GroupMembership m = membershipOf(anchorTrack);
        if (m == null || !isCompoundGroupAnchor(anchorTrack)) return;

        ActorGroup group = m.group();
        List<TimelineTrack> members = m.memberTracks();
        float labelWidth = contentX - winX;
        float rightX = contentX + contentW;

        boolean allMuted = !members.isEmpty() && members.stream().allMatch(TimelineTrack::isMuted);
        boolean allLocked = !members.isEmpty() && members.stream().allMatch(TimelineTrack::isLocked);
        boolean isInspected = PropertyContextService.get().getActorInspection() == group;

        // 1. Backgrounds
        drawList.addRectFilled(contentX, trackY, rightX, trackY + rowHeight, GROUP_CANVAS_BG);
        drawList.addRectFilled(winX, trackY, contentX, trackY + rowHeight, GROUP_LABEL_BG);
        drawList.addRectFilled(winX, trackY, winX + 4f, trackY + rowHeight, GROUP_ACCENT_COLOR);
        if (isInspected) {
            drawList.addRect(winX + 1f, trackY + 1f, contentX - 1f, trackY + rowHeight - 1f, GROUP_ACCENT_COLOR);
        }
        drawList.addLine(winX, trackY + rowHeight, rightX, trackY + rowHeight, TimelineColors.COLOR_SEPARATOR_LINE, 1.0f);

        // 2. Left header: chevron > + group name (N) + separator + group keyframe + lock + mute (all vertically centered)
        float textY = trackY + Math.max(0f, (rowHeight - ImGui.getFontSize()) * 0.5f);
        float separatorX = winX + labelWidth + TimelineTrackRenderer.getNameButtonsSeparatorOffset();
        float chevronX = winX + 8f;
        float chevronX2 = winX + 24f;
        var subClipsByKind = ActorGroupSubClipService.groupSubClipsByKind(model, group);
        boolean subExpanded = !subClipsByKind.isEmpty() && expandedSubLaneGroups.contains(group.getGroupId());
        drawList.addText(chevronX, textY, GROUP_ACCENT_COLOR,
                subExpanded ? Icons.CHEVRON_DOWN : Icons.CHEVRON_RIGHT);

        String title = group.getName() + " (" + members.size() + ")";
        float nameX = chevronX2 + 2f;
        if (separatorX - nameX > 12f) {
            drawList.pushClipRect(nameX, trackY, separatorX - 4f, trackY + rowHeight, true);
            drawList.addText(nameX, textY, TimelineColors.COLOR_TEXT_LIGHT, title);
            drawList.popClipRect();
        }

        drawList.addLine(separatorX, trackY, separatorX, trackY + rowHeight, TimelineColors.COLOR_SEPARATOR_LINE, 1.0f);

        float keyframeX = winX + labelWidth - 62f;
        float lockX = winX + labelWidth - 42f;
        float muteX = winX + labelWidth - 22f;
        boolean canKey = !allLocked && !allMuted && !model.isPlaying() && !model.isScrubbing();
        drawList.addText(keyframeX, textY,
                canKey ? TimelineColors.COLOR_KEYFRAME : TimelineColors.rgba(100, 100, 100, 120),
                Icons.KEYFRAME);
        drawList.addText(lockX, textY,
                allLocked ? TimelineColors.rgba(220, 190, 90, 255) : TimelineColors.rgba(140, 150, 160, 190),
                allLocked ? Icons.LOCK : Icons.UNLOCK);
        drawList.addText(muteX, textY,
                allMuted ? TimelineColors.rgba(150, 150, 150, 140) : TimelineColors.rgba(180, 220, 240, 225),
                allMuted ? Icons.PAUSE : Icons.VOLUME);

        // 3. Right canvas: compound summary bar (clean upper text zone + bottom 4px member strip)
        var range = ActorGroupTimelineCommandService.getInstance().computeGroupTimeRange(model, group);
        float barLeftX = 0f;
        float barRightX = 0f;
        boolean hasRange = !range.isEmpty();

        if (hasRange) {
            float previewStart = range.startTime();
            float previewEnd = range.endTime();
            float previewDeltaShift = 0f;
            float previewDeltaEnd = 0f;
            if (activeDrag != null && group.getGroupId().equals(activeDrag.groupId())) {
                float deltaSec = math.pixelsToTime(ImGui.getMousePosX() - activeDrag.startMouseX());
                if (activeDrag.mode() == DragMode.SHIFT) {
                    previewDeltaShift = Math.max(deltaSec, -range.startTime());
                    previewStart = range.startTime() + previewDeltaShift;
                    previewEnd = range.endTime() + previewDeltaShift;
                } else if (activeDrag.mode() == DragMode.RESIZE_END) {
                    previewDeltaEnd = Math.max(deltaSec, -(range.duration() - 0.1f));
                    previewEnd = Math.max(previewStart + 0.1f, range.endTime() + previewDeltaEnd);
                }
            }

            barLeftX = math.timeToX(previewStart);
            barRightX = math.timeToX(previewEnd);
            float clippedLeft = Math.max(contentX, barLeftX);
            float clippedRight = Math.min(rightX, barRightX);

            if (clippedRight > clippedLeft) {
                drawList.pushClipRect(contentX, trackY, rightX, trackY + rowHeight, true);
                try {
                    int fill = allMuted ? GROUP_BAR_FILL_MUTED : (allLocked ? GROUP_BAR_FILL_LOCKED : GROUP_BAR_FILL);
                    // Match standard TimelineClipRenderer height & flat sharp corners (no rounding)
                    float barTop = trackY + TimelineClipRenderer.CLIP_VERT_PADDING + 1.0f;
                    float barBottom = trackY + rowHeight - TimelineClipRenderer.CLIP_VERT_PADDING - 1.0f;
                    float stripHeight = 2.5f;
                    float stripTop = barBottom - stripHeight;

                    drawList.addRectFilled(clippedLeft, barTop, clippedRight, barBottom, fill, 0.0f);
                    // Dedicated bottom timing strip so member ticks never cover the title text
                    drawList.addRectFilled(clippedLeft + 1f, stripTop, clippedRight - 1f, barBottom - 1f, GROUP_BAR_STRIP_BG, 0.0f);

                    int n = Math.min(members.size(), 4);
                    float lineH = Math.max(1f, (stripHeight - 0.5f) / Math.max(1, n));
                    for (int i = 0; i < n; i++) {
                        TimelineTrack member = members.get(i);
                        var payload = member.getActorTrackPayload();
                        if (payload == null) continue;
                        float y0 = stripTop + 0.25f + i * lineH;
                        float y1 = Math.min(barBottom - 1.0f, y0 + Math.max(1f, lineH));
                        for (EntityClip clip : payload.getClips()) {
                            if (!(clip instanceof EntitySpawnClip)) continue;
                            float cs = clip.getStartTime() + previewDeltaShift;
                            float ce = clip.getEndTime() + previewDeltaShift + previewDeltaEnd;
                            float cx0 = Math.max(clippedLeft + 2f, math.timeToX(cs));
                            float cx1 = Math.min(clippedRight - 2f, math.timeToX(Math.max(cs + 0.05f, ce)));
                            if (cx1 > cx0) {
                                drawList.addRectFilled(cx0, y0, cx1, y1, GROUP_BAR_TICK);
                            }
                        }
                    }

                    drawList.addRect(clippedLeft, barTop, clippedRight, barBottom,
                            isInspected ? TimelineColors.COLOR_KEYFRAME_SELECTED : TimelineColors.rgba(0, 0, 0, 200),
                            0.0f, 0, isInspected ? 2.0f : 1.0f);

                    // Clean vertically-centered summary label across the clip height
                    if (clippedRight - clippedLeft > 56f) {
                        float dur = Math.max(0f, previewEnd - previewStart);
                        String summary = String.format("%s · %d · %.1fs", group.getName(), members.size(), dur);
                        float textH = ImGui.calcTextSize(summary).y;
                        float barTextY = barTop + Math.max(0f, (barBottom - barTop - textH) * 0.5f);
                        drawList.pushClipRect(clippedLeft + 6f, barTop, clippedRight - 6f, barBottom, true);
                        drawList.addText(clippedLeft + 6f, barTextY, TimelineColors.COLOR_TEXT_LIGHT, summary);
                        drawList.popClipRect();
                    }

                    // Aggregated Group Keyframe Diamonds (◆) rendered on top of the summary bar
                    var kfMarkers = ActorGroupTimelineCommandService.getInstance().collectGroupKeyframes(model, group);
                    float kfCenterY = trackY + rowHeight * 0.5f;
                    for (var marker : kfMarkers) {
                        float kt = marker.time() + previewDeltaShift;
                        boolean isBeingDragged = activeDrag != null
                                && activeDrag.mode() == DragMode.MOVE_KEYFRAME
                                && group.getGroupId().equals(activeDrag.groupId())
                                && Math.abs(activeDrag.originalStart() - marker.time()) <= ActorGroupTimelineCommandService.GROUP_KEYFRAME_EPSILON;
                        if (isBeingDragged) {
                            kt = Math.clamp(marker.time() + math.pixelsToTime(ImGui.getMousePosX() - activeDrag.startMouseX()),
                                    range.startTime(), range.endTime());
                        }
                        float kx = math.timeToX(kt);
                        if (kx < contentX - 6f || kx > rightX + 6f) continue;
                        boolean isSel = group.getGroupId().equals(selectedKeyframeGroupId)
                                && Float.isFinite(selectedKeyframeTime)
                                && Math.abs(selectedKeyframeTime - marker.time()) <= ActorGroupTimelineCommandService.GROUP_KEYFRAME_EPSILON;
                        float r = isSel ? 5.5f : 4.5f;
                        int kfColor = isSel ? TimelineColors.rgba(255, 240, 120, 255) : TimelineColors.COLOR_KEYFRAME;
                        drawList.addQuadFilled(kx, kfCenterY - r, kx + r, kfCenterY, kx, kfCenterY + r, kx - r, kfCenterY, kfColor);
                        drawList.addQuad(kx, kfCenterY - r, kx + r, kfCenterY, kx, kfCenterY + r, kx - r, kfCenterY,
                                isSel ? TimelineColors.COLOR_TEXT_LIGHT : TimelineColors.rgba(20, 20, 25, 220), isSel ? 1.5f : 1.0f);
                        keyframeHits.add(new KeyframeHit(group, marker.time(), kx, kfCenterY, marker.interpolation()));
                    }
                } finally {
                    drawList.popClipRect();
                }
            }
        }

        compoundRowHits.add(new FolderHit(
                group, members,
                winX, contentX, rightX,
                trackY, trackY + rowHeight,
                barLeftX, barRightX, hasRange,
                keyframeX - 2f, keyframeX + 18f,
                lockX - 2f, lockX + 18f,
                muteX - 2f, muteX + 18f,
                chevronX2
        ));

        // 4. Expanded Group Sub-Clip Lanes (one lane per SubClipKind, matching single-actor behavior rows)
        if (subExpanded) {
            float[] spawnBounds = ActorGroupSubClipService.computeGroupSpawnBounds(model, group);
            float subY = trackY + rowHeight;
            var entries = new ArrayList<>(subClipsByKind.entrySet());
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.get(i);
                boolean isLast = (i == entries.size() - 1);
                renderGroupSubClipKindLane(drawList, math, group, entry.getKey(), entry.getValue(),
                        spawnBounds, winX, contentX, rightX, subY, SUB_LANE_HEIGHT, isLast);
                subY += SUB_LANE_HEIGHT;
            }
        }
    }

    private void renderGroupSubClipKindLane(
            ImDrawList drawList,
            TimelineRenderMath math,
            ActorGroup group,
            ActorGroupSubClipService.SubClipKind kind,
            List<ActorGroupSubClipService.GroupSubClip> clipsOnLane,
            float[] spawnBounds,
            float winX, float contentX, float rightX,
            float laneY, float laneH, boolean isLastLane
    ) {
        int bgCanvas = TimelineColors.rgba(24, 28, 35, 235);
        int bgLabel = TimelineColors.rgba(30, 36, 44, 245);
        drawList.addRectFilled(contentX, laneY, rightX, laneY + laneH, bgCanvas);
        drawList.addRectFilled(winX, laneY, contentX, laneY + laneH, bgLabel);
        drawList.addLine(winX, laneY + laneH, rightX, laneY + laneH, TimelineColors.COLOR_SEPARATOR_LINE, 0.75f);

        // Tree connector matching single-actor behavior rows (├─ • 动作区间 / └─ • 注视区间)
        float treeX = winX + 12f;
        float midY = laneY + laneH * 0.5f;
        int treeCol = TimelineColors.rgba(140, 150, 165, 175);
        drawList.addLine(treeX, laneY, treeX, isLastLane ? midY : laneY + laneH, treeCol, 1.0f);
        drawList.addLine(treeX, midY, treeX + 8f, midY, treeCol, 1.0f);
        drawList.addCircleFilled(treeX + 12f, midY, 2.5f, kind.colorRgba());

        String laneTitle = switch (kind) {
            case ROUTE -> DirectorI18n.translate("gui.director.actor.group_subclip.lane.route");
            case ACTION -> DirectorI18n.translate("gui.director.actor.group_subclip.lane.action");
            case LOOK_AT -> DirectorI18n.translate("gui.director.actor.group_subclip.lane.look_at");
            case PROP -> DirectorI18n.translate("gui.director.actor.group_subclip.lane.prop");
            case RELATION -> DirectorI18n.translate("gui.director.actor.group_subclip.lane.relation");
        };
        float textY = laneY + Math.max(0f, (laneH - ImGui.getFontSize()) * 0.5f);
        drawList.pushClipRect(treeX + 18f, laneY, contentX - 6f, laneY + laneH, true);
        drawList.addText(treeX + 18f, textY, TimelineColors.COLOR_TEXT_LIGHT, laneTitle);
        drawList.popClipRect();

        for (var sub : clipsOnLane) {
            boolean selected = group.getGroupId().equals(activeSelectedSubClipGroupId)
                    && sub.batchId().equals(activeSelectedSubClipBatchId);
            float previewStart = sub.startTime();
            float previewEnd = sub.endTime();
            if (activeDrag != null && sub.batchId().equals(activeDrag.subClipBatchId())) {
                float deltaSec = math.pixelsToTime(ImGui.getMousePosX() - activeDrag.startMouseX());
                float minBound = spawnBounds != null ? spawnBounds[0] : 0f;
                float maxBound = spawnBounds != null ? spawnBounds[1] : Float.POSITIVE_INFINITY;
                if (activeDrag.mode() == DragMode.SUB_SHIFT) {
                    float minDelta = minBound - sub.startTime();
                    float maxDelta = maxBound - sub.endTime();
                    float clamped = minDelta <= maxDelta ? clampSafe(deltaSec, minDelta, maxDelta) : 0f;
                    previewStart = sub.startTime() + clamped;
                    previewEnd = sub.endTime() + clamped;
                } else if (activeDrag.mode() == DragMode.SUB_RESIZE_START) {
                    float maxStart = Math.max(minBound, sub.endTime() - ActorGroupSubClipService.MIN_SUB_CLIP_DURATION);
                    previewStart = clampSafe(sub.startTime() + deltaSec, minBound, maxStart);
                } else if (activeDrag.mode() == DragMode.SUB_RESIZE_END) {
                    float minEnd = Math.min(maxBound, sub.startTime() + ActorGroupSubClipService.MIN_SUB_CLIP_DURATION);
                    previewEnd = clampSafe(sub.endTime() + deltaSec, minEnd, maxBound);
                }
            }

            float barLeftX = math.timeToX(previewStart);
            float barRightX = Math.max(barLeftX + 6f, math.timeToX(previewEnd));
            float clippedLeft = Math.max(contentX, barLeftX);
            float clippedRight = Math.min(rightX, barRightX);
            if (clippedRight > clippedLeft) {
                drawList.pushClipRect(contentX, laneY, rightX, laneY + laneH, true);
                try {
                    float barTop = laneY + 3f;
                    float barBottom = laneY + laneH - 3f;
                    int fill = sub.hasLockedTrack() ? GROUP_BAR_FILL_LOCKED : kind.colorRgba();
                    drawList.addRectFilled(clippedLeft, barTop, clippedRight, barBottom, fill, 0.0f);
                    drawList.addRect(clippedLeft, barTop, clippedRight, barBottom,
                            selected ? TimelineColors.COLOR_KEYFRAME_SELECTED : TimelineColors.rgba(0, 0, 0, 190),
                            0.0f, 0, selected ? 2.0f : 1.0f);
                    if (clippedRight - clippedLeft > 42f) {
                        String barLabel = String.format("%s (%d)", sub.label(), sub.memberCount());
                        float th = ImGui.calcTextSize(barLabel).y;
                        float ty = barTop + Math.max(0f, (barBottom - barTop - th) * 0.5f);
                        drawList.pushClipRect(clippedLeft + 4f, barTop, clippedRight - 4f, barBottom, true);
                        drawList.addText(clippedLeft + 4f, ty, TimelineColors.COLOR_TEXT_LIGHT, barLabel);
                        drawList.popClipRect();
                    }
                } finally {
                    drawList.popClipRect();
                }
            }

            subClipHits.add(new SubClipHit(group, sub, winX, contentX, rightX, laneY, laneY + laneH, barLeftX, barRightX));
        }
    }

    /**
     * Handles clicks, double-click drill-in, summary-bar drags, and context menu for ActorGroup compound rows.
     *
     * @return {@code true} if the event was consumed so underlying clip/track handlers skip it
     */
    public boolean handleInteraction(
            TimelineModel model,
            TimelineRenderMath math,
            boolean canvasHovered
    ) {
        if (model == null) return false;

        // Keep explicit timeline group selection synchronized: any clip/track selection or missing group clears it.
        if (!model.getSelectedItems().isEmpty()) {
            selectedGroupId = null;
        } else if (selectedGroupId != null
                && ActorRegistryManager.getInstance().getGroup(selectedGroupId).isEmpty()) {
            selectedGroupId = null;
        }

        boolean popupConsumed = renderContextMenu(model)
                | renderKeyframeContextMenu(model)
                | renderDeleteConfirmModal(model);
        if (popupConsumed) return true;

        // 1. Update ongoing summary bar / keyframe drag
        if (activeDrag != null) {
            return updateActiveDrag(model, math);
        }

        if (!canvasHovered || ImGui.isPopupOpen("", imgui.flag.ImGuiPopupFlags.AnyPopupId)) {
            return false;
        }

        float mx = ImGui.getMousePosX();
        float my = ImGui.getMousePosY();

        // 1.5 Check aggregated Group Keyframe diamonds (highest priority on summary bar)
        for (KeyframeHit kfHit : keyframeHits) {
            if (!kfHit.contains(mx, my)) continue;
            ImGui.setMouseCursor(ImGuiMouseCursor.Hand);
            if (ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                selectedKeyframeGroupId = kfHit.group().getGroupId();
                selectedKeyframeTime = kfHit.time();
                keyframeMenuGroupId = kfHit.group().getGroupId();
                keyframeMenuTime = kfHit.time();
                ImGui.openPopup(KEYFRAME_POPUP_ID);
                return true;
            }
            if (ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
                inspectGroup(kfHit.group());
                selectedKeyframeGroupId = kfHit.group().getGroupId();
                selectedKeyframeTime = kfHit.time();
                if (!model.isPlaying() && !model.isScrubbing()) {
                    var range = ActorGroupTimelineCommandService.getInstance().computeGroupTimeRange(model, kfHit.group());
                    activeDrag = new ActiveDrag(kfHit.group().getGroupId(), null, DragMode.MOVE_KEYFRAME, mx,
                            kfHit.time(), range.endTime(), false);
                }
                return true;
            }
        }
        // 1.7 Check expanded Group Sub-Clip lanes (bar & edge hit first so multiple clips on the same lane pick accurately)
        for (SubClipHit subHit : subClipHits) {
            if (!subHit.containsBar(mx, my) && !subHit.containsLeftEdge(mx, my) && !subHit.containsRightEdge(mx, my)) continue;
            var sub = subHit.subClip();
            boolean locked = sub.hasLockedTrack();
            if (!locked && (subHit.containsLeftEdge(mx, my) || subHit.containsRightEdge(mx, my))) {
                ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
            } else if (!locked && subHit.containsBar(mx, my)) {
                ImGui.setMouseCursor(ImGuiMouseCursor.Hand);
            }
            if (ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
                selectGroupOnTimeline(subHit.group().getGroupId());
                selectGroupSubClip(subHit.group().getGroupId(), sub.batchId());
                model.clearSelection();
                inspectGroup(subHit.group());
                if (!locked && !model.isPlaying() && !model.isScrubbing()) {
                    if (subHit.containsLeftEdge(mx, my)) {
                        activeDrag = new ActiveDrag(subHit.group().getGroupId(), sub.batchId(),
                                DragMode.SUB_RESIZE_START, mx, sub.startTime(), sub.endTime(), false);
                    } else if (subHit.containsRightEdge(mx, my)) {
                        activeDrag = new ActiveDrag(subHit.group().getGroupId(), sub.batchId(),
                                DragMode.SUB_RESIZE_END, mx, sub.startTime(), sub.endTime(), false);
                    } else if (subHit.containsBar(mx, my)) {
                        activeDrag = new ActiveDrag(subHit.group().getGroupId(), sub.batchId(),
                                DragMode.SUB_SHIFT, mx, sub.startTime(), sub.endTime(), false);
                    }
                }
                return true;
            }
        }
        // Pass 2: consume clicks on empty canvas/label of any group sub-clip lane so underlying handlers never steal focus
        for (SubClipHit subHit : subClipHits) {
            if (!subHit.containsRow(mx, my)) continue;
            if (ImGui.isMouseClicked(ImGuiMouseButton.Left) || ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                return true;
            }
        }

        // 2. Check compound group rows (only present in Main Timeline view)
        for (FolderHit hit : compoundRowHits) {
            if (!hit.containsRow(mx, my)) continue;

            boolean allLocked = !hit.memberTracks().isEmpty()
                    && hit.memberTracks().stream().allMatch(TimelineTrack::isLocked);
            boolean allMuted = !hit.memberTracks().isEmpty()
                    && hit.memberTracks().stream().allMatch(TimelineTrack::isMuted);

            if (!allLocked && hit.containsBarRightEdge(mx, my)) {
                ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
            } else if (!allLocked && hit.containsBar(mx, my)) {
                ImGui.setMouseCursor(ImGuiMouseCursor.Hand);
            }

            if (ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                contextMenuGroupId = hit.group().getGroupId();
                ImGui.openPopup(CONTEXT_POPUP_ID);
                return true;
            }

            if (ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)) {
                enterGroup(hit.group().getGroupId());
                return true;
            }

            if (ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
                var service = ActorGroupTimelineCommandService.getInstance();
                // Left label buttons: chevron toggles group sub-clip lanes if present, else drills into group isolation
                if (mx <= hit.chevronX2()) {
                    var subs = ActorGroupSubClipService.collectGroupSubClips(model, hit.group());
                    if (!subs.isEmpty()) {
                        UUID gid = hit.group().getGroupId();
                        setSubLanesExpanded(gid, !isSubLanesExpanded(gid));
                    } else {
                        enterGroup(hit.group().getGroupId());
                    }
                    return true;
                }
                if (mx >= hit.keyframeX1() && mx <= hit.keyframeX2()) {
                    inspectGroup(hit.group());
                    service.recordGroupKeyframeAtPlayhead(model, hit.group());
                    return true;
                }
                if (mx >= hit.lockX1() && mx <= hit.lockX2()) {
                    service.setGroupTracksLocked(model, hit.group(), !allLocked);
                    return true;
                }
                if (mx >= hit.muteX1() && mx <= hit.muteX2()) {
                    service.setGroupTracksMuted(model, hit.group(), !allMuted);
                    return true;
                }
                // Label name area -> inspect group (opens group properties + 3D Group Gizmo)
                if (mx < hit.contentX()) {
                    clearSelectedGroupSubClip();
                    selectGroupOnTimeline(hit.group().getGroupId());
                    model.clearSelection();
                    inspectGroup(hit.group());
                    return true;
                }
                // Canvas summary bar -> inspect group + start drag (shift or right-edge resize)
                if (hit.containsBarRightEdge(mx, my) && !allLocked && !model.isPlaying() && !model.isScrubbing()) {
                    clearSelectedGroupSubClip();
                    selectGroupOnTimeline(hit.group().getGroupId());
                    model.clearSelection();
                    inspectGroup(hit.group());
                    var range = service.computeGroupTimeRange(model, hit.group());
                    activeDrag = new ActiveDrag(hit.group().getGroupId(), null, DragMode.RESIZE_END, mx,
                            range.startTime(), range.endTime(), false);
                    return true;
                }
                if (hit.containsBar(mx, my)) {
                    clearSelectedGroupSubClip();
                    selectGroupOnTimeline(hit.group().getGroupId());
                    model.clearSelection();
                    inspectGroup(hit.group());
                    if (!allLocked && !model.isPlaying() && !model.isScrubbing()) {
                        var range = service.computeGroupTimeRange(model, hit.group());
                        activeDrag = new ActiveDrag(hit.group().getGroupId(), null, DragMode.SHIFT, mx,
                                range.startTime(), range.endTime(), false);
                    }
                    return true;
                }
                // Empty canvas area on a compound group row: inspect group & consume click
                clearSelectedGroupSubClip();
                selectGroupOnTimeline(hit.group().getGroupId());
                model.clearSelection();
                inspectGroup(hit.group());
                return true;
            }
        }
        // Pass 2: consume clicks on empty canvas/label of any group sub-clip lane so underlying handlers never steal focus
        for (SubClipHit subHit : subClipHits) {
            if (!subHit.containsRow(mx, my)) continue;
            if (ImGui.isMouseClicked(ImGuiMouseButton.Left) || ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                return true;
            }
        }

        return false;
    }

    private boolean updateActiveDrag(TimelineModel model, TimelineRenderMath math) {
        ActiveDrag drag = activeDrag;
        if (drag == null) return false;

        ActorGroup group = ActorRegistryManager.getInstance().getGroup(drag.groupId()).orElse(null);
        if (group == null || model.isPlaying() || model.isScrubbing()
                || ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
            activeDrag = null;
            return true;
        }

        float dx = ImGui.getMousePosX() - drag.startMouseX();
        boolean moved = drag.moved() || Math.abs(dx) >= DRAG_THRESHOLD_PX;
        if (moved != drag.moved()) {
            activeDrag = new ActiveDrag(drag.groupId(), drag.subClipBatchId(), drag.mode(), drag.startMouseX(),
                    drag.originalStart(), drag.originalEnd(), true);
        }

        float deltaSec = math.pixelsToTime(dx);
        if (moved) {
            if (drag.mode() == DragMode.MOVE_KEYFRAME) {
                float targetTime = Math.max(0f, drag.originalStart() + deltaSec);
                ImGui.setTooltip(DirectorI18n.translate(
                        "gui.director.timeline.actor_group.drag_keyframe_tooltip",
                        String.format("%.2fs", targetTime)));
            } else if (drag.mode() == DragMode.SHIFT || drag.mode() == DragMode.SUB_SHIFT) {
                float clamped = Math.max(deltaSec, -drag.originalStart());
                ImGui.setTooltip(DirectorI18n.translate(
                        "gui.director.timeline.actor_group.drag_shift_tooltip",
                        String.format("%+.2fs", clamped)));
            } else {
                float clamped = Math.max(deltaSec, -(Math.max(0.1f, drag.originalEnd() - drag.originalStart()) - 0.1f));
                ImGui.setTooltip(DirectorI18n.translate(
                        "gui.director.timeline.actor_group.drag_resize_tooltip",
                        String.format("%+.2fs", clamped)));
            }
        }

        if (ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            activeDrag = null;
            if (moved && Math.abs(deltaSec) >= 0.01f) {
                var service = ActorGroupTimelineCommandService.getInstance();
                if (drag.mode() == DragMode.MOVE_KEYFRAME) {
                    float newTime = Math.max(0f, drag.originalStart() + deltaSec);
                    service.moveGroupKeyframe(model, group, drag.originalStart(), newTime);
                    selectedKeyframeTime = newTime;
                } else if (drag.mode() == DragMode.SHIFT) {
                    service.shiftGroupTime(model, group, deltaSec);
                } else if (drag.mode() == DragMode.RESIZE_END) {
                    service.adjustGroupSpawnEnd(model, group, deltaSec);
                } else if (drag.subClipBatchId() != null) {
                    var subOpt = ActorGroupSubClipService.findSubClip(model, group, drag.subClipBatchId());
                    if (subOpt.isPresent()) {
                        var sub = subOpt.get();
                        if (drag.mode() == DragMode.SUB_SHIFT) {
                            ActorGroupSubClipService.shiftGroupSubClip(model, sub, deltaSec);
                        } else if (drag.mode() == DragMode.SUB_RESIZE_START) {
                            ActorGroupSubClipService.resizeGroupSubClip(model, sub, deltaSec, 0f);
                        } else if (drag.mode() == DragMode.SUB_RESIZE_END) {
                            ActorGroupSubClipService.resizeGroupSubClip(model, sub, 0f, deltaSec);
                        }
                    }
                }
            }
        } else if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            activeDrag = null;
        }
        return true;
    }

    private boolean renderKeyframeContextMenu(TimelineModel model) {
        if (keyframeMenuGroupId == null || !Float.isFinite(keyframeMenuTime)) return false;
        if (!ImGui.beginPopup(KEYFRAME_POPUP_ID)) {
            return false;
        }
        try {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(keyframeMenuGroupId).orElse(null);
            if (group == null) {
                ImGui.closeCurrentPopup();
                keyframeMenuGroupId = null;
                return true;
            }
            var service = ActorGroupTimelineCommandService.getInstance();
            ImGui.textDisabled(String.format("%s · %.2fs", group.getName(), keyframeMenuTime));
            ImGui.separator();
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.kf_interp_linear"))) {
                service.setGroupKeyframeInterpolation(model, group, keyframeMenuTime,
                        com.director.timeline.model.TimelineInterpolation.LINEAR);
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.kf_interp_ease"))) {
                service.setGroupKeyframeInterpolation(model, group, keyframeMenuTime,
                        com.director.timeline.model.TimelineInterpolation.SMOOTH);
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.kf_interp_step"))) {
                service.setGroupKeyframeInterpolation(model, group, keyframeMenuTime,
                        com.director.timeline.model.TimelineInterpolation.STEP);
            }
            ImGui.separator();
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.kf_delete"))) {
                service.deleteGroupKeyframe(model, group, keyframeMenuTime);
                selectedKeyframeGroupId = null;
                selectedKeyframeTime = Float.NaN;
            }
        } finally {
            ImGui.endPopup();
        }
        return true;
    }

    private boolean renderContextMenu(TimelineModel model) {
        if (contextMenuGroupId == null) return false;
        if (!ImGui.beginPopup(CONTEXT_POPUP_ID)) {
            return false;
        }
        try {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(contextMenuGroupId).orElse(null);
            if (group == null) {
                ImGui.closeCurrentPopup();
                contextMenuGroupId = null;
                return true;
            }
            var service = ActorGroupTimelineCommandService.getInstance();
            List<TimelineTrack> members = service.resolveGroupTracks(model, group);
            boolean allMuted = !members.isEmpty() && members.stream().allMatch(TimelineTrack::isMuted);
            boolean allLocked = !members.isEmpty() && members.stream().allMatch(TimelineTrack::isLocked);

            ImGui.textDisabled(group.getName() + " (" + members.size() + ")");
            ImGui.separator();

            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.menu_enter"))) {
                enterGroup(group.getGroupId());
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.menu_inspect"))) {
                inspectGroup(group);
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.menu_select_clips"))) {
                service.selectAllGroupClips(model, group);
                inspectGroup(group);
            }
            ImGui.separator();
            if (ImGui.menuItem(DirectorI18n.translate(allMuted
                    ? "gui.director.timeline.actor_group.menu_unmute"
                    : "gui.director.timeline.actor_group.menu_mute"))) {
                service.setGroupTracksMuted(model, group, !allMuted);
            }
            if (ImGui.menuItem(DirectorI18n.translate(allLocked
                    ? "gui.director.timeline.actor_group.menu_unlock"
                    : "gui.director.timeline.actor_group.menu_lock"))) {
                service.setGroupTracksLocked(model, group, !allLocked);
            }
            ImGui.separator();
            boolean anyLocked = com.director.ui.actor.ActorProjectEditing.hasAnyLockedMemberTrack(model, group);
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.menu_place_camera"),
                    "", false, !anyLocked)) {
                service.placeGroupAtCamera(group);
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.menu_bind_leader"),
                    "", false, !anyLocked)) {
                service.bindLeaderRelations(model, group);
            }
            ImGui.separator();
            boolean canEdit = !model.isPlaying() && !model.isScrubbing()
                    && !com.director.export.video.VideoExportManager.getInstance().isExporting();
            if (ImGui.menuItem(
                    DirectorI18n.translate("gui.director.timeline.actor_group.menu_delete"),
                    "Del", false, canEdit && !anyLocked)) {
                requestDeleteConfirmation(group.getGroupId());
            }
        } finally {
            ImGui.endPopup();
        }
        return true;
    }

    private boolean renderDeleteConfirmModal(TimelineModel model) {
        if (pendingDeleteGroupId == null) return false;
        String title = DirectorI18n.translate("gui.director.timeline.actor_group.delete_confirm_title")
                + DELETE_CONFIRM_POPUP_ID;
        if (openDeleteConfirmPopup) {
            ImGui.openPopup(title);
            openDeleteConfirmPopup = false;
        }
        if (!ImGui.beginPopupModal(title, imgui.flag.ImGuiWindowFlags.AlwaysAutoResize
                | imgui.flag.ImGuiWindowFlags.NoSavedSettings)) {
            return false;
        }
        try {
            ActorGroup group = ActorRegistryManager.getInstance().getGroup(pendingDeleteGroupId).orElse(null);
            if (group == null) {
                cancelDeleteConfirmation();
                ImGui.closeCurrentPopup();
                return true;
            }
            boolean hasLocked = com.director.ui.actor.ActorProjectEditing.hasAnyLockedMemberTrack(model, group);
            boolean canEdit = !model.isPlaying() && !model.isScrubbing()
                    && !com.director.export.video.VideoExportManager.getInstance().isExporting();

            ImGui.text(DirectorI18n.translate(
                    "gui.director.timeline.actor_group.delete_confirm_body",
                    group.getName(), group.getActorIds().size()));

            if (hasLocked) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.WARNING,
                        DirectorI18n.translate("gui.director.timeline.actor_group.delete_locked_warning"));
            }
            if (!lastDeleteError.isEmpty()) {
                com.director.ui.feedback.InlineNotice.draw(
                        com.director.ui.feedback.InlineNotice.Level.ERROR, lastDeleteError);
            }

            ImGui.spacing();
            ImGui.separator();
            ImGui.spacing();

            ImGui.beginDisabled(!canEdit || hasLocked);
            if (ImGui.button(DirectorI18n.translate("gui.director.properties.adapter.actor.group.confirm_delete_only"))) {
                if (executeDeleteGroup(model, group, false)) {
                    cancelDeleteConfirmation();
                    ImGui.closeCurrentPopup();
                }
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(DirectorI18n.translate(hasLocked
                        ? "gui.director.timeline.actor_group.delete_locked_warning"
                        : "gui.director.properties.adapter.actor.group.confirm_delete_only_tip"));
            }
            ImGui.endDisabled();

            ImGui.sameLine();
            ImGui.beginDisabled(!canEdit || hasLocked);
            float[] danger = com.director.ui.theme.UITheme.toFloatArrayPublic(com.director.ui.theme.UITheme.Semantic.DANGER);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, danger[0], danger[1], danger[2], danger[3]);
            try {
                if (ImGui.button(DirectorI18n.translate("gui.director.properties.adapter.actor.group.confirm_delete_with_members"))) {
                    if (executeDeleteGroup(model, group, true)) {
                        cancelDeleteConfirmation();
                        ImGui.closeCurrentPopup();
                    }
                }
            } finally {
                ImGui.popStyleColor();
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(DirectorI18n.translate(hasLocked
                        ? "gui.director.timeline.actor_group.delete_locked_warning"
                        : "gui.director.properties.adapter.actor.group.confirm_delete_with_members_tip"));
            }
            ImGui.endDisabled();

            ImGui.sameLine();
            if (ImGui.button(DirectorI18n.translate("gui.director.properties.adapter.actor.common.cancel"))
                    || ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
                cancelDeleteConfirmation();
                ImGui.closeCurrentPopup();
            }
            // Default focus on Cancel to prevent accidental destructive confirmation.
            ImGui.setItemDefaultFocus();
        } finally {
            ImGui.endPopup();
        }
        return true;
    }

    /**
     * Executes group deletion via {@link com.director.ui.actor.ActorProjectEditing}, clearing
     * selection/gizmo/isolation state ONLY inside the command execute callback (never on rejection).
     *
     * @return {@code true} if deletion succeeded; {@code false} if rejected or failed
     */
    boolean executeDeleteGroup(TimelineModel model, ActorGroup group, boolean withMembers) {
        if (model == null || group == null) return false;
        UUID groupId = group.getGroupId();
        Runnable clearSelection = () -> {
            if (groupId.equals(isolatedGroupId)) exitGroup();
            if (groupId.equals(selectedGroupId)) selectedGroupId = null;
            if (groupId.equals(selectedKeyframeGroupId)) {
                selectedKeyframeGroupId = null;
                selectedKeyframeTime = Float.NaN;
            }
            if (groupId.equals(contextMenuGroupId)) contextMenuGroupId = null;
            if (activeDrag != null && groupId.equals(activeDrag.groupId())) activeDrag = null;
            if (DirectorServices.isInitialized()) {
                DirectorServices.get().uiSelection().clearSelection();
            }
            com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
            PropertyContextService.get().clear();
        };
        try {
            if (withMembers) {
                com.director.ui.actor.ActorProjectEditing.deleteGroupWithMembers(
                        model, ActorRegistryManager.getInstance(), group, clearSelection);
            } else {
                com.director.ui.actor.ActorProjectEditing.deleteGroup(
                        model, ActorRegistryManager.getInstance(), group, clearSelection);
            }
            lastDeleteError = "";
            return true;
        } catch (IllegalArgumentException rejected) {
            lastDeleteError = rejected.getMessage() != null ? rejected.getMessage() : "无法删除演员组";
            LOGGER.warn("[ActorGroupTimelineFolders] 拒绝删除演员组 {} (withMembers={}): {}",
                    groupId, withMembers, lastDeleteError);
            return false;
        } catch (RuntimeException unexpected) {
            lastDeleteError = unexpected.getMessage() != null ? unexpected.getMessage() : unexpected.getClass().getSimpleName();
            LOGGER.error("[ActorGroupTimelineFolders] 删除演员组 {} 发生未预期异常", groupId, unexpected);
            return false;
        }
    }

    private static void inspectGroup(ActorGroup group) {
        if (group == null) return;
        DirectorServices.get().uiSelection().clearSelection();
        com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
        PropertyContextService.get().inspectActorObject(group);
    }
}
