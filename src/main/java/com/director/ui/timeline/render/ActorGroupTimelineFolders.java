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
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.properties.PropertyContextService;
import com.director.ui.theme.Icons;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiMouseCursor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * View-only collapsible folder state and whole-group summary bar controller for {@link ActorGroup}s
 * on the Timeline.
 *
 * <p>Underlying {@link TimelineModel} tracks remain individual {@link TrackType#ACTOR} tracks so
 * persistence, deterministic sampling, video export, and per-member fine tuning remain unchanged.</p>
 */
public final class ActorGroupTimelineFolders {

    private static final String CONTEXT_POPUP_ID = "##ActorGroupTimelineContextMenu";
    private static final int GROUP_ACCENT_COLOR = TimelineColors.rgba(56, 189, 248, 255);
    private static final int GROUP_LABEL_BG = TimelineColors.rgba(30, 44, 56, 255);
    private static final int GROUP_CANVAS_BG = TimelineColors.rgba(24, 34, 44, 220);
    private static final int GROUP_BAR_FILL = TimelineColors.rgba(46, 128, 178, 215);
    private static final int GROUP_BAR_FILL_LOCKED = TimelineColors.rgba(96, 108, 120, 180);
    private static final int GROUP_BAR_FILL_MUTED = TimelineColors.rgba(60, 74, 86, 140);
    private static final int GROUP_BAR_BORDER = TimelineColors.rgba(125, 211, 252, 235);
    private static final int GROUP_BAR_TICK = TimelineColors.rgba(224, 242, 254, 150);
    private static final int GROUP_PILL_BG = TimelineColors.rgba(38, 92, 128, 220);
    private static final int GROUP_PILL_BG_HOVER = TimelineColors.rgba(52, 122, 168, 240);
    private static final float EDGE_HIT_WIDTH = 8f;
    private static final float DRAG_THRESHOLD_PX = 3f;

    public record GroupMembership(
            ActorGroup group,
            List<TimelineTrack> memberTracks,
            int memberIndex,
            boolean collapsed
    ) {
        public boolean isAnchor() { return memberIndex == 0; }
        public boolean isHidden() { return collapsed && memberIndex > 0; }
        public boolean isCollapsedAnchor() { return collapsed && memberIndex == 0; }
    }

    private record PillHit(ActorGroup group, float x1, float y1, float x2, float y2) {
        boolean contains(float x, float y) { return x >= x1 && x <= x2 && y >= y1 && y <= y2; }
    }

    private record FolderHit(
            ActorGroup group,
            List<TimelineTrack> memberTracks,
            float winX, float contentX, float rightX,
            float topY, float bottomY,
            float barLeftX, float barRightX,
            boolean hasRange,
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

    private enum DragMode { SHIFT, RESIZE_END }

    private record ActiveDrag(
            UUID groupId,
            DragMode mode,
            float startMouseX,
            float originalStart,
            float originalEnd,
            boolean moved
    ) {}

    private final Set<UUID> collapsedGroupIds = new HashSet<>();
    private final Map<TimelineTrack, GroupMembership> memberships = new IdentityHashMap<>();
    private final List<PillHit> expandedPillHits = new ArrayList<>();
    private final List<FolderHit> collapsedFolderHits = new ArrayList<>();

    private ActiveDrag activeDrag;
    private UUID contextMenuGroupId;

    public boolean isCollapsed(UUID groupId) {
        return groupId != null && collapsedGroupIds.contains(groupId);
    }

    public void setCollapsed(UUID groupId, boolean collapsed) {
        if (groupId == null) return;
        if (collapsed) collapsedGroupIds.add(groupId);
        else collapsedGroupIds.remove(groupId);
    }

    public void toggleCollapsed(UUID groupId) {
        if (groupId == null) return;
        if (!collapsedGroupIds.remove(groupId)) {
            collapsedGroupIds.add(groupId);
        }
    }

    public void clearState() {
        collapsedGroupIds.clear();
        memberships.clear();
        expandedPillHits.clear();
        collapsedFolderHits.clear();
        activeDrag = null;
        contextMenuGroupId = null;
    }

    public boolean isDragging() {
        return activeDrag != null;
    }

    /** Rebuilds per-frame group-to-track membership lookup for {@code model}. */
    public void prepare(TimelineModel model) {
        memberships.clear();
        if (model == null) return;
        var groups = ActorRegistryManager.getInstance().getAllGroups();
        if (groups.isEmpty()) {
            collapsedGroupIds.clear();
            return;
        }

        // Map actorId -> first ActorGroup containing it (deterministic order)
        Map<UUID, ActorGroup> actorToGroup = new HashMap<>();
        Set<UUID> liveGroupIds = new HashSet<>();
        for (ActorGroup group : groups) {
            if (group == null || group.getGroupId() == null) continue;
            liveGroupIds.add(group.getGroupId());
            for (UUID actorId : group.getActorIds()) {
                actorToGroup.putIfAbsent(actorId, group);
            }
        }
        collapsedGroupIds.retainAll(liveGroupIds);

        // Collect member tracks in TimelineModel track order so anchor is always the topmost visible row.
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

        for (var entry : groupTracks.entrySet()) {
            UUID groupId = entry.getKey();
            ActorGroup group = groupById.get(groupId);
            List<TimelineTrack> tracks = List.copyOf(entry.getValue());
            boolean collapsed = collapsedGroupIds.contains(groupId);
            for (int i = 0; i < tracks.size(); i++) {
                memberships.put(tracks.get(i), new GroupMembership(group, tracks, i, collapsed));
            }
        }
    }

    public GroupMembership membershipOf(TimelineTrack track) {
        return track == null ? null : memberships.get(track);
    }

    public boolean isHiddenByCollapsedGroup(TimelineTrack track) {
        GroupMembership m = membershipOf(track);
        return m != null && m.isHidden();
    }

    public boolean isCollapsedGroupAnchor(TimelineTrack track) {
        GroupMembership m = membershipOf(track);
        return m != null && m.isCollapsedAnchor();
    }

    public void beginFrameRender() {
        expandedPillHits.clear();
        collapsedFolderHits.clear();
    }

    /**
     * Renders group visual indicator on an expanded member track (left cyan rail, plus a compact
     * clickable {@code [v N]} collapse badge on the first member track).
     */
    public void renderExpandedMemberDecor(
            ImDrawList drawList,
            TimelineTrack track,
            float winX,
            float labelWidth,
            float trackY,
            float headerHeight
    ) {
        GroupMembership m = membershipOf(track);
        if (m == null || m.collapsed()) return;

        // Left group rail
        drawList.addRectFilled(winX, trackY, winX + 3.5f, trackY + headerHeight, GROUP_ACCENT_COLOR);

        if (!m.isAnchor()) return;

        // Compact clickable [v N] pill right before the actor '+' button
        float separatorX = winX + labelWidth + TimelineTrackRenderer.getNameButtonsSeparatorOffset();
        float pillRight = separatorX - 24f;
        String label = Icons.CHEVRON_DOWN + " " + m.memberTracks().size();
        float textW = ImGui.calcTextSize(label).x;
        float pillW = Math.max(28f, textW + 8f);
        float pillLeft = pillRight - pillW;
        float pillTop = trackY + 4f;
        float pillBottom = trackY + Math.min(headerHeight, TimelineRenderer.getTrackHeight()) - 4f;
        if (pillLeft <= winX + 44f) return;

        float mx = ImGui.getMousePosX();
        float my = ImGui.getMousePosY();
        boolean hovered = mx >= pillLeft && mx <= pillRight && my >= pillTop && my <= pillBottom;
        drawList.addRectFilled(pillLeft, pillTop, pillRight, pillBottom, hovered ? GROUP_PILL_BG_HOVER : GROUP_PILL_BG, 3f);
        drawList.addRect(pillLeft, pillTop, pillRight, pillBottom, GROUP_ACCENT_COLOR, 3f);
        drawList.addText(pillLeft + 4f, pillTop + 1f, TimelineColors.COLOR_TEXT_LIGHT, label);

        expandedPillHits.add(new PillHit(m.group(), pillLeft, pillTop, pillRight, pillBottom));
        if (hovered && ImGui.isWindowHovered()) {
            ImGui.setTooltip(DirectorI18n.translate(
                    "gui.director.timeline.actor_group.collapse_tooltip",
                    m.group().getName(), m.memberTracks().size()));
        }
    }

    /**
     * Renders a collapsed {@link ActorGroup} as a single folder row with whole-group mute/lock
     * controls on the left and a draggable merged summary bar on the right.
     */
    public void renderCollapsedGroupRow(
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
        if (m == null || !m.isCollapsedAnchor()) return;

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

        // 2. Left header: chevron > + group name (N) + separator + group lock + group mute
        float separatorX = winX + labelWidth + TimelineTrackRenderer.getNameButtonsSeparatorOffset();
        float chevronX = winX + 8f;
        float chevronX2 = winX + 24f;
        drawList.addText(chevronX, trackY + 6f, GROUP_ACCENT_COLOR, Icons.CHEVRON_RIGHT);

        String title = group.getName() + " (" + members.size() + ")";
        float nameX = chevronX2 + 2f;
        if (separatorX - nameX > 12f) {
            drawList.pushClipRect(nameX, trackY, separatorX - 4f, trackY + rowHeight, true);
            drawList.addText(nameX, trackY + 6f, TimelineColors.COLOR_TEXT_LIGHT, title);
            drawList.popClipRect();
        }

        drawList.addLine(separatorX, trackY, separatorX, trackY + rowHeight, TimelineColors.COLOR_SEPARATOR_LINE, 1.0f);

        float lockX = winX + labelWidth - 42f;
        float muteX = winX + labelWidth - 22f;
        drawList.addText(lockX, trackY + 6f,
                allLocked ? TimelineColors.rgba(220, 190, 90, 255) : TimelineColors.rgba(140, 150, 160, 190),
                allLocked ? Icons.LOCK : Icons.UNLOCK);
        drawList.addText(muteX, trackY + 6f,
                allMuted ? TimelineColors.rgba(150, 150, 150, 140) : TimelineColors.rgba(180, 220, 240, 225),
                allMuted ? Icons.PAUSE : Icons.VOLUME);

        // 3. Right canvas: merged summary bar with member clip mini-bars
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
                } else {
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
                    float barTop = trackY + 3f;
                    float barBottom = trackY + rowHeight - 3f;
                    drawList.addRectFilled(clippedLeft, barTop, clippedRight, barBottom, fill, 4f);
                    drawList.addRect(clippedLeft, barTop, clippedRight, barBottom,
                            isInspected ? TimelineColors.COLOR_SELECTED_BORDER : GROUP_BAR_BORDER, 4f, 0, isInspected ? 1.8f : 1.0f);

                    // Subtle per-member mini-bars showing staggered wave offsets inside the summary bar
                    int n = Math.min(members.size(), 6);
                    float innerH = Math.max(2f, (barBottom - barTop - 4f) / Math.max(1, n));
                    for (int i = 0; i < n; i++) {
                        TimelineTrack member = members.get(i);
                        var payload = member.getActorTrackPayload();
                        if (payload == null) continue;
                        float y0 = barTop + 2f + i * innerH;
                        float y1 = Math.min(barBottom - 2f, y0 + Math.max(1.5f, innerH - 1f));
                        for (EntityClip clip : payload.getClips()) {
                            if (!(clip instanceof EntitySpawnClip)) continue;
                            float cs = clip.getStartTime() + previewDeltaShift;
                            float ce = clip.getEndTime() + previewDeltaShift + previewDeltaEnd;
                            float cx0 = Math.max(clippedLeft + 1f, math.timeToX(cs));
                            float cx1 = Math.min(clippedRight - 1f, math.timeToX(Math.max(cs + 0.05f, ce)));
                            if (cx1 > cx0) {
                                drawList.addRectFilled(cx0, y0, cx1, y1, GROUP_BAR_TICK, 1f);
                            }
                        }
                    }

                    // Right-edge resize handle accent
                    if (!allLocked && barRightX >= contentX && barRightX <= rightX) {
                        drawList.addRectFilled(barRightX - 3f, barTop + 3f, barRightX - 1f, barBottom - 3f,
                                TimelineColors.rgba(224, 242, 254, 210), 1f);
                    }

                    // Summary label inside bar if wide enough
                    if (clippedRight - clippedLeft > 64f) {
                        String summary = group.getName() + " · " + members.size();
                        drawList.pushClipRect(clippedLeft + 6f, barTop, clippedRight - 6f, barBottom, true);
                        drawList.addText(clippedLeft + 6f, barTop + 3f, TimelineColors.COLOR_TEXT_LIGHT, summary);
                        drawList.popClipRect();
                    }
                } finally {
                    drawList.popClipRect();
                }
            }
        }

        collapsedFolderHits.add(new FolderHit(
                group, members,
                winX, contentX, rightX,
                trackY, trackY + rowHeight,
                barLeftX, barRightX, hasRange,
                lockX - 2f, lockX + 18f,
                muteX - 2f, muteX + 18f,
                chevronX2
        ));
    }

    /**
     * Handles clicks, summary-bar drags, and context menu for ActorGroup folder rows.
     *
     * @return {@code true} if the event was consumed so underlying clip/track handlers skip it
     */
    public boolean handleInteraction(
            TimelineModel model,
            TimelineRenderMath math,
            boolean canvasHovered
    ) {
        if (model == null) return false;

        boolean popupConsumed = renderContextMenu(model);
        if (popupConsumed) return true;

        // 1. Update ongoing summary bar drag
        if (activeDrag != null) {
            return updateActiveDrag(model, math);
        }

        if (!canvasHovered || ImGui.isPopupOpen("", imgui.flag.ImGuiPopupFlags.AnyPopupId)) {
            return false;
        }

        float mx = ImGui.getMousePosX();
        float my = ImGui.getMousePosY();

        // 2. Check expanded group [v N] pill badges
        for (PillHit pill : expandedPillHits) {
            if (!pill.contains(mx, my)) continue;
            if (ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
                toggleCollapsed(pill.group().getGroupId());
                return true;
            }
            if (ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
                contextMenuGroupId = pill.group().getGroupId();
                ImGui.openPopup(CONTEXT_POPUP_ID);
                return true;
            }
        }

        // 3. Check collapsed group folder rows
        for (FolderHit hit : collapsedFolderHits) {
            if (!hit.containsRow(mx, my)) continue;

            boolean allLocked = !hit.memberTracks().isEmpty()
                    && hit.memberTracks().stream().allMatch(TimelineTrack::isLocked);
            boolean allMuted = !hit.memberTracks().isEmpty()
                    && hit.memberTracks().stream().allMatch(TimelineTrack::isMuted);

            // Hover cursor feedback on summary bar right edge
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
                toggleCollapsed(hit.group().getGroupId());
                return true;
            }

            if (ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
                var service = ActorGroupTimelineCommandService.getInstance();
                // Left label buttons
                if (mx <= hit.chevronX2()) {
                    toggleCollapsed(hit.group().getGroupId());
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
                // Label name area -> inspect group
                if (mx < hit.contentX()) {
                    inspectGroup(hit.group());
                    return true;
                }
                // Canvas summary bar -> inspect group + start drag (shift or right-edge resize)
                if (hit.containsBarRightEdge(mx, my) && !allLocked && !model.isPlaying() && !model.isScrubbing()) {
                    inspectGroup(hit.group());
                    var range = service.computeGroupTimeRange(model, hit.group());
                    activeDrag = new ActiveDrag(hit.group().getGroupId(), DragMode.RESIZE_END, mx,
                            range.startTime(), range.endTime(), false);
                    return true;
                }
                if (hit.containsBar(mx, my)) {
                    inspectGroup(hit.group());
                    if (!allLocked && !model.isPlaying() && !model.isScrubbing()) {
                        var range = service.computeGroupTimeRange(model, hit.group());
                        activeDrag = new ActiveDrag(hit.group().getGroupId(), DragMode.SHIFT, mx,
                                range.startTime(), range.endTime(), false);
                    }
                    return true;
                }
                // Empty canvas area on a collapsed group row: still consume click so hidden member clips aren't hit
                inspectGroup(hit.group());
                return true;
            }
        }

        return false;
    }

    private boolean updateActiveDrag(TimelineModel model, TimelineRenderMath math) {
        ActiveDrag drag = activeDrag;
        if (drag == null) return false;

        ActorGroup group = ActorRegistryManager.getInstance().getGroup(drag.groupId()).orElse(null);
        if (group == null || model.isPlaying() || model.isScrubbing()) {
            activeDrag = null;
            return true;
        }

        float dx = ImGui.getMousePosX() - drag.startMouseX();
        boolean moved = drag.moved() || Math.abs(dx) >= DRAG_THRESHOLD_PX;
        if (moved != drag.moved()) {
            activeDrag = new ActiveDrag(drag.groupId(), drag.mode(), drag.startMouseX(),
                    drag.originalStart(), drag.originalEnd(), true);
        }

        float deltaSec = math.pixelsToTime(dx);
        if (moved) {
            if (drag.mode() == DragMode.SHIFT) {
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
                if (drag.mode() == DragMode.SHIFT) {
                    service.shiftGroupTime(model, group, deltaSec);
                } else {
                    service.adjustGroupSpawnEnd(model, group, deltaSec);
                }
            }
        } else if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            activeDrag = null;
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
            boolean collapsed = isCollapsed(group.getGroupId());
            boolean allMuted = !members.isEmpty() && members.stream().allMatch(TimelineTrack::isMuted);
            boolean allLocked = !members.isEmpty() && members.stream().allMatch(TimelineTrack::isLocked);

            ImGui.textDisabled(group.getName() + " (" + members.size() + ")");
            ImGui.separator();

            if (ImGui.menuItem(DirectorI18n.translate(collapsed
                    ? "gui.director.timeline.actor_group.menu_expand"
                    : "gui.director.timeline.actor_group.menu_collapse"))) {
                toggleCollapsed(group.getGroupId());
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
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.menu_place_camera"))) {
                service.placeGroupAtCamera(group);
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_group.menu_bind_leader"))) {
                service.bindLeaderRelations(model, group);
            }
        } finally {
            ImGui.endPopup();
        }
        return true;
    }

    private static void inspectGroup(ActorGroup group) {
        if (group == null) return;
        DirectorServices.get().uiSelection().clearSelection();
        PropertyContextService.get().inspectActorObject(group);
    }
}
