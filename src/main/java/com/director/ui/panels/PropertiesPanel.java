package com.director.ui.panels;

import com.director.export.video.VideoExportManager;
import com.director.ui.feedback.InlineNotice;
import com.director.actor.ActorRegistryManager;
import com.director.core.DirectorServices;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyAdapterContext;
import com.director.ui.properties.PropertyAdapterRegistry;
import com.director.ui.properties.PropertyContext;
import com.director.ui.properties.PropertyContextService;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.path.CameraPathType;
import com.director.ui.aware.ICommandsAware;
import com.director.ui.commands.UICommandFacade;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.TimelineSelectionProperties;
import com.director.ui.properties.adapters.ActorProjectPropertyAdapter;
import com.director.ui.properties.adapters.OrbitPathClipPropertyAdapter;
import com.director.ui.theme.UITheme;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;


/** Property panel. Picks an inspector from the current actor, tool, or timeline selection. */
public class PropertiesPanel extends AbstractPanel implements ICommandsAware {
    private static final Logger LOGGER = LoggerFactory.getLogger(PropertiesPanel.class);
    private static final DateTimeFormatter SAVE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private UICommandFacade commands;
    private OrbitPathClipPropertyAdapter orbitInspector;
    private final Consumer<Object> selectionListener = this::onSelectionChanged;

    @Override
    public void setCommands(UICommandFacade commands) {
        this.commands = commands;
    }


    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String tr(String key, Object... args) {
        return DirectorI18n.translate(key, args);
    }
    
    // ==================== 当前选择 ====================
    
    /** 当前选择的对象 */
    private Object currentSelection;
    
    /** 当前适配器 */
    private IPropertyAdapter<Object> currentAdapter;
    
    /** 上次更新时间（用于检测选择变化） */
    private long lastUpdateTime = 0;
    
    /** 更新间隔（毫秒） */
    private static final long UPDATE_INTERVAL = 100;
    
    
    // ==================== UI 状态（精简版） ====================
    
    // ==================== 面板配置 ====================

    @Override
    public String getPanelName() {
        return PanelId.PROPERTIES;
    }
    
    @Override
    public String getWindowName() {
        return PanelWindows.properties();
    }
    
    @Override
    protected int getWindowFlags() {
        return super.getWindowFlags();
    }

    @Override
    public int getPriority() {
        return 150;
    }
    
    @Override
    public boolean shouldReserveDockSpaceWhenHidden() {
        return super.shouldReserveDockSpaceWhenHidden();
    }
    
    @Override
    protected boolean shouldShowHiddenPlaceholderIndicator() {
        return false;
    }
    
    // ==================== 初始化 ====================
    
    /**
     * 构造函数
     */
    public PropertiesPanel() {
        super();
        
        // 注册选择变化监听器
        DirectorServices.get().uiSelection().addSelectionChangedListener(selectionListener);
        
        
        LOGGER.info("[PropertiesPanel] 已初始化智能属性面板");
    }
    
    // ==================== 主渲染方法 ====================

