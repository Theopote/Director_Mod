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
    
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorProjectPropertyAdapter.class);
    private static final float DEFAULT_CLIP_DURATION = 5.0f;
    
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
        
            PropertyRow.label("搜索演员");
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
                    ImGui.setTooltip("清空搜索");
                }
            }
            PropertyRow.field("类型筛选");
            if (ImGui.beginCombo("##actorTypeFilter", actorTypeFilter == null ? "全部类型" : ActorPropertyAdapterI18n.actorTypeLabel(actorTypeFilter))) {
                if (ImGui.selectable("全部类型", actorTypeFilter == null)) actorTypeFilter = null;
                for (var type : ActorType.values()) {
                    if (ImGui.selectable(ActorPropertyAdapterI18n.actorTypeLabel(type), type == actorTypeFilter)) actorTypeFilter = type;
                }
                ImGui.endCombo();
            }
            String query = actorSearch.get().strip().toLowerCase(java.util.Locale.ROOT);
            var filtered = actors.stream().filter(actor -> actorTypeFilter == null || actor.getType() == actorTypeFilter)
                    .filter(actor -> (actor.getName() + " (" + ActorPropertyAdapterI18n.actorTypeLabel(actor.getType()) + ")")
                            .toLowerCase(java.util.Locale.ROOT).contains(query)).toList();
            if (filtered.isEmpty()) { ImGui.textDisabled("没有匹配的演员"); return false; }
            ImGui.beginChild("##actorBrowserRows", 0, Math.clamp(ImGui.getContentRegionAvailY() * .6f, UITheme.scaled(100f), UITheme.scaled(320f)), true);
            try {
                imgui.ImGuiListClipper.forEach(filtered.size(), new imgui.callback.ImListClipperCallback() {
                    @Override public void accept(int index) {
                        Actor actor = filtered.get(index);
                        String label = actor.getName() + " (" + ActorPropertyAdapterI18n.actorTypeLabel(actor.getType()) + ")";
                ImGui.pushID(actor.getActorId().toString());
                String placeLabel = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.ADD_APPEARANCE);
                float buttonWidth = ImGui.calcTextSize(placeLabel).x + ImGui.getStyle().getFramePaddingX() * 2;
                float rowWidth = Math.max(30, ImGui.getContentRegionAvailX() - buttonWidth - ImGui.getStyle().getItemSpacingX());
                if (ImGui.selectable(label + "###actorRow", actor.getActorId().equals(selectedActorId), 0, rowWidth, 0)) selectActor(actor);
                if (ImGui.beginPopupContextItem("ActorContextMenu")) {
                    if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.EDIT))) editActor(actor);
                    if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.ADD_APPEARANCE))) ActorSelectionHub.beginPlace(actor);
                    if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CLONE))) cloneActor(actor);
                    if (ImGui.menuItem(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DELETE))) {
                        deletingActorId = actor.getActorId();
                        deleteConfirmOpen = true;
                    }
                    ImGui.endPopup();
                }
                ImGui.sameLine();
                if (ImGui.smallButton(placeLabel)) ActorSelectionHub.beginPlace(actor);
                if (ImGui.isItemHovered()) ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.PLACE_TOOLTIP));
                ImGui.popID();
                    }
                });
            } finally { ImGui.endChild(); }
            return false;
        } finally {
            Card.end();
        }
    }

    private boolean renderGroupList(ActorRegistry actorRegistry) {
        if (!Card.begin("actorProject2", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ACTOR_GROUPS))) { Card.end(); return false; }
        try {

            List<ActorGroup> groups = actorRegistry.getAllGroups();
            if (groups.isEmpty()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.NO_GROUPS));
                return false;
            }

            for(ActorGroup group:groups) {
                ImGui.pushID(group.getGroupId().toString());
                String label=ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.GROUP_LABEL_FMT,group.getName(),group.size());
                boolean selected=com.director.ui.properties.PropertyContextService.get().getActorInspection()==group;
                if(ImGui.selectable(label+"##groupRow",selected)) {
                    ActorSelectionHub.clearSelection();
                    DirectorServices.get().uiSelection().setCurrentSelection(group);
                    com.director.ui.properties.PropertyContextService.get().inspectActorObject(group);
                }
                ImGui.popID();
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
        renderGroupActionAuthoring(group);
        renderGroupPresetAuthoring(currentModel, group);
        renderGroupRouteAuthoring(group);
        renderGroupPlacement(group);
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

            var sourceRoute = sourceActorId == null ? null : ActorGroupTimelineCommandService.getInstance().findLatestRouteClip(
                    DirectorServices.get().containerTimeline().getTimelineModel(), sourceActorId);
            var routeModel = DirectorServices.get().containerTimeline().getTimelineModel();
            var routeService = ActorGroupTimelineCommandService.getInstance();
            UUID routeId = routeClips.get(group);
            if (routeId != null) sourceRoute = routeService.availableRoutes(routeModel, sourceActorId).stream()
                    .filter(c -> c.getId().equals(routeClips.get(group))).findFirst().orElse(null);
            String routeLabel = sourceRoute == null ? ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.choose")
                    : String.format("%s (%.2f–%.2f)", sourceRoute.getName(), sourceRoute.getStartTime(), sourceRoute.getEndTime());
            PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.group_route.clip"));
            if (ImGui.beginCombo("##actor_project_clip", routeLabel)) {
                for (var candidate : routeService.availableRoutes(routeModel, sourceActorId)) {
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
        
        if (Card.begin("actorProperties", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ACTOR_PROPERTIES))) {
        try {
        if (!actor.getActorId().equals(nameDraftActorId)) {
            nameDraftActorId = actor.getActorId();
            nameDraftSource = actor.getName();
            editingActorName.set(nameDraftSource);
        }
        PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NAME));
        ImGui.inputText("##actor_project_name", editingActorName);
        boolean nameActive = ImGui.isItemActive();
        if (ImGui.isItemDeactivatedAfterEdit()) {
            String newName = editingActorName.get() == null ? "" : editingActorName.get().strip();
            if (!newName.isBlank() && !newName.equals(actor.getName())) {
                var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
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
                    var timeline = DirectorServices.get().containerTimeline().getTimelineModel();
                    if (timeline != null && com.director.actor.rig.ActorRigCompatibility.canChangeType(timeline, actor.getActorId(), type)) {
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
                        }
                        incompatibleTypeActor = null;
                        modified = true;
                    } else {
                        incompatibleTypeActor = actor.getActorId();
                    }
                }
                if (isSelected) {
                    ImGui.setItemDefaultFocus();
                }
            }
            ImGui.endCombo();
        }
        if (actor.getActorId().equals(incompatibleTypeActor)) {
            ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.identity.incompatible_type"));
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

        // Scene operations — one primary entry each; placement mode as secondary option
        if (Card.begin("actor.scene", ActorPropertyAdapterI18n.tr("gui.director.actor.identity.section_scene"))) {
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.ADD_APPEARANCE) + "##addAppearancePrimary")) {
                placeActorAtCamera(actor);
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.PLACE_TOOLTIP));
            }
            ImGui.sameLine();
            if (ImGui.smallButton(ActorPropertyAdapterI18n.tr("gui.director.actor.identity.place_world") + "##beginPlaceWorld")) {
                ActorSelectionHub.beginPlace(actor);
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ADD_APPEARANCE_TIP));
            }

            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.RELOCATE) + "##relocatePrimary")) {
                relocateActorAtCamera(actor);
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.RELOCATE_AT_CAMERA));
            }

            String placementSuccess = com.director.ui.actor.placement.ActorPlacementEditing.success(actor.getActorId());
            if (!placementSuccess.isBlank()) {
                com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.INFO, placementSuccess);
            }
            String placementFailure = com.director.ui.actor.placement.ActorPlacementEditing.failure(actor.getActorId());
            if (!placementFailure.isBlank()) {
                com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.ERROR, placementFailure);
            }
        }
        Card.end();

        // Identity management
        if (Card.begin("actor.identityOps", ActorPropertyAdapterI18n.tr("gui.director.actor.identity.section_identity"))) {
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CLONE))) {
                cloneActor(actor);
            }
            ImGui.sameLine();
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.DELETE_ACTOR))) {
                openDeleteConfirm(actor.getActorId());
            }
            var rig = actor.resolveRigDefinition();
            if (rig.isPresent() && ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.track.open_pose"))) {
                com.director.ui.tools.ToolRegistry.get().activate(com.director.ui.tools.ToolRegistry.ACTOR_POSE_TOOL_ID);
            }
            if (ImGui.treeNode(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.ACTION_BRUSH))) {
                renderActionBrushSelector(actor);
                ImGui.treePop();
            }
        }
        Card.end();
        } else {
            Card.end();
        }

        modified |= renderSelectedActorGroups(actorRegistry, actor);

        ImGui.spacing();
        
        // ---- Skin / Appearance ----
        modified |= renderActorSkinSection(actor);

        ImGui.spacing();

        // ---- Usage Information (只读) ----
        renderActorUsage(actor);
        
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
                    editModelBinding(actor,rig.id(),null);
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
            bbModelRigId.set(result.rig().id());
            bbModelModelId.set(result.model().id());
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
                    } catch (Exception e) {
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
    
    /**
     * 名单点击只切换当前演员。已打开姿态工具时保留工具和同一演员的草稿。
     */
    private void selectActor(Actor actor) {
        if (actor == null) {
            selectedActorId = null;
            return;
        }
        ActorSelectionHub.selectActor(actor.getActorId());
        this.selectedActorId = actor.getActorId();
        // Identity properties: inspect Actor. Do not demote SM to TRACK (that clears identity context).
        // Track association/highlight is owned by ActorSelectionHub.selectActor — do not call
        // model.selectItem again (duplicate events / clip demotion risk; UX1-R03).
        com.director.ui.properties.PropertyContextService.get().inspectActorObject(actor);
        LOGGER.debug("[ActorProjectPropertyAdapter] Selected actor in panel: {}", actor.getActorId());
    }

    /** 身份卡只从「编辑」、新建演员或轨道页「查看演员」进入。 */
    private void editActor(Actor actor) {
        if (actor == null) {
            selectedActorId = null;
            return;
        }
        ActorSelectionHub.selectActor(actor.getActorId());
        this.selectedActorId = actor.getActorId();
        com.director.ui.properties.PropertyContextService.get().inspectActorObject(actor);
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
        if (ImGui.beginPopupModal(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.POPUP_CREATE),
                imgui.flag.ImGuiWindowFlags.AlwaysAutoResize)) {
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
            
            ImGui.textWrapped(com.director.actor.rig.ActorRigCompatibility.explanation(newActorType));
            ImGui.separator();
            
            // Buttons
            if (submitOnEnter || ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CREATE))) {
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
            
            if (ImGui.button(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.CANCEL))) {
                ImGui.closeCurrentPopup();
            }
            
            if (!createError.isEmpty()) InlineNotice.draw(InlineNotice.Level.ERROR, createError);
            ImGui.endPopup();
        }
    }
    
    // =========================================================
    // Create Actor and Track（原子性操作）
    // =========================================================
    
    /**
     * 生成唯一的演员名称（检查演员和轨道名称）
     *
     * @param baseName 基础名称
     * @param actorRegistry ActorRegistry
     * @param timelineModel TimelineModel
     * @return 唯一的名称
     */
    private String generateUniqueActorName(String baseName, ActorRegistry actorRegistry, TimelineModel timelineModel) {
        if (baseName == null || baseName.isBlank()) {
            baseName = "Actor";
        }
        String trimmed = baseName.trim();
        String candidate = trimmed;
        int index = 1;

        // 检查名称是否已存在（检查演员和轨道）
        while (isNameTaken(candidate, actorRegistry, timelineModel)) {
            candidate = trimmed + index;
            index++;
        }

        return candidate;
    }

    /**
     * 检查名称是否已被使用（检查演员和轨道）
     *
     * @param name 名称
     * @param actorRegistry ActorRegistry
     * @param timelineModel TimelineModel
     * @return 如果名称已被使用则返回 true
     */
    private boolean isNameTaken(String name, ActorRegistry actorRegistry, TimelineModel timelineModel) {
        // 检查演员名称
        if (actorRegistry.hasActorWithName(name)) {
            return true;
        }

        // 检查轨道名称（特别是演员轨道）
        if (timelineModel != null) {
            for (TimelineTrack track : timelineModel.getTracks()) {
                if (track != null && name.equals(track.getName())) {
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * 创建 Actor 和 Track（原子性操作）
     * <p>与 ActorSelectorPanel.createActorAndTrack() 保持一致
     *
     * @param actorName Actor 名称
     * @param actorType Actor 类型
     */
    private void createActorAndTrack(String actorName, ActorType actorType) {
        ActorRegistry actorRegistry = ActorRegistryManager.getInstance();
        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();

        try {
            // 0️⃣ 生成唯一的名称
            String uniqueName = generateUniqueActorName(actorName, actorRegistry, timelineModel);

            // 1️⃣ Create Actor
            Actor actor = actorRegistry.createActor(uniqueName, actorType);
            ActorRef ref = new ActorRef(actor.getActorId());

            // 2️⃣ Create ActorTrack
            ActorTrack actorTrack = new ActorTrack();
            actorTrack.setActorRef(ref);
            actorTrack.setDisplayName(actor.getName());

            // 3️⃣ Create TimelineTrack with ActorTrack payload
            if (timelineModel == null) {
                LOGGER.warn("[ActorProjectPropertyAdapter] TimelineModel 未初始化，无法创建 Track");
                // 即使没有 TimelineModel，也打开新建演员的身份卡
                editActor(actor);
                return;
            }

            // 使用唯一的名称创建轨道
            TimelineTrack timelineTrack = new TimelineTrack(uniqueName, TrackType.ACTOR);
            timelineTrack.setActorTrackPayload(actorTrack);

            // 4️⃣ Add to TimelineModel
            timelineModel.addTrack(timelineTrack);

            // 5️⃣ Insert SpawnClip at current time
            float currentTime = timelineModel.getCurrentTime();
            EntitySpawnClip spawnClip = new EntitySpawnClip(
                    "Spawn",
                    currentTime,
                    currentTime + DEFAULT_CLIP_DURATION
            );
            spawnClip.setVisibleOnSpawn(true);
            actorTrack.addClip(spawnClip);
            EntityTimelineClip timelineClip = new EntityTimelineClip(spawnClip, actorTrack.getColorRgba());
            timelineTrack.addClip(timelineClip);

            // 6️⃣ Mark model as dirty (trigger save)
            timelineModel.markDirty();

            // 新建演员后打开身份卡，而不是只高亮名单。
            editActor(actor);

            LOGGER.info("[ActorProjectPropertyAdapter] 成功创建 Actor: {} ({}), ActorTrack 已添加到时间线",
                    actor.getName(), actorType);
        } catch (Exception e) {
            LOGGER.error("[ActorProjectPropertyAdapter] 创建 Actor 失败", e);
            // TODO: 如果实现了撤销/重做系统，这里应该回滚所有操作
        }
    }
    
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

    // =========================================================
    // Action Brush Selector
    // =========================================================
    
    /**
     * 渲染 Action Brush 选择器（用于涂抹式编辑）
     * <p>导演在这里选择当前绘制动作（RUN / DANCE / CARRY 等）
     */
    private void renderActionBrushSelector(Actor actor) {

        ActorActionType currentBrush = ActionBrushState.get();
        if (currentBrush != null && !com.director.actor.ActorCapabilities.of(actor).supports(currentBrush))
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.track.brush_unsupported"));
        String currentLabel = currentBrush != null
                ? ActorPropertyAdapterI18n.actionSemanticLabel(currentBrush)
                : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.NONE);

        PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.CURRENT_BRUSH));
        if (ImGui.beginCombo("##actor_project_current_brush", currentLabel)) {
            for (ActorActionType type : ActorActionType.values()) {
                if (!com.director.actor.ActorCapabilities.of(actor).supports(type)) continue;
                boolean selected = type == currentBrush;
                if (ImGui.selectable(ActorPropertyAdapterI18n.actionSemanticLabel(type), selected)) {
                    ActionBrushState.set(type);
                    LOGGER.debug("[ActorProjectPropertyAdapter] Action Brush 设置为: {}", type);
                }
                if (selected) {
                    ImGui.setItemDefaultFocus();
                }
            }
            ImGui.endCombo();
        }
        
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.BRUSH_TOOLTIP));
        }

        ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.BRUSH_HINT_FMT, currentLabel));
    }
}
