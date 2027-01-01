package com.director.ui.timeline.render;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CameraPathType;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import com.director.timeline.model.entity.EntityStateClip;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiMouseCursor;
import com.director.ui.actor.edit.ActorOwnedIntervalEditing;
import com.director.ui.actor.edit.ActorOwnedIntervalEditing.DragMode;
import com.director.ui.actor.edit.ActorOwnedIntervalEditing.Range;

import imgui.ImDrawList;
import imgui.ImGui;
import java.util.List;

/**
 * TimelineRenderer v9.0 - 专业级渲染器（Director 风格）
 * 
 * <p>架构升级：
 * <ul>
 *   <li>使用 TimelineRenderViewport 管理视口状态</li>
 *   <li>使用 TimelineRenderMath 进行坐标转换</li>
 *   <li>使用 TimelineRenderHitTest 进行命中检测</li>
 *   <li>支持无限缩放和无限滚动</li>
 *   <li>精确的像素级对齐</li>
 * </ul>
 * 
 * <p>职责（v9.0 重构后）：
 * <ul>
 *   <li>作为渲染协调器，组装和委托给各个专门的渲染组件</li>
 *   <li>管理视口状态和坐标转换</li>
 *   <li>提供向后兼容的公共 API</li>
 * </ul>
 * 
 * <p>拆分后的组件：
 * <ul>
 *   <li>{@link TimelineColors} - 颜色常量和管理</li>
 *   <li>{@link TimelineTimeFormatter} - 时间格式化</li>
 *   <li>{@link TimelineRulerRenderer} - 标尺渲染</li>
 *   <li>{@link TimelineTrackRenderer} - 轨道渲染</li>
 *   <li>{@link TimelineClipRenderer} - Clip 渲染</li>
 *   <li>{@link TimelinePlayheadRenderer} - 播放头渲染</li>
 *   <li>{@link TimelineDividerHandler} - 分隔线拖动处理</li>
 *   <li>{@link TimelineTrackControlHit} - TrackControl 命中检测</li>
 * </ul>
 * 
 * <p>真正的数据修改都交给 TimelineModel / CommandHistory 去做。
 * 
 * @author Director Team
 * @version 9.0 - 专业级架构（拆分优化）
 */
public class TimelineRenderer {

    // ========== 颜色常量已迁移到 TimelineColors ==========
    // 所有颜色常量现在通过 TimelineColors 访问

    // ========== 布局常量 ==========
    // 时间线轨道尺寸从 UITheme 中获取，保持UI规范统一
    private static final float TRACK_HEIGHT = UITheme.Spacing.TIMELINE_TRACK_HEIGHT;
    private static final float TRACK_GAP = UITheme.Spacing.TIMELINE_TRACK_GAP;
    private static final float RULER_BOTTOM_PADDING = UITheme.Spacing.SMALL;

    /** 时间刻度高度动态跟随当前缩放后的按钮高度（比按钮低 2px）。 */
    private static float rulerHeight() {
        return Math.max(16f, UITheme.Spacing.BUTTON_HEIGHT - 2f);
    }
    private static final float DEFAULT_LEFT_LABEL_WIDTH = TimelineDividerHandler.getDefaultLeftLabelWidth();
    // LEFT_LABEL_MIN 和 LEFT_LABEL_MAX 现在由 TimelineDividerHandler 管理
    @SuppressWarnings("unused")
    private static final float LEFT_LABEL_MIN = TimelineDividerHandler.getLeftLabelMin();
    @SuppressWarnings("unused")
    private static final float LEFT_LABEL_MAX = TimelineDividerHandler.getLeftLabelMax();
    private static final float TRACK_LABEL_TEXT_OFFSET = 8f;
    
    // leftLabelWidth 现在由 dividerHandler 管理，保留静态变量作为缓存以兼容旧代码
    private static float leftLabelWidth = DEFAULT_LEFT_LABEL_WIDTH;
    
    // ========== Keyframe 视觉 & Hit 常量（统一）==========
    /** 命中检测半径（略大，方便选中） */
    public static final float KEYFRAME_HIT_RADIUS = TimelineClipRenderer.KEYFRAME_HIT_RADIUS;

    private final TimelineModel model;
    private final TimelineViewportState viewportState;

    // 当前渲染区域的顶部 Y 坐标（由 updateRenderArea 设置）
    private float trackAreaTop = 0f;

    // ======= 新架构：专业级渲染组件（v9.0） =======
    private final TimelineRenderViewport viewport;
    private final TimelineRenderMath math;
    private final ActorBoneTimelineRows actorBoneRows = new ActorBoneTimelineRows();

    private static final int ACTION_BAND = 2;
    private static final int POSE_BAND = 3;
    private static final int LOOK_BAND = 4;
    private static final int STATE_BAND = 5;

    enum BehaviorBand {
        ACTION("gui.director.actor.behavior.intervals", TimelineColors.rgba(232, 152, 72, 255)),
        POSE("gui.director.actor.pose_edit.intervals", TimelineColors.rgba(185, 109, 158, 255)),
        LOOK("gui.director.actor.look_interval.title", TimelineColors.rgba(161, 124, 224, 255)),
        STATE("gui.director.actor.state_edit.intervals", TimelineColors.rgba(75, 170, 151, 255)),
        DIALOGUE("对话气泡", TimelineColors.rgba(96, 178, 246, 255)),
        PROP("gui.director.timeline.actor_subrow.prop", TimelineColors.rgba(244, 114, 182, 255));

        final String labelKey;
        final int accentColor;

        BehaviorBand(String labelKey, int accentColor) {
            this.labelKey = labelKey;
            this.accentColor = accentColor;
        }
    }

    private static final java.util.Set<TimelineTrack> PENDING_AUTO_EXPAND =
            java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    /** Requests that any active TimelineRenderer expand this actor track on its next layout pass. */
    public static void requestActorRowExpand(TimelineTrack track) {
        if (track != null && track.getType() == TrackType.ACTOR) {
            PENDING_AUTO_EXPAND.add(track);
        }
    }

    private final java.util.WeakHashMap<TimelineTrack, Integer> actorHeightSteps = new java.util.WeakHashMap<>();

    public boolean isActorRowExpanded(TimelineTrack track) {
        return track != null && actorHeightSteps.getOrDefault(track, 0) > 0;
    }

    public void setActorRowExpanded(TimelineTrack track, boolean expanded) {
        if (track == null || track.getType() != com.director.timeline.model.TrackType.ACTOR) return;
        actorHeightSteps.put(track, expanded ? 1 : 0);
    }

    public void toggleActorRowHeight(TimelineTrack track) {
        if (track == null || track.getType() != com.director.timeline.model.TrackType.ACTOR) return;
        actorHeightSteps.put(track, isActorRowExpanded(track) ? 0 : 1);
    }

    public boolean resizeActorRow(float contentY, float wheel) {
        var layout = math.getRowLayout();
        int row = layout == null ? -1 : layout.ownerAt(contentY);
        if (row < 0) return false;
        var track = model.getTrackAt(row);
        if (track == null || track.getType() != com.director.timeline.model.TrackType.ACTOR) return false;
        int step = actorHeightSteps.getOrDefault(track, 0) + (wheel > 0f ? 1 : -1);
        actorHeightSteps.put(track, Math.max(0, Math.min(1, step)));
        return true;
    }

    public float trackHeight(int index) {
        return math.trackHeaderHeight(index);
    }

    public record ActionPaintRow(int index, boolean expanded, float top, float height) {
        public boolean contains(float contentY) {
            return contentY >= top && contentY < top + height;
        }
    }

    public ActionPaintRow actionPaintRowAt(float contentY) {
        var layout = math.getRowLayout();
        int index = layout == null ? -1 : layout.ownerAt(contentY);
        if (index < 0) return null;
        var expanded = actionPaintRow(index, true);
        if (expanded != null && expanded.contains(contentY)) return expanded;
        var main = actionPaintRow(index, false);
        return main != null && main.contains(contentY) ? main : null;
    }

    public ActionPaintRow actionPaintRow(int index, boolean expanded) {
        var track = model.getTrackAt(index);
        var layout = math.getRowLayout();
        if (track == null || track.getType() != TrackType.ACTOR || layout == null || index >= layout.trackCount())
            return null;
        float top = layout.trackTop(index);
        float headerHeight = layout.headerHeight(index);
        var activeBands = activeBehaviorBands(track);
        int actionIdx = activeBands.indexOf(BehaviorBand.ACTION);
        if (expanded) {
            var spawnBands = activeSpawnIntervalBands(track);
            int spawnActionIdx = spawnBands.indexOf(BehaviorBand.ACTION);
            if (!actorBoneRows.isExpanded(track) || isActorHeaderExpanded(headerHeight) || spawnActionIdx < 0)
                return null;
            return new ActionPaintRow(index, true,
                    top + ActorBoneTimelineRows.behaviorRowsOffset(headerHeight, TRACK_GAP)
                            + spawnActionIdx * ActorBoneTimelineRows.CHILD_HEIGHT,
                    ActorBoneTimelineRows.CHILD_HEIGHT);
        }
        if (!isActorHeaderExpanded(headerHeight) || actionIdx < 0)
            return new ActionPaintRow(index, false, top, Math.min(headerHeight, TRACK_HEIGHT));
        int band = behaviorBandIndex(track, BehaviorBand.ACTION, headerHeight);
        return new ActionPaintRow(index, false, top + band * TRACK_HEIGHT, TRACK_HEIGHT);
    }

    static ActionPaintRow actionPaintRow(TimelineRowLayout layout, int index, boolean expanded, boolean trackExpanded) {
        float top = layout.trackTop(index);
        float headerHeight = layout.headerHeight(index);
        if (expanded) {
            return trackExpanded && !hasActorHeaderBehaviorRows(headerHeight) ? new ActionPaintRow(index, true,
                    top + ActorBoneTimelineRows.behaviorRowsOffset(headerHeight, TRACK_GAP), ActorBoneTimelineRows.CHILD_HEIGHT) : null;
        }
        if (!hasActorHeaderBehaviorRows(headerHeight))
            return new ActionPaintRow(index, false, top, headerHeight);
        return new ActionPaintRow(index, false, top + behaviorBand(headerHeight, ACTION_BAND) * TRACK_HEIGHT, TRACK_HEIGHT);
    }

    public static float clipBandHeight(float headerHeight) {
        return Math.min(headerHeight, TRACK_HEIGHT);
    }

    static boolean isActorHeaderExpanded(float headerHeight) {
        return headerHeight > TRACK_HEIGHT + 0.5f;
    }

    static boolean hasActorHeaderBehaviorRows(float headerHeight) {
        return headerHeight >= STATE_BAND * TRACK_HEIGHT;
    }

    private static int behaviorBand(float headerHeight, int band) {
        return Math.round(headerHeight / TRACK_HEIGHT) - STATE_BAND - 1 + band;
    }

    private static int legacyBandConstant(BehaviorBand band) {
        return switch (band) {
            case ACTION -> ACTION_BAND;
            case POSE -> POSE_BAND;
            case LOOK -> LOOK_BAND;
            case STATE, DIALOGUE, PROP -> STATE_BAND;
        };
    }

    static int behaviorBandIndex(TimelineTrack track, BehaviorBand band, float headerHeight) {
        if (track == null) {
            return behaviorBand(headerHeight, legacyBandConstant(band));
        }
        var spatials = spatialTypes(track);
        var behaviors = activeBehaviorBands(track);
        int dynamicTotalBands = 1 + spatials.size() + behaviors.size();
        int actualBands = Math.max(1, Math.round(headerHeight / TRACK_HEIGHT));
        if (actualBands == dynamicTotalBands) {
            int idx = behaviors.indexOf(band);
            return idx >= 0 ? 1 + spatials.size() + idx : 0;
        }
        return behaviorBand(headerHeight, legacyBandConstant(band));
    }