    @Override
    protected void doRender() {
        OrbitPathClipPropertyAdapter previous = orbitInspector;
        orbitInspector = null;
        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            InlineNotice.drawReason(tr("gui.director.properties.export_locked"));
            ImGui.beginDisabled();
        }
        try {
            renderInspector();
        } finally {
            if (exporting) ImGui.endDisabled();
            if (previous != null && previous != orbitInspector) {
                previous.finishEditing();
            }
        }
    }

    private void renderInspector() {
        // 定期检查选择变化（备用机制）
        long currentTime = System.currentTimeMillis();
        if (currentTime - lastUpdateTime > UPDATE_INTERVAL) {
            checkSelectionChange();
            lastUpdateTime = currentTime;
        }

        // Single arbitration path — same result as ActorPropertyPanelArbitration / tests.
        PropertyContextService svc = PropertyContextService.get();
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        switch (com.director.ui.actor.selection.ActorPropertyPanelArbitration.resolvePage()) {
            case ROOT_KEYFRAME -> {
                if (com.director.ui.timeline.render.ActorRootKeyPropertyUI.render(model)) return;
                renderProjectPanel();
            }
            case BONE_KEYFRAME -> {
                if (com.director.ui.actor.pose.ActorKeySelectionPropertyUI.render(model)) return;
                renderProjectPanel();
            }
            case ACTOR_OR_GROUP_IDENTITY -> {
                Object actorInspection = svc.getActorInspection();
                if (actorInspection != null) {
                    var adapter = PropertyAdapterRegistry.getAdapterFor(null, actorInspection);
                    if (adapter != null) {
                        try {
                            UITheme.title(adapter.getAdapterName());
                            if (adapter.renderProperties(actorInspection, PropertyAdapterContext.of(1f, false))) {
                                if (model != null) model.markDirty();
                            }
                        } catch (Exception e) {
                            LOGGER.error("[PropertiesPanel] 渲染演员属性时出错", e);
                            renderErrorMessage(e);
                        }
                        return;
                    }
                }
                renderProjectPanel();
            }
            case ACTIVE_TOOL -> {
                Object target = svc.getContextTarget();
                if (target != null) {
                    var ad = PropertyAdapterRegistry.getAdapterFor(PropertyContext.TOOL, target);
                    if (ad != null) {
                        currentSelection = target;
                        currentAdapter = ad;
                        try {
                            UITheme.title(ad.getAdapterName());
                            if (ad.renderProperties(target, PropertyAdapterContext.of(1f, false))) {
                                if (model != null) model.markDirty();
                            }
                        } catch (Exception e) {
                            LOGGER.error("[PropertiesPanel] 渲染 TOOL 属性时出错", e);
                            renderErrorMessage(e);
                        }
                        return;
                    }
                }
                renderNoToolMessage();
            }
            case TIMELINE_OR_WORLD -> {
                PropertyContext ctx = svc.getCurrentContext();
                Object target = svc.getContextTarget();
                if (target == null) {
                    renderProjectPanel();
                    return;
                }
                if (ctx == PropertyContext.TIMELINE && TimelineSelectionProperties.render(model, target)) {
                    return;
                }
                var ad = PropertyAdapterRegistry.getAdapterFor(ctx, target);
                if (ad == null) {
                    currentSelection = target;
                    currentAdapter = null;
                    renderNoAdapterMessage();
                    return;
                }
                currentSelection = target;
                currentAdapter = ad;
                var adapterCtx = PropertyAdapterContext.of(1f, false);
                try {
                    if (target instanceof com.director.timeline.model.entity.EntityClip actorClip) {
                        if (renderActorClipContext(actorClip)) return;
                    } else if (!(target instanceof com.director.timeline.model.TimelineTrack track
                            && track.getType() == com.director.timeline.model.TrackType.ACTOR)) {
                        renderObjectTypeHeader();
                    }
                    if ((IPropertyAdapter<?>) ad instanceof OrbitPathClipPropertyAdapter orbit) {
                        orbitInspector = orbit;
                    }
                    boolean modified = ad.renderProperties(target, adapterCtx);
                    if (modified && model != null) model.markDirty();
                } catch (Exception e) {
                    LOGGER.error("[PropertiesPanel] 渲染 TIMELINE 属性时出错", e);
                    renderErrorMessage(e);
                }
            }
            case PROJECT_OVERVIEW -> renderProjectPanel();
        }
    }

    private void renderProjectPanel() {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        var actors = ActorRegistryManager.getInstance();
        UITheme.title(tr(DirectorLang.Properties.Overview.TITLE));

        if (model == null) {
            InlineNotice.draw(InlineNotice.Level.INFO, tr(DirectorLang.Properties.AdapterActor.Project.TIMELINE_NOT_READY));
            return;
        }

        if (com.director.ui.properties.Card.begin("properties.project.overview", tr(DirectorLang.Properties.Overview.TITLE))) {
            long cameras = model.getTracks().stream().filter(track -> track.getType() == TrackType.CAMERA).count();
            PropertyRow.value(tr(DirectorLang.Properties.Overview.DURATION),
                    tr(DirectorLang.Properties.Overview.SECONDS, model.getDuration()));
            PropertyRow.value(tr(DirectorLang.Properties.Overview.CAMERAS), Long.toString(cameras));
            PropertyRow.value(tr(DirectorLang.Properties.Overview.ACTORS), Integer.toString(actors.size()));
            PropertyRow.value(tr(DirectorLang.Properties.Overview.TRACKS), Integer.toString(model.getTrackCount()));
            var lastSaved = model.getLastTimelineSave();
            PropertyRow.value(tr(DirectorLang.Properties.Overview.LAST_SAVE),
                    lastSaved == null ? tr(DirectorLang.Properties.Overview.NEVER_SAVED)
                            : SAVE_TIME.format(lastSaved.atZone(ZoneId.systemDefault())));
        }
        com.director.ui.properties.Card.end();

        boolean busy = model.isPlaying() || model.isScrubbing();
        var timeline = commands == null ? null : commands.timeline();
        IPropertyAdapter<?> adapter = PropertyAdapterRegistry.getAdapterFor("ACTOR_PROJECT");
        ActorProjectPropertyAdapter actorProject = adapter instanceof ActorProjectPropertyAdapter ap ? ap : null;
        boolean openCreateActor = false;

        if (com.director.ui.properties.Card.begin("properties.project.actions", tr("gui.director.properties.quick_create"))) {
            if (busy) {
                InlineNotice.drawReason(tr(model.isPlaying()
                        ? "gui.director.properties.create_busy_playing"
                        : "gui.director.properties.create_busy_scrubbing"));
            }
            float spx = ImGui.getStyle().getItemSpacing().x;
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;
            float btnW = actorProject != null
                    ? Math.max(UITheme.scaled(80f), (ImGui.getContentRegionAvailX() - spx) * 0.5f)
                    : -1f;

            ImGui.beginDisabled(busy || timeline == null);
            if (ImGui.button(tr(DirectorLang.Properties.Overview.NEW_CAMERA), btnW, btnH)) {
                if (timeline != null) {
                    timeline.addCameraTrack(CameraPathType.CUSTOM);
                }
            }
            ImGui.endDisabled();

            if (actorProject != null) {
                ImGui.sameLine();
                ImGui.beginDisabled(busy);
                openCreateActor = ImGui.button(tr(DirectorLang.Properties.AdapterActor.Project.ADD_ACTOR), btnW, btnH);
                ImGui.endDisabled();
            }
        }
        com.director.ui.properties.Card.end();

        if (actorProject != null) {
            actorProject.renderCreateActorDialog(openCreateActor);
        }
    }

    /**
     * 工具上下文下无当前工具时显示
     */
    private void renderNoToolMessage() {
        UITheme.colored(UITheme.Semantic.WARNING, Icons.WARNING + " " + tr(DirectorLang.Properties.NO_TOOL));
        UITheme.label(tr(DirectorLang.Properties.SELECT_TOOL_HINT), UITheme.DarkTheme.TEXT);
    }
    
    /**
     * Selection change callback.
     */
    private void onSelectionChanged(Object newSelection) {
        LOGGER.debug("[PropertiesPanel] Selection changed event: {} → {}",
            currentSelection != null ? currentSelection.getClass().getSimpleName() : "null",
            newSelection != null ? newSelection.getClass().getSimpleName() : "null");
        
        updateSelection(newSelection);
    }
    
    /**
     * 检查选择是否变化
     */
    private void checkSelectionChange() {
        Object newSelection = DirectorServices.get().uiSelection().getCurrentSelection();
        if (newSelection != currentSelection) {
            updateSelection(newSelection);
        }
    }
    
    /**
     * 更新当前选择和适配器
     * <p>注意：v5.0 后，此方法主要用于向后兼容。
     * 新的 SelectionType 系统在 doRender() 中直接处理。
     */
    private void updateSelection(Object newSelection) {
        currentSelection = newSelection;
        currentAdapter = PropertyAdapterRegistry.getAdapterFor(newSelection);
        
        if (newSelection != null) {
            LOGGER.debug("[PropertiesPanel] 选中对象: {} ({})", 
                newSelection.getClass().getSimpleName(),
                currentAdapter != null ? "有适配器" : "无适配器");
        } else {
            LOGGER.debug("[PropertiesPanel] 清除选择");
        }
    }
    
    /**
     * 渲染对象类型标题
     */
    private boolean renderActorClipContext(com.director.timeline.model.entity.EntityClip clip) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        var wrapper = clip.getTimelineClip();
        var track = wrapper == null ? null : wrapper.getParentTrack();
        if (model == null || track == null || !model.getAllTracks().contains(track)
                || !track.getClips().contains(wrapper)) return false;

        UITheme.title(clip.getName());
        // Ancestry: Actor › Track(role) › Clip (› Interval). Track navigation is the breadcrumb middle segment
        // (no duplicate "打开轨道 · Actor1" button — that repeated the same action under a same-looking name).
        java.util.List<String> detail = java.util.List.of();
        if (clip instanceof com.director.timeline.model.entity.EntitySpawnClip spawn) {
            var interval = com.director.ui.properties.PropertyContextService.get().inspectedActorInterval(spawn);
            if (interval != null && interval.getName() != null && !interval.getName().isBlank()) {
                detail = java.util.List.of(interval.getName());
            }
        }
        if (com.director.ui.properties.actor.ActorPropertyBreadcrumb.render(track, clip, null, detail))
            return true;

        ImGui.beginDisabled(track.isLocked() || model.isPlaying() || model.isScrubbing()
                || com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging()
                || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging());
        if (ImGui.checkbox(tr("gui.director.actor.clip_inspector.mute_clip"), clip.isMuted())) {
            boolean before = clip.isMuted();
            com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                    new com.director.ui.timeline.commands.StateChangeCommand(model,
                            tr("gui.director.actor.clip_inspector.mute_clip"),
                            () -> clip.setMuted(before), () -> clip.setMuted(!before)));
        }
        ImGui.endDisabled();
        return false;
    }

    private void renderObjectTypeHeader() {
        // 各专用适配器均自行渲染 UITheme.title(...)，此处仅在无适配器时显示回退类型标签，避免顶部双标题重复
        if (currentAdapter == null && currentSelection != null) {
            String typeName = currentSelection.getClass().getSimpleName();
            UITheme.label(tr(DirectorLang.Properties.OBJECT_LABEL, typeName), UITheme.DarkTheme.TEXT);
            UITheme.separator();
        }
    }
    
    /**
     * 渲染无适配器消息
     */
    private void renderNoAdapterMessage() {
        UITheme.title(Icons.WARNING + " " + tr(DirectorLang.Properties.NO_ADAPTER_TITLE));
        String typeName = currentSelection == null ? "null" : currentSelection.getClass().getSimpleName();
        InlineNotice.draw(InlineNotice.Level.WARNING, tr(DirectorLang.Properties.NO_ADAPTER_MESSAGE, typeName));
    }

    /**
     * 渲染错误消息
     */
    private void renderErrorMessage(Exception e) {
        UITheme.title(Icons.ERROR + " " + tr(DirectorLang.Properties.RENDER_ERROR_TITLE));
        InlineNotice.draw(InlineNotice.Level.ERROR, tr(DirectorLang.Properties.RENDER_ERROR_MESSAGE));

        if (com.director.ui.properties.Card.begin("properties.error.details", tr(DirectorLang.Properties.ERROR_DETAILS))) {
            PropertyRow.value(tr("gui.director.properties.error_type"), e.getClass().getSimpleName());
            String msg = e.getMessage() != null ? e.getMessage() : tr(DirectorLang.Properties.NO_MESSAGE);
            ImGui.textWrapped(tr(DirectorLang.Properties.ERROR_MESSAGE, msg));
        }
        com.director.ui.properties.Card.end();

        if (ImGui.button(Icons.REFRESH + " " + tr(DirectorLang.Properties.CLEAR_SELECTION_RETRY), -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
            DirectorServices.get().uiSelection().clearSelection();
            updateSelection(null);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(tr(DirectorLang.Properties.CLEAR_SELECTION_TOOLTIP));
        }
    }
    
    // ==================== 生命周期 ====================
    
    @Override
    protected void onContentUnavailable() {
        finishOrbitInspector();
        com.director.ui.lighting.PointLightParameterEditing.finish();
        // Shared actor drafts remain valid in the timeline inspector.
    }

    @Override
    public void dispose() {
        try {
            finishOrbitInspector();
            com.director.ui.lighting.PointLightParameterEditing.finish();
        } finally {
            DirectorServices.get().uiSelection().removeSelectionChangedListener(selectionListener);
            super.dispose();
            LOGGER.debug("[PropertiesPanel] 已销毁");
        }
    }

    private void finishOrbitInspector() {
        if (orbitInspector != null) {
            orbitInspector.finishEditing();
            orbitInspector = null;
        }
    }
}
