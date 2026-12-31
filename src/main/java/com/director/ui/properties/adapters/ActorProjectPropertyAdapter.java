package com.director.ui.properties.adapters;

import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.actor.animation.AnimationData;
import com.director.actor.animation.asset.AnimationAsset;
import com.director.timeline.model.TimelineClip;

import com.director.core.DirectorServices;
import com.director.actor.Actor;
import com.director.actor.ActorGroup;
import com.director.actor.ActorRef;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.actor.ActorType;
import com.director.actor.action.ActorActionType;
import com.director.ui.timeline.interaction.ActionBrushState;
import com.director.actor.skin.ActorSkinStorage;
import com.director.actor.skin.ActorSkinTextureManager;
import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.query.ActorUsageQuery;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.actor.group.ActorGroupTimelineCommandService;
import com.director.ui.actor.model.BbModelAssetEditing;
import com.director.ui.actor.model.CustomModelCuboidPropertyUI;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.entity.ActorTrack;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import imgui.ImGui;
import imgui.flag.ImGuiInputTextFlags;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import imgui.type.ImString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * ActorProjectPropertyAdapter v1.0
 *
 * <p>Project-level 属性面板：管理项目中的所有 Actor（演员）
 *
 * <p>职责边界：
 * <ul>
 *   <li>✅ 显示 Actor 列表</li>
 *   <li>✅ 新建 Actor</li>
 *   <li>✅ 删除 Actor</li>
 *   <li>✅ 编辑 Actor 的基础属性（name / type）</li>
 *   <li>✅ 将 Actor 设为 Selection</li>
 *   <li>❌ 不编辑 Transform / LookAt / Animation（这些在 Clip 面板）</li>
 *   <li>❌ 不操作 Timeline 播放</li>
 *   <li>❌ 不直接创建 Clip（SpawnClip 已在创建 Actor 时由上层处理）</li>
 * </ul>
 *
 * <p>设计原则：
 * <ul>
 *   <li>Actor 是 Project 级资产，生命周期 > Timeline</li>
 *   <li>不污染 Track / Clip 编辑逻辑</li>
 *   <li>不与 Gizmo 强耦合</li>
 * </ul>
 *
 * @author Director Team
 * @version 1.0
 */