    static List<BehaviorBand> activeBehaviorBands(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.ACTOR) return List.of();
        var present = java.util.EnumSet.noneOf(BehaviorBand.class);
        for (var clip : track.getClips()) {
            if (!(clip instanceof EntityTimelineClip actor)) continue;
            var entityClip = actor.getEntityClip();
            if (entityClip instanceof EntitySpawnClip spawn) {
                if (!spawn.getActionIntervals().isEmpty()) present.add(BehaviorBand.ACTION);
                if (!spawn.getPoseIntervals().isEmpty()) present.add(BehaviorBand.POSE);
                if (!spawn.getLookTargets().isEmpty()) present.add(BehaviorBand.LOOK);
                if (!spawn.getStateIntervals().isEmpty()) present.add(BehaviorBand.STATE);
                if (!spawn.getDialogueIntervals().isEmpty()) present.add(BehaviorBand.DIALOGUE);
            }
            switch (entityClip.getClipType()) {
                case ANIMATION, ACTOR_ACTION -> present.add(BehaviorBand.ACTION);
                case ACTOR_POSE -> present.add(BehaviorBand.POSE);
                case LOOK_AT -> present.add(BehaviorBand.LOOK);
                case STATE -> present.add(BehaviorBand.STATE);
                case DIALOGUE -> present.add(BehaviorBand.DIALOGUE);
                case ACTION -> present.add(BehaviorBand.PROP);
                default -> {}
            }
        }
        if (present.isEmpty()) return List.of();
        return java.util.Arrays.stream(BehaviorBand.values()).filter(present::contains).toList();
    }

    /** Spawn-owned interval bands rendered under Root TRS when only bone rows are expanded. */
    static List<BehaviorBand> activeSpawnIntervalBands(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.ACTOR) return List.of();
        var present = java.util.EnumSet.noneOf(BehaviorBand.class);
        for (var clip : track.getClips()) {
            if (!(clip instanceof EntityTimelineClip actor)) continue;
            if (actor.getEntityClip() instanceof EntitySpawnClip spawn) {
                if (!spawn.getActionIntervals().isEmpty()) present.add(BehaviorBand.ACTION);
                if (!spawn.getPoseIntervals().isEmpty()) present.add(BehaviorBand.POSE);
                if (!spawn.getLookTargets().isEmpty()) present.add(BehaviorBand.LOOK);
                if (!spawn.getStateIntervals().isEmpty()) present.add(BehaviorBand.STATE);
                if (!spawn.getDialogueIntervals().isEmpty()) present.add(BehaviorBand.DIALOGUE);
            }
        }
        if (present.isEmpty()) return List.of();
        return java.util.Arrays.stream(BehaviorBand.values()).filter(present::contains).toList();
    }

    static boolean hasActorSubRows(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.ACTOR) return false;
        return !spatialTypes(track).isEmpty() || !activeBehaviorBands(track).isEmpty();
    }

    static float expandedActorTrackHeight(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.ACTOR) return TRACK_HEIGHT;
        int subRows = spatialTypes(track).size() + activeBehaviorBands(track).size();
        return TRACK_HEIGHT * (1 + subRows);
    }

    private static final List<com.director.timeline.model.entity.EntityClipType> SPATIAL_TYPES = List.of(
            com.director.timeline.model.entity.EntityClipType.TRANSFORM,
            com.director.timeline.model.entity.EntityClipType.ACTOR_ROUTE,
            com.director.timeline.model.entity.EntityClipType.ACTOR_RELATION);

    private static List<com.director.timeline.model.entity.EntityClipType> spatialTypes(TimelineTrack track) {
        var present = java.util.EnumSet.noneOf(com.director.timeline.model.entity.EntityClipType.class);
        for (var clip : track.getClips())
            if (clip instanceof EntityTimelineClip actor) present.add(actor.getEntityClip().getClipType());
        return SPATIAL_TYPES.stream().filter(present::contains).toList();
    }

    private record ActorIntervalSummary(EntityTimelineClip owner, EntityClip target,
                               float start, float end, float left, float top, float right, float bottom) {}

    private record CompactActorInterval(EntityTimelineClip owner, EntityClip target,
                                        float left, float right, float top, float bottom, boolean muted) {}

    private static final int POSE_INTERVAL_COLOR = TimelineColors.rgba(185, 109, 158, 255);
    private static final int LOOK_INTERVAL_COLOR = TimelineColors.rgba(161, 124, 224, 255);
    private static final int STATE_INTERVAL_COLOR = TimelineColors.rgba(75, 170, 151, 255);
    private static final int MUTED_INTERVAL_COLOR = TimelineColors.rgba(98, 100, 113, 255);
    private final List<CompactActorInterval> compactActorIntervals = new java.util.ArrayList<>();
    private final TimelineTimeFormatter intervalTimeFormatter = new TimelineTimeFormatter();
    private final List<ActorIntervalSummary> actorIntervalSummaries = new java.util.ArrayList<>();

    private record ActorIntervalDrag(ActorIntervalSummary summary, DragMode mode, Range original, Range bounds,
                            float pressX, float pressTime, long revision) {
        EntitySpawnClip spawn() { return (EntitySpawnClip) summary.owner.getEntityClip(); }
    }

    private ActorIntervalDrag actorIntervalDrag;
    private record ActorIntervalSelection(EntityTimelineClip owner, EntityClip target) {}

    private static final String ACTOR_INTERVAL_MENU = "##ActorIntervalMenu";
    private static final String ACTOR_SPATIAL_MENU = "##ActorSpatialMenu";
    private static final String ACTOR_QUICK_ADD_MENU = "##ActorQuickAddMenu";
    private TimelineTrack quickAddTrack;
    private String quickAddFeedback;

    public void openActorQuickAddMenu(TimelineTrack track) {
        if (track == null || track.getType() != TrackType.ACTOR) return;
        this.quickAddTrack = track;
        this.quickAddFeedback = null;
        ImGui.openPopup(ACTOR_QUICK_ADD_MENU);
    }
    private record SpatialHit(EntityTimelineClip clip, float left, float right, float top, float bottom) {}
    private final List<SpatialHit> spatialHits = new java.util.ArrayList<>();
    private List<EntityTimelineClip> spatialChoices = List.of();
    private List<ActorIntervalSelection> actorIntervalMenuChoices = List.of();
    private boolean actorIntervalDragValid;
    private float actorIntervalSnapTime = Float.NaN;
    private String actorIntervalDragError;
    private double actorIntervalDragErrorUntil;

    private ActorIntervalSelection selectedActorInterval() {
        if (model.getSelectedClip() instanceof EntityTimelineClip owner
                && owner.getEntityClip() instanceof EntitySpawnClip spawn) {
            var target = com.director.ui.properties.PropertyContextService.get().inspectedActorInterval(spawn);
            if (target != null) return new ActorIntervalSelection(owner, target);
        }
        return null;
    }
    private EntityClip actorIntervalClipboard;
    private Range actorIntervalDragPreview;
    private boolean actorIntervalDragMoved;

    public boolean handleActorIntervalSummary(boolean canvasHovered) {
        float x = ImGui.getIO().getMousePosX();
        if (actorIntervalDrag != null) return updateActorIntervalDrag(x);
        if (!canvasHovered) return false;

        float y = ImGui.getIO().getMousePosY();
        var hits = actorIntervalSummaries.reversed().stream()
                .filter(summary -> x >= summary.left && x < summary.right && y >= summary.top && y < summary.bottom)
                .toList();
        if (ImGui.isMouseClicked(ImGuiMouseButton.Right)) {
            var choices = hits.stream().map(hit -> new ActorIntervalSelection(hit.owner, hit.target)).toList();
            if (choices.isEmpty()) {
                choices = compactActorIntervals.reversed().stream()
                        .filter(hit -> x >= hit.left && x < hit.right && y >= hit.top && y < hit.bottom)
                        .map(hit -> new ActorIntervalSelection(hit.owner, hit.target)).toList();
            }
            if (!choices.isEmpty()) {
                actorIntervalMenuChoices = choices;
                var selected = selectedActorInterval();
                if (selected == null || !choices.contains(selected)) selectIntervalOwner(choices.getFirst());
                ImGui.openPopup(ACTOR_INTERVAL_MENU);
                return true;
            }
            spatialChoices = spatialHits.stream()
                    .filter(hit -> x >= hit.left && x <= hit.right && y >= hit.top && y < hit.bottom)
                    .map(SpatialHit::clip).toList();
            if (spatialChoices.size() > 1) {
                ImGui.openPopup(ACTOR_SPATIAL_MENU);
                return true;
            }
        }
        if (!hits.isEmpty()) {
            var selected = selectedActorInterval();
            var summary = hits.stream().filter(hit -> new ActorIntervalSelection(hit.owner, hit.target).equals(selected))
                    .findFirst().orElse(hits.getFirst());
            String hint = intervalLabel(summary.target) + "  " + intervalTimeFormatter.formatTimeLabel(summary.start)
                    + " – " + intervalTimeFormatter.formatTimeLabel(summary.end);
            if (hits.size() > 1) hint += "\n" + DirectorI18n.translate("gui.director.actor.look_interval.overlap_hint");
            ImGui.setTooltip(actorIntervalDragError != null && ImGui.getTime() < actorIntervalDragErrorUntil
                    ? actorIntervalDragError : hint);
            var spawn = (EntitySpawnClip) summary.owner.getEntityClip();
            var mode = actorIntervalDragMode(summary, x);
            boolean editable = summary.start == summary.target.getStartTime() && summary.end == summary.target.getEndTime()
                    && ActorOwnedIntervalEditing.editable(model, spawn, summary.target);
            if (editable && mode != DragMode.MOVE) ImGui.setMouseCursor(ImGuiMouseCursor.ResizeEW);
            if (!ImGui.isMouseClicked(ImGuiMouseButton.Left) || ImGui.getIO().getKeyCtrl()
                    || ImGui.getIO().getKeyShift() || ImGui.getIO().getKeyAlt()) return false;
            selectIntervalOwner(new ActorIntervalSelection(summary.owner, summary.target));
            actorIntervalDragError = null;
            float time = Math.clamp(math.xToTime(x), summary.start, summary.end);
            if (editable) {
                actorIntervalDrag = new ActorIntervalDrag(summary, mode, new Range(summary.start, summary.end),
                        new Range(spawn.getStartTime(), spawn.getEndTime()), x, time, model.getActorEditContextRevision());
            } else {
                model.setPlaying(false);
                model.setCurrentTime(time);
            }
            return true;
        }
        if (ImGui.isMouseClicked(ImGuiMouseButton.Left))
            com.director.ui.properties.PropertyContextService.get().clearActorInterval();
        if (actorIntervalDragError != null && ImGui.getTime() < actorIntervalDragErrorUntil) {
            ImGui.setTooltip(actorIntervalDragError);
        }
        showCompactActorTooltip(x, y);
        return false;
    }

    public void renderActorIntervalMenu() {
        renderActorQuickAddMenu();
        if (ImGui.beginPopup(ACTOR_SPATIAL_MENU)) {
            try {
                for (var clip : spatialChoices) {
                    var track = clip.getParentTrack();
                    if (track == null || !model.getAllTracks().contains(track) || !track.getClips().contains(clip)) continue;
                    ImGui.pushID(clip.getEntityClip().getId().toString());
                    if (ImGui.menuItem(clip.getLabel(), "", model.getSelectedClip() == clip)) {
                        model.selectItem(clip, false);
                        com.director.core.DirectorServices.get().uiSelection().selectClip(clip.getEntityClip());
                        com.director.ui.properties.PropertyContextService.get().onTimelineSelectionChanged(clip);
                    }
                    ImGui.popID();
                }
            } finally {
                ImGui.endPopup();
            }
        }
        if (!ImGui.beginPopup(ACTOR_INTERVAL_MENU)) return;
        try {
            var selection = selectedActorInterval();
            if (selection == null || model.getSelectedClip() != selection.owner) {
                ImGui.closeCurrentPopup();
                return;
            }
            var spawn = (EntitySpawnClip) selection.owner.getEntityClip();
            if (!ActorOwnedIntervalEditing.contains(spawn, selection.target)) {
                ImGui.closeCurrentPopup();
                return;
            }
            if (actorIntervalMenuChoices.size() > 1) {
                for (int index = 0; index < actorIntervalMenuChoices.size(); index++) {
                    var choice = actorIntervalMenuChoices.get(index);
                    var choiceSpawn = (EntitySpawnClip) choice.owner.getEntityClip();
                    var track = choice.owner.getParentTrack();
                    if (track == null || !track.getClips().contains(choice.owner)
                            || !ActorOwnedIntervalEditing.contains(choiceSpawn, choice.target)) continue;
                    ImGui.pushID(choice.target.getId().toString());
                    boolean chosen = ImGui.menuItem((index + 1) + ". " + choice.owner.getLabel() + " · " + intervalLabel(choice.target)
                            + "  " + intervalTimeFormatter.formatTimeLabel(choice.target.getStartTime())
                            + " – " + intervalTimeFormatter.formatTimeLabel(choice.target.getEndTime()),
                            "", choice.equals(selection));
                    ImGui.popID();
                    if (chosen) {
                        selectIntervalOwner(choice);
                        return;
                    }
                }
                ImGui.separator();
            }
            ImGui.textDisabled(intervalLabel(selection.target));
            ImGui.separator();
            boolean editable = ActorOwnedIntervalEditing.editable(model, spawn, selection.target);
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.shortcuts.desc.timeline_cut"), "Ctrl+X", false, editable))
                handleActorKeyCommand("cut");
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.shortcuts.desc.timeline_copy"), "Ctrl+C"))
                handleActorKeyCommand("copy");
            boolean pasteable = ActorOwnedIntervalEditing.canPaste(model, spawn, actorIntervalClipboard);
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.actor.root_rows.paste"), "Ctrl+V", false, pasteable))
                handleActorKeyCommand("paste");
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.common.delete"), "Del", false, editable))
                handleActorKeyCommand("delete");
        } finally {
            ImGui.endPopup();
        }
    }

    private void showCompactActorTooltip(float x, float y) {
        EntityTimelineClip owner = null;
        java.util.Set<String> labels = null;
        for (var interval : compactActorIntervals.reversed()) {
            if (x < interval.left || x > interval.right || y < interval.top || y > interval.bottom) continue;
            if (owner == null) {
                owner = interval.owner;
                labels = new java.util.LinkedHashSet<>();
            }
            if (interval.owner != owner) continue;
            String label = intervalLabel(interval.target);
            if (interval.muted) label += " · " + DirectorI18n.translate("gui.director.actor.clip_inspector.clip_muted");
            labels.add(label);
        }
        if (labels != null) ImGui.setTooltip(owner.getLabel() + "\n" + String.join("\n", labels)
                + "\n" + DirectorI18n.translate("gui.director.actor.look_interval.overlap_hint"));
    }

    private DragMode actorIntervalDragMode(ActorIntervalSummary summary, float x) {
        if (summary.right - summary.left < 14f) return DragMode.MOVE;
        if (Math.abs(x - math.timeToX(summary.start)) <= 5f) return DragMode.START;
        if (Math.abs(x - math.timeToX(summary.end)) <= 5f) return DragMode.END;
        return DragMode.MOVE;
    }

    private void selectIntervalOwner(ActorIntervalSelection selection) {
        actorBoneRows.leaveKeyFocus();
        model.selectItem(selection.owner, false);
        var spawn = (EntitySpawnClip) selection.owner.getEntityClip();
        com.director.core.DirectorServices.get().uiSelection().selectClip(spawn);
        var properties = com.director.ui.properties.PropertyContextService.get();
        properties.onTimelineSelectionChanged(selection.owner);
        properties.inspectActorInterval(spawn, selection.target);
    }

    private boolean updateActorIntervalDrag(float mouseX) {
        var drag = actorIntervalDrag;
        var target = drag.summary.target;
        var spawn = drag.spawn();
        boolean current = model.getActorEditContextRevision() == drag.revision
                && model.getSelectedClip() == drag.summary.owner
                && spawn.getStartTime() == drag.bounds.start() && spawn.getEndTime() == drag.bounds.end()
                && target.getStartTime() == drag.original.start() && target.getEndTime() == drag.original.end()
                && ActorOwnedIntervalEditing.editable(model, spawn, target);
        if (current && !ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
            actorIntervalDragMoved |= Math.abs(mouseX - drag.pressX) >= 4f;
            if (actorIntervalDragMoved) {
                float delta = math.xToTime(mouseX) - drag.pressTime;
                float edge = drag.mode == DragMode.END ? drag.original.end() : drag.original.start();
                float candidate = edge + delta;
                var snap = com.director.timeline.snapping.TimelineSnapping.snapTime(model, candidate,
                        drag.summary.owner.getParentTrack(), null, 0f, target);
                delta += snap.snappedTime - candidate;
                actorIntervalDragPreview = ActorOwnedIntervalEditing.dragRange(drag.original, drag.bounds, drag.mode, delta,
                        target instanceof ActorActionClip ? .1f : .01f);
                actorIntervalDragValid = ActorOwnedIntervalEditing.canResize(model, spawn, target,
                        actorIntervalDragPreview.start(), actorIntervalDragPreview.end());
                float previewEdge = drag.mode == DragMode.END ? actorIntervalDragPreview.end() : actorIntervalDragPreview.start();
                actorIntervalSnapTime = actorIntervalDragValid && Math.abs(previewEdge - snap.snappedTime) < 1e-4f
                        && (snap.snappedToGrid || snap.snappedToClipEdge || snap.snappedToKeyframe)
                        ? snap.snappedTime : Float.NaN;
                if (!actorIntervalDragValid) ImGui.setTooltip(intervalDragError(target));
            }
            if (ImGui.isMouseDown(ImGuiMouseButton.Left)) return true;
            if (ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
                if (actorIntervalDragPreview != null) {
                    if (!actorIntervalDragValid || !ActorOwnedIntervalEditing.resize(model, spawn, target,
                            actorIntervalDragPreview.start(), actorIntervalDragPreview.end())) {
                        actorIntervalDragError = intervalDragError(target);
                        actorIntervalDragErrorUntil = ImGui.getTime() + 2;
                    }
                } else {
                    model.setCurrentTime(drag.pressTime);
                }
            }
        }
        actorIntervalDrag = null;
        actorIntervalDragPreview = null;
        actorIntervalSnapTime = Float.NaN;
        actorIntervalDragMoved = false;
        return true;
    }

    private static String intervalDragError(EntityClip target) {
        return DirectorI18n.translate(target instanceof ActorActionClip
                ? "gui.director.actor.behavior.owned_range_invalid" : "gui.director.actor.look_interval.invalid");
    }

    private static String intervalLabel(EntityClip target) {
        if (target instanceof EntityStateClip
                || target instanceof com.director.timeline.model.entity.ActorPoseClip
                || target instanceof com.director.timeline.model.entity.EntityDialogueClip)
            return target.getName();
        if (target instanceof ActorActionClip action)
            return com.director.i18n.ActorPropertyAdapterI18n.actionSemanticLabel(action.getActionType());
        if (!(target instanceof EntityLookAtClip look))
            return target != null ? target.getName() : "";
        String mode = switch (look.getMode()) {
            case CAMERA -> "mode_camera";
            case WORLD_POINT -> "mode_world_point";
            case ENTITY_UUID -> "mode_entity";
        };
        String prefix = "gui.director.properties.adapter.actor.look_at.";
        return com.director.i18n.ActorPropertyAdapterI18n.tr(prefix + "title") + " · "
                + com.director.i18n.ActorPropertyAdapterI18n.tr(prefix + mode);
    }

    private void renderActorQuickAddMenu() {
        if (!ImGui.beginPopup(ACTOR_QUICK_ADD_MENU)) return;
        try {
            var track = quickAddTrack;
            if (track == null || model == null || !model.getAllTracks().contains(track)) {
                ImGui.closeCurrentPopup();
                return;
            }
            var service = com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance();
            String blockReason = service.creationBlockReason(model, track);
            var payload = track.getActorTrackPayload();
            float now = model.getCurrentTime();
            boolean hasSpawnAtPlayhead = payload != null && payload.isPresentAt(now)
                    && payload.findSpawnClipAt(now) != null;
            boolean canAddBehavior = blockReason == null && hasSpawnAtPlayhead;

            ImGui.textDisabled(track.getName());
            ImGui.separator();

            if (ImGui.menuItem(DirectorI18n.translate("gui.director.actor.behavior.intervals"), "", false, canAddBehavior)) {
                var created = service.createClip(model, track,
                        com.director.ui.actor.track.ActorTrackClipKind.ACTION,
                        com.director.actor.action.ActorActionType.IDLE);
                if (created != null) {
                    setActorRowExpanded(track, true);
                    service.focusCreatedInterval(model, created);
                } else {
                    quickAddFeedback = service.lastRefusal();
                }
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.actor.pose_edit.intervals"), "", false, canAddBehavior)) {
                var created = service.createClip(model, track,
                        com.director.ui.actor.track.ActorTrackClipKind.POSE, null);
                if (created != null) {
                    setActorRowExpanded(track, true);
                    service.focusCreatedInterval(model, created);
                } else {
                    quickAddFeedback = service.lastRefusal();
                }
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.actor.look_interval.title"), "", false, canAddBehavior)) {
                var created = service.createClip(model, track,
                        com.director.ui.actor.track.ActorTrackClipKind.LOOK_AT_CAMERA, null);
                if (created != null) {
                    setActorRowExpanded(track, true);
                    service.focusCreatedInterval(model, created);
                } else {
                    quickAddFeedback = service.lastRefusal();
                }
            }
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.actor.state_edit.intervals"), "", false, canAddBehavior)) {
                var created = service.createClip(model, track,
                        com.director.ui.actor.track.ActorTrackClipKind.STATE, null);
                if (created != null) {
                    setActorRowExpanded(track, true);
                    service.focusCreatedInterval(model, created);
                } else {
                    quickAddFeedback = service.lastRefusal();
                }
            }
            if (ImGui.menuItem("对话气泡", "", false, canAddBehavior)) {
                var created = service.createClip(model, track,
                        com.director.ui.actor.track.ActorTrackClipKind.DIALOGUE, null);
                if (created != null) {
                    setActorRowExpanded(track, true);
                    service.focusCreatedInterval(model, created);
                } else {
                    quickAddFeedback = service.lastRefusal();
                }
            }

            String propBlockReason = service.propEventBlockReason(model, track);
            boolean canAddProp = propBlockReason == null;
            if (ImGui.beginMenu(DirectorI18n.translate(DirectorLang.Timeline.ContextMenu.PROP_EVENT_SUBMENU), canAddProp)) {
                addQuickPropEvent(track, com.director.timeline.model.entity.EntityActionClip.ActionType.ATTACH_PROP,
                        DirectorLang.Timeline.ContextMenu.PROP_ATTACH);
                addQuickPropEvent(track, com.director.timeline.model.entity.EntityActionClip.ActionType.DETACH_PROP,
                        DirectorLang.Timeline.ContextMenu.PROP_DETACH);
                addQuickPropEvent(track, com.director.timeline.model.entity.EntityActionClip.ActionType.SWITCH_PROP,
                        DirectorLang.Timeline.ContextMenu.PROP_SWITCH);
                addQuickPropEvent(track, com.director.timeline.model.entity.EntityActionClip.ActionType.THROW_PROP,
                        DirectorLang.Timeline.ContextMenu.PROP_THROW);
                ImGui.endMenu();
            }

            boolean canAddRelation = canAddBehavior;
            if (ImGui.menuItem(DirectorI18n.translate(DirectorLang.Timeline.ContextMenu.ACTOR_RELATION), "", false, canAddRelation)) {
                var created = service.createRelation(model, track);
                if (created != null) {
                    setActorRowExpanded(track, true);
                    if (com.director.core.DirectorServices.isInitialized() && created.getEntityClip() != null) {
                        model.selectItem(created, false);
                        com.director.core.DirectorServices.get().uiSelection().selectClip(created.getEntityClip());
                    }
                    ImGui.closeCurrentPopup();
                } else {
                    quickAddFeedback = service.lastRefusal();
                }
            }

            if (!canAddBehavior || !canAddProp) {
                ImGui.separator();
                String hintKey = blockReason != null ? blockReason
                        : (propBlockReason != null ? propBlockReason : "gui.director.timeline.actor_quick_add.require_spawn");
                ImGui.textDisabled(DirectorI18n.translate(hintKey));
            }

            ImGui.separator();
            boolean canDrawPath = !track.isLocked() && !model.isPlaying();
            if (ImGui.menuItem(DirectorI18n.translate("gui.director.timeline.actor_quick_add.draw_path"), "", false, canDrawPath)) {
                setActorRowExpanded(track, true);
                model.selectItem(track, false);
                var tools = com.director.ui.tools.ToolRegistry.get();
                tools.initializeIfNeeded();
                tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_PATH_TOOL_ID);
                com.director.ui.actor.path.ActorPathController.getInstance().startNewPath();
            }

            if (quickAddFeedback != null && !quickAddFeedback.isEmpty()) {
                ImGui.separator();
                ImGui.textColored(1.0f, 0.55f, 0.45f, 1.0f, DirectorI18n.translate(quickAddFeedback));
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void addQuickPropEvent(TimelineTrack track,
                                   com.director.timeline.model.entity.EntityActionClip.ActionType type,
                                   String labelKey) {
        if (!ImGui.menuItem(DirectorI18n.translate(labelKey))) return;
        var service = com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance();
        var wrapper = service.createPropEvent(model, track, type);
        if (wrapper == null) {
            quickAddFeedback = service.lastRefusal();
            return;
        }
        setActorRowExpanded(track, true);
        service.focusCreatedPropEvent(model, wrapper);
        ImGui.closeCurrentPopup();
    }

    private static String spatialRowLabelKey(com.director.timeline.model.entity.EntityClipType type) {
        return switch (type) {
            case ACTOR_ROUTE -> "gui.director.timeline.actor_subrow.route";
            case TRANSFORM -> "gui.director.timeline.actor_subrow.transform";
            case ACTOR_RELATION -> "gui.director.timeline.actor_subrow.relation";
            default -> "gui.director.timeline.actor_subrow.transform";
        };
    }

    private static int spatialRowAccentColor(com.director.timeline.model.entity.EntityClipType type) {
        return switch (type) {
            case ACTOR_ROUTE -> TimelineColors.rgba(56, 189, 248, 255);
            case TRANSFORM -> TimelineColors.rgba(245, 158, 11, 255);
            default -> TimelineColors.rgba(167, 139, 250, 255);
        };
    }

    private void renderActorSubRowLabel(ImDrawList draw, float left, float contentX, float y, float rowHeight,
                                        int guideColor, int accentColor, String label) {
        float guideX = left + 12f;
        float midY = y + rowHeight * 0.5f;
        draw.addLine(guideX, midY, guideX + 6f, midY, guideColor, 1.2f);
        draw.addCircleFilled(guideX + 11f, midY, 2.5f, accentColor);
        draw.pushClipRect(left + 28f, y, contentX - 4f, y + rowHeight, true);
        float textY = y + Math.max(0, (rowHeight - ImGui.getTextLineHeight()) / 2f);
        draw.addText(left + 31f, textY, TimelineColors.COLOR_TEXT_LIGHT, label);
        draw.popClipRect();
    }

    private void renderActorHeaderBands(ImDrawList draw, TimelineTrack track, float left, float contentX,
                                        float right, float top, float headerHeight) {
        var spatials = spatialTypes(track);
        var behaviors = activeBehaviorBands(track);
        int totalSubRows = spatials.size() + behaviors.size();
        if (totalSubRows == 0) return;

        int actorColor = track.getType() != null ? track.getType().getClipColor() : TimelineColors.rgba(220, 120, 180, 255);
        int guideColor = (actorColor & 0x00FFFFFF) | (185 << 24);

        for (int i = 0; i < totalSubRows; i++) {
            float y = top + (1 + i) * TRACK_HEIGHT;
            int labelBg = i % 2 == 0 ? TimelineColors.COLOR_ACTOR_CHILD_BG : TimelineColors.COLOR_ACTOR_CHILD_BG_ALT;
            draw.addRectFilled(left + 3f, y, contentX, y + TRACK_HEIGHT, labelBg);
            draw.addLine(left, y, right, y, TimelineColors.COLOR_ACTOR_CHILD_SEPARATOR);
            draw.addLine(contentX, y, contentX, y + TRACK_HEIGHT, TimelineColors.COLOR_SEPARATOR_LINE);

            String label;
            int accent;
            if (i < spatials.size()) {
                var spatial = spatials.get(i);
                label = DirectorI18n.translate(spatialRowLabelKey(spatial));
                accent = spatialRowAccentColor(spatial);
            } else {
                var band = behaviors.get(i - spatials.size());
                label = DirectorI18n.translate(band.labelKey);
                accent = band.accentColor;
            }
            renderActorSubRowLabel(draw, left, contentX, y, TRACK_HEIGHT, guideColor, accent, label);
        }

        // Left vertical ownership guide line connecting main actor row to its sub-rows
        float guideX = left + 12f;
        float guideTop = top + TRACK_HEIGHT;
        float guideBottom = top + (1 + totalSubRows - 0.5f) * TRACK_HEIGHT;
        draw.addLine(guideX, guideTop, guideX, guideBottom, guideColor, 1.8f);
    }

    private void renderActorBehaviorRows(ImDrawList draw, TimelineTrack track, float left, float contentX,
                                         float contentW, float trackY, float headerHeight) {
        if (!actorBoneRows.isExpanded(track) || isActorHeaderExpanded(headerHeight)) return;
        var behaviors = activeSpawnIntervalBands(track);
        if (behaviors.isEmpty()) return;
        float rowHeight = ActorBoneTimelineRows.CHILD_HEIGHT;
        float top = trackY + ActorBoneTimelineRows.behaviorRowsOffset(headerHeight, TRACK_GAP);
        float right = contentX + contentW;
        int actorColor = track.getType() != null ? track.getType().getClipColor() : TimelineColors.rgba(220, 120, 180, 255);
        int guideColor = (actorColor & 0x00FFFFFF) | (185 << 24);

        for (int i = 0; i < behaviors.size(); i++) {
            var band = behaviors.get(i);
            float y = top + i * rowHeight;
            int background = i % 2 == 0 ? TimelineColors.COLOR_ACTOR_CHILD_BG : TimelineColors.COLOR_ACTOR_CHILD_BG_ALT;
            draw.addRectFilled(left, y, right, y + rowHeight, background);
            draw.addLine(left, y + rowHeight - 1, right, y + rowHeight - 1, TimelineColors.COLOR_ACTOR_CHILD_SEPARATOR);
            draw.addLine(contentX, y, contentX, y + rowHeight, TimelineColors.COLOR_SEPARATOR_LINE);
            renderActorSubRowLabel(draw, left, contentX, y, rowHeight, guideColor, band.accentColor,
                    DirectorI18n.translate(band.labelKey));
        }

        float guideX = left + 12f;
        draw.addLine(guideX, top, guideX, top + (behaviors.size() - 0.5f) * rowHeight, guideColor, 1.8f);

        float visibleStart = math.xToTime(contentX);
        float visibleEnd = math.xToTime(contentX + contentW);
        for (var clip : track.getClipsInRange(visibleStart, visibleEnd)) {
            if (!(clip instanceof EntityTimelineClip owner) || !(owner.getEntityClip() instanceof EntitySpawnClip spawn)) continue;
            for (int i = 0; i < behaviors.size(); i++) {
                float rowY = top + 2 + i * rowHeight;
                switch (behaviors.get(i)) {
                    case ACTION -> {
                        for (var action : spawn.getActionIntervals())
                            renderActorInterval(draw, track, owner, spawn, action, contentX, contentW, rowY, rowHeight,
                                    ActionTypeColors.getColorForActionType(action.getActionType()));
                    }
                    case POSE -> {
                        for (var pose : spawn.getPoseIntervals())
                            renderActorInterval(draw, track, owner, spawn, pose, contentX, contentW, rowY, rowHeight, POSE_INTERVAL_COLOR);
                    }
                    case LOOK -> {
                        for (var target : spawn.getLookTargets())
                            renderActorInterval(draw, track, owner, spawn, target, contentX, contentW, rowY, rowHeight, LOOK_INTERVAL_COLOR);
                    }
                    case STATE -> {
                        for (var state : spawn.getStateIntervals())
                            renderActorInterval(draw, track, owner, spawn, state, contentX, contentW, rowY, rowHeight, STATE_INTERVAL_COLOR);
                    }
                    case DIALOGUE -> {
                        for (var dialogue : spawn.getDialogueIntervals())
                            renderActorInterval(draw, track, owner, spawn, dialogue, contentX, contentW, rowY, rowHeight, BehaviorBand.DIALOGUE.accentColor);
                    }
                }
            }
        }
    }

    private void renderActorIntervalSummaries(ImDrawList draw, TimelineTrack track, float contentX, float contentW,
                                              float trackY, float headerHeight) {
        float bandHeight = clipBandHeight(headerHeight);
        float visibleStart = math.xToTime(contentX);
        float visibleEnd = math.xToTime(contentX + contentW);
        boolean headerExpanded = isActorHeaderExpanded(headerHeight);
        for (var clip : track.getClipsInRange(visibleStart, visibleEnd)) {
            if (!(clip instanceof EntityTimelineClip owner) || !(owner.getEntityClip() instanceof EntitySpawnClip spawn)) continue;
            var poses = spawn.getPoseIntervals();
            var actions = spawn.getActionIntervals();
            if (!actorBoneRows.isExpanded(track)) {
                for (var key : spawn.getKeyframes()) {
                    float time = key.getTime();
                    if (time < spawn.getStartTime() || time > spawn.getEndTime()) continue;
                    float x = math.timeToX(time);
                    if (x < contentX || x > contentX + contentW) continue;
                    float y = trackY + TRACK_HEIGHT - 5;
                    draw.addQuadFilled(x, y - 2, x + 2, y, x, y + 2, x - 2, y,
                            TimelineColors.COLOR_TEXT_LIGHT);
                }
            }
            if (!headerExpanded) {
                if (actorBoneRows.isExpanded(track)) continue;
                for (var action : actions)
                    renderCompactActorInterval(draw, track, owner, action, contentX, contentW, trackY, bandHeight, 0,
                            ActionTypeColors.getColorForActionType(action.getActionType()));
                for (var pose : poses)
                    renderCompactActorInterval(draw, track, owner, pose, contentX, contentW, trackY, bandHeight, 1, POSE_INTERVAL_COLOR);
                for (var target : spawn.getLookTargets())
                    renderCompactActorInterval(draw, track, owner, target, contentX, contentW, trackY, bandHeight, 2, LOOK_INTERVAL_COLOR);
                for (var state : spawn.getStateIntervals())
                    renderCompactActorInterval(draw, track, owner, state, contentX, contentW, trackY, bandHeight, 3, STATE_INTERVAL_COLOR);
                for (var dialogue : spawn.getDialogueIntervals())
                    renderCompactActorInterval(draw, track, owner, dialogue, contentX, contentW, trackY, bandHeight, 4, BehaviorBand.DIALOGUE.accentColor);
                continue;
            }
            float y = trackY + 2;
            if (!actions.isEmpty()) {
                int bandIdx = behaviorBandIndex(track, BehaviorBand.ACTION, headerHeight);
                for (var action : actions)
                    renderActorInterval(draw, track, owner, spawn, action, contentX, contentW,
                            y + bandIdx * bandHeight, bandHeight, ActionTypeColors.getColorForActionType(action.getActionType()));
            }
            if (!poses.isEmpty()) {
                int bandIdx = behaviorBandIndex(track, BehaviorBand.POSE, headerHeight);
                for (var pose : poses)
                    renderActorInterval(draw, track, owner, spawn, pose, contentX, contentW,
                            y + bandIdx * bandHeight, bandHeight, POSE_INTERVAL_COLOR);
            }
            if (!spawn.getLookTargets().isEmpty()) {
                int bandIdx = behaviorBandIndex(track, BehaviorBand.LOOK, headerHeight);
                for (var target : spawn.getLookTargets())
                    renderActorInterval(draw, track, owner, spawn, target, contentX, contentW,
                            y + bandIdx * bandHeight, bandHeight, LOOK_INTERVAL_COLOR);
            }
            if (!spawn.getStateIntervals().isEmpty()) {
                int bandIdx = behaviorBandIndex(track, BehaviorBand.STATE, headerHeight);
                for (var state : spawn.getStateIntervals())
                    renderActorInterval(draw, track, owner, spawn, state, contentX, contentW,
                            y + bandIdx * bandHeight, bandHeight, STATE_INTERVAL_COLOR);
            }
            if (!spawn.getDialogueIntervals().isEmpty()) {
                int bandIdx = behaviorBandIndex(track, BehaviorBand.DIALOGUE, headerHeight);
                for (var dialogue : spawn.getDialogueIntervals())
                    renderActorInterval(draw, track, owner, spawn, dialogue, contentX, contentW,
                            y + bandIdx * bandHeight, bandHeight, BehaviorBand.DIALOGUE.accentColor);
            }
        }
    }

    private void renderCompactActorInterval(ImDrawList draw, TimelineTrack track, EntityTimelineClip owner,
                                            EntityClip target, float contentX, float contentW,
                                            float trackY, float bandHeight, int line, int color) {
        var spawn = (EntitySpawnClip) owner.getEntityClip();
        var range = visibleActorInterval(spawn, target);
        if (range == null) return;
        float left = Math.max(contentX, math.timeToX(range.start()));
        float right = Math.min(contentX + contentW, math.timeToX(range.end()));
        if (right <= left) return;
        float y = trackY + bandHeight - 7 + line;
        boolean muted = track.isMuted() || spawn.isMuted() || target.isMuted();
        draw.addRectFilled(left, y, right, y + 1, muted ? MUTED_INTERVAL_COLOR : color);
        compactActorIntervals.add(new CompactActorInterval(owner, target, left, right,
                trackY + bandHeight - 9, trackY + bandHeight - 2, muted));
    }

    static Range visibleActorInterval(EntitySpawnClip spawn, EntityClip target) {
        float start = Math.max(spawn.getStartTime(), target.getStartTime());
        float end = Math.min(spawn.getEndTime(), target.getEndTime());
        return end > start ? new Range(start, end) : null;
    }

    private void renderActorInterval(ImDrawList draw, TimelineTrack track, EntityTimelineClip owner,
                                     EntitySpawnClip spawn, EntityClip target, float contentX, float contentW,
                                     float y, float bandHeight, int activeColor) {
        var range = visibleActorInterval(spawn, target);
        if (range == null) return;
        float start = range.start();
        float end = range.end();
        boolean dragging = actorIntervalDrag != null && actorIntervalDrag.summary.target == target && actorIntervalDragPreview != null;
        if (dragging) {
            start = actorIntervalDragPreview.start();
            end = actorIntervalDragPreview.end();
        }
        float left = Math.max(contentX, math.timeToX(start));
        float right = Math.min(contentX + contentW, math.timeToX(end));
        if (right <= left) return;
        float bottom = y + bandHeight - 4;
        boolean muted = track.isMuted() || spawn.isMuted() || target.isMuted();
        int color = dragging && !actorIntervalDragValid ? TimelineColors.rgba(180, 59, 62, 255)
                : muted ? MUTED_INTERVAL_COLOR : activeColor;
        draw.addRectFilled(left, y, right, bottom, color, 2f);
        if (dragging)
            draw.addRect(left, y, right, bottom, TimelineColors.COLOR_SELECTED_BORDER, 2f);
        if (right - left >= 14f && model.isSelected(owner) && !muted && !track.isLocked()
                && (dragging || start == target.getStartTime() && end == target.getEndTime())) {
            if (left == math.timeToX(start))
                draw.addLine(left + 2, y + 4, left + 2, bottom - 4, TimelineColors.COLOR_RESIZE_HANDLE);
            if (right == math.timeToX(end))
                draw.addLine(right - 2, y + 4, right - 2, bottom - 4, TimelineColors.COLOR_RESIZE_HANDLE);
        }
        if (right - left >= 18) {
            draw.pushClipRect(left, y, right, bottom, true);
            float textY = y + Math.max(0, (bottom - y - ImGui.getTextLineHeight()) / 2);
            draw.addText(left + 3, textY, TimelineColors.COLOR_TEXT_LIGHT, intervalLabel(target));
            draw.popClipRect();
        }
        actorIntervalSummaries.add(new ActorIntervalSummary(owner, target, start, end, left, y, right, bottom));
    }

    private void renderCollapsedSpatialBar(ImDrawList draw, EntityTimelineClip actorClip, TimelineTrack track,
                                           float contentX, float contentW, float trackY) {
        float left = Math.max(contentX, math.timeToX(actorClip.getStartTime()));
        float right = Math.min(contentX + contentW, math.timeToX(actorClip.getEndTime()));
        if (right <= left) return;
        var spatials = spatialTypes(track);
        int slot = Math.max(0, spatials.indexOf(actorClip.getEntityClip().getClipType()));
        float barHeight = spatials.size() <= 1 ? 5f : 3f;
        float top = trackY + 1.5f + slot * (barHeight + 1f);
        float bottom = top + barHeight;
        boolean muted = track.isMuted() || actorClip.getEntityClip().isMuted();
        int color = muted ? MUTED_INTERVAL_COLOR : switch (actorClip.getEntityClip().getClipType()) {
            case ACTOR_ROUTE -> TimelineColors.rgba(56, 189, 248, 235);
            case TRANSFORM -> TimelineColors.rgba(245, 158, 11, 235);
            default -> TimelineColors.rgba(167, 139, 250, 235);
        };
        draw.addRectFilled(left, top, right, bottom, color, 2f);
        if (model.isSelected(actorClip)) {
            draw.addRect(left, top, right, bottom, TimelineColors.COLOR_SELECTED_BORDER, 2f);
        }
        spatialHits.add(new SpatialHit(actorClip, left, right, top, bottom));
    }

    public static float clipBandOffset(TimelineClip clip, float headerHeight) {
        if (!(clip instanceof com.director.timeline.model.entity.EntityTimelineClip actor)) return 0f;
        if (!isActorHeaderExpanded(headerHeight)) return 0f;
        float bandHeight = clipBandHeight(headerHeight);
        var track = clip.getParentTrack();
        int band = switch (actor.getEntityClip().getClipType()) {
            case SPAWN, DESPAWN -> 0;
            case TRANSFORM, ACTOR_ROUTE, ACTOR_RELATION ->
                    1 + (track == null ? 0 : Math.max(0, spatialTypes(track).indexOf(actor.getEntityClip().getClipType())));
            case ANIMATION, ACTOR_ACTION -> behaviorBandIndex(track, BehaviorBand.ACTION, headerHeight);
            case ACTOR_POSE -> behaviorBandIndex(track, BehaviorBand.POSE, headerHeight);
            case LOOK_AT -> behaviorBandIndex(track, BehaviorBand.LOOK, headerHeight);
            case STATE -> behaviorBandIndex(track, BehaviorBand.STATE, headerHeight);
            case DIALOGUE -> behaviorBandIndex(track, BehaviorBand.DIALOGUE, headerHeight);
            case ACTION -> behaviorBandIndex(track, BehaviorBand.PROP, headerHeight);
        };
        return band * bandHeight;
    }

    private final ActorGroupTimelineFolders actorGroupFolders = new ActorGroupTimelineFolders();

    public ActorGroupTimelineFolders getActorGroupFolders() {
        return actorGroupFolders;
    }

    public boolean handleFlowKeys(boolean hovered) {
        return clipRenderer.flowKeys.handle(model,math,hovered);
    }

    public boolean handleActorGroupFolderInteraction(boolean canvasHovered) {
        return actorGroupFolders.handleInteraction(model, math, canvasHovered);
    }

    public float prepareTrackRows() {
        actorGroupFolders.prepare(model);
        if (model != null && !PENDING_AUTO_EXPAND.isEmpty()) {
            synchronized (PENDING_AUTO_EXPAND) {
                var it = PENDING_AUTO_EXPAND.iterator();
                while (it.hasNext()) {
                    var track = it.next();
                    if (model.getAllTracks().contains(track)) {
                        actorHeightSteps.put(track, 1);
                        it.remove();
                    }
                }
            }
        }
        var layout = actorBoneRows.prepare(model, track -> {
            if (actorGroupFolders.isTrackHidden(track)) return 0.0;
            if (actorGroupFolders.isCompoundGroupAnchor(track)) return actorGroupFolders.compoundRowHeight(model, track, TRACK_HEIGHT);
            if (actorHeightSteps.getOrDefault(track, 0) == 0) return TRACK_HEIGHT;
            return expandedActorTrackHeight(track);
        }, actorGroupFolders::isCompoundGroupAnchor, TRACK_GAP);
        math.setRowLayout(layout);
        return layout.totalHeight();
    }

    public boolean handleActorRowClick(float x, float contentX, float right, float top, float height, float scrollY) {
        if (actorBoneRows.updateMarquee(model,contentX,right,top,height,scrollY,math)) return true;
        if (actorBoneRows.updateDrag(model)) return true;
        return math.getRowLayout() != null && actorBoneRows.handleClick(model, math.getRowLayout(),
                x, contentX, right, top, height, scrollY, TRACK_HEIGHT, TRACK_GAP, math.getPixelsPerSecond(),math);
    }

    public boolean handleActorKeyCommand(String action) {
        var selection = selectedActorInterval();
        if (selection != null && model.getSelectedClip() == selection.owner) {
            var spawn = (EntitySpawnClip) selection.owner.getEntityClip();
            if (action.equals("copy") || action.equals("cut") || action.equals("delete")) {
                if (actorIntervalDrag != null || !ActorOwnedIntervalEditing.contains(spawn, selection.target)) return true;
                if (action.equals("copy")) {
                    actorIntervalClipboard = com.director.timeline.model.TimelineClipCopies.copyEntityClip(selection.target);
                } else {
                    var copy = action.equals("cut")
                            ? com.director.timeline.model.TimelineClipCopies.copyEntityClip(selection.target) : null;
                    if (ActorOwnedIntervalEditing.remove(model, spawn, selection.target)) {
                        if (copy != null) actorIntervalClipboard = copy;
                        com.director.ui.properties.PropertyContextService.get().clearActorInterval();
                    }
                }
                return true;
            }
        }
        if (action.equals("delete") && actorGroupFolders.handleDeleteCommand(model)) {
            return true;
        }
        if (action.equals("copy") || action.equals("cut")) actorIntervalClipboard = null;
        if (action.equals("paste") && actorIntervalClipboard != null) {
            if (actorIntervalDrag == null && model.getSelectedClip() instanceof EntityTimelineClip wrapper
                    && wrapper.getEntityClip() instanceof EntitySpawnClip spawn) {
                var pasted = ActorOwnedIntervalEditing.paste(model, spawn, actorIntervalClipboard);
                if (pasted != null) {
                    selectIntervalOwner(new ActorIntervalSelection(wrapper, pasted));
                    return true;
                }
                actorIntervalDragError = DirectorI18n.translate("gui.director.actor.look_interval.paste_invalid");
                actorIntervalDragErrorUntil = ImGui.getTime() + 2;
                return true;
            }
        }
        return actorBoneRows.handleKeyCommand(model, action);
    }
    public boolean isActorKeyInteractionActive() { return clipRenderer.flowKeys.dragging() || actorGroupFolders.isDragging() || actorIntervalDrag != null || actorBoneRows.isKeyInteractionActive(); }
    public void cancelActorKeyInteraction() {
        clipRenderer.flowKeys.cancel();
        actorGroupFolders.cancelActiveDrag();
        actorBoneRows.cancelKeyInteraction();
        actorIntervalDrag = null;
        actorIntervalDragPreview = null;
        actorIntervalSnapTime = Float.NaN;
        actorIntervalDragMoved = false;
        actorIntervalMenuChoices = List.of();
        actorIntervalDragError = null;
        com.director.ui.properties.PropertyContextService.get().clearActorInterval();
    }

    // ======= 拆分后的渲染组件（v9.0 重构） =======
    private final TimelineDividerHandler dividerHandler;
    private final TimelineRulerRenderer rulerRenderer;
    private final TimelineTrackRenderer trackRenderer;
    private TimelineClipRenderer clipRenderer;
    private final TimelinePlayheadRenderer playheadRenderer;
    private final TimelineTrackControlHit trackControlHit;
    private final TimelineRenderHitTest renderHitTest;
    private final TimelineAudioRenderer audioRenderer;

    // ⭐ 拖动状态查询器（用于实时显示拖动中的关键帧位置）
    private DragStateQuery dragStateQuery = null;

    /**
     * 拖动状态查询接口（用于渲染时获取拖动中的临时时间）
     */
    public interface DragStateQuery {
        /**
         * 获取正在拖动中的自动化关键帧的临时时间
         * @param keyframe 关键帧
         * @return 临时时间，如果没有拖动则返回 -1
         */
        float getDraggedAutomationKeyframeTime(TimelineSelectable keyframe);
        
        /**
         * 获取正在拖动中的 Clip 关键帧的临时时间
         * @param clip 片段
         * @param keyframeTime 关键帧的原始时间
         * @return 临时时间，如果没有拖动则返回 -1
         */
        float getDraggedClipKeyframeTime(TimelineClip clip, float keyframeTime);
        
        /**
         * ⭐ 获取正在拖动中的标记的临时时间
         * @param marker 标记
         * @return 临时时间，如果没有拖动则返回 -1
         */
        float getDraggedMarkerTime(com.director.timeline.model.TimelineMarker marker);
        
        /**
         * ⭐ 获取正在拖动中的 Path Clip 的临时开始时间
         * @param clip Path Clip
         * @return 临时开始时间，如果没有拖动则返回 -1
         */
        float getDraggedPathClipStartTime(CameraPathClip clip);
        
        /**
         * ⭐ 获取正在拖动中的 Path Clip 的临时结束时间
         * @param clip Path Clip
         * @return 临时结束时间，如果没有拖动则返回 -1
         */
        float getDraggedPathClipEndTime(CameraPathClip clip);

        // ========== 吸附参考线状态（可选实现）==========
        default boolean isSnapGuideActive() {
            return false;
        }

        default float getSnapGuideTime() {
            return -1f;
        }

        default boolean isSnapGuideToGrid() {
            return false;
        }

        default boolean isSnapGuideToClip() {
            return false;
        }

        default boolean isSnapGuideToKeyframe() {
            return false;
        }

        /** 容器片段自由二维拖拽时的轻量级候选预览（无拖拽时返回 null）。 */
        default com.director.ui.timeline.interaction.TimelineClipDragHandler.ContainerDragPreview getDraggedContainerClipPreview() {
            return null;
        }
    }

    public TimelineRenderer(TimelineModel model, TimelineViewportState viewportState) {
        this.model = model;
        this.viewportState = viewportState;
        
        // 初始化新架构组件
        this.viewport = new TimelineRenderViewport();
        this.viewport.setBasePixelsPerSecond(100f);
        this.viewport.setTrackHeight(TRACK_HEIGHT);
        this.viewport.setTrackGap(TRACK_GAP);
        this.viewport.setLeftLabelWidth(DEFAULT_LEFT_LABEL_WIDTH);
        
        this.math = new TimelineRenderMath(viewport);

        // 初始化拆分后的渲染组件
        this.dividerHandler = new TimelineDividerHandler(viewport);
        this.rulerRenderer = new TimelineRulerRenderer(math, viewport);
        this.rulerRenderer.setModel(model);  // ⭐ 设置 model 用于渲染标记
        this.trackRenderer = new TimelineTrackRenderer(viewport);
        this.clipRenderer = new TimelineClipRenderer(model, math);
        this.playheadRenderer = new TimelinePlayheadRenderer(model, math);
        this.trackControlHit = new TimelineTrackControlHit();
        this.audioRenderer = new TimelineAudioRenderer(viewport);
        
        // 初始化命中检测组件
        this.renderHitTest = new TimelineRenderHitTest(math, viewport, model);
    }

    /**
     * 设置拖动状态查询器（用于实时显示拖动中的关键帧位置）
     * 
     * @param dragStateQuery 拖动状态查询器，可以为 null
     */
    public void setDragStateQuery(DragStateQuery dragStateQuery) {
        this.dragStateQuery = dragStateQuery;
        // 同时传递给 clipRenderer
        if (clipRenderer != null) {
            clipRenderer.setDragStateQuery(dragStateQuery);
        }
        // 同时传递给 audioRenderer（用于音频点实时预览）
        if (audioRenderer != null) {
            audioRenderer.setDragStateQuery(dragStateQuery);
        }
        // ⭐ 同时传递给 rulerRenderer（用于标记拖动实时预览）
        if (rulerRenderer != null) {
            rulerRenderer.setDragStateQuery(dragStateQuery);
        }
    }

    private void syncViewportFromState() {
        if (viewportState == null) {
            throw new IllegalStateException("ViewportState not initialized");
        }
        viewport.setScrollX(viewportState.getScrollX());
        viewport.setScrollY(viewportState.getScrollY());
        viewport.setBasePixelsPerSecond(viewportState.getPixelsPerSecond());
    }

    // ===================== 每帧由 Panel 驱动的入口 =====================

    /**
     * 由 TimelinePanel 每帧调用，告知当前面板区域信息（v9.0 统一入口）
     */
    public void beginFrame(float x, float y, float width, float height) {
        // 更新新架构的视口
        viewport.update(x, y, width, height);
        
        // ★ v9.0 修复：确保 viewport 的 leftLabelWidth 与 dividerHandler 同步（双重保险）
        // 这样即使 updateLeftSectionWidth 在 beginFrame 之前调用，
        // viewport 也能获取到最新的宽度值
        float currentWidth = dividerHandler.getLeftLabelWidth();
        viewport.setLeftLabelWidth(currentWidth);
        
        syncViewportFromState();

        // 更新鼠标状态
        float mx = ImGui.getMousePosX();
        float my = ImGui.getMousePosY();
        boolean inside = viewport.contains(mx, my);
        viewport.setMouse(mx, my, inside);

        // beginFrame 仅负责同步视口，滚动范围由 Panel / ImGui 控制
    }

    /**
     * 更新左侧轨道标签区域宽度（带跳过标志）
     */
    public void updateLeftSectionWidth(float winX, float winY, float totalHeight, boolean shouldSkipDividerDrag) {
        dividerHandler.updateLeftSectionWidth(winX, winY, totalHeight, shouldSkipDividerDrag);
        // 同步静态变量（向后兼容）
        leftLabelWidth = dividerHandler.getLeftLabelWidth();
        viewport.setLeftLabelWidth(leftLabelWidth);
    }

    /**
     * 渲染时间线头部（轨道标签背景 + 时间标尺）
     */
    public void renderTimelineHeader(ImDrawList drawList, float winX, float winY, float winW) {
        float labelWidth = dividerHandler.getLeftLabelWidth();
        float contentX = winX + labelWidth;
        float contentW = Math.max(0f, winW - labelWidth);
        float rulerH = rulerHeight();
        float rulerBottom = winY + rulerH;
        float headerBottom = winY + getHeaderHeight();

        // 背景块
        drawList.addRectFilled(winX, winY, winX + winW, headerBottom, TimelineColors.COLOR_BG_DARK);
        drawList.addRectFilled(winX, rulerBottom, winX + labelWidth, headerBottom, TimelineColors.COLOR_TRACK_LABEL_BG);
        drawList.addRectFilled(contentX, rulerBottom, contentX + contentW, headerBottom, TimelineColors.COLOR_BG_MEDIUM);
        drawList.addLine(contentX, winY, contentX, headerBottom, TimelineColors.rgba(60, 60, 60, 200));

        drawList.addText(winX + TRACK_LABEL_TEXT_OFFSET, winY + 6, TimelineColors.COLOR_TEXT_MEDIUM,
                DirectorI18n.translate(DirectorLang.Timeline.TRACKS_HEADER));

        rulerRenderer.renderRuler(drawList, contentX, winY, contentW, rulerH);
    }

    /**
     * 渲染轨道区域（支持垂直滚动）
     */
    public void renderTrackArea(ImDrawList drawList, float winX, float winY, float winW, float viewportHeight) {
        // 保存 trackAreaTop 供简化版本的 getTrackHeaderBounds 使用
        this.trackAreaTop = winY;
        actorIntervalSummaries.clear();
        spatialHits.clear();
        clipRenderer.flowKeys.clearHits();
        compactActorIntervals.clear();
        actorGroupFolders.beginFrameRender();

        syncViewportFromState();
        float scrollY = viewport.getScrollY();

        float labelWidth = viewport.getLeftLabelWidth();
        float contentX = winX + labelWidth;
        float contentW = Math.max(0f, winW - labelWidth);

        drawList.addRectFilled(winX, winY, winX + winW, winY + viewportHeight, TimelineColors.COLOR_BG_DARK);
        // ★ v9.0 优化：移除整体轨道名称背景填充，让每个轨道自己绘制斑马纹背景色
        // 这样用户可以看到清晰的相间效果，每行轨道更易区分
        // 之前的代码：drawList.addRectFilled(winX, winY, winX + labelWidth, winY + viewportHeight, TimelineColors.COLOR_TRACK_LABEL_BG);
        drawList.addLine(contentX, winY, contentX, winY + viewportHeight, TimelineColors.rgba(60, 60, 60, 200));

        // 重置 TrackControlHit 对象池（每帧开始）
        trackControlHit.reset();

        int trackCount = model != null ? model.getTrackCount() : 0;
        if (trackCount > 0) {
            float rowHeight = TRACK_HEIGHT + TRACK_GAP;
            // ★ 优化：使用 Math 工具类计算可见轨道范围，考虑部分可见轨道
            int[] visibleRange = math.getVisibleTrackRange(trackCount);
            int startIndex = visibleRange[0];
            int endIndex = visibleRange[1];
            float visibleStartTime = math.xToTime(contentX);
            float visibleEndTime = math.xToTime(contentX + contentW);

            if (startIndex < 0) return;

            for (int idx = startIndex; idx <= endIndex; idx++) {
                TimelineTrack track = model.getTrackAt(idx);
                if (track == null) {
                    continue;
                }
                float trackY = winY + math.trackContentY(idx) - scrollY;
                float headerHeight = trackHeight(idx);
                if (headerHeight <= 0f) {
                    continue;
                }
                if (actorGroupFolders.isCompoundGroupAnchor(track)) {
                    actorGroupFolders.renderCompoundGroupRow(
                            drawList, model, math, track, winX, contentX, contentW, trackY, TRACK_HEIGHT);
                    continue;
                }
                
                // 使用 TimelineTrackRenderer 渲染轨道
                trackRenderer.renderTrack(drawList, track, idx, winX, contentX, trackY, contentW,
                        actorBoneRows.supports(track), headerHeight, isActorRowExpanded(track));
                actorGroupFolders.renderIsolatedMemberRail(drawList, track, winX, trackY, headerHeight);
                if (track.getType() == TrackType.ACTOR && isActorHeaderExpanded(headerHeight))
                    renderActorHeaderBands(drawList, track, winX, contentX, contentX + contentW, trackY, headerHeight);
                actorBoneRows.render(drawList, track, winX, contentX, contentX + contentW, trackY, headerHeight, TRACK_GAP, math);
                renderActorBehaviorRows(drawList, track, winX, contentX, contentW, trackY, headerHeight);
                
                // 注册控制区域（使用 TimelineTrackControlHit）
                trackControlHit.registerTrackControlAreas(track, winX, trackY, labelWidth, actorBoneRows.supports(track));
                
                // 渲染 Clip 内容（使用 TimelineClipRenderer）
                // ★ 性能优化：在渲染所有 clip 前更新一次鼠标位置
                clipRenderer.updateMousePosition();
                var containerDragPreview = dragStateQuery != null
                        ? dragStateQuery.getDraggedContainerClipPreview() : null;
                drawList.pushClipRect(contentX, trackY, contentX + contentW, trackY + headerHeight, true);
                for (TimelineClip clip : track.getClipsInRange(visibleStartTime, visibleEndTime)) {
                    float offset = clipBandOffset(clip, headerHeight);
                    if (containerDragPreview != null && clip == containerDragPreview.clip()) {
                        // 原位置仅绘制淡化虚影，实际候选位置由 renderContainerDragPreview 绘制
                        renderContainerDragOriginGhost(drawList, clip, contentX, trackY + offset,
                                clipBandHeight(headerHeight), contentW);
                        continue;
                    }
                    boolean collapsedSpatial = track.getType() == TrackType.ACTOR
                            && !isActorHeaderExpanded(headerHeight)
                            && clip instanceof EntityTimelineClip actorClip
                            && SPATIAL_TYPES.contains(actorClip.getEntityClip().getClipType());
                    if (collapsedSpatial) {
                        // 演员轨道折叠态：空间片段（路径/变换/关系）渲染为顶部紧凑色条，避免全高盖住演员出场片段造成重叠
                        renderCollapsedSpatialBar(drawList, (EntityTimelineClip) clip, track, contentX, contentW, trackY);
                        continue;
                    }
                    clipRenderer.renderClip(drawList, clip, track, idx, contentX, trackY + offset,
                            clipBandHeight(headerHeight), contentW);
                    if (clip instanceof EntityTimelineClip actor && SPATIAL_TYPES.contains(actor.getEntityClip().getClipType())) {
                        float left = Math.max(contentX, math.timeToX(clip.getStartTime()));
                        float right = Math.min(contentX + contentW, math.timeToX(clip.getEndTime()));
                        if (right > left) spatialHits.add(new SpatialHit(actor, left, right,
                                trackY + offset, trackY + offset + clipBandHeight(headerHeight)));
                    }
                }
                if (containerDragPreview != null && containerDragPreview.candidateTrack() == track) {
                    renderContainerDragPreview(drawList, containerDragPreview, contentX, trackY,
                            clipBandHeight(headerHeight), contentW);
                }
                if (track.getType() == TrackType.ACTOR)
                    renderActorIntervalSummaries(drawList, track, contentX, contentW, trackY, headerHeight);
                drawList.popClipRect();
                
                // ⭐ 渲染摄像机路径片段（Path Clips）- 在关键帧之前渲染，使其在关键帧下方
                if (track.getType() == TrackType.CAMERA && track.hasCameraPathClips()) {
                    renderCameraPathClips(drawList, track, contentX, trackY, contentW);
                }
                
                // ★ 渲染轨道级自动化关键帧（摄像机关键帧、天气关键帧等）
                renderAutomationKeyframes(drawList, track, contentX, trackY, contentW);
                if (track.getType() == TrackType.CAMERA) {
                    renderCameraCuts(drawList, track, contentX, trackY, contentW);
                }
                
                // ★ 渲染音频轨道的事件点（如果是音频轨道）
                if (track.getType() == TrackType.AUDIO) {
                    // 音频轨道使用点事件渲染（AudioEvent），而不是复用普通自动化关键帧渲染
                    audioRenderer.renderAudioEvents(drawList, track, contentX, trackY, contentW);
                }
            }
        }
        if (Float.isFinite(actorIntervalSnapTime)) {
            float guideX = math.timeToX(actorIntervalSnapTime);
            if (guideX >= contentX && guideX <= contentX + contentW)
                drawList.addLine(guideX, winY, guideX, winY + viewportHeight, TimelineColors.COLOR_SELECTED_BORDER);
        }
        var selectedInterval = selectedActorInterval();
        if (selectedInterval != null) {
            for (var summary : actorIntervalSummaries) {
                if (summary.owner == selectedInterval.owner && summary.target == selectedInterval.target) {
                    drawList.addRect(summary.left, summary.top, summary.right, summary.bottom,
                            TimelineColors.COLOR_SELECTED_BORDER, 2f);
                }
            }
        }
    }

    /**
     * ⭐ 渲染摄像机路径片段（Path Clips）
     * 
     * <p>Path Clip 作为"块"显示在轨道上，位于关键帧下方。
     * 不同路径类型使用不同颜色区分。
     */
    private static final float PATH_CLIP_MIN_WIDTH_PX = 10f; // 太窄也要可点中
    
    private void renderCameraCuts(ImDrawList drawList, TimelineTrack track, float contentX, float y, float contentW) {
        // Collect global cut schedule across all unmuted camera tracks so each track can show
        // its exact active ownership bands in multi-camera timelines.
        record CutEntry(float time, TimelineTrack owner) {}
        java.util.List<CutEntry> allCuts = new java.util.ArrayList<>();
        for (TimelineTrack t : model.getTracks()) {
            if (t.getType() != TrackType.CAMERA || t.isMuted()) continue;
            for (float ct : t.getCameraCutTimes()) {
                allCuts.add(new CutEntry(ct, t));
            }
        }
        if (allCuts.isEmpty()) return;
        allCuts.sort(java.util.Comparator.comparingDouble(CutEntry::time));

        float right = contentX + contentW;
        float top = y + 2f;
        float bottom = y + TRACK_HEIGHT - 2f;
        int cutColor = TimelineColors.COLOR_SELECTED_BORDER;
        int spanColor = TimelineColors.rgba(255, 200, 70, 195);
        float maxTimelineEnd = Math.max(model.getDuration(), math.xToTime(right));

        drawList.pushClipRect(contentX, y, right, y + TRACK_HEIGHT, true);
        // 1. Active ownership top band for segments where this track is the active camera cut
        for (int i = 0; i < allCuts.size(); i++) {
            CutEntry entry = allCuts.get(i);
            if (entry.owner() != track) continue;
            float segStart = entry.time();
            float segEnd = (i + 1 < allCuts.size()) ? allCuts.get(i + 1).time() : maxTimelineEnd;
            if (segEnd <= segStart) continue;
            float x0 = Math.max(contentX, math.timeToX(segStart));
            float x1 = Math.min(right, math.timeToX(segEnd));
            if (x1 > x0) {
                drawList.addRectFilled(x0, y + 1f, x1, y + 4f, spanColor);
            }
        }
        // 2. Cut vertical marker + flag triangle
        for (float time : track.getCameraCutTimes()) {
            float x = math.timeToX(time);
            if (x < contentX || x > right) continue;
            drawList.addLine(x, top, x, bottom, cutColor, 1.5f);
            drawList.addTriangleFilled(x - 4f, top, x + 4f, top, x, top + 6f, cutColor);
            if (ImGui.isMouseHoveringRect(Math.max(contentX, x - 5f), top,
                    Math.min(right, x + 5f), top + 9f)) {
                String seconds = String.format(java.util.Locale.ROOT, "%.3f", time);
                ImGui.setTooltip(com.director.i18n.DirectorI18n.translate(
                        "gui.director.camera.cut_marker", track.getName(), seconds));
            }
        }
        drawList.popClipRect();
    }

    private void renderCameraPathClips(ImDrawList drawList, TimelineTrack track,
                                      float contentX, float y, float contentW) {
        if (track == null || !track.hasCameraPathClips()) {
            return;
        }
        
        // ⭐ 性能优化：移除重复的 syncViewportFromState() 调用
        // renderTrackArea 已经调用了 syncViewportFromState()，这里不需要重复调用
        
        // ⭐ 布局：与轨道垂直居中对齐（与容器片段视觉一致）
        float pathClipHeight = TimelineClipRenderer.CLIP_HEIGHT;  // 20px（与容器片段一致）
        float pathClipY = y + (TRACK_HEIGHT - pathClipHeight) * 0.5f;  // 轨道内垂直居中
        
        // ⭐ 性能优化：直接计算可见时间范围，避免创建数组
        float contentXForTime = viewport.getContentX();
        float contentWForTime = viewport.getContentWidth();
        float visibleStart = math.xToTime(contentXForTime);
        float visibleEnd = math.xToTime(contentXForTime + contentWForTime);
        
        // ⭐ 性能优化：获取鼠标位置用于 hover 检测（只获取一次，避免重复调用）
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        
        // 遍历轨道上的所有 Path Clip
        for (CameraPathClip clip : track.getCameraPathClips()) {
            if (clip == null || !clip.isEnabled()) {
                continue;
            }
            
            // ⭐ 检查是否正在拖动中，如果是则使用临时时间
            float startTime = clip.getStartTime();
            float endTime = clip.getEndTime();
            if (dragStateQuery != null) {
                float tempStart = dragStateQuery.getDraggedPathClipStartTime(clip);
                float tempEnd = dragStateQuery.getDraggedPathClipEndTime(clip);
                if (tempStart >= 0) {
                    startTime = tempStart;
                }
                if (tempEnd >= 0) {
                    endTime = tempEnd;
                }
            }
            
            // ⭐ 性能优化：早期跳过不可见的 Path Clip（在计算屏幕坐标之前）
            if (endTime < visibleStart || startTime > visibleEnd) {
                continue;
            }
            
            // 计算屏幕坐标
            float x1 = math.timeToX(startTime);
            float x2 = math.timeToX(endTime);
            
            // ⭐ 性能优化：早期跳过不在内容区域内的 Path Clip
            if (x2 < contentX || x1 > contentX + contentW) {
                continue;
            }
            
            // 裁剪到内容区域
            float clipX1 = Math.max(contentX, x1);
            float clipX2 = Math.min(contentX + contentW, x2);
            float clipW = clipX2 - clipX1;
            
            // ⭐ 最小宽度保证（确保即使很窄的 Path Clip 也能被点击）
            if (clipW < PATH_CLIP_MIN_WIDTH_PX) {
                float centerX = (clipX1 + clipX2) * 0.5f;
                clipX1 = centerX - PATH_CLIP_MIN_WIDTH_PX * 0.5f;
                clipX2 = centerX + PATH_CLIP_MIN_WIDTH_PX * 0.5f;
                clipW = clipX2 - clipX1;
            }
            
            if (clipW <= 0) {
                continue;
            }
            
            boolean isTrackLocked = track.isLocked();
            // Hover 检测（锁定轨道不显示悬停高亮）
            boolean hovering = !isTrackLocked
                    && mouseX >= clipX1 && mouseX <= clipX2
                    && mouseY >= pathClipY && mouseY <= pathClipY + pathClipHeight;
            
            // 检查是否被选中（isSelected 使用 HashSet.contains，已经是 O(1)）
            boolean isSelected = model != null && model.isSelected(clip);
            
            // ⭐ 性能优化：只调用一次 getPathType()，避免重复调用
            CameraPathType pathType = clip.getPathType();
            int clipColor = getPathClipColor(pathType, isSelected, hovering);
            if (isTrackLocked) {
                clipColor = TimelineColors.grayscale(clipColor);
            }
            int borderColor = isSelected 
                ? TimelineColors.COLOR_KEYFRAME_SELECTED 
                : TimelineColors.rgba(0, 0, 0, 200);
            
            // 绘制 Path Clip 块（扁平化风格，无圆角）
            // ⭐ 统一风格：与容器片段、音频片段保持一致，使用扁平化设计
            drawList.addRectFilled(
                clipX1, pathClipY, 
                clipX2, pathClipY + pathClipHeight,
                clipColor, 0.0f, 0  // 无圆角
            );
            
            // 边框（选中时高亮，扁平化）
            float borderWidth = isSelected ? 2.0f : 1.0f;
            drawList.addRect(
                clipX1, pathClipY,
                clipX2, pathClipY + pathClipHeight,
                borderColor, 0.0f, 0, borderWidth  // 无圆角
            );
            
            // ⭐ 移除白色竖条把手，统一扁平化风格（与容器片段、音频片段保持一致）
            
            // ⭐ 性能优化：只在需要时才计算和绘制文本（块足够宽时才绘制）
            // ⭐ 性能优化：避免字符串格式化，使用简单的字符串拼接
            if (clipW > 40) {
                String label = getPathClipLabelFast(clip, pathType);
                float textX = clipX1 + 6;
                float textY = pathClipY + pathClipHeight * 0.5f;
                
                // 文本颜色（根据背景色自动调整）
                int textColor = TimelineColors.COLOR_TEXT_LIGHT;
                if (isSelected) {
                    textColor = TimelineColors.COLOR_TEXT_DARK;
                }
                
                // 绘制文本
                drawList.addText(textX, textY - 7, textColor, label);
            }

            if (clip instanceof com.director.timeline.model.camera.path.CustomPathClip customPathClip
                    && customPathClip.hasKeyframes()) {
                float centerY = pathClipY + pathClipHeight * 0.5f;
                float origStart = clip.getStartTime();
                float origEnd = clip.getEndTime();
                boolean clipTransformed = Math.abs(startTime - origStart) > 1e-5f
                        || Math.abs(endTime - origEnd) > 1e-5f;
                float origDuration = origEnd - origStart;
                float newDuration = Math.max(0f, endTime - startTime);
                for (com.director.timeline.model.camera.CameraKeyframe keyframe : customPathClip.getKeyframes()) {
                    if (keyframe == null) {
                        continue;
                    }
                    float keyTime = keyframe.getTime();
                    if (clipTransformed) {
                        float normalized = origDuration > 1e-4f
                                ? Math.max(0f, Math.min(1f, (keyTime - origStart) / origDuration))
                                : 0f;
                        keyTime = startTime + normalized * newDuration;
                    } else if (dragStateQuery != null) {
                        float draggedTime = dragStateQuery.getDraggedAutomationKeyframeTime(keyframe);
                        if (draggedTime >= 0) {
                            keyTime = draggedTime;
                        }
                    }
                    if (keyTime < startTime || keyTime > endTime || keyTime < visibleStart || keyTime > visibleEnd) {
                        continue;
                    }
                    float kx = math.timeToX(keyTime);
                    if (kx < contentX || kx > contentX + contentW) {
                        continue;
                    }
                    float kxAligned = (float) Math.floor(kx) + 0.5f;
                    boolean keySelected = model != null && model.isSelected(keyframe);
                    int kfColor = keySelected ? TimelineColors.COLOR_KEYFRAME_SELECTED : TimelineColors.COLOR_KEYFRAME;
                    if (isTrackLocked) {
                        kfColor = TimelineColors.grayscale(kfColor);
                    }
                    drawList.addRectFilled(kxAligned - 1.5f, pathClipY + 3f, kxAligned + 1.5f,
                            pathClipY + pathClipHeight - 3f, TimelineColors.rgba(0, 0, 0, 80));
                    drawList.addRectFilled(kxAligned - 0.5f, pathClipY + 3f, kxAligned + 0.5f,
                            pathClipY + pathClipHeight - 3f, kfColor);
                    float keyframeSize = TimelineClipRenderer.KEYFRAME_RADIUS * 1.2f;
                    if (keySelected) {
                        keyframeSize *= 1.15f;
                        drawList.addCircle(kxAligned, centerY, keyframeSize + 3.0f,
                                TimelineColors.COLOR_KEYFRAME_SELECTED_RING, 0, 2.0f);
                    }
                    drawKeyframeShape(drawList, kxAligned, centerY, keyframeSize,
                            kfColor, keyframe.getKeyType(), keySelected);
                }
            } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip orthoPathClip
                    && orthoPathClip.hasKeyframes()) {
                float centerY = pathClipY + pathClipHeight * 0.5f;
                float origStart = clip.getStartTime();
                float origEnd = clip.getEndTime();
                boolean clipTransformed = Math.abs(startTime - origStart) > 1e-5f
                        || Math.abs(endTime - origEnd) > 1e-5f;
                float origDuration = origEnd - origStart;
                float newDuration = Math.max(0f, endTime - startTime);
                for (var kf : orthoPathClip.getKeyframes()) {
                    if (kf == null) {
                        continue;
                    }
                    float keyTime = kf.getTime();
                    if (clipTransformed) {
                        float normalized = origDuration > 1e-4f
                                ? Math.max(0f, Math.min(1f, (keyTime - origStart) / origDuration))
                                : 0f;
                        keyTime = startTime + normalized * newDuration;
                    } else if (dragStateQuery != null) {
                        float draggedTime = dragStateQuery.getDraggedAutomationKeyframeTime(kf);
                        if (draggedTime >= 0) {
                            keyTime = draggedTime;
                        }
                    }
                    if (keyTime < startTime || keyTime > endTime || keyTime < visibleStart || keyTime > visibleEnd) {
                        continue;
                    }
                    float kx = math.timeToX(keyTime);
                    if (kx < contentX || kx > contentX + contentW) {
                        continue;
                    }
                    float kxAligned = (float) Math.floor(kx) + 0.5f;
                    boolean keySelected = model != null && model.isSelected(kf);
                    int kfColor = keySelected ? TimelineColors.COLOR_KEYFRAME_SELECTED : TimelineColors.COLOR_KEYFRAME;
                    if (isTrackLocked) {
                        kfColor = TimelineColors.grayscale(kfColor);
                    }
                    drawList.addRectFilled(kxAligned - 1.5f, pathClipY + 3f, kxAligned + 1.5f,
                            pathClipY + pathClipHeight - 3f, TimelineColors.rgba(0, 0, 0, 80));
                    drawList.addRectFilled(kxAligned - 0.5f, pathClipY + 3f, kxAligned + 0.5f,
                            pathClipY + pathClipHeight - 3f, kfColor);
                    float keyframeSize = TimelineClipRenderer.KEYFRAME_RADIUS * 1.2f;
                    if (keySelected) {
                        keyframeSize *= 1.15f;
                        drawList.addCircle(kxAligned, centerY, keyframeSize + 3.0f,
                                TimelineColors.COLOR_KEYFRAME_SELECTED_RING, 0, 2.0f);
                    }
                    drawKeyframeShape(drawList, kxAligned, centerY, keyframeSize,
                            kfColor, com.director.timeline.model.camera.CameraKeyframe.KeyType.SMOOTH, keySelected);
                }
            }
        }
    }
    
    /**
     * 获取 Path Clip 的颜色（根据类型、选中状态、hover 状态）
     * ⭐ 性能优化：内联颜色计算，减少方法调用
     */
    private int getPathClipColor(CameraPathType pathType, boolean isSelected, boolean hovering) {
        // ⭐ 性能优化：根据状态直接返回最终颜色，避免多次调用 lighten/adjustAlpha
        if (isSelected) {
            // 选中时：使用预计算的亮色
            return switch (pathType) {
                case ORBIT -> TimelineColors.rgba(120, 210, 255, 240);  // 蓝色/青色（选中）
                case CUSTOM -> TimelineColors.rgba(210, 210, 210, 240); // 自定义路径（选中）
                case RECORDED -> TimelineColors.rgba(255, 110, 125, 225);
                case FOLLOW -> TimelineColors.rgba(214, 145, 255, 215);
                case DOLLY -> TimelineColors.rgba(120, 255, 195, 240);  // 绿色（选中）
                case CRANE -> TimelineColors.rgba(255, 210, 120, 240);  // 橙色（选中）
                case ORTHOGRAPHIC -> TimelineColors.rgba(110, 235, 235, 240); // 建筑制图青色（选中）
                default -> TimelineColors.rgba(180, 180, 180, 240);     // 灰色（选中）
            };
        } else if (hovering) {
            // Hover 时：使用预计算的稍亮色
            return switch (pathType) {
                case ORBIT -> TimelineColors.rgba(90, 190, 255, 200);   // 蓝色/青色（hover）
                case CUSTOM -> TimelineColors.rgba(200, 200, 200, 200); // 自定义路径（hover）
                case RECORDED -> TimelineColors.rgba(255, 110, 125, 225);
                case FOLLOW -> TimelineColors.rgba(214, 145, 255, 215);
                case DOLLY -> TimelineColors.rgba(90, 255, 180, 200);   // 绿色（hover）
                case CRANE -> TimelineColors.rgba(255, 200, 120, 200);  // 橙色（hover）
                case ORTHOGRAPHIC -> TimelineColors.rgba(85, 215, 215, 210); // 建筑制图青色（hover）
                default -> TimelineColors.rgba(170, 170, 170, 200);     // 灰色（hover）
            };
        } else {
            // 默认：基础颜色
            return switch (pathType) {
                case ORBIT -> TimelineColors.rgba(100, 180, 255, 180);  // 蓝色/青色
                case CUSTOM -> TimelineColors.rgba(180, 180, 180, 180); // 自定义路径
                case RECORDED -> TimelineColors.rgba(255, 110, 125, 225);
                case FOLLOW -> TimelineColors.rgba(214, 145, 255, 215);
                case DOLLY -> TimelineColors.rgba(100, 255, 150, 180);  // 绿色
                case CRANE -> TimelineColors.rgba(255, 180, 100, 180);  // 橙色
                case ORTHOGRAPHIC -> TimelineColors.rgba(70, 195, 200, 190); // 建筑制图青色
                default -> TimelineColors.rgba(150, 150, 150, 180);      // 灰色（FREE 或其他）
            };
        }
    }
    
    /**
     * 获取 Path Clip 的显示标签（性能优化版本）
     * ⭐ 优化：接受 pathType 参数，避免重复调用 getPathType()
     */
    private String getPathClipLabelFast(CameraPathClip clip, CameraPathType pathType) {
        String typeName = switch (pathType) {
            case ORBIT -> "ORBIT";
            case CUSTOM -> "CUSTOM";
            case RECORDED -> "REC";
            case FOLLOW -> "FOLLOW";
            case DOLLY -> "DOLLY";
            case CRANE -> "CRANE";
            case ORTHOGRAPHIC -> "ORTHO";
            default -> "PATH";
        };
        
        // ⭐ 性能优化：如果是 Orbit，显示角度范围（避免使用 String.format，改用简单拼接）
        if (pathType == CameraPathType.ORBIT && clip instanceof com.director.timeline.model.camera.path.OrbitPathClip orbit) {
            if (orbit.drive == com.director.timeline.model.camera.path.OrbitPathClip.Drive.TURNS)
                return typeName + " · " + Math.round(orbit.turns * 360) + "°";
            if (orbit.drive == com.director.timeline.model.camera.path.OrbitPathClip.Drive.SPEED)
                return typeName + " · " + orbit.degreesPerSecond + "°/s";
            float startAngle = orbit.getStartAngle();
            float endAngle = orbit.getEndAngle();
            float angleRange = endAngle - startAngle;
            if (angleRange < 0) {
                angleRange += 360f;
            }
            // ⭐ 性能优化：使用 StringBuilder 或简单字符串拼接，避免 String.format
            // String.format 会创建 Formatter 对象，相对昂贵
            int angleInt = Math.round(angleRange);
            return typeName + " · " + angleInt + "°";
        }

        if (pathType == CameraPathType.CUSTOM && clip instanceof com.director.timeline.model.camera.path.CustomPathClip custom) {
            return typeName + " · " + custom.getKeyframes().size() + " KF";
        }
        if (pathType == CameraPathType.ORTHOGRAPHIC && clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho
                && ortho.hasKeyframes()) {
            return typeName + " · " + ortho.getKeyframes().size() + " KF";
        }
        
        return typeName;
    }

    /**
     * 渲染轨道级自动化关键帧（摄像机关键帧、天气关键帧等）
     * 
     * <p>参考 TimelineClipRenderer 中渲染关键帧的逻辑，但用于轨道级别的自动化关键帧。
     */
    private void renderAutomationKeyframes(ImDrawList drawList, TimelineTrack track,
                                           float contentX, float y, float contentW) {
        // ✅ 修复：容器轨道不支持关键帧，跳过渲染
        if (track == null 
                || track.getType() == TrackType.AUDIO 
                || track.getType() == TrackType.CONTAINER 
                || !track.hasAutomationKeyframes()) {
            return;
        }

        syncViewportFromState();
        float centerY = y + TimelineRenderer.TRACK_HEIGHT / 2.0f;
        
        // 获取可见时间范围（性能优化：只渲染可见的关键帧）
        float[] visibleTimeRange = math.getVisibleTimeRange();
        float visibleStart = visibleTimeRange[0];
        float visibleEnd = visibleTimeRange[1];
        
        // 获取鼠标位置用于 hover 检测
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        
        // 遍历轨道上的所有自动化关键帧
        for (TimelineSelectable keyframe : track.getAutomationKeyframes()) {
            if (keyframe == null) continue;
            
            // ⭐⭐ 修复：检查是否正在拖动中，如果是则使用临时时间
            float keyTime = keyframe.getStartTime();
            if (dragStateQuery != null) {
                float draggedTime = dragStateQuery.getDraggedAutomationKeyframeTime(keyframe);
                if (draggedTime >= 0) {
                    keyTime = draggedTime; // 使用拖动中的临时时间
                }
            }
            
            // ★ 优化：早期跳过不可见的关键帧
            if (keyTime < visibleStart || keyTime > visibleEnd) {
                continue;
            }
            
            float kx = math.timeToX(keyTime);
            if (kx < contentX || kx > contentX + contentW) continue;
            // ✅ 像素对齐：让“竖线”和“形状”使用同一个像素中心，避免看起来左右不对齐
            float kxAligned = snapToPixelCenter(kx);

            // Hover 检测用圆形区域（与 KEYFRAME_HIT_RADIUS 一致；锁定轨道不显示悬停高亮）
            boolean isTrackLocked = track.isLocked();
            float dx = mouseX - kx;
            float dy = mouseY - centerY;
            float distSq = dx * dx + dy * dy;
            boolean hovering = !isTrackLocked && distSq <= KEYFRAME_HIT_RADIUS * KEYFRAME_HIT_RADIUS;
            
            // 检查是否被选中
            boolean isSelected = model != null && model.isSelected(keyframe);
            
            // 确定关键帧类型（如果是 CameraKeyframe）
            CameraKeyframe.KeyType keyType = null;
            if (keyframe instanceof CameraKeyframe) {
                keyType = ((CameraKeyframe) keyframe).getKeyType();
            }
            
            // ⚠️ 标记已移至时间标尺渲染，不再在轨道上渲染
            // boolean isMarker = keyframe instanceof TimelineMarker;
            
            // ⭐ 时间关键帧使用特殊颜色（橙色系，与时间轨道颜色一致）
            boolean isTimeKeyframe = keyframe instanceof TimeKeyframe;
            
            // ⭐ v1.0：季节关键帧使用特殊颜色（绿色系，与季节轨道颜色一致）
            boolean isSeasonKeyframe = keyframe instanceof SeasonKeyframe;
            
            // 确定颜色：选中 > hover > 默认
            int kfCol;
            if (isSelected) {
                kfCol = TimelineColors.COLOR_KEYFRAME_SELECTED;
            } else if (hovering) {
                if (isTimeKeyframe) {
                    kfCol = TimelineColors.rgba(255, 200, 100, 255);  // 时间关键帧 hover：亮橙色
                } else if (isSeasonKeyframe) {
                    kfCol = TimelineColors.rgba(140, 220, 140, 255);  // 季节关键帧 hover：亮绿色
                } else {
                    kfCol = TimelineColors.COLOR_KEYFRAME_HOVER;
                }
            } else {
                if (isTimeKeyframe) {
                    kfCol = TimelineColors.rgba(240, 160, 60, 255);  // 时间关键帧默认：橙色（与 TrackType.TIME 颜色一致）
                } else if (isSeasonKeyframe) {
                    kfCol = TimelineColors.rgba(100, 200, 120, 255);  // 季节关键帧默认：绿色（与 TrackType.SEASON 颜色一致）
                } else {
                    kfCol = TimelineColors.COLOR_KEYFRAME;
                }
            }
            if (isTrackLocked) {
                kfCol = TimelineColors.grayscale(kfCol);
            }

            // ⚠️ 标记已移至时间标尺渲染，不再在轨道上渲染
            {
                // ✅ 像素级对齐：不要用粗线 addLine（容易出现视觉偏移）
                // 改为明确宽度的填充矩形：1px 主线 + 3px 阴影，中心严格对齐 kxAligned。
                float lineBottom = y + TimelineRenderer.TRACK_HEIGHT;
                drawList.addRectFilled(kxAligned - 1.5f, y, kxAligned + 1.5f, lineBottom, TimelineColors.rgba(0, 0, 0, 80));
                drawList.addRectFilled(kxAligned - 0.5f, y, kxAligned + 0.5f, lineBottom, kfCol);
            }

            // 绘制关键帧形状（根据 KeyType）
            // 增大关键帧尺寸
            float keyframeSize = TimelineClipRenderer.KEYFRAME_RADIUS * 1.5f;
            if (isSelected) {
                // 选中时稍微放大
                keyframeSize *= 1.2f;
            }
            
            // 绘制选中外圈
            if (isSelected) {
                drawList.addCircle(kxAligned, centerY, keyframeSize + 3.0f, TimelineColors.COLOR_KEYFRAME_SELECTED_RING, 0, 2.5f);
            }
            
            // 根据关键帧类型绘制不同形状
            if (keyType != null) {
                // CameraKeyframe：根据 KeyType 绘制不同形状
                drawKeyframeShape(drawList, kxAligned, centerY, keyframeSize, kfCol, keyType, isSelected);
            } else if (isTimeKeyframe) {
                // ⭐ 时间关键帧：使用填充圆形（橙色，与时间轨道颜色一致）
                if (isSelected) {
                    // 选中时绘制空心圆 + 外圈
                    drawList.addCircle(kxAligned, centerY, keyframeSize + 1.5f, TimelineColors.rgba(0, 0, 0, 180), 0, 1.5f); // 描边
                    drawList.addCircle(kxAligned, centerY, keyframeSize, kfCol, 0, 2.0f); // 空心
                } else {
                    // 默认：填充圆形（橙色）
                    drawList.addCircleFilled(kxAligned, centerY, keyframeSize + 1.5f, TimelineColors.rgba(0, 0, 0, 180)); // 描边
                    drawList.addCircleFilled(kxAligned, centerY, keyframeSize, kfCol); // 填充
                }
            } else if (isSeasonKeyframe) {
                // ⭐ v1.0：季节关键帧：使用填充圆形（绿色，与季节轨道颜色一致）
                if (isSelected) {
                    // 选中时绘制空心圆 + 外圈
                    drawList.addCircle(kxAligned, centerY, keyframeSize + 1.5f, TimelineColors.rgba(0, 0, 0, 180), 0, 1.5f); // 描边
                    drawList.addCircle(kxAligned, centerY, keyframeSize, kfCol, 0, 2.0f); // 空心
                } else {
                    // 默认：填充圆形（绿色）
                    drawList.addCircleFilled(kxAligned, centerY, keyframeSize + 1.5f, TimelineColors.rgba(0, 0, 0, 180)); // 描边
                    drawList.addCircleFilled(kxAligned, centerY, keyframeSize, kfCol); // 填充
                }
            } else {
                // 默认圆形（其他类型的自动化关键帧，如 WeatherKeyframe）
                if (isSelected) {
                    // 选中时绘制空心
                    drawList.addCircle(kxAligned, centerY, keyframeSize + 1.5f, TimelineColors.rgba(0, 0, 0, 180), 0, 1.5f); // 描边
                    drawList.addCircle(kxAligned, centerY, keyframeSize, kfCol, 0, 2.0f); // 空心
                } else {
                    drawList.addCircleFilled(kxAligned, centerY, keyframeSize + 1.5f, TimelineColors.rgba(0, 0, 0, 180)); // 描边
                    drawList.addCircleFilled(kxAligned, centerY, keyframeSize, kfCol); // 填充
                }
            }
        }
    }

    /**
     * 将 X 坐标对齐到像素中心（+0.5），避免线条/形状在亚像素时出现“看起来偏左/偏右”的错觉。
     */
    private static float snapToPixelCenter(float x) {
        return (float) Math.floor(x) + 0.5f;
    }

    /**
     * 根据 KeyType 绘制关键帧形状
     * 
     * @param drawList ImDrawList 实例
     * @param x 中心 X 坐标
     * @param y 中心 Y 坐标
     * @param size 形状大小（半径或边长的一半）
     * @param color 填充颜色
     * @param keyType 关键帧类型
     * @param isSelected 是否被选中（选中时绘制空心）
     */
    private void drawKeyframeShape(ImDrawList drawList, float x, float y, float size, int color, CameraKeyframe.KeyType keyType, boolean isSelected) {
        int outlineColor = TimelineColors.rgba(0, 0, 0, 180);
        float outlineWidth = isSelected ? 2.0f : 1.5f;
        float shapeWidth = isSelected ? 2.0f : 1.0f; // 选中时线条更粗
        
        switch (keyType) {
            case STANDARD -> {
                // 菱形（Diamond）：4个顶点
                float[] diamondX = {x, x + size, x, x - size};
                float[] diamondY = {y - size, y, y + size, y};
                // 绘制描边
                for (int i = 0; i < 4; i++) {
                    int next = (i + 1) % 4;
                    drawList.addLine(diamondX[i], diamondY[i], diamondX[next], diamondY[next], outlineColor, outlineWidth);
                }
                if (isSelected) {
                    // 选中时绘制空心（只绘制轮廓）
                    for (int i = 0; i < 4; i++) {
                        int next = (i + 1) % 4;
                        drawList.addLine(diamondX[i], diamondY[i], diamondX[next], diamondY[next], color, shapeWidth);
                    }
                } else {
                    // 绘制填充（使用两个三角形）
                    drawList.addTriangleFilled(x, y - size, x + size, y, x, y + size, color);
                    drawList.addTriangleFilled(x, y - size, x - size, y, x, y + size, color);
                }
            }
            case CORNER -> {
                // 三角形（Triangle）：向上指向
                if (isSelected) {
                    // 选中时绘制空心
                    drawList.addTriangle(x, y - size, x - size, y + size, x + size, y + size, outlineColor, outlineWidth);
                    drawList.addTriangle(x, y - size, x - size, y + size, x + size, y + size, color, shapeWidth);
                } else {
                    drawList.addTriangleFilled(x, y - size, x - size, y + size, x + size, y + size, color);
                    // 绘制描边
                    drawList.addTriangle(x, y - size, x - size, y + size, x + size, y + size, outlineColor, outlineWidth);
                }
            }
            case HOLD -> {
                // 方形（Square）
                float halfSize = size * 0.8f; // 稍微小一点，看起来更协调
                if (isSelected) {
                    // 选中时绘制空心
                    drawList.addRect(x - halfSize, y - halfSize, x + halfSize, y + halfSize, outlineColor, 0.0f, 0, outlineWidth);
                    drawList.addRect(x - halfSize, y - halfSize, x + halfSize, y + halfSize, color, 0.0f, 0, shapeWidth);
                } else {
                    drawList.addRectFilled(x - halfSize, y - halfSize, x + halfSize, y + halfSize, color);
                    drawList.addRect(x - halfSize, y - halfSize, x + halfSize, y + halfSize, outlineColor, 0.0f, 0, outlineWidth);
                }
            }
            case SMOOTH -> {
                // 圆形（Circle）
                if (isSelected) {
                    // 选中时绘制空心
                    drawList.addCircle(x, y, size + outlineWidth, outlineColor, 0, outlineWidth);
                    drawList.addCircle(x, y, size, color, 0, shapeWidth);
                } else {
                    drawList.addCircleFilled(x, y, size + outlineWidth, outlineColor); // 描边
                    drawList.addCircleFilled(x, y, size, color); // 填充
                }
            }
            case MANUAL_BEZIER -> {
                // 六边形（Hexagon）：6个顶点
                int numPoints = 6;
                float[] hexX = new float[numPoints];
                float[] hexY = new float[numPoints];
                for (int i = 0; i < numPoints; i++) {
                    float angle = (float) (Math.PI / 3.0 * i - Math.PI / 2.0); // 从顶部开始
                    hexX[i] = x + size * (float) Math.cos(angle);
                    hexY[i] = y + size * (float) Math.sin(angle);
                }
                // 绘制描边
                for (int i = 0; i < numPoints; i++) {
                    int next = (i + 1) % numPoints;
                    drawList.addLine(hexX[i], hexY[i], hexX[next], hexY[next], outlineColor, outlineWidth);
                }
                if (isSelected) {
                    // 选中时绘制空心（只绘制轮廓）
                    for (int i = 0; i < numPoints; i++) {
                        int next = (i + 1) % numPoints;
                        drawList.addLine(hexX[i], hexY[i], hexX[next], hexY[next], color, shapeWidth);
                    }
                } else {
                    // 绘制填充（使用多个三角形，从中心点）
                    for (int i = 0; i < numPoints; i++) {
                        int next = (i + 1) % numPoints;
                        drawList.addTriangleFilled(x, y, hexX[i], hexY[i], hexX[next], hexY[next], color);
                    }
                }
            }
        }
    }

    /**
     * 渲染播放头（委托给 TimelinePlayheadRenderer）
     */
    public void renderPlayhead(ImDrawList drawList, float contentX, float contentY,
                               float contentW, float contentH) {
        playheadRenderer.renderPlayhead(drawList, contentX, contentY, contentW, contentH);
    }

    /**
     * 渲染拖放目标高亮
     */
    public void renderDropHighlight(ImDrawList drawList, float contentX,
                                    float y, float contentW) {
        drawList.addRectFilled(contentX, y, contentX + contentW, y + TRACK_HEIGHT,
                TimelineColors.COLOR_DROP_HIGHLIGHT);
    }

    /**
     * 渲染吸附参考线（拖动时显示）
     */
    public void renderSnapGuide(ImDrawList drawList, float contentX,
                                float contentY, float contentW, float contentH) {
        if (dragStateQuery == null || !dragStateQuery.isSnapGuideActive()) {
            return;
        }

        float time = dragStateQuery.getSnapGuideTime();
        if (time < 0f) {
            return;
        }

        float x = timeToX(time, contentX);
        if (x < contentX - 2f || x > contentX + contentW + 2f) {
            return;
        }

        int color;
        if (dragStateQuery.isSnapGuideToClip()) {
            color = TimelineColors.rgba(100, 220, 255, 200);
        } else if (dragStateQuery.isSnapGuideToKeyframe()) {
            color = TimelineColors.COLOR_KEYFRAME_SELECTED;
        } else if (dragStateQuery.isSnapGuideToGrid()) {
            color = TimelineColors.rgba(200, 200, 200, 160);
        } else {
            color = TimelineColors.rgba(255, 255, 255, 160);
        }

        float xAligned = (float) Math.floor(x) + 0.5f;
        float y1 = contentY;
        float y2 = contentY + contentH;
        drawList.addRectFilled(xAligned - 1.5f, y1, xAligned + 1.5f, y2, TimelineColors.rgba(0, 0, 0, 80));
        drawList.addRectFilled(xAligned - 0.5f, y1, xAligned + 0.5f, y2, color);
    }

    public List<TimelineTrackControlHit.Hit> getTrackControlHitAreas() {
        return trackControlHit.getTrackControlHitAreas();
    }

    /**
     * 屏幕像素 X → 时间秒数（带 contentX 参数）
     * 
     * @param screenX 屏幕 X 坐标
     * @param contentX 轨道内容区域的屏幕 X 起点（== winX + leftLabelWidth）
     */
    public float xToTime(float screenX, float contentX) {
        float scrollX = viewportState != null ? viewportState.getScrollX() : 0f;
        float pps = viewportState != null ? viewportState.getPixelsPerSecond() : 100f;
        if (pps <= 0.0001f) return 0f;
        return (screenX - contentX + scrollX) / pps;
    }

    /**
     * 时间 → 像素坐标（带 contentX 参数）
     * 
     * @param time 时间值（秒）
     * @param contentX 轨道内容区域的屏幕 X 起点
     */
    public float timeToX(float time, float contentX) {
        float scrollX = viewportState != null ? viewportState.getScrollX() : 0f;
        float pps = viewportState != null ? viewportState.getPixelsPerSecond() : 100f;
        return contentX + (time * pps) - scrollX;
    }

    /**
     * Y 像素坐标 → 轨道索引（带 scrollY 参数）
     * 
     * @param yLocal 相对于轨道区域顶部的局部 Y
     * @param scrollY 垂直滚动
     */
    public int yToTrackIndex(float yLocal, float scrollY) {
        // ★ 关键修复：对于第一行轨道，即使yLocal非常接近0（可能是浮点精度问题），也应该返回索引0
        // 添加一个小容差来处理边界情况，确保第一行轨道能被正确检测到
        if (yLocal < 0) {
            // 如果yLocal只是稍微小于0（可能是浮点精度问题），且scrollY也是0或很小，可能是第一行轨道
            if (yLocal > -0.5f && scrollY <= 0.5f) {
                yLocal = 0f; // 修正为0，确保第一行轨道能被检测到
            } else {
                return -1;
            }
        }
        float rowHeight = TRACK_HEIGHT + TRACK_GAP;
        float relativeY = yLocal + scrollY;
        if (relativeY < 0) {
            // 同样的容差处理
            if (relativeY > -0.5f) {
                relativeY = 0f;
            } else {
                return -1;
            }
        }
        int index = math.headerAtContentY(relativeY);
        int trackCount = model.getTrackCount();
        return (index >= 0 && index < trackCount) ? index : -1;
    }

    /**
     * 获取渲染数学工具（用于高级操作）
     * 
     * @return TimelineRenderMath 实例
     */
    public TimelineRenderMath getMath() {
        return math;
    }


    // ===================== Getter / Setter =====================
    
    public static float getTrackHeight() { return TRACK_HEIGHT; }
    public static float getTrackGap() { return TRACK_GAP; }
    public static float getRulerHeight() { return rulerHeight(); }
    public static float getHeaderHeight() { return rulerHeight() + RULER_BOTTOM_PADDING; }
    public static float getLeftLabelWidth() {
        return leftLabelWidth;
    }
    public static float getKeyframeHitRadius() { return KEYFRAME_HIT_RADIUS; }

    // ========== TrackHeader 边界查询 ==========
    // ★ v9.0 重构：Rect 和 Circle 已迁移到 TimelineRenderHitTest，这里保留作为类型别名以保持向后兼容
    // 注意：为了保持向后兼容，保留 TimelineRenderer.Rect 和 TimelineRenderer.Circle 作为类型别名
    // 实际实现已经委托给 TimelineRenderHitTest

    /**
     * 轨道头部边界矩形（用于命中检测）
     * 
     * <p>★ v9.0 重构：此类型已迁移到 TimelineRenderHitTest，保留此别名以保持向后兼容。
     * 使用 TimelineRenderHitTest.Rect 作为实际类型，这里只是类型别名。
     */
    public static class Rect {
        public final float x1, y1, x2, y2;
        
        public Rect(float x1, float y1, float x2, float y2) {
            this.x1 = x1;
            this.y1 = y1;
            this.x2 = x2;
            this.y2 = y2;
        }
        
        public boolean contains(float x, float y) {
            return x >= x1 && x <= x2 && y >= y1 && y <= y2;
        }
        
        // 与 TimelineRenderHitTest.Rect 互转
        public static Rect from(TimelineRenderHitTest.Rect rect) {
            return new Rect(rect.x1(), rect.y1(), rect.x2(), rect.y2());
        }

    }

    /**
     * 获取指定轨道的头部边界矩形（完整版本，指定参数）
     * 
     * <p>★ v9.0 重构：委托给 TimelineRenderHitTest
     * 
     * @param trackIndex 轨道索引
     * @param contentX 轨道内容区域的屏幕 X 起点（== winX + leftLabelWidth）
     * @param trackAreaTop 轨道区域顶部 Y 坐标
     * @param scrollY 垂直滚动偏移
     * @return 轨道头部边界矩形
     */
    public Rect getTrackHeaderBounds(int trackIndex, float contentX, float trackAreaTop, float scrollY) {
        if (renderHitTest != null) {
            TimelineRenderHitTest.Rect rect = renderHitTest.getTrackHeaderBounds(
                trackIndex, contentX, trackAreaTop, scrollY, dividerHandler.getLeftLabelWidth());
            return Rect.from(rect);
        }
        
        // 回退到旧实现（向后兼容）
        if (trackIndex < 0 || trackIndex >= model.getTrackCount()) {
            return new Rect(0, 0, 0, 0);
        }

        float x1 = contentX - dividerHandler.getLeftLabelWidth();
        float y1 = trackAreaTop + math.trackContentY(trackIndex) - scrollY;
        float y2 = y1 + math.trackHeaderHeight(trackIndex);

        return new Rect(x1, y1, contentX, y2);
    }

    /**
     * 容器片段自由二维拖拽期间，在原始轨道原位置绘制淡化虚影。
     */
    private void renderContainerDragOriginGhost(ImDrawList drawList, TimelineClip clip,
                                                float contentX, float y, float trackH, float contentW) {
        float x1 = math.timeToX(clip.getStartTime());
        float x2 = math.timeToX(clip.getEndTime());
        float maxX = contentX + contentW;
        if (x2 < contentX || x1 > maxX) return;
        float clampedX1 = Math.max(contentX, x1);
        float clampedX2 = Math.min(maxX, x2);
        float clipTop = y + 2.0f;
        float clipBottom = y + trackH - 2.0f;
        drawList.addRectFilled(clampedX1, clipTop, clampedX2, clipBottom, TimelineColors.rgba(160, 160, 160, 45), 0.0f, 0);
        drawList.addRect(clampedX1, clipTop, clampedX2, clipBottom, TimelineColors.rgba(200, 200, 200, 110), 0.0f, 0, 1.0f);
    }

    /**
     * 容器片段自由二维拖拽期间，在候选目标轨道与候选时间位置绘制实时预览（冲突时标红）。
     */
    private void renderContainerDragPreview(ImDrawList drawList,
                                            com.director.ui.timeline.interaction.TimelineClipDragHandler.ContainerDragPreview preview,
                                            float contentX, float y, float trackH, float contentW) {
        float x1 = math.timeToX(preview.candidateStart());
        float x2 = math.timeToX(preview.candidateEnd());
        float maxX = contentX + contentW;
        if (x2 < contentX || x1 > maxX) return;
        float clampedX1 = Math.max(contentX, x1);
        float clampedX2 = Math.min(maxX, x2);
        float clipTop = y + 2.0f;
        float clipBottom = y + trackH - 2.0f;

        int fillColor;
        int borderColor;
        if (preview.valid()) {
            int base = preview.clip().getColor();
            fillColor = (base & 0x00FFFFFF) | (210 << 24);
            borderColor = TimelineColors.COLOR_KEYFRAME_SELECTED;
        } else {
            fillColor = TimelineColors.rgba(220, 48, 48, 175);
            borderColor = TimelineColors.rgba(255, 90, 90, 255);
        }

        drawList.addRectFilled(clampedX1, clipTop, clampedX2, clipBottom, fillColor, 0.0f, 0);
        drawList.addRect(clampedX1, clipTop, clampedX2, clipBottom, borderColor, 0.0f, 0, 2.0f);

        String label = preview.valid()
                ? preview.clip().getLabel()
                : preview.clip().getLabel() + " [冲突]";
        float textWidth = ImGui.calcTextSize(label).x;
        float clipWidth = clampedX2 - clampedX1;
        if (clipWidth > textWidth + 10.0f) {
            float textX = clampedX1 + Math.max(6.0f, (clipWidth - textWidth) * 0.5f);
            if (textX + textWidth <= maxX && textX >= contentX) {
                float textY = (clipTop + clipBottom) * 0.5f - 7.0f;
                drawList.addText(textX, textY, TimelineColors.COLOR_TEXT_LIGHT, label);
            }
        }
    }

}