public class ActorProjectPropertyAdapter implements IPropertyAdapter<Object> {
    private java.util.UUID incompatibleTypeActor;
    private String incompatibleTypeDetail = "";
    
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorProjectPropertyAdapter.class);
    
    // UI state
    private UUID selectedActorId;
    private UUID nameDraftActorId;
    private String nameDraftSource;
    private ActorType actorTypeFilter;
    private final ImString actorSearch = new ImString("", 256);
    
    // Create popup state
    private String createError = "";
    private final ImString newActorName = new ImString("Actor", 256);
    private ActorType newActorType = ActorType.VILLAGER;
    private final ImString newGroupName = new ImString("Group", 256);
    
    // Edit state
    private final ImString editingActorName = new ImString("", 256);
    private final ImString bbModelRigId = new ImString("", 256);
    private final ImString bbModelModelId = new ImString("", 256);
    private String bbModelImportMessage = "";
    private String skinStatusMessage = "";
    private final ImFloat groupActionDuration = new ImFloat(2.0f);
    private final ImFloat groupPresetDuration = new ImFloat(2.0f);
    private final imgui.type.ImBoolean groupPresetLoop = new imgui.type.ImBoolean(false);
    private String groupPresetId;
    private final imgui.type.ImBoolean groupRouteAtPlayhead = new imgui.type.ImBoolean(false);
    private final imgui.type.ImBoolean groupActionLoop = new imgui.type.ImBoolean(false);
    private final ImFloat groupActionIntensity = new ImFloat(1.0f);
    private final java.util.Map<ActorGroup, UUID> routeClips = new java.util.WeakHashMap<>();
    private final java.util.Map<ActorGroup, UUID> routeSources = new java.util.WeakHashMap<>();
    
    // Delete confirm state
    private UUID deletingActorId = null;
    private boolean deleteConfirmOpen = false;
    
    // =========================================================
    // IPropertyAdapter implementation
    // =========================================================
    
    @Override
    public Class<Object> getTargetType() {
        return Object.class;
    }

    @Override
    public int getPriority() { return 40; }
    
    @Override
    public boolean supports(Object obj) {
        // 支持两种情况：
        // 1. 特定标记对象 "ACTOR_PROJECT"（用于无选择时显示）
        // 2. Actor 对象（用于选中 Actor 时显示）
        if (obj == null) {
            return false; // null 由 PropertiesPanel 的 renderNoSelectionMessage 处理
        }
        if ("ACTOR_PROJECT".equals(obj)) {
            return true;
        }
        return obj instanceof Actor;
    }
    
    @Override
    public boolean renderProperties(Object obj) {
        ActorRegistry actorRegistry = ActorRegistryManager.getInstance();

        boolean modified = false;
        boolean projectView = "ACTOR_PROJECT".equals(obj);
        
        // 如果传入的是 Actor 对象，直接选中它
        if (obj instanceof Actor actor) {
            selectedActorId = actor.getActorId();
        }
        
        if (projectView) {
            selectedActorId = ActorSelectionHub.getSelectedActorId();
            var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
            boolean groupDisabled = timeline == null || timeline.isPlaying() || timeline.isScrubbing();

            // 顶部固定操作栏：将新建演员 / 新建组提到列表上方，并把教学提示收进 (?) Tooltip
            boolean addActor = ImGui.button(
                    ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ADD_ACTOR),
                    0, UITheme.Spacing.BUTTON_HEIGHT);
            ImGui.sameLine();
            ImGui.beginDisabled(groupDisabled);
            if (ImGui.button(
                    ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ADD_GROUP),
                    0, UITheme.Spacing.BUTTON_HEIGHT) && !groupDisabled) {
                createGroup(actorRegistry);
                modified = true;
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.textDisabled("(?)");
            if (ImGui.isItemHovered()) {
                ImGui.beginTooltip();
                ImGui.pushTextWrapPos(ImGui.getFontSize() * 22f);
                ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.browser.hint"));
                ImGui.popTextWrapPos();
                ImGui.endTooltip();
            }
            ImGui.separator();

            // Actor 列表
            modified |= renderActorList(actorRegistry);

            ImGui.spacing();
            modified |= renderGroupList(actorRegistry);

            // 创建 Actor 弹窗
            renderCreateActorDialog(addActor);
        }
        
        // 选中的 Actor 编辑器
        if (!projectView && selectedActorId != null) {
            modified = renderSelectedActorEditor(actorRegistry);
        }
        
        return modified;
    }
    
    @Override
    public String getAdapterName() {
        return ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ADAPTER_NAME);
    }
    
    // =========================================================
    // Actor list
    // =========================================================
    
    private boolean renderActorList(ActorRegistry actorRegistry) {
        // 使用 UITheme 的方式显示分隔符文本
        if (!Card.begin("actorProject1", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ACTOR_LIST))) { Card.end(); return false; }
        try {

            List<Actor> actors = actorRegistry.getAllActors();
            if (actors.isEmpty()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.NO_ACTORS));
                return false;
            }
        
            PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.actor.browser.search"));
            boolean hasQuery = !actorSearch.get().isEmpty();
            float clearBtnSize = UITheme.Spacing.BUTTON_HEIGHT;
            float spx = ImGui.getStyle().getItemSpacing().x;
            ImGui.setNextItemWidth(hasQuery ? Math.max(UITheme.scaled(40f), ImGui.getContentRegionAvailX() - clearBtnSize - spx) : -1f);
            ImGui.inputText("##actorSearch", actorSearch);
            if (hasQuery) {
                ImGui.sameLine();
                if (ImGui.button(com.director.ui.theme.Icons.CLOSE + "##clearActorSearch", clearBtnSize, clearBtnSize)) {
                    actorSearch.set("");
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.browser.clear_search"));
                }
            }
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.browser.type_filter"));
            if (ImGui.beginCombo("##actorTypeFilter", actorTypeFilter == null
                    ? ActorPropertyAdapterI18n.tr("gui.director.actor.browser.all_types")
                    : ActorPropertyAdapterI18n.actorTypeLabel(actorTypeFilter))) {
                if (ImGui.selectable(ActorPropertyAdapterI18n.tr("gui.director.actor.browser.all_types"), actorTypeFilter == null)) actorTypeFilter = null;
                for (var type : ActorType.values()) {
                    if (ImGui.selectable(ActorPropertyAdapterI18n.actorTypeLabel(type), type == actorTypeFilter)) actorTypeFilter = type;
                }
                ImGui.endCombo();
            }
            // Map actorId -> list of group names so grouped actors display a clear badge and are searchable by group
            java.util.Map<UUID, java.util.List<String>> actorGroups = new java.util.HashMap<>();
            for (ActorGroup group : actorRegistry.getAllGroups()) {
                if (group == null) continue;
                for (UUID memberId : group.getActorIds()) {
                    actorGroups.computeIfAbsent(memberId, k -> new java.util.ArrayList<>()).add(group.getName());
                }
            }

            String query = actorSearch.get().strip().toLowerCase(java.util.Locale.ROOT);
            var filtered = actors.stream().filter(actor -> actorTypeFilter == null || actor.getType() == actorTypeFilter)
                    .filter(actor -> {
                        var groups = actorGroups.get(actor.getActorId());
                        String groupSuffix = groups == null ? "" : " " + String.join(" ", groups);
                        return (actor.getName() + " (" + ActorPropertyAdapterI18n.actorTypeLabel(actor.getType()) + ")" + groupSuffix)
                                .toLowerCase(java.util.Locale.ROOT).contains(query);
                    }).toList();
            // Drag update is driven once per frame from DirectorScreen.render() so panel collapse/close never stalls drag.

            // Multi-selection quick action bar (scoped to currently visible filtered actors)
            multiSelectedActorIds.retainAll(actors.stream().map(Actor::getActorId).collect(java.util.stream.Collectors.toSet()));
            java.util.Set<UUID> visibleActorIds = filtered.stream().map(Actor::getActorId).collect(java.util.stream.Collectors.toSet());
            java.util.List<UUID> visibleSelectedActorIds = multiSelectedActorIds.stream()
                    .filter(visibleActorIds::contains)
                    .toList();
            if (visibleSelectedActorIds.size() >= 2) {
                ImGui.textColored(0.35f, 0.85f, 1.0f, 1.0f,
                        ActorPropertyAdapterI18n.tr("gui.director.actor.browser.multi_selected", visibleSelectedActorIds.size()));
                String blockReason = sceneEditBlockReason();
                ImGui.beginDisabled(blockReason != null);
                if (ImGui.smallButton(com.director.ui.theme.Icons.GROUP + " "
                        + ActorPropertyAdapterI18n.tr("gui.director.actor.browser.create_group_from_sel") + "##mkGrpFromSel")) {
                    var model = DirectorServices.get().containerTimeline().getTimelineModel();
                    if (model != null) {
                        var created = com.director.ui.actor.ActorProjectEditing.createGroup(
                                model, actorRegistry, "Group_" + (actorRegistry.getAllGroups().size() + 1));
                        com.director.ui.actor.ActorProjectEditing.addMembers(
                                model, actorRegistry, created, new java.util.ArrayList<>(visibleSelectedActorIds));
                        com.director.ui.properties.PropertyContextService.get().inspectActorObject(created);
                    }
                }
                ImGui.endDisabled();
                ImGui.sameLine();
                if (ImGui.smallButton(ActorPropertyAdapterI18n.tr("gui.director.actor.browser.clear_sel") + "##clrActorMultiSel")) {
                    multiSelectedActorIds.clear();
                }
            }

            if (filtered.isEmpty()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.browser.no_match"));
                return false;
            }
            // Adaptive capped height: fits content tightly up to max height (~320px), then scrolls.
            float rowH = ImGui.getFrameHeightWithSpacing();
            float maxListH = Math.clamp(ImGui.getContentRegionAvailY() * .6f, UITheme.scaled(100f), UITheme.scaled(320f));
            float desiredH = filtered.size() * rowH + ImGui.getStyle().getWindowPaddingY() * 2f + UITheme.scaled(4f);
            float listH = Math.min(maxListH, Math.max(rowH + UITheme.scaled(6f), desiredH));

            String placeBlocked = sceneEditBlockReason();
            float listOriginX = ImGui.getCursorScreenPosX();
            float listOriginY = ImGui.getCursorScreenPosY();
            ImGui.beginChild("##actorBrowserRows", 0, listH, true);
            try {
                float childMinX = ImGui.getWindowPosX();
                float childMinY = ImGui.getWindowPosY();
                float childMaxX = childMinX + ImGui.getWindowWidth();
                float childMaxY = childMinY + ImGui.getWindowHeight();
                boolean childHovered = ImGui.isWindowHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenBlockedByActiveItem);

                // Marquee box selection inside actor list (drag with Alt or on empty area of list)
                if (actorListMarqueeActive) {
                    if (ImGui.isMouseDown(imgui.flag.ImGuiMouseButton.Left)) {
                        actorListMarqueeCurX = ImGui.getMousePosX();
                        actorListMarqueeCurY = ImGui.getMousePosY();
                        float mx1 = Math.min(actorListMarqueeStartX, actorListMarqueeCurX);
                        float my1 = Math.min(actorListMarqueeStartY, actorListMarqueeCurY);
                        float mx2 = Math.max(actorListMarqueeStartX, actorListMarqueeCurX);
                        float my2 = Math.max(actorListMarqueeStartY, actorListMarqueeCurY);
                        ImGui.getForegroundDrawList().addRectFilled(mx1, my1, mx2, my2,
                                imgui.ImColor.rgba(80, 160, 255, 42), 2f);
                        ImGui.getForegroundDrawList().addRect(mx1, my1, mx2, my2,
                                imgui.ImColor.rgba(80, 160, 255, 200), 2f, 0, 1.5f);
                    } else {
                        actorListMarqueeActive = false;
                    }
                } else if (childHovered && ImGui.isMouseClicked(imgui.flag.ImGuiMouseButton.Left)
                        && (ImGui.getIO().getKeyAlt() || !ImGui.isAnyItemHovered())) {
                    actorListMarqueeActive = true;
                    actorListMarqueeStartX = ImGui.getMousePosX();
                    actorListMarqueeStartY = ImGui.getMousePosY();
                    actorListMarqueeCurX = actorListMarqueeStartX;
                    actorListMarqueeCurY = actorListMarqueeStartY;
                    if (!ImGui.getIO().getKeyCtrl()) {
                        multiSelectedActorIds.clear();
                    }
                }

                float marqueeTop = Math.min(actorListMarqueeStartY, actorListMarqueeCurY);
                float marqueeBot = Math.max(actorListMarqueeStartY, actorListMarqueeCurY);
                boolean marqueeSelecting = actorListMarqueeActive
                        && Math.hypot(actorListMarqueeCurX - actorListMarqueeStartX, actorListMarqueeCurY - actorListMarqueeStartY) >= 5f;
                if (marqueeSelecting && !ImGui.getIO().getKeyCtrl()) {
                    multiSelectedActorIds.clear();
                }

                float padX = ImGui.getStyle().getFramePaddingX() * 2f;
                float spX = ImGui.getStyle().getItemSpacingX();
                float actionsWidth = (ImGui.calcTextSize(com.director.ui.theme.Icons.PIN).x + padX)
                        + (ImGui.calcTextSize(com.director.ui.theme.Icons.COPY).x + padX)
                        + (ImGui.calcTextSize(com.director.ui.theme.Icons.DELETE).x + padX)
                        + spX * 3f + UITheme.scaled(6f);

                imgui.ImGuiListClipper.forEach(filtered.size(), new imgui.callback.ImListClipperCallback() {
                    @Override public void accept(int index) {
                        Actor actor = filtered.get(index);
                        UUID actorId = actor.getActorId();
                        var memberGroups = actorGroups.get(actorId);
                        String groupTag = "";
                        if (memberGroups != null && !memberGroups.isEmpty()) {
                            String first = memberGroups.getFirst();
                            groupTag = memberGroups.size() == 1
                                    ? " [" + first + "]"
                                    : " [" + first + " +" + (memberGroups.size() - 1) + "]";
                        }
                        String label = actor.getName() + " (" + ActorPropertyAdapterI18n.actorTypeLabel(actor.getType()) + ")" + groupTag;
                        ImGui.pushID(actorId.toString());
                        float rowWidth = Math.max(30, ImGui.getContentRegionAvailX() - actionsWidth);
                        float rowMinX = ImGui.getCursorScreenPosX();
                        float rowMinY = ImGui.getCursorScreenPosY();
                        if (marqueeSelecting && rowMinY + rowH >= marqueeTop && rowMinY <= marqueeBot) {
                            multiSelectedActorIds.add(actorId);
                        }
                        boolean isSelected = actorId.equals(selectedActorId) || multiSelectedActorIds.contains(actorId);
                        if (ImGui.selectable(label + "###actorRow", isSelected, 0, rowWidth, 0)) {
                            if (ImGui.getIO().getKeyCtrl()) {
                                if (!multiSelectedActorIds.add(actorId)) {
                                    multiSelectedActorIds.remove(actorId);
                                }
                                lastClickedActorId = actorId;
                            } else if (ImGui.getIO().getKeyShift() && lastClickedActorId != null) {
                                int anchorIdx = -1;
                                for (int k = 0; k < filtered.size(); k++) {
                                    if (lastClickedActorId.equals(filtered.get(k).getActorId())) {
                                        anchorIdx = k;
                                        break;
                                    }
                                }
                                if (anchorIdx >= 0) {
                                    int a = Math.min(anchorIdx, index);
                                    int b = Math.max(anchorIdx, index);
                                    for (int k = a; k <= b; k++) {
                                        multiSelectedActorIds.add(filtered.get(k).getActorId());
                                    }
                                } else {
                                    multiSelectedActorIds.add(actorId);
                                    lastClickedActorId = actorId;
                                }
                            } else {
                                multiSelectedActorIds.clear();
                                multiSelectedActorIds.add(actorId);
                                lastClickedActorId = actorId;
                                selectActor(actor);
                            }
                        }
                        // Drag selected actor(s) directly from list into Minecraft 3D world (visible filtered selection only)
                        if (placeBlocked == null && !actorListMarqueeActive
                                && ImGui.isItemActive() && ImGui.isMouseDragging(imgui.flag.ImGuiMouseButton.Left, 8f)
                                && !com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().isDragging()) {
                            java.util.List<UUID> toPlace = visibleSelectedActorIds.contains(actorId) && !visibleSelectedActorIds.isEmpty()
                                    ? new java.util.ArrayList<>(visibleSelectedActorIds)
                                    : java.util.List.of(actorId);
                            com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().beginDrag(toPlace);
                        }
                        if (memberGroups != null && !memberGroups.isEmpty()) {
                            float rowMaxY = ImGui.getItemRectMaxY();
                            ImGui.getWindowDrawList().addRectFilled(rowMinX - 3f, rowMinY, rowMinX, rowMaxY,
                                    imgui.ImColor.rgba(56, 189, 248, 255));
                            if (ImGui.isItemHovered()) {
                                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(
                                        "gui.director.actor.browser.in_group_tip", String.join(", ", memberGroups)));
                            }
                        }
                        if (ImGui.beginPopupContextItem("ActorContextMenu")) {
                            try {
                                if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.EDIT))) editActor(actor);
                                ImGui.beginDisabled(placeBlocked != null);
                                try {
                                    if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.ADD_APPEARANCE))) ActorSelectionHub.beginPlace(actor);
                                    if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CLONE))) cloneActor(actor);
                                    if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DELETE))) {
                                        deletingActorId = actorId;
                                        deleteConfirmOpen = true;
                                    }
                                } finally {
                                    ImGui.endDisabled();
                                }
                            } finally {
                                ImGui.endPopup();
                            }
                        }
                        ImGui.sameLine();
                        ImGui.beginDisabled(placeBlocked != null);
                        if (ImGui.smallButton(com.director.ui.theme.Icons.PIN + "##placeRow")) {
                            ActorSelectionHub.beginPlace(actor);
                        }
                        ImGui.endDisabled();
                        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip(placeBlocked != null ? placeBlocked
                                    : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.PLACE_TOOLTIP));
                        }
                        ImGui.sameLine();
                        ImGui.beginDisabled(placeBlocked != null);
                        if (ImGui.smallButton(com.director.ui.theme.Icons.COPY + "##cloneRow")) {
                            cloneActor(actor);
                        }
                        ImGui.endDisabled();
                        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CLONE));
                        }
                        ImGui.sameLine();
                        ImGui.beginDisabled(placeBlocked != null);
                        if (ImGui.smallButton(com.director.ui.theme.Icons.DELETE + "##delRow")) {
                            deletingActorId = actorId;
                            deleteConfirmOpen = true;
                        }
                        ImGui.endDisabled();
                        if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                            ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DELETE));
                        }
                        ImGui.popID();
                    }
                });
            } finally { ImGui.endChild(); }
            return false;
        } finally {
            Card.end();
        }
    }

    private final java.util.LinkedHashSet<UUID> multiSelectedActorIds = new java.util.LinkedHashSet<>();
    private UUID lastClickedActorId = null;
    private boolean actorListMarqueeActive;
    private float actorListMarqueeStartX, actorListMarqueeStartY, actorListMarqueeCurX, actorListMarqueeCurY;

    private boolean renderGroupList(ActorRegistry actorRegistry) {
        if (!Card.begin("actorProject2", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ACTOR_GROUPS))) { Card.end(); return false; }
        try {
            List<ActorGroup> groups = actorRegistry.getAllGroups();
            if (groups.isEmpty()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.NO_GROUPS));
                return false;
            }
            String placeBlocked = sceneEditBlockReason();
            float rowH = ImGui.getFrameHeightWithSpacing();
            float maxH = UITheme.scaled(180f);
            float desiredH = groups.size() * rowH + ImGui.getStyle().getWindowPaddingY() * 2f + UITheme.scaled(4f);
            boolean useChild = desiredH > maxH;
            if (useChild) {
                ImGui.beginChild("##actorGroupBrowserRows", 0, maxH, true);
            }
            try {
                float padX = ImGui.getStyle().getFramePaddingX() * 2f;
                float spX = ImGui.getStyle().getItemSpacingX();
                float actionsWidth = (ImGui.calcTextSize(com.director.ui.theme.Icons.PIN).x + padX)
                        + (ImGui.calcTextSize(com.director.ui.theme.Icons.DELETE).x + padX)
                        + spX * 2f + UITheme.scaled(6f);
                for (ActorGroup group : groups) {
                    ImGui.pushID(group.getGroupId().toString());
                    String label = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_LABEL_FMT, group.getName(), group.size());
                    boolean selected = com.director.ui.properties.PropertyContextService.get().getActorInspection() == group;
                    float rowW = Math.max(30f, ImGui.getContentRegionAvailX() - actionsWidth);
                    if (ImGui.selectable(label + "##groupRow", selected, 0, rowW, 0)) {
                        ActorSelectionHub.cancelPlace();
                        com.director.ui.properties.PropertyContextService.get().inspectActorObject(group);
                    }
                    // Drag group row directly into Minecraft 3D world to place all members
                    if (placeBlocked == null && !group.getActorIds().isEmpty()
                            && ImGui.isItemActive() && ImGui.isMouseDragging(imgui.flag.ImGuiMouseButton.Left, 8f)
                            && !com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().isDragging()) {
                        com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().beginDrag(group.getActorIds());
                    }
                    ImGui.sameLine();
                    ImGui.beginDisabled(placeBlocked != null || group.size() == 0);
                    if (ImGui.smallButton(com.director.ui.theme.Icons.PIN + "##placeGrpRow")) {
                        com.director.ui.actor.group.ActorGroupTimelineCommandService.getInstance().placeGroupAtCamera(group);
                        com.director.ui.properties.PropertyContextService.get().inspectActorObject(group);
                    }
                    ImGui.endDisabled();
                    if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                        ImGui.setTooltip(placeBlocked != null ? placeBlocked
                                : ActorPropertyAdapterI18n.tr("gui.director.actor.browser.group_place_tip"));
                    }
                    ImGui.sameLine();
                    ImGui.beginDisabled(placeBlocked != null);
                    if (ImGui.smallButton(com.director.ui.theme.Icons.DELETE + "##delGrpRow")) {
                        com.director.ui.properties.PropertyContextService.get().inspectActorObject(group);
                        var tlModel = DirectorServices.get().containerTimeline().getTimelineModel();
                        var uiMgr = net.minecraft.client.MinecraftClient.getInstance() != null
                                && net.minecraft.client.MinecraftClient.getInstance().currentScreen instanceof com.director.ui.DirectorScreen ds
                                ? ds.getUIManager() : null;
                        var tlPanel = uiMgr != null ? uiMgr.getPanelRegistry().getPanel(com.director.ui.panels.TimelinePanel.class) : null;
                        if (tlPanel != null) {
                            tlPanel.requestGroupDeleteConfirmation(group.getGroupId());
                        } else if (tlModel != null) {
                            com.director.ui.actor.ActorProjectEditing.deleteGroup(tlModel, actorRegistry, group, () -> {});
                        }
                    }
                    ImGui.endDisabled();
                    if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                        ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.browser.group_delete_tip"));
                    }
                    ImGui.popID();
                }
            } finally {
                if (useChild) ImGui.endChild();
            }
            return false;
        } finally {
            Card.end();
        }
    }

    private record GroupResult(TimelineModel model, ActorGroup group, int count, java.util.List<TimelineClip> clips) {}
    private final java.util.Map<String, GroupResult> groupResults = new java.util.HashMap<>();

    private static java.util.Set<TimelineClip> clipSnapshot(TimelineModel model) {
        var result = new java.util.HashSet<TimelineClip>();
        if (model != null) for (var track : model.getAllTracks()) result.addAll(track.getClips());
        return result;
    }

    private void rememberGroupResult(String operation, ActorGroup group, int count, TimelineModel model,
            java.util.Set<TimelineClip> before) {
        var generated = clipSnapshot(model); generated.removeAll(before);
        groupResults.put(operation, new GroupResult(model, group, count, java.util.List.copyOf(generated)));
    }

    private void renderGroupResult(String operation, ActorGroup group) {
        var result = groupResults.get(operation);
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (result == null || result.model() != model || result.group() != group) return;
        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.group_result.completed", result.count()));
        var attached = result.clips().stream().filter(c -> c.getParentTrack() != null
                && model.getAllTracks().contains(c.getParentTrack()) && c.getParentTrack().getClips().contains(c)).toList();
        if (!attached.isEmpty()) {
            ImGui.pushID("result:" + operation);
            if (ImGui.smallButton(ActorPropertyAdapterI18n.tr("gui.director.actor.group_result.select"))) {
                model.clearSelection();
                attached.forEach(c -> model.selectItem(c, true));
            }
            ImGui.popID();
        }
    }

    public void renderGroupCommands(ActorGroup group) {
        var currentModel = DirectorServices.get().containerTimeline().getTimelineModel();
        groupResults.values().removeIf(r -> r.model() != currentModel || r.group() != group);
        // Natural staging workflow: whole-group timeline controls, unified group sub-clips hub, then detailed tools.
        renderGroupTimelineControls(currentModel, group);
        renderGroupSubClipHub(currentModel, group);
        renderGroupPlacement(group);
        renderGroupLeaderRelations(currentModel, group);
        renderGroupPropAuthoring(currentModel, group);
        renderGroupRouteAuthoring(group);
        renderGroupActionAuthoring(group);
        renderGroupPresetAuthoring(currentModel, group);
    }

    private UUID groupPathLibrarySelectedId;
    private com.director.ui.actor.group.ActorGroupSubClipService.GroupRouteMode groupPathMode =
            com.director.ui.actor.group.ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET;
    private final float[] groupPathDuration = {6.0f};
    private com.director.timeline.model.entity.EntityLookAtClip.TargetMode groupLookAtMode =
            com.director.timeline.model.entity.EntityLookAtClip.TargetMode.CAMERA;
    private UUID groupLookAtTargetActorId;
    private final float[] groupLookAtPoint = {0f, 64f, 0f};
    private final float[] groupLookAtDuration = {4.0f};

    private static String subClipTr(String key, Object... args) {
        return ActorPropertyAdapterI18n.tr("gui.director.actor.group_subclip." + key, args);
    }

    private void renderGroupSubClipHub(TimelineModel model, ActorGroup group) {
        if (!Card.begin("actorGroupSubClipHub_" + group.getGroupId(), subClipTr("title"), true)) {
            Card.end();
            return;
        }
        try {
            boolean busy = model == null || model.isPlaying() || model.isScrubbing()
                    || com.director.export.video.VideoExportManager.getInstance().isExporting();
            var subs = com.director.ui.actor.group.ActorGroupSubClipService.collectGroupSubClips(model, group);
            UUID selectedBatch = group.getGroupId().equals(
                    com.director.ui.timeline.render.ActorGroupTimelineFolders.getSelectedSubClipGroupId())
                    ? com.director.ui.timeline.render.ActorGroupTimelineFolders.getSelectedSubClipBatchId()
                    : null;

            if (subs.isEmpty()) {
                ImGui.textDisabled(subClipTr("empty"));
            } else {
                for (var sub : subs) {
                    boolean isSel = sub.batchId().equals(selectedBatch);
                    String kindLabel = switch (sub.kind()) {
                        case ROUTE -> subClipTr("kind.route");
                        case ACTION -> subClipTr("kind.action");
                        case LOOK_AT -> subClipTr("kind.look_at");
                        case PROP -> subClipTr("kind.prop");
                        case RELATION -> subClipTr("kind.relation");
                    };
                    String row = String.format("[%s] %s (%d · %.1f-%.1fs)##grpSub_%s",
                            kindLabel, sub.label(), sub.memberCount(), sub.startTime(), sub.endTime(), sub.batchId());
                    if (ImGui.selectable(row, isSel, 0, Math.max(UITheme.scaled(120f), ImGui.getContentRegionAvailX() - UITheme.scaled(32f)), 0f)) {
                        com.director.ui.timeline.render.ActorGroupTimelineFolders.selectGroupSubClip(
                                group.getGroupId(), sub.batchId());
                        selectedBatch = sub.batchId();
                    }
                    ImGui.sameLine();
                    ImGui.beginDisabled(busy || sub.hasLockedTrack());
                    if (ImGui.smallButton(com.director.ui.theme.Icons.DELETE + "##delGrpSub_" + sub.batchId())) {
                        if (com.director.ui.actor.group.ActorGroupSubClipService.deleteGroupSubClip(model, sub)) {
                            if (isSel) {
                                com.director.ui.timeline.render.ActorGroupTimelineFolders.clearSelectedGroupSubClip();
                                selectedBatch = null;
                            }
                        }
                        ImGui.endDisabled();
                        break;
                    }
                    ImGui.endDisabled();
                }

                // Inline inspector for currently selected group sub-clip
                if (selectedBatch != null) {
                    var selOpt = com.director.ui.actor.group.ActorGroupSubClipService.findSubClip(model, group, selectedBatch);
                    if (selOpt.isPresent()) {
                        var sub = selOpt.get();
                        ImGui.separator();
                        ImGui.textWrapped(subClipTr("selected_header", sub.label(), sub.memberCount(), sub.startTime(), sub.endTime()));
                        if (sub.hasLockedTrack()) {
                            com.director.ui.feedback.InlineNotice.draw(
                                    com.director.ui.feedback.InlineNotice.Level.WARNING, subClipTr("locked_hint"));
                        }
                        ImGui.beginDisabled(busy || sub.hasLockedTrack());
                        if (ImGui.smallButton("-0.5s##subShiftL")) {
                            com.director.ui.actor.group.ActorGroupSubClipService.shiftGroupSubClip(model, sub, -0.5f);
                        }
                        ImGui.sameLine();
                        if (ImGui.smallButton("+0.5s##subShiftR")) {
                            com.director.ui.actor.group.ActorGroupSubClipService.shiftGroupSubClip(model, sub, 0.5f);
                        }
                        ImGui.sameLine();
                        if (ImGui.smallButton("-0.5s " + subClipTr("duration") + "##subDurM")) {
                            com.director.ui.actor.group.ActorGroupSubClipService.resizeGroupSubClip(model, sub, 0f, -0.5f);
                        }
                        ImGui.sameLine();
                        if (ImGui.smallButton("+0.5s " + subClipTr("duration") + "##subDurP")) {
                            com.director.ui.actor.group.ActorGroupSubClipService.resizeGroupSubClip(model, sub, 0f, 0.5f);
                        }
                        if (sub.kind() == com.director.ui.actor.group.ActorGroupSubClipService.SubClipKind.LOOK_AT) {
                            if (ImGui.button(subClipTr("update_lookat") + "##updGrpLookAt", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                                com.director.ui.actor.group.ActorGroupSubClipService.updateGroupLookAtTarget(
                                        model, sub, groupLookAtMode,
                                        new org.joml.Vector3f(groupLookAtPoint[0], groupLookAtPoint[1], groupLookAtPoint[2]),
                                        groupLookAtTargetActorId);
                            }
                        }
                        ImGui.endDisabled();
                    }
                }
            }

            ImGui.separator();
            // Direct Path Library -> Group Path authoring
            if (ImGui.treeNode(subClipTr("add_path") + "##grpAddPathTree")) {
                var paths = com.director.actor.path.ActorPathLibraryManager.getInstance().getAll();
                if (paths.isEmpty()) {
                    ImGui.textDisabled(subClipTr("no_paths"));
                } else {
                    var selectedPath = groupPathLibrarySelectedId == null ? paths.getFirst()
                            : paths.stream().filter(p -> p.getId().equals(groupPathLibrarySelectedId)).findFirst().orElse(paths.getFirst());
                    groupPathLibrarySelectedId = selectedPath.getId();
                    PropertyRow.field(subClipTr("path_select"));
                    if (ImGui.beginCombo("##grpPathLibCombo", selectedPath.getName())) {
                        for (var p : paths) {
                            if (ImGui.selectable(p.getName() + "##grpPathOpt_" + p.getId(), p.getId().equals(groupPathLibrarySelectedId))) {
                                groupPathLibrarySelectedId = p.getId();
                                selectedPath = p;
                            }
                        }
                        ImGui.endCombo();
                    }
                    PropertyRow.field(subClipTr("route_mode"));
                    String modeLabel = groupPathMode == com.director.ui.actor.group.ActorGroupSubClipService.GroupRouteMode.LEADER_FOLLOW
                            ? subClipTr("route_mode.leader") : subClipTr("route_mode.formation");
                    if (ImGui.beginCombo("##grpPathModeCombo", modeLabel)) {
                        if (ImGui.selectable(subClipTr("route_mode.formation"),
                                groupPathMode == com.director.ui.actor.group.ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET)) {
                            groupPathMode = com.director.ui.actor.group.ActorGroupSubClipService.GroupRouteMode.FORMATION_OFFSET;
                        }
                        if (ImGui.selectable(subClipTr("route_mode.leader"),
                                groupPathMode == com.director.ui.actor.group.ActorGroupSubClipService.GroupRouteMode.LEADER_FOLLOW)) {
                            groupPathMode = com.director.ui.actor.group.ActorGroupSubClipService.GroupRouteMode.LEADER_FOLLOW;
                        }
                        ImGui.endCombo();
                    }
                    PropertyRow.field(subClipTr("duration"));
                    ImGui.sliderFloat("##grpPathDur", groupPathDuration, 0.5f, 60.0f, "%.1fs");
                    ImGui.beginDisabled(busy);
                    if (ImGui.button(subClipTr("apply_path") + "##applyGrpPathBtn", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        float startT = model == null ? 0f : Math.max(0f, model.getCurrentTime());
                        UUID created = com.director.ui.actor.group.ActorGroupSubClipService.applyGroupPath(
                                model, group, groupPathLibrarySelectedId, startT, groupPathDuration[0], groupPathMode);
                        if (created != null) {
                            com.director.ui.timeline.render.ActorGroupTimelineFolders.selectGroupSubClip(
                                    group.getGroupId(), created);
                        }
                    }
                    ImGui.endDisabled();
                }
                ImGui.treePop();
            }

            // Direct Group LookAt authoring
            if (ImGui.treeNode(subClipTr("add_lookat") + "##grpAddLookAtTree")) {
                PropertyRow.field(subClipTr("lookat_mode"));
                String lookLabel = switch (groupLookAtMode) {
                    case CAMERA -> subClipTr("lookat_mode.camera");
                    case ENTITY_UUID -> subClipTr("lookat_mode.actor");
                    case WORLD_POINT -> subClipTr("lookat_mode.point");
                };
                if (ImGui.beginCombo("##grpLookAtModeCombo", lookLabel)) {
                    if (ImGui.selectable(subClipTr("lookat_mode.camera"),
                            groupLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.CAMERA)) {
                        groupLookAtMode = com.director.timeline.model.entity.EntityLookAtClip.TargetMode.CAMERA;
                    }
                    if (ImGui.selectable(subClipTr("lookat_mode.actor"),
                            groupLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.ENTITY_UUID)) {
                        groupLookAtMode = com.director.timeline.model.entity.EntityLookAtClip.TargetMode.ENTITY_UUID;
                    }
                    if (ImGui.selectable(subClipTr("lookat_mode.point"),
                            groupLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.WORLD_POINT)) {
                        groupLookAtMode = com.director.timeline.model.entity.EntityLookAtClip.TargetMode.WORLD_POINT;
                    }
                    ImGui.endCombo();
                }
                if (groupLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.ENTITY_UUID) {
                    var actors = ActorRegistryManager.getInstance().getAllActors();
                    Actor selActor = groupLookAtTargetActorId == null && !actors.isEmpty() ? actors.getFirst()
                            : actors.stream().filter(a -> a.getActorId().equals(groupLookAtTargetActorId)).findFirst()
                            .orElse(actors.isEmpty() ? null : actors.getFirst());
                    if (selActor != null) groupLookAtTargetActorId = selActor.getActorId();
                    PropertyRow.field(subClipTr("lookat_actor"));
                    if (ImGui.beginCombo("##grpLookAtActorCombo", selActor != null ? selActor.getName() : "-")) {
                        for (Actor a : actors) {
                            if (ImGui.selectable(a.getName() + "##grpLookAct_" + a.getActorId(),
                                    a.getActorId().equals(groupLookAtTargetActorId))) {
                                groupLookAtTargetActorId = a.getActorId();
                            }
                        }
                        ImGui.endCombo();
                    }
                } else if (groupLookAtMode == com.director.timeline.model.entity.EntityLookAtClip.TargetMode.WORLD_POINT) {
                    PropertyRow.field(subClipTr("lookat_point"));
                    ImGui.dragFloat3("##grpLookAtPt", groupLookAtPoint, 0.25f);
                }
                PropertyRow.field(subClipTr("duration"));
                ImGui.sliderFloat("##grpLookAtDur", groupLookAtDuration, 0.5f, 60.0f, "%.1fs");
                ImGui.beginDisabled(busy);
                if (ImGui.button(subClipTr("apply_lookat") + "##applyGrpLookAtBtn", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    float startT = model == null ? 0f : Math.max(0f, model.getCurrentTime());
                    UUID created = com.director.ui.actor.group.ActorGroupSubClipService.applyGroupLookAt(
                            model, group, groupLookAtMode,
                            new org.joml.Vector3f(groupLookAtPoint[0], groupLookAtPoint[1], groupLookAtPoint[2]),
                            groupLookAtTargetActorId, startT, groupLookAtDuration[0]);
                    if (created != null) {
                        com.director.ui.timeline.render.ActorGroupTimelineFolders.selectGroupSubClip(
                                group.getGroupId(), created);
                    }
                }
                ImGui.endDisabled();
                ImGui.treePop();
            }
        } finally {
            Card.end();
        }
    }

    private final imgui.type.ImFloat groupTimeShiftDelta = new imgui.type.ImFloat(0f);
    private final imgui.type.ImFloat groupUniformDuration = new imgui.type.ImFloat(5f);

    private void renderGroupTimelineControls(TimelineModel model, ActorGroup group) {
        String prefix = "gui.director.properties.adapter.actor.group_timeline.";
        if (!Card.begin("actorProjectGroupTimeline_" + group.getGroupId(),
                ActorPropertyAdapterI18n.tr(prefix + "title"), true)) {
            Card.end();
            return;
        }
        try {
            var service = ActorGroupTimelineCommandService.getInstance();
            var tracks = service.resolveGroupTracks(model, group);
            var range = service.computeGroupTimeRange(model, group);
            if (range.isEmpty()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(prefix + "empty", tracks.size()));
            } else {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(prefix + "range",
                        String.format("%.2fs", range.startTime()),
                        String.format("%.2fs", range.endTime()),
                        range.clipCount(),
                        range.memberTrackCount()));
            }

            boolean busy = model == null || model.isPlaying() || model.isScrubbing();
            boolean hasTracks = !tracks.isEmpty();
            boolean allMuted = hasTracks && tracks.stream().allMatch(TimelineTrack::isMuted);
            boolean allLocked = hasTracks && tracks.stream().allMatch(TimelineTrack::isLocked);

            // 3D Whole-Group Gizmo mode (Move / Rotate) + Rotation Pivot + terrain snapping + Record Group Keyframe
            var gizmoCtrl = com.director.ui.actor.group.ActorGroupGizmoController.getInstance();
            var mode = gizmoCtrl.getMode();
            PropertyRow.field(ActorPropertyAdapterI18n.tr(prefix + "gizmo_mode"));
            boolean isMove = mode == com.director.client.gizmo.GizmoMode.TRANSLATE;
            if (isMove) ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, 0.16f, 0.48f, 0.72f, 1.0f);
            if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "gizmo_move") + "##grpGizmoMove_" + group.getGroupId(),
                    0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                gizmoCtrl.setMode(com.director.client.gizmo.GizmoMode.TRANSLATE);
            }
            if (isMove) ImGui.popStyleColor();
            ImGui.sameLine();
            boolean isRotate = mode == com.director.client.gizmo.GizmoMode.ROTATE;
            if (isRotate) ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button, 0.16f, 0.48f, 0.72f, 1.0f);
            if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "gizmo_rotate") + "##grpGizmoRot_" + group.getGroupId(),
                    0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                gizmoCtrl.setMode(com.director.client.gizmo.GizmoMode.ROTATE);
            }
            if (isRotate) ImGui.popStyleColor();

            // 3 Rotation pivot modes: Group Center / Individual Origins / Orbit Only
            PropertyRow.field(ActorPropertyAdapterI18n.tr(prefix + "rotate_pivot"));
            var pivotMode = gizmoCtrl.getRotatePivotMode();
            if (ImGui.beginCombo("##grpRotPivot_" + group.getGroupId(),
                    ActorPropertyAdapterI18n.tr(prefix + "rotate_pivot_" + pivotMode.name()))) {
                for (var opt : com.director.ui.actor.group.ActorGroupGizmoController.RotatePivotMode.values()) {
                    if (ImGui.selectable(ActorPropertyAdapterI18n.tr(prefix + "rotate_pivot_" + opt.name()) + "##rp_" + opt.name(),
                            opt == pivotMode)) {
                        gizmoCtrl.setRotatePivotMode(opt);
                    }
                }
                ImGui.endCombo();
            }

            var snapBox = new imgui.type.ImBoolean(gizmoCtrl.isSnapToGroundOnXZ());
            if (ImGui.checkbox(ActorPropertyAdapterI18n.tr(prefix + "gizmo_ground_snap") + "##grpGizmoSnap_" + group.getGroupId(), snapBox)) {
                gizmoCtrl.setSnapToGroundOnXZ(snapBox.get());
            }

            // Whole-group playback surface-follow toggle (moves along solid blocks, ignores flowers/grass)
            boolean allSurfaceFollow = hasTracks && tracks.stream()
                    .allMatch(t -> t.getActorTrackPayload() != null && t.getActorTrackPayload().isSurfaceFollow());
            ImGui.beginDisabled(busy || !hasTracks);
            var groupSfBox = new imgui.type.ImBoolean(allSurfaceFollow);
            if (ImGui.checkbox(ActorPropertyAdapterI18n.tr(prefix + "surface_follow") + "##grpSurfaceFollow_" + group.getGroupId(), groupSfBox)) {
                service.setGroupSurfaceFollow(model, group, groupSfBox.get());
            }
            ImGui.endDisabled();
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.track.surface_follow_tip"));
            }

            // Record synchronized group keyframe at playhead
            int kfCount = service.collectGroupKeyframes(model, group).size();
            ImGui.beginDisabled(busy || !hasTracks);
            try {
                if (ImGui.button(com.director.ui.theme.Icons.KEYFRAME + " "
                        + ActorPropertyAdapterI18n.tr(prefix + "record_keyframe", kfCount)
                        + "##grpRecordKf_" + group.getGroupId(), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    service.recordGroupKeyframeAtPlayhead(model, group);
                }
            } finally {
                ImGui.endDisabled();
            }

            // Quick batch toggles: Select All Clips | Mute/Unmute | Lock/Unlock
            ImGui.beginDisabled(!hasTracks);
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "select_clips") + "##grpSel_" + group.getGroupId())) {
                    service.selectAllGroupClips(model, group);
                }
                ImGui.sameLine();
                ImGui.beginDisabled(busy);
                try {
                    if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + (allMuted ? "unmute_all" : "mute_all"))
                            + "##grpMute_" + group.getGroupId())) {
                        service.setGroupTracksMuted(model, group, !allMuted);
                    }
                    ImGui.sameLine();
                    if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + (allLocked ? "unlock_all" : "lock_all"))
                            + "##grpLock_" + group.getGroupId())) {
                        service.setGroupTracksLocked(model, group, !allLocked);
                    }
                } finally {
                    ImGui.endDisabled();
                }
            } finally {
                ImGui.endDisabled();
            }

            // Whole-group time shift
            PropertyRow.field(ActorPropertyAdapterI18n.tr(prefix + "shift_label"));
            ImGui.dragFloat("##grpShiftDelta_" + group.getGroupId(), groupTimeShiftDelta.getData(), 0.1f, -300f, 300f, "%+.2fs");
            com.director.ui.properties.NumericFieldReset.apply(groupTimeShiftDelta.getData(), 0f);
            ImGui.sameLine();
            ImGui.beginDisabled(busy || range.isEmpty() || Math.abs(groupTimeShiftDelta.get()) < 1e-4f);
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "shift_apply") + "##grpShiftBtn_" + group.getGroupId())) {
                    int shifted = service.shiftGroupTime(model, group, groupTimeShiftDelta.get());
                    if (shifted > 0) groupTimeShiftDelta.set(0f);
                }
            } finally {
                ImGui.endDisabled();
            }

            // Uniform spawn duration
            PropertyRow.field(ActorPropertyAdapterI18n.tr(prefix + "duration_label"));
            ImGui.dragFloat("##grpUniformDur_" + group.getGroupId(), groupUniformDuration.getData(), 0.1f, 0.1f, 600f, "%.2fs");
            com.director.ui.properties.NumericFieldReset.apply(groupUniformDuration.getData(), 5f);
            ImGui.sameLine();
            ImGui.beginDisabled(busy || range.isEmpty() || groupUniformDuration.get() < 0.1f);
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "duration_apply") + "##grpDurBtn_" + group.getGroupId())) {
                    service.setGroupSpawnDuration(model, group, groupUniformDuration.get());
                }
            } finally {
                ImGui.endDisabled();
            }
        } finally {
            Card.end();
        }
    }

    private String groupPropId = "iron_sword";
    private com.director.actor.prop.ActorPropSlot groupPropSlot = com.director.actor.prop.ActorPropSlot.MAIN_HAND;

    private void renderGroupLeaderRelations(TimelineModel model, ActorGroup group) {
        String prefix = "gui.director.properties.adapter.actor.group_relation.";
        if (!Card.begin("actorProjectGroupRelation_" + group.getGroupId(),
                ActorPropertyAdapterI18n.tr(prefix + "title"), false)) {
            Card.end();
            return;
        }
        try {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(prefix + "hint"));
            var service = ActorGroupTimelineCommandService.getInstance();
            var preview = service.previewLeaderRelations(model, group);
            renderGroupPreview(preview);
            ImGui.beginDisabled(!preview.canExecute());
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "bind") + "##groupBindLeader_" + group.getGroupId())) {
                    var beforeClips = clipSnapshot(model);
                    int count = service.bindLeaderRelations(model, group);
                    rememberGroupResult("leaderRelations", group, count, model, beforeClips);
                }
            } finally {
                ImGui.endDisabled();
            }
            renderGroupResult("leaderRelations", group);
        } finally {
            Card.end();
        }
    }

    private void renderGroupPropAuthoring(TimelineModel model, ActorGroup group) {
        String prefix = "gui.director.properties.adapter.actor.group_prop.";
        if (!Card.begin("actorProjectGroupProp_" + group.getGroupId(),
                ActorPropertyAdapterI18n.tr(prefix + "title"), false)) {
            Card.end();
            return;
        }
        try {
            var registryProps = com.director.actor.prop.PropRegistry.getInstance();
            String propLabel = registryProps.get(groupPropId)
                    .map(com.director.actor.prop.PropDescriptor::getDisplayName).orElse(groupPropId);
            PropertyRow.field(ActorPropertyAdapterI18n.tr(prefix + "prop"));
            if (ImGui.beginCombo("##groupPropItem_" + group.getGroupId(), propLabel)) {
                for (var item : registryProps.suggest("", 32)) {
                    if (ImGui.selectable(item.getDisplayName() + "##gProp_" + item.getId(),
                            item.getId().equals(groupPropId))) {
                        groupPropId = item.getId();
                    }
                }
                ImGui.endCombo();
            }
            PropertyRow.field(ActorPropertyAdapterI18n.tr(prefix + "slot"));
            if (ImGui.beginCombo("##groupPropSlot_" + group.getGroupId(),
                    ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event.slot_" + groupPropSlot.name()))) {
                for (var slot : com.director.actor.prop.ActorPropSlot.values()) {
                    if (ImGui.selectable(
                            ActorPropertyAdapterI18n.tr("gui.director.actor.prop_event.slot_" + slot.name()) + "##gSlot_" + slot.name(),
                            slot == groupPropSlot)) {
                        groupPropSlot = slot;
                    }
                }
                ImGui.endCombo();
            }
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(prefix + "hint"));
            var service = ActorGroupTimelineCommandService.getInstance();
            var preview = service.previewGroupPropEvents(model, group, groupPropId, groupPropSlot);
            renderGroupPreview(preview);
            ImGui.beginDisabled(!preview.canExecute());
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "equip") + "##groupEquipProp_" + group.getGroupId())) {
                    var beforeClips = clipSnapshot(model);
                    int count = service.createGroupPropEvents(model, group, groupPropId, groupPropSlot);
                    rememberGroupResult("props", group, count, model, beforeClips);
                }
            } finally {
                ImGui.endDisabled();
            }
            renderGroupResult("props", group);
        } finally {
            Card.end();
        }
    }

    private void renderGroupPresetAuthoring(TimelineModel model, ActorGroup group) {
        String prefix = "gui.director.properties.adapter.actor.group_preset.";
        if (!Card.begin("actorProjectGroupPreset_" + group.getGroupId(), ActorPropertyAdapterI18n.tr(prefix + "title"), false)) { Card.end(); return; }
        try {
            var assets = com.director.actor.animation.asset.AnimationAssetLibrary.getInstance();
            var builtins = com.director.actor.animation.AnimationLibrary.getInstance();
            var entries = com.director.ui.actor.pose.ActorAnimationCatalog.entries(assets, builtins.getAllAnimations(), null)
                    .stream().filter(entry -> !entry.isPose()).toList();
            var selected = entries.stream().filter(entry -> entry.id().equals(groupPresetId)).findFirst().orElse(null);
            String selectedName = selected == null ? ActorPropertyAdapterI18n.tr(prefix + "choose") : selected.name();
            PropertyRow.field(ActorPropertyAdapterI18n.tr(prefix + "preset"));
            if (ImGui.beginCombo("##groupPreset" + group.getGroupId(), selectedName)) {
                try {
                    for (var entry : entries) {
                        if (ImGui.selectable(entry.name() + " · " + entry.rigName() + "##" + entry.id(), entry.equals(selected))) {
                            groupPresetId = entry.id();
                            groupPresetLoop.set(false);
                            float duration = assets.find(entry.id()).map(AnimationAsset::duration)
                                    .orElseGet(() -> builtins.get(entry.id()).map(AnimationData::getDuration).orElse(2f));
                            groupPresetDuration.set(Math.clamp(duration, .05f, 60f));
                        }
                    }
                } finally { ImGui.endCombo(); }
            }
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DURATION));
            ImGui.sliderFloat("##actor_project_duration",
                    groupPresetDuration.getData(), .05f, 60f, "%.2fs");
            PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group_preview.loop"));
            ImGui.checkbox("##actor_project_loop", groupPresetLoop);
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(prefix + "hint"));
            var service = ActorGroupTimelineCommandService.getInstance();
            var preview = service.previewPresets(model, group, groupPresetId, groupPresetDuration.get());
            renderGroupPreview(preview);
            ImGui.beginDisabled(!preview.canExecute());
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr(prefix + "create"))) {
                    var beforeClips = clipSnapshot(model);
                    int count = service.createPresetClips(model, group, groupPresetId, groupPresetDuration.get(), groupPresetLoop.get());
                    rememberGroupResult("presets", group, count, model, beforeClips);
                }
            } finally { ImGui.endDisabled(); }
            renderGroupResult("presets", group);
        } finally { Card.end(); }
    }

    private void renderGroupActionAuthoring(ActorGroup group) {
        ImGui.spacing();
        if (!Card.begin("actorProject3", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_ACTION))) { Card.end(); return; }
        try {

            ActorActionType currentBrush = ActionBrushState.get();
            String currentLabel = currentBrush != null
                    ? ActorPropertyAdapterI18n.actionSemanticLabel(currentBrush)
                    : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NONE);
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ACTION));
            if (ImGui.beginCombo("##groupAction" + group.getGroupId(), currentLabel)) {
                for (ActorActionType type : ActorActionType.values()) {
                    boolean selected = type == currentBrush;
                    if (ImGui.selectable(ActorPropertyAdapterI18n.actionSemanticLabel(type), selected)) {
                        ActionBrushState.set(type);
                    }
                    if (selected) {
                        ImGui.setItemDefaultFocus();
                    }
                }
                ImGui.endCombo();
            }

            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DURATION));
            ImGui.sliderFloat("##groupActionDuration" + group.getGroupId(),
                    groupActionDuration.getData(), 0.05f, 20.0f, "%.2fs");
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.INTENSITY));
            ImGui.sliderFloat("##groupActionIntensity" + group.getGroupId(),
                    groupActionIntensity.getData(), 0.0f, 1.0f, "%.2f");

            PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group_preview.loop"));
            ImGui.checkbox("##groupLoop", groupActionLoop);
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group_preview.loop_hint"));
            var preview = ActorGroupTimelineCommandService.getInstance().previewActions(
                    DirectorServices.get().containerTimeline().getTimelineModel(), group, currentBrush, groupActionDuration.get());
            ImGui.pushID("actionPreview:" + group.getGroupId());
            renderGroupPreview(preview);
            ImGui.popID();
            boolean canCreate = preview.canExecute();
            if (!canCreate) {
                ImGui.beginDisabled();
            }
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.CREATE_ACTION_CLIPS) + "##groupCreateAction" + group.getGroupId())) {
                var resultModel = DirectorServices.get().containerTimeline().getTimelineModel();
                var beforeClips = clipSnapshot(resultModel);
                int created = ActorGroupTimelineCommandService.getInstance().createActionClips(
                        group,
                        currentBrush,
                        groupActionDuration.get(),
                        groupActionIntensity.get(),
                        groupActionLoop.get()
                );
                rememberGroupResult("actions", group, created, resultModel, beforeClips);
                LOGGER.info("[ActorProjectPropertyAdapter] Created {} group action clips for {}", created, group.getName());
            }
            if (!canCreate) {
                ImGui.endDisabled();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_ACTION_TOOLTIP));
            }
            renderGroupResult("actions", group);
        } finally {
            Card.end();
        }
    }

    private void renderGroupRouteAuthoring(ActorGroup group) {
        ImGui.spacing();
        if (!Card.begin("actorProject4", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_ROUTE))) { Card.end(); return; }
        try {

            var registry = ActorRegistryManager.getInstance();
            UUID sourceActorId = routeSources.get(group);
            if (sourceActorId != null && !registry.contains(sourceActorId)) {
                routeSources.remove(group);
                sourceActorId = null;
            }
            String sourceName = sourceActorId == null
                    ? ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.choose_actor")
                    : registry.getActor(sourceActorId).map(Actor::getName).orElse("");
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.source_actor"));
            if (ImGui.beginCombo("##routeSource" + group.getGroupId(), sourceName)) {
                for (Actor candidate : registry.getAllActors()) {
                    if (ImGui.selectable(candidate.getName() + "##" + candidate.getActorId(), candidate.getActorId().equals(sourceActorId))) {
                        sourceActorId = candidate.getActorId();
                        routeSources.put(group, sourceActorId);
                        routeClips.remove(group);
                    }
                }
                ImGui.endCombo();
            }

            var routeModel = DirectorServices.get().containerTimeline().getTimelineModel();
            var routeService = ActorGroupTimelineCommandService.getInstance();
            var available = sourceActorId == null ? java.util.List.<com.director.timeline.model.entity.ActorRouteClip>of()
                    : routeService.availableRoutes(routeModel, sourceActorId);
            UUID routeId = routeClips.get(group);
            com.director.timeline.model.entity.ActorRouteClip sourceRoute = null;
            if (routeId != null) {
                final UUID targetRouteId = routeId;
                sourceRoute = available.stream().filter(c -> c.getId().equals(targetRouteId)).findFirst().orElse(null);
                if (sourceRoute == null) {
                    routeClips.remove(group);
                    routeId = null;
                }
            }
            if (sourceRoute == null && sourceActorId != null) {
                sourceRoute = routeService.findLatestRouteClip(routeModel, sourceActorId);
            }
            String routeLabel = sourceRoute == null ? ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.choose")
                    : String.format("%s (%.2f–%.2f)", sourceRoute.getName(), sourceRoute.getStartTime(), sourceRoute.getEndTime());
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.clip"));
            if (ImGui.beginCombo("##actor_project_clip", routeLabel)) {
                for (var candidate : available) {
                    if (ImGui.selectable(String.format("%s (%.2f–%.2f)##%s", candidate.getName(), candidate.getStartTime(), candidate.getEndTime(), candidate.getId()), candidate == sourceRoute)) {
                        routeClips.put(group, candidate.getId()); sourceRoute = candidate;
                    }
                }
                ImGui.endCombo();
            }
            routeId = routeClips.get(group);
            if (sourceRoute != null && !groupRouteAtPlayhead.get()) ImGui.textWrapped(ActorPropertyAdapterI18n.tr(
                    "gui.director.properties.adapter.actor.group_preview.route_source", sourceRoute.getName(), sourceRoute.getStartTime(), sourceRoute.getEndTime()));
            PropertyRow.label(ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.at_playhead"));
            ImGui.checkbox("##actor_project_at_playhead", groupRouteAtPlayhead);
            if (sourceRoute != null && groupRouteAtPlayhead.get() && routeModel != null)
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.output_range",
                        routeModel.getCurrentTime(), routeModel.getCurrentTime() + sourceRoute.getLength()));
            var preview = ActorGroupTimelineCommandService.getInstance().previewRoutes(
                    DirectorServices.get().containerTimeline().getTimelineModel(), group, sourceActorId, routeId, groupRouteAtPlayhead.get());
            ImGui.pushID("routePreview:" + group.getGroupId());
            renderGroupPreview(preview);
            ImGui.popID();
            boolean canCreate = preview.canExecute();
            if (!canCreate) {
                ImGui.beginDisabled();
            }
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.COPY_SELECTED_ROUTE) + "##groupCopyRoute" + group.getGroupId())) {
                var beforeClips = clipSnapshot(routeModel);
                int created = ActorGroupTimelineCommandService.getInstance()
                        .copyRouteFromActor(routeModel, group, sourceActorId, routeId, groupRouteAtPlayhead.get());
                rememberGroupResult("routes", group, created, routeModel, beforeClips);
                LOGGER.info("[ActorProjectPropertyAdapter] Copied selected actor route to {} group members", created);
            }
            if (!canCreate) {
                ImGui.endDisabled();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_ROUTE_TOOLTIP));
            }
            renderGroupResult("routes", group);
        } finally {
            Card.end();
        }
    }

    private static void renderGroupPreview(ActorGroupTimelineCommandService.Preview preview) {
        String prefix = "gui.director.properties.adapter.actor.group_preview.";
        if (preview.problem() != null) {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(prefix + preview.problem()));
            return;
        }
        ImGui.textWrapped(ActorPropertyAdapterI18n.tr(prefix + "summary", preview.eligible().size(), preview.skipped().size()));
        if (preview.overwrittenMembers() > 0)
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(prefix + "overwrite", preview.overwrittenMembers()));
        if (!preview.skipped().isEmpty()) {
            ImGui.pushID(preview.overwrittenMembers() > 0 ? "groupActionPreview" : "groupPreview");
            if (ImGui.treeNode(ActorPropertyAdapterI18n.tr(prefix + "details"))) {
                var registry = ActorRegistryManager.getInstance();
                for (var skipped : preview.skipped()) {
                    String name = registry.getActor(skipped.actorId()).map(Actor::getName).orElse(skipped.actorId().toString());
                    ImGui.textWrapped(name + ": " + ActorPropertyAdapterI18n.tr(prefix + skipped.reason().name().toLowerCase(java.util.Locale.ROOT)));
                }
                ImGui.treePop();
            }
            ImGui.popID();
        }
    }

    private void renderGroupPlacement(ActorGroup group) {
        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.properties.adapter.actor.group_preview.placement_scope"));
        ImGui.spacing();
        if (!Card.begin("actorProject5", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_PLACEMENT))) { Card.end(); return; }
        try {
            var model = DirectorServices.get().containerTimeline().getTimelineModel();
            var addPreview = ActorGroupTimelineCommandService.getInstance().previewAddAppearance(model, group);
            ImGui.pushID("placementPreview:" + group.getGroupId());
            renderGroupPreview(addPreview);
            ImGui.popID();
            boolean canAdd = addPreview.canExecute();
            if (!canAdd) ImGui.beginDisabled();
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ADD_GROUP_APPEARANCE) + "##groupAddAppearance" + group.getGroupId())) {
                var beforeClips = clipSnapshot(model);
                int placed = ActorGroupTimelineCommandService.getInstance().placeGroupAtCamera(group);
                rememberGroupResult("placement", group, placed, model, beforeClips);
                LOGGER.info("[ActorProjectPropertyAdapter] Group add appearance: {}", placed);
            }
            if (!canAdd) ImGui.endDisabled();
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_PLACEMENT_TOOLTIP));
            }
            ImGui.sameLine();
            var relocatePreview = ActorGroupTimelineCommandService.getInstance().previewPlacement(model, group);
            boolean canRelocate = relocatePreview.canExecute();
            if (!canRelocate) ImGui.beginDisabled();
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.RELOCATE_GROUP_AT_CAMERA) + "##groupRelocate" + group.getGroupId())) {
                var beforeClips = clipSnapshot(model);
                int relocated = ActorGroupTimelineCommandService.getInstance().relocateGroupAtCamera(group);
                rememberGroupResult("placement", group, relocated, model, beforeClips);
                LOGGER.info("[ActorProjectPropertyAdapter] Group relocate: {}", relocated);
            }
            if (!canRelocate) ImGui.endDisabled();
            renderGroupResult("placement", group);
        } finally {
            Card.end();
        }
    }
    
    // =========================================================
    // Selected actor editor
    // =========================================================
    
    private boolean renderSelectedActorEditor(ActorRegistry actorRegistry) {
        Optional<Actor> actorOpt = actorRegistry.getActor(selectedActorId);
        if (actorOpt.isEmpty()) {
            selectedActorId = null;
            return false;
        }
        
        Actor actor = actorOpt.get();
        boolean modified = false;
        var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
        var boundTrack = timeline == null ? null
                : com.director.ui.actor.selection.ActorSelectionTarget.resolve(timeline, actor.getActorId());
        UITheme.title(actor.getName());
        com.director.ui.properties.actor.ActorPanelChrome.status(timeline, boundTrack, null, false);
        renderSceneActions(actor);

        if (Card.begin("actorProperties", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ACTOR_PROPERTIES))) {
        try {
        if (!actor.getActorId().equals(nameDraftActorId)) {
            nameDraftActorId = actor.getActorId();
            nameDraftSource = actor.getName();
            editingActorName.set(nameDraftSource);
            bbModelRigId.set("");
            bbModelModelId.set("");
            bbModelImportMessage = "";
            skinStatusMessage = "";
        }
        PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NAME));
        ImGui.inputText("##actor_project_name", editingActorName);
        boolean nameActive = ImGui.isItemActive();
        if (ImGui.isItemDeactivatedAfterEdit()) {
            String newName = editingActorName.get() == null ? "" : editingActorName.get().strip();
            if (!newName.isBlank() && !newName.equals(actor.getName())) {
                timeline = DirectorServices.get().containerTimeline().getTimelineModel();
                com.director.ui.actor.ActorPropertyEditing.rename(timeline, actor, newName);
                nameDraftSource = actor.getName();
                editingActorName.set(nameDraftSource);
                modified = true;
                LOGGER.debug("[ActorProjectPropertyAdapter] Actor name changed: {}", newName);
            } else {
                editingActorName.set(actor.getName());
            }
        } else if (!nameActive && !actor.getName().equals(nameDraftSource)) {
            nameDraftSource = actor.getName();
            editingActorName.set(nameDraftSource);
        }

        // ---- Overhead Name Tag Toggle ----
        boolean nameTagEditable = com.director.ui.actor.ActorAppearanceEditing.editable(DirectorServices.get().containerTimeline().getTimelineModel());
        ImGui.beginDisabled(!nameTagEditable);
        var showNameBox = new imgui.type.ImBoolean(actor.isShowNameTag());
        if (ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.show_name_tag") + "##actorShowNameTag", showNameBox)) {
            boolean before = actor.isShowNameTag();
            boolean after = showNameBox.get();
            timeline = DirectorServices.get().containerTimeline().getTimelineModel();
            if (timeline != null) {
                com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                        new com.director.ui.timeline.commands.StateChangeCommand(
                                timeline, "Toggle actor name tag",
                                () -> {
                                    actor.setShowNameTag(before);
                                    ActorPreviewManager.getInstance().syncNameTag(actor);
                                    ActorRegistryManager.scheduleSave();
                                },
                                () -> {
                                    actor.setShowNameTag(after);
                                    ActorPreviewManager.getInstance().syncNameTag(actor);
                                    ActorRegistryManager.scheduleSave();
                                }));
                modified = true;
            }
        }
        ImGui.endDisabled();
        
        if (incompatibleTypeActor != null && !actor.getActorId().equals(incompatibleTypeActor)) {
            incompatibleTypeActor = null;
            incompatibleTypeDetail = "";
        }
        // ---- Type ----
        boolean typeEditable = com.director.ui.actor.ActorAppearanceEditing.editable(DirectorServices.get().containerTimeline().getTimelineModel());
        ImGui.beginDisabled(!typeEditable);
        String currentTypeName = ActorPropertyAdapterI18n.actorTypeLabel(actor.getType());
        PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.TYPE));
        if (ImGui.beginCombo("##actor_project_type", currentTypeName)) {
            ActorType[] types = ActorType.values();
            String[] typeLabels = ActorPropertyAdapterI18n.actorTypeLabels();
            for (int i = 0; i < types.length; i++) {
                ActorType type = types[i];
                boolean isSelected = type == actor.getType();
                if (ImGui.selectable(typeLabels[i], isSelected)) {
                    timeline = DirectorServices.get().containerTimeline().getTimelineModel();
                    var typeCheck = timeline == null
                            ? com.director.actor.rig.ActorRigCompatibility.TypeChangeCheck.ALLOWED
                            : com.director.actor.rig.ActorRigCompatibility.diagnoseTypeChange(timeline, actor.getActorId(), type);
                    if (timeline != null && typeCheck.allowed()) {
                        if (actor.getType() != type) {
                            com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().deactivate();
                            com.director.ui.actor.ActorPropertyEditing.changeType(timeline, actor, type, () -> {
                                ActorPreviewManager.getInstance().removePreview(actor.getActorId());
                                if (actor.getActorId().equals(ActorSelectionHub.getSelectedActorId())) {
                                    com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().deactivate();
                                    com.director.ui.actor.pose.ActorBoneSelectionController.getInstance().deactivate();
                                    ActorSelectionHub.selectActor(actor.getActorId());
                                    var tools = com.director.ui.tools.ToolRegistry.get();
                                    if (com.director.ui.tools.ToolRegistry.ACTOR_POSE_TOOL_ID.equals(tools.getActiveNonSelectionToolId())) {
                                        tools.activate(actor.resolveRigDefinition().isPresent()
                                                ? com.director.ui.tools.ToolRegistry.ACTOR_POSE_TOOL_ID
                                                : com.director.ui.tools.ToolRegistry.ACTOR_SELECT_TOOL_ID);
                                    }
                                }
                            });
                            modified = true;
                        }
                        incompatibleTypeActor = null;
                        incompatibleTypeDetail = "";
                    } else {
                        incompatibleTypeActor = actor.getActorId();
                        incompatibleTypeDetail = typeCheck.reason()
                                + (typeCheck.suggestion().isEmpty() ? "" : "\n" + typeCheck.suggestion());
                    }
                }
                if (isSelected) {
                    ImGui.setItemDefaultFocus();
                }
            }
            ImGui.endCombo();
        }
        if (actor.getActorId().equals(incompatibleTypeActor)) {
            String msg = incompatibleTypeDetail != null && !incompatibleTypeDetail.isBlank()
                    ? incompatibleTypeDetail
                    : com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.identity.incompatible_type");
            com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.WARNING, msg);
        }
        ImGui.endDisabled();
        if (!typeEditable) ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.identity.pause_to_change"));
        ImGui.textWrapped(com.director.actor.rig.ActorRigCompatibility.explanation(actor));
        // ---- Custom rig binding (only relevant for ActorType.CUSTOM) ----
        if (actor.getType() == ActorType.CUSTOM) {
            modified |= renderCustomActorAssets(actor);
        }
        
        ImGui.spacing();
        } finally {
            Card.end();
        }
        } else {
            Card.end();
        }

        modified |= renderActorDossier(actorRegistry, actor, timeline);
        return modified;
    }

    private void renderSceneActions(Actor actor) {
        if (!Card.begin("actor.scene", ActorPropertyAdapterI18n.tr("gui.director.actor.identity.section_scene"))) {
            Card.end();
            return;
        }
        try {
            String sceneBlocked = sceneEditBlockReason();
            ImGui.beginDisabled(sceneBlocked != null);
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.add_at_camera") + "##addAppearancePrimary",
                    -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                placeActorAtCamera(actor);
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(sceneBlocked != null ? sceneBlocked
                        : ActorPropertyAdapterI18n.tr("gui.director.actor.identity.add_at_camera_tip"));
            }
            float gap = ImGui.getStyle().getItemSpacing().x;
            float half = Math.max(40f, (ImGui.getContentRegionAvailX() - gap) * 0.5f);
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.place_world") + "##beginPlaceWorld",
                    half, UITheme.Spacing.BUTTON_HEIGHT)) {
                ActorSelectionHub.beginPlace(actor);
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(sceneBlocked != null ? sceneBlocked
                        : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ADD_APPEARANCE_TIP));
            }
            ImGui.sameLine();
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.RELOCATE) + "##relocatePrimary",
                    -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                relocateActorAtCamera(actor);
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(sceneBlocked != null ? sceneBlocked
                        : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.RELOCATE_AT_CAMERA));
            }
            ImGui.endDisabled();
            if (sceneBlocked != null) InlineNotice.drawReason(sceneBlocked);

            String placementSuccess = com.director.ui.actor.placement.ActorPlacementEditing.success(actor.getActorId());
            if (!placementSuccess.isBlank()) {
                com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.INFO, placementSuccess);
            }
            String placementFailure = com.director.ui.actor.placement.ActorPlacementEditing.failure(actor.getActorId());
            if (!placementFailure.isBlank()) {
                com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, placementFailure);
            }
        } finally {
            Card.end();
        }
    }

    private boolean renderActorDossier(ActorRegistry actorRegistry, Actor actor, TimelineModel timeline) {
        String skin = actor.getSkinFileName() == null
                ? ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Skin.DEFAULT)
                : actor.getSkinFileName();
        int tracks = timeline == null ? 0 : ActorUsageQuery.findTimelineTracksUsingActor(timeline, actor.getActorId()).size();
        String title = ActorPropertyAdapterI18n.tr("gui.director.actor.panel.dossier")
                + " · " + skin
                + " · " + ActorPropertyAdapterI18n.tr("gui.director.actor.panel.dossier_tracks", tracks);
        if (!Card.begin("actor.dossier", title, false)) {
            Card.end();
            return false;
        }
        boolean modified = false;
        try {
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CLONE))) {
                cloneActor(actor);
            }
            ImGui.sameLine();
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.DELETE_ACTOR))) {
                openDeleteConfirm(actor.getActorId());
            }
            if (actor.resolveRigDefinition().isPresent()
                    && ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.track.open_pose"))) {
                com.director.ui.tools.ToolRegistry.get().activate(com.director.ui.tools.ToolRegistry.ACTOR_POSE_TOOL_ID);
            }
            modified |= renderSelectedActorGroups(actorRegistry, actor);
            modified |= renderActorSkinSection(actor);
            renderActorUsage(actor);
        } finally {
            Card.end();
        }
        return modified;
    }

    private void editModelBinding(Actor actor,String rig,String model) {
        try {
            com.director.ui.actor.ActorAppearanceEditing.binding(DirectorServices.get().containerTimeline().getTimelineModel(),actor,
                    new com.director.ui.actor.ActorAppearanceEditing.Binding(rig,model));
            bbModelImportMessage=ActorPropertyAdapterI18n.tr("gui.director.actor.identity.binding_updated");
        } catch(RuntimeException error) {bbModelImportMessage=error.getMessage();}
    }

    private boolean renderCustomActorAssets(Actor actor) {
        boolean modified = false;
        var editingModel=DirectorServices.get().containerTimeline().getTimelineModel();
        ImGui.beginDisabled(!com.director.ui.actor.ActorAppearanceEditing.editable(editingModel));
        var customRigs = com.director.actor.rig.skeleton.CustomRigLibrary.getInstance().all();
        String currentRigLabel = actor.getCustomRigId() == null ? com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.identity.unbound") : actor.getCustomRigId();
        PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.custom_rig"));
        if (ImGui.beginCombo("##customRig", currentRigLabel)) {
            if (ImGui.selectable(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.identity.unbound"), actor.getCustomRigId() == null)) {
                editModelBinding(actor,null,null);
                modified = true;
            }
            for (var rig : customRigs) {
                boolean isSelected = rig.id().equals(actor.getCustomRigId());
                if (ImGui.selectable(rig.displayName() + "##rig:" + rig.id(), isSelected)) {
                    var matchingModels = com.director.actor.model.CustomModelLibrary.getInstance().forRig(rig.id());
                    String autoModelId = matchingModels.size() == 1 ? matchingModels.getFirst().id() : null;
                    editModelBinding(actor, rig.id(), autoModelId);
                    modified = true;
                }
                if (isSelected) {
                    ImGui.setItemDefaultFocus();
                }
            }
            ImGui.endCombo();
        }
        if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.import_bbmodel") + "##importBbModel")) {
            modified |= importBbModel(actor);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.import_bbmodel_tip"));
        }

        PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.rig_id"));
        ImGui.inputText("##bbModelRigId", bbModelRigId);
        PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.model_id"));
        ImGui.inputText("##bbModelModelId", bbModelModelId);

        if (customRigs.isEmpty()) {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.no_custom_rig"));
        }

        if (actor.getCustomRigId() != null) {
            var models = com.director.actor.model.CustomModelLibrary.getInstance().forRig(actor.getCustomRigId());
            String none = ActorPropertyAdapterI18n.tr("gui.director.actor.identity.model_none");
            String currentModelLabel = actor.getCustomModelId() == null ? none : actor.getCustomModelId();
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.custom_model"));
            if (ImGui.beginCombo("##customModel", currentModelLabel)) {
                if (ImGui.selectable(none, actor.getCustomModelId() == null)) {
                    editModelBinding(actor,actor.getCustomRigId(),null);
                    modified = true;
                }
                for (var model : models) {
                    boolean isSelected = model.id().equals(actor.getCustomModelId());
                    if (ImGui.selectable(model.displayName() + "##model:" + model.id(), isSelected)) {
                        editModelBinding(actor,actor.getCustomRigId(),model.id());
                        modified = true;
                    }
                    if (isSelected) {
                        ImGui.setItemDefaultFocus();
                    }
                }
                ImGui.endCombo();
            }
            if (models.isEmpty()) {
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.no_custom_model"));
            }
        }

        if (!bbModelImportMessage.isEmpty()) {
            ImGui.textWrapped(bbModelImportMessage);
        }

        if (actor.getCustomModelId() != null) {
            TimelineModel timeline = DirectorServices.get().containerTimeline().getTimelineModel();
            if (timeline != null) {
                CustomModelCuboidPropertyUI.render(actor, timeline);
            }
        }
        ImGui.endDisabled();
        return modified;
    }

    private boolean importBbModel(Actor actor) {
        TimelineModel timeline = DirectorServices.get().containerTimeline().getTimelineModel();
        if (timeline == null) {
            bbModelImportMessage = ActorPropertyAdapterI18n.tr("gui.director.actor.identity.timeline_missing");
            return false;
        }

        String file = chooseBbModelFile();
        if (file == null || file.isBlank()) {
            return false;
        }

        Path path = Paths.get(file.trim());
        if (bbModelRigId.get().isBlank()) {
            bbModelRigId.set(BbModelAssetEditing.suggestRigId(path));
        }
        if (bbModelModelId.get().isBlank()) {
            bbModelModelId.set(BbModelAssetEditing.suggestModelId(path));
        }

        try {
            var result = BbModelAssetEditing.importFile(
                    timeline,
                    path,
                    bbModelRigId.get().trim(),
                    bbModelModelId.get().trim(),
                    actor);
            // Clear ID drafts after a successful import so importing a second .bbmodel suggests fresh IDs.
            bbModelRigId.set("");
            bbModelModelId.set("");
            StringBuilder message = new StringBuilder(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.import_done"));
            if (!result.warnings().isEmpty()) {
                message.append('\n').append(String.join("\n", result.warnings()));
            }
            bbModelImportMessage = message.toString();
            return true;
        } catch (IllegalArgumentException e) {
            bbModelImportMessage = e.getMessage();
        } catch (Exception e) {
            bbModelImportMessage = ActorPropertyAdapterI18n.tr("gui.director.actor.identity.import_failed", e.getMessage());
            LOGGER.warn("[ActorProjectPropertyAdapter] bbmodel import failed", e);
        }
        return false;
    }

    private static String chooseBbModelFile() {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            org.lwjgl.PointerBuffer filters = stack.mallocPointer(1);
            filters.put(stack.UTF8("*.bbmodel")).flip();
            return org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                    ActorPropertyAdapterI18n.tr("gui.director.actor.identity.import_dialog"), "", filters, "Blockbench .bbmodel", false);
        } catch (Throwable t) {
            LOGGER.warn("[ActorProjectPropertyAdapter] 打开 .bbmodel 选择对话框失败: {}", t.getMessage());
            return null;
        }
    }

    private boolean renderActorSkinSection(Actor actor) {
        if (actor == null) {
            return false;
        }
        var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
        var registry = ActorRegistryManager.getInstance();
        boolean skinDisabled = timeline == null || timeline.isPlaying() || timeline.isScrubbing();
        boolean modified = false;
        if (!Card.begin("actorProject6", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Skin.SECTION))) { Card.end(); return false; }
        ImGui.beginDisabled(skinDisabled);
        try {
            boolean skinPreview = actor.getType() == ActorType.PLAYER || actor.getType() == ActorType.CUSTOM;
            if (!skinPreview) ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.skin_unused"));

            if (actor.getType() == ActorType.PLAYER) {
                ImInt model = new ImInt(actor.getPlayerModel().ordinal());
                String[] labels = {net.minecraft.client.resource.language.I18n.translate("gui.director.actor.player_model.default"),
                        net.minecraft.client.resource.language.I18n.translate("gui.director.actor.player_model.wide"),
                        net.minecraft.client.resource.language.I18n.translate("gui.director.actor.player_model.slim")};
                PropertyRow.field(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.player_model"));
                if (ImGui.combo("##actor_project_player_model", model, labels)) {
                    com.director.ui.actor.ActorProjectEditing.appearance(timeline, registry, actor, com.director.ui.actor.ActorProjectEditing.Appearance.capture(actor).withModel(Actor.PlayerModel.values()[Math.clamp(model.get(), 0, labels.length - 1)]), () -> ActorSkinTextureManager.invalidate(actor.getActorId()));
                    modified = true;
                }
                ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.player_model.hint"));
                ImInt bendMode=new ImInt(actor.getLimbBendMode().ordinal());
                PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.limb_bend"));
                if(ImGui.combo("##actorLimbBend",bendMode,new String[]{
                        ActorPropertyAdapterI18n.tr("gui.director.actor.identity.limb_smooth"),
                        ActorPropertyAdapterI18n.tr("gui.director.actor.identity.limb_direct")})) {
                    com.director.ui.actor.ActorProjectEditing.appearance(timeline, registry, actor, com.director.ui.actor.ActorProjectEditing.Appearance.capture(actor).withBend(com.director.actor.rig.skeleton.LimbBendMode.values()[bendMode.get()]), () -> {});
                    modified=true;
                }
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.limb_hint"));
            }

            if (!skinStatusMessage.isEmpty()) ImGui.textWrapped(skinStatusMessage);
            if (!skinPreview && actor.getSkinFileName() == null) {
                return modified;
            }
            String current = actor.getSkinFileName();
            ImGui.textDisabled(current != null ? current : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Skin.DEFAULT));

            if (skinPreview && ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Skin.CHOOSE_PNG))) {
                String chosen = openPngFileDialog();
                if (chosen != null && !chosen.isBlank()) {
                    try {
                        Path source = Paths.get(chosen.trim());
                        // Keep imported files immutable so undo can restore an earlier skin binding.
                        String relative = ActorSkinStorage.importSkin(source, UUID.randomUUID());
                        if (relative != null) {
                            com.director.ui.actor.ActorProjectEditing.appearance(timeline, registry, actor, com.director.ui.actor.ActorProjectEditing.Appearance.capture(actor).withSkin(relative), () -> ActorSkinTextureManager.invalidate(actor.getActorId()));
                            modified = true;
                        }
                        skinStatusMessage = "";
                    } catch (Exception e) {
                        skinStatusMessage = ActorPropertyAdapterI18n.tr("gui.director.actor.identity.skin_import_failed");
                        LOGGER.warn("[ActorProjectPropertyAdapter] 导入皮肤失败: {}", chosen, e);
                    }
                }
            }

            if (skinPreview) ImGui.sameLine();

            boolean hasSkin = actor.getSkinFileName() != null;
            ImGui.beginDisabled(!hasSkin);
            try {
                if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Skin.CLEAR)) && hasSkin) {
                    UUID id = actor.getActorId();
                    com.director.ui.actor.ActorProjectEditing.appearance(timeline, registry, actor, com.director.ui.actor.ActorProjectEditing.Appearance.capture(actor).withSkin(null), () -> ActorSkinTextureManager.invalidate(id));
                    modified = true;
                }
            } finally {
                ImGui.endDisabled();
            }
            return modified;
        } finally {
            ImGui.endDisabled();
            Card.end();
        }
    }

    private String openPngFileDialog() {
        // 复用 VideoExportDialog 使用的 tinyfd 依赖；此处简单包装，仅选择 PNG。
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            String title = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Skin.DIALOG_TITLE);
            String defaultPath = "";
            String[] patterns = new String[]{"*.png"};
            org.lwjgl.PointerBuffer filters = stack.mallocPointer(patterns.length);
            for (String p : patterns) {
                filters.put(stack.UTF8(p));
            }
            filters.flip();
            String filterDesc = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Skin.DIALOG_FILTER);
            return org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(title, defaultPath, filters, filterDesc, false);
        } catch (Throwable t) {
            LOGGER.warn("[ActorProjectPropertyAdapter] 打开皮肤选择对话框失败: {}", t.getMessage());
            return null;
        }
    }

    private boolean renderSelectedActorGroups(ActorRegistry actorRegistry, Actor actor) {
        if (actor == null) {
            return false;
        }
        if (!Card.begin("actorProject7", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUPS_SECTION))) { Card.end(); return false; }
        try {
            List<ActorGroup> groups = actorRegistry.getAllGroups();
            if (groups.isEmpty()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.NO_GROUPS_HINT));
                return false;
            }

            var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
            ImGui.beginDisabled(timeline == null || timeline.isPlaying() || timeline.isScrubbing());
            boolean modified = false;
            UUID actorId = actor.getActorId();
            for (ActorGroup group : groups) {
                boolean member = group.containsActor(actorId);
                if (ImGui.checkbox(group.getName() + "##actorGroupMember" + group.getGroupId(), member)) {
                    com.director.ui.actor.ActorProjectEditing.setMembership(
                            DirectorServices.get().containerTimeline().getTimelineModel(), actorRegistry, group, actorId, !member);
                    modified = true;
                }
            }
            if (modified) {
                ActorRegistryManager.scheduleSave();
            }
            ImGui.endDisabled();
            return modified;
        } finally {
            Card.end();
        }
    }
    
    // =========================================================
    // Selection handling
    // =========================================================
    
    /** Row click keeps the active tool, or shows the actor track when no tool is active. */
    private void selectActor(Actor actor) {
        if (actor == null) {
            selectedActorId = null;
            return;
        }
        this.selectedActorId = actor.getActorId();
        com.director.ui.actor.selection.ActorListInteraction.selectRow(actor);
        LOGGER.debug("[ActorProjectPropertyAdapter] Selected actor in panel: {}", actor.getActorId());
    }

    /** Identity card: row menu Edit, after create/clone, and the track page View Actor button. */
    private void editActor(Actor actor) {
        if (actor == null) {
            selectedActorId = null;
            return;
        }
        this.selectedActorId = actor.getActorId();
        com.director.ui.actor.selection.ActorListInteraction.edit(actor);
    }

    private static String sceneEditBlockReason() {
        var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
        if (timeline == null) return ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_no_project");
        if (timeline.isPlaying() || timeline.isScrubbing())
            return ActorPropertyAdapterI18n.tr("gui.director.actor.track.create_busy");
        return null;
    }
    
    // =========================================================
    // Create actor
    // =========================================================
    
    private void openCreateActorPopup() {
        createError = "";
        newActorName.set("Actor");
        newActorType = ActorType.VILLAGER;
        ImGui.openPopup(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.POPUP_CREATE));
    }

    private void createGroup(ActorRegistry actorRegistry) {
        String baseName = newGroupName.get();
        if (baseName == null || baseName.isBlank()) {
            baseName = "Group";
        }
        String name = baseName.trim();
        int suffix = 1;
        String candidate = name;
        while (actorRegistry.hasGroupWithName(candidate)) {
            candidate = name + " " + suffix++;
        }
        com.director.ui.actor.ActorProjectEditing.createGroup(DirectorServices.get().containerTimeline().getTimelineModel(), actorRegistry, candidate);
        LOGGER.info("[ActorProjectPropertyAdapter] Created ActorGroup: {}", candidate);
    }
    
    public void renderCreateActorDialog(boolean requested) {
        if (requested) {
            openCreateActorPopup();
        }

        var viewport = ImGui.getMainViewport();
        ImGui.setNextWindowPos(viewport.getCenterX(), viewport.getCenterY(), imgui.flag.ImGuiCond.Appearing, 0.5f, 0.5f);
        // Fixed width: AlwaysAutoResize + PropertyRow(-1) collapses the modal so Chinese type
        // explanations wrap to a few characters per line.
        ImGui.setNextWindowSize(460f, 0f, imgui.flag.ImGuiCond.Appearing);
        ImGui.setNextWindowSizeConstraints(420f, 200f, 720f, 480f);
        if (ImGui.beginPopupModal(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.POPUP_CREATE))) {
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.CREATE_NEW_ACTOR));
            ImGui.separator();

            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NAME));
            boolean submitOnEnter = ImGui.inputText("##actor_project_create_name", newActorName, ImGuiInputTextFlags.EnterReturnsTrue);
            
            // Type combo
            String currentTypeName = ActorPropertyAdapterI18n.actorTypeLabel(newActorType);
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.TYPE));
            if (ImGui.beginCombo("##actor_project_create_type", currentTypeName)) {
                ActorType[] types = ActorType.values();
                String[] typeLabels = ActorPropertyAdapterI18n.actorTypeLabels();
                for (int i = 0; i < types.length; i++) {
                    ActorType type = types[i];
                    boolean selected = type == newActorType;
                    if (ImGui.selectable(typeLabels[i], selected)) {
                        newActorType = type;
                    }
                    if (selected) {
                        ImGui.setItemDefaultFocus();
                    }
                }
                ImGui.endCombo();
            }
            
            ImGui.spacing();
            ImGui.pushTextWrapPos(ImGui.getCursorPosX() + Math.max(280f, ImGui.getContentRegionAvailX()));
            ImGui.textWrapped(com.director.actor.rig.ActorRigCompatibility.explanation(newActorType));
            ImGui.popTextWrapPos();
            ImGui.separator();
            
            // Buttons
            float buttonW = 120f;
            if (submitOnEnter || ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CREATE), buttonW, 0f)) {
                String name = newActorName.get().strip();
                if (name.isBlank()) {
                    createError = ActorPropertyAdapterI18n.tr("gui.director.actor.identity.name_required");
                } else {
                    var result = com.director.ui.actor.placement.ActorPlacementController.getInstance()
                            .startPlacement(name, newActorType);
                    if (result.success()) {
                        ImGui.closeCurrentPopup();
                        createError = "";
                    } else {
                        createError = ActorPropertyAdapterI18n.tr(result.failure().translationKey());
                    }
                }
            }

            ImGui.sameLine();
            
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL), buttonW, 0f)) {
                ImGui.closeCurrentPopup();
            }
            
            if (!createError.isEmpty()) InlineNotice.draw(InlineNotice.Level.ERROR, createError);
            ImGui.endPopup();
        }
    }
    
    // =========================================================
    // Create Actor and Track（原子性操作）
    // =========================================================
    
    // =========================================================
    // Actor Usage (只读查询)
    // =========================================================
    
    /**
     * 渲染 Actor 使用情况（只读）
     * <p>显示该 Actor 在哪些 Timeline/Track 中被使用
     *
     * @param actor Actor 实例
     */
    private void renderActorUsage(Actor actor) {
        TimelineModel timeline = DirectorServices.get().containerTimeline().getTimelineModel();
        if (timeline == null) return;
        if (!Card.begin("actorProject8", ActorPropertyAdapterI18n.tr("gui.director.actor.identity.tracks"))) { Card.end(); return; }
        try {
            var tracks = ActorUsageQuery.findTimelineTracksUsingActor(timeline, actor.getActorId());
            if (tracks.isEmpty()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.no_track"));
                ImGui.beginDisabled(timeline.isPlaying() || timeline.isScrubbing());
                if (ImGui.smallButton(ActorPropertyAdapterI18n.tr("gui.director.actor.binding.create"))) {
                    try {
                        var created = com.director.ui.actor.ActorTrackBindingEditing.create(timeline, actor);
                        focusTrack(timeline, created);
                    } catch (IllegalStateException | IllegalArgumentException failure) {
                        LOGGER.warn("Cannot bind actor track: {}", failure.getMessage());
                    }
                }
                ImGui.endDisabled();
                return;
            }
            for (int index = 0; index < tracks.size(); index++) {
                var track = tracks.get(index);
                if (ImGui.selectable(track.getName() + "##actorTrack" + index)) focusTrack(timeline, track);
            }
        } finally {
            Card.end();
        }
    }

    private void focusTrack(TimelineModel timeline, TimelineTrack track) {
        timeline.selectItem(track, false);
        DirectorServices.get().uiSelection().selectTrack(track);
    }

    // =========================================================
    // Place Actor at Camera
    // =========================================================
    
    /** Add appearance at camera — new Spawn only. */
    private void placeActorAtCamera(Actor actor) {
        if (actor == null) return;
        var cameraSample = sampleCameraOrNull();
        var timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (cameraSample == null || timelineModel == null) {
            LOGGER.warn("[ActorProjectPropertyAdapter] 无法添加出场：摄像机或时间线不可用");
            return;
        }
        try {
            com.director.ui.actor.placement.ActorPlacementEditing.place(timelineModel, ActorRegistryManager.getInstance(), actor,
                    new org.joml.Vector3f((float) cameraSample.position().x, (float) cameraSample.position().y, (float) cameraSample.position().z),
                    new org.joml.Vector3f(cameraSample.yaw(), 0f, 0f));
            ActorSelectionHub.selectActor(actor.getActorId());
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            com.director.ui.actor.placement.ActorPlacementEditing.reportFailure(actor.getActorId(), unavailable.getMessage());
            LOGGER.warn("无法添加出场：{}", unavailable.getMessage());
        }
    }

    /** Adjust position at camera — rewrite current editable clip; never creates a new Spawn. */
    private void relocateActorAtCamera(Actor actor) {
        if (actor == null) return;
        var cameraSample = sampleCameraOrNull();
        var timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (cameraSample == null || timelineModel == null) {
            LOGGER.warn("[ActorProjectPropertyAdapter] 无法调整位置：摄像机或时间线不可用");
            return;
        }
        try {
            com.director.ui.actor.placement.ActorPlacementEditing.relocate(timelineModel, ActorRegistryManager.getInstance(), actor,
                    new org.joml.Vector3f((float) cameraSample.position().x, (float) cameraSample.position().y, (float) cameraSample.position().z),
                    new org.joml.Vector3f(cameraSample.yaw(), 0f, 0f));
            ActorSelectionHub.selectActor(actor.getActorId());
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            com.director.ui.actor.placement.ActorPlacementEditing.reportFailure(actor.getActorId(), unavailable.getMessage());
            LOGGER.warn("无法调整位置：{}", unavailable.getMessage());
        }
    }

    private static com.director.timeline.playback.camera.CameraSample sampleCameraOrNull() {
        net.minecraft.client.MinecraftClient client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.world == null) return null;
        return com.director.timeline.playback.camera.CameraAccessor.sampleFromGameCamera(client);
    }
    
    // =========================================================
    // Delete actor
    // =========================================================
    
    private void openDeleteConfirm(UUID actorId) {
        deletingActorId = actorId;
        deleteConfirmOpen = true;
    }
    
    /** Render once from the global dialog layer, outside all panel and item ID scopes. */
    public void renderDeleteConfirmPopup() {
        ActorRegistry actorRegistry = ActorRegistryManager.getInstance();
        if (!deleteConfirmOpen || deletingActorId == null) {
            return;
        }
        
        String deletePopup = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.POPUP_DELETE)
                + "###DirectorDeleteActorConfirm";
        if (!ImGui.isPopupOpen(deletePopup)) ImGui.openPopup(deletePopup);
        var viewport = ImGui.getMainViewport();
        ImGui.setNextWindowPos(viewport.getCenterX(), viewport.getCenterY(), imgui.flag.ImGuiCond.Appearing, 0.5f, 0.5f);
        imgui.type.ImBoolean open = new imgui.type.ImBoolean(true);
        ImGui.setNextWindowSizeConstraints(UITheme.scaled(360f), 0f, UITheme.scaled(560f), Float.MAX_VALUE);
        if (ImGui.beginPopupModal(deletePopup, open, imgui.flag.ImGuiWindowFlags.AlwaysAutoResize)) {
            try {
                if (!open.get() || ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
                    ImGui.closeCurrentPopup();
                    deleteConfirmOpen = false;
                    deletingActorId = null;
                    return;
                }
                Optional<Actor> actorOpt = actorRegistry.getActor(deletingActorId);
                if (actorOpt.isEmpty()) {
                    ImGui.closeCurrentPopup();
                    deleteConfirmOpen = false;
                    deletingActorId = null;
                    return;
                }
            
                Actor actor = actorOpt.get();
            
                ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.DELETE_CONFIRM));
                InlineNotice.draw(InlineNotice.Level.ERROR,
                        ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.DELETE_ACTOR_FMT,
                                actor.getName(), ActorPropertyAdapterI18n.actorTypeLabel(actor.getType())));
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.DELETE_UNDO_WARNING));

                ImGui.separator();

                if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DELETE))) {
                    deleteActor(actorRegistry, deletingActorId);
                
                    ImGui.closeCurrentPopup();
                    deleteConfirmOpen = false;
                    deletingActorId = null;
                }
            
                ImGui.sameLine();
            
                if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL))) {
                    ImGui.closeCurrentPopup();
                    deleteConfirmOpen = false;
                    deletingActorId = null;
                }
            
            } finally {
                ImGui.endPopup();
            }
        }
        if (!open.get()) {
            deleteConfirmOpen = false;
            deletingActorId = null;
        }
    }
    
    /**
     * Clone appearance into a new Actor UUID so two identical-looking people can be placed.
     * Does not create a timeline track — place the clone afterwards.
     */
    private void cloneActor(Actor source) {
        if (source == null) return;
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        ActorRegistry registry = ActorRegistryManager.getInstance();
        try {
            Actor clone = com.director.ui.actor.ActorProjectEditing.cloneActor(model, registry, source);
            selectActor(clone);
            editActor(clone);
            LOGGER.info("[ActorProjectPropertyAdapter] Cloned actor {} -> {} ({})",
                    source.getActorId(), clone.getActorId(), clone.getName());
        } catch (IllegalArgumentException | IllegalStateException failure) {
            LOGGER.warn("[ActorProjectPropertyAdapter] Clone actor failed: {}", failure.getMessage());
        }
    }

    /**
     * Explicit instance deletion uses one history command, including unused actors.
     * Skin assets are retained so undo can restore the original appearance.
     */
    private void deleteActor(ActorRegistry actorRegistry, UUID actorId) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        com.director.ui.actor.ActorDeletionService.delete(model, actorRegistry, actorId);
        if (actorId != null && !actorRegistry.contains(actorId) && actorId.equals(selectedActorId)) selectedActorId = null;
    }

}
