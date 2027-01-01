package com.director.ui.panels;

import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.timeline.commands.*;
import com.director.core.container.Container;
import com.director.core.container.ContainerManager;
import com.director.ui.timeline.dialog.*;
import com.director.ui.timeline.interaction.*;
import com.director.ui.timeline.menu.TimelineContextMenu;
import com.director.ui.timeline.menu.TimelineContextMenuFactory;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.entity.EntityClipKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.render.TimelineColors;
import com.director.ui.timeline.render.TimelineRenderer;
import com.director.ui.timeline.audio.TimelineAudioService;
import com.director.ui.timeline.state.*;
import com.director.ui.timeline.ui.CameraGraphEditor;
import com.director.ui.timeline.ui.TimelineControlBar;
import com.director.ui.timeline.ui.TimelineHistoryStrip;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.playback.camera.CameraRuntime;
import com.director.timeline.playback.camera.TimelineCameraController;
import com.director.timeline.playback.season.TimelineSeasonController;
import com.director.timeline.playback.time.TimelineWorldController;
import com.director.timeline.playback.weather.TimelineWeatherController;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.navigation.TimelineViewRange;
import com.director.timeline.snapping.TimelineSnapping;
import net.minecraft.client.MinecraftClient;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.type.ImBoolean;
import imgui.ImDrawList;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiFocusedFlags;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
// ⚠️ GLFW 导入已不再使用（时间线快捷键已迁移到 ShortcutDispatcher）

/**
 * Director 专业级时间轴面板（架构重构版 v8.0）
 * <p>
 * 基于完全分离的 MVC 架构设计，
 * <ul>
 *   <li>✅ Model: {@link TimelineModel} - 时间数据模型</li>
 *   <li>✅ View: {@link TimelineRenderer} - 时间线渲染逻辑</li>
 *   <li>✅ Controller: {@link TimelinePanel} - 中央协调器</li>
 *   <li>⚙ Command Pattern: 完整的撤销/重做</li>
 *   <li>⚙ Interaction Handler: 专职交互处理器</li>
 *   <li>✅ Control Bar: 独立的工具栏组件</li>
 *   <li>⚙ Context Menu Factory: 菜单工厂模式</li>
 *   <li>✅ Drag & Drop Handler: 专职的拖放处理器</li>
 *   <li>✅ Navigation Handler: 专职的导航缩放处理器</li>
 *   <li>✅ Track Controller: 专职的轨道管理控制器</li>
 * </ul>
 * </p>
 *
 * <p>
 * 拆分原则，
 * <ul>
 *   <li>{@link TimelineDragAndDropHandler} - 处理拖放选段和标签管理</li>
 *   <li>{@link TimelineNavigationHandler} - 处理视图缩放、滚动和平移</li>
 *   <li>{@link TimelineTrackController} - 处理轨道的 CRUD 操作和菜单项</li>
 * </ul>
 * </p>
 *
 * @author Director Team
 * @version 8.0 - 职责拆分优化
 * @since 1.0
 */
public class TimelinePanel extends AbstractPanel
        implements TimelineInteractionHandler.InteractionCallbacks,
        TimelineControlBar.Callbacks,
        ContainerManager.ContainerListener,
        com.director.ui.aware.ICommandsAware,
        com.director.ui.aware.IPlaybackModelProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelinePanel.class);

    // ========== UI 布局常量（v9.0 优化：提取常量数值）==========
    /** 轨道名称编辑框的 X 偏移量（相对于窗口左侧） */
    private static final float TRACK_EDIT_OFFSET_X = 28f;
    /** 轨道名称编辑框的 Y 偏移量（相对于轨道顶部） */
    private static final float TRACK_EDIT_OFFSET_Y = 6f;
    /** 轨道名称编辑框宽度需要减去的值（为右侧控件留出空间） */
    private static final float TRACK_EDIT_WIDTH_SUBTRACT = 65f;
    /** 轨道名称编辑框的最小宽度（防止过小无法输入） */
    private static final float TRACK_EDIT_MIN_WIDTH = 20f;
    /** 刻度尺最小交互的宽度（小于此值不处理交互，避免布局异常） */
    private static final float RULER_INTERACTION_MIN_WIDTH = 10f;
    /** 虚拟滚动条底部填充（像素），用于改善滚动体验 */
    private static final float DUMMY_SCROLL_PADDING = 50.0f;
    /** In/Out 标签宽度 */
    private static final float RANGE_TAG_WIDTH = 28.0f;
    /** In/Out 标签高度 */
    private static final float RANGE_TAG_HEIGHT = 14.0f;
    /** In/Out 标签与线的水平间距 */
    private static final float RANGE_TAG_GAP = 4.0f;

    // ========== 核心组件（框架优化）==========
    private final TimelineModel model;
    private final TimelineViewportState viewportState;
    private final TimelineRenderer renderer;
    private final TimelineCommandHistory commandHistory;
    private final TimelineInteractionManager interactionManager;
    private final TimelineInteractionHandler interactionHandler;
    private final TimelineControlBar controlBar;
    private final TimelineHistoryStrip historyStrip = new TimelineHistoryStrip();
    private final CameraGraphEditor cameraGraphEditor = new CameraGraphEditor();
    private boolean cameraGraphOpen;
    private boolean historyOpen;
    private boolean playheadFollow = true;
    private enum RangeDrag { NONE, IN, OUT }
    private RangeDrag rangeDrag = RangeDrag.NONE;
    private float rangeDragTime;
    private Float rangeDragIn;
    private Float rangeDragOut;
    private float rangeDragPlayhead;
    private float rangeDragOriginX;
    private final TimelineAudioService audioService = TimelineAudioService.getInstance();
    
    // ⭐ Facade 架构：命令门面（用于控制命令，如播放/暂停/跳转）
    private com.director.ui.commands.UICommandFacade commands;
    
    // ⭐ v1.1：焦点状态追踪（用于快捷键上下文检测）
    private static volatile boolean isTimelinePanelFocused = false;
    
    /**
     * 检查 TimelinePanel 是否聚焦（供 ShortcutContext 使用）
     * 
     * @return true 如果 TimelinePanel 聚焦，false 如果不聚焦
     */
    public static boolean isFocused() {
        return isTimelinePanelFocused;
    }

    // ========== 新的拆分组件 (Controllers/Handlers) ==========
    private final TimelineDragAndDropHandler dragDropHandler;
    private final TimelineNavigationHandler navigationHandler;
    private final TimelineTrackController trackController;

    // ========== UI 状态（封装优化） ==========
    private final ClipboardManager clipboard = ClipboardManager.getInstance();
    private final AutoSaveManager autoSave;
    private int dropTargetTrackIndex = -1;
    
    // ⭐ 时间标尺交互状态跟踪（用于区分点击和拖动）
    private float rulerClickStartX = -1f;
    private float rulerClickStartY = -1f;
    private static final float DRAG_THRESHOLD = 5f; // 拖动阈值（像素）
    
    // ⭐ 标记拖动状态跟踪（右键拖动标记）
    private com.director.timeline.model.TimelineMarker draggedMarker = null;
    private float markerDragStartX = -1f;
    // 右键标尺空白区菜单（跨帧保留并渲染，避免局部变量打开后丢失）
    private TimelineContextMenu rulerContextMenu = null;
    // 轨道内联重命名首帧聚焦跟踪（避免每帧反复强制聚焦打断光标）
    private TimelineTrack lastFocusedInlineTrack = null;
    // 复用独立编辑窗口关闭标志，避免每帧分配 ImBoolean
    private final ImBoolean detachedWindowOpenBuf = new ImBoolean(true);

    // ========== 常量定义 ==========
    private static final int MAX_HISTORY_SIZE = 100;
    private static final float KEYFRAME_TOLERANCE = 0.1f;
    @SuppressWarnings("unused")
    private static final float CLIP_DUPLICATE_OFFSET = 0.5f; // 预留：片段复制时的偏移量
    @SuppressWarnings("unused")
    private static final float FIXED_DELTA_TIME = 1.0f / 60.0f; // 预留：60 FPS 固定时间步长（可在updatePlayback中使用）

    public TimelinePanel() {
        this(new TimelineCommandHistory());
    }

    public TimelinePanel(TimelineCommandHistory sharedCommandHistory) {
        super();

        // 1. 初始化核心组件
        this.viewportState = new TimelineViewportState();
        this.model = new TimelineModel(viewportState, false);
        this.renderer = new TimelineRenderer(model, viewportState);
        this.commandHistory = sharedCommandHistory != null ? sharedCommandHistory : new TimelineCommandHistory();
        com.director.ui.timeline.commands.TimelineCommandBridge.bind(this.commandHistory);
        this.interactionManager = new TimelineInteractionManager();
        this.interactionHandler = new TimelineInteractionHandler(model, interactionManager, commandHistory, renderer);
        
        // ⭐ 设置拖动状态查询器（用于实时显示拖动中的关键帧位置）
        renderer.setDragStateQuery(new TimelineRenderer.DragStateQuery() {
            @Override
            public float getDraggedAutomationKeyframeTime(TimelineSelectable keyframe) {
                return interactionHandler.getDraggedAutomationKeyframeTime(keyframe);
            }
            
            @Override
            public float getDraggedClipKeyframeTime(TimelineClip clip, float keyframeTime) {
                return interactionHandler.getDraggedClipKeyframeTime(clip, keyframeTime);
            }
            
            @Override
            public float getDraggedMarkerTime(com.director.timeline.model.TimelineMarker marker) {
                return interactionHandler.getDraggedMarkerTime(marker);
            }
            
            @Override
            public float getDraggedPathClipStartTime(com.director.timeline.model.camera.path.CameraPathClip clip) {
                return interactionHandler.getDraggedPathClipStartTime(clip);
            }
            
            @Override
            public float getDraggedPathClipEndTime(com.director.timeline.model.camera.path.CameraPathClip clip) {
                return interactionHandler.getDraggedPathClipEndTime(clip);
            }

            @Override
            public boolean isSnapGuideActive() {
                return interactionHandler.isSnapGuideActive();
            }

            @Override
            public float getSnapGuideTime() {
                return interactionHandler.getSnapGuideTime();
            }

            @Override
            public boolean isSnapGuideToGrid() {
                return interactionHandler.isSnapGuideToGrid();
            }

            @Override
            public boolean isSnapGuideToClip() {
                return interactionHandler.isSnapGuideToClip();
            }

            @Override
            public boolean isSnapGuideToKeyframe() {
                return interactionHandler.isSnapGuideToKeyframe();
            }

            @Override
            public com.director.ui.timeline.interaction.TimelineClipDragHandler.ContainerDragPreview getDraggedContainerClipPreview() {
                return interactionHandler.getDraggedContainerClipPreview();
            }
        });

        // 配置历史管理
        commandHistory.setMaxHistorySize(MAX_HISTORY_SIZE);
        // 设置模型引用，使命令历史自动触发模型更新
        commandHistory.setModel(model);

        // 2. 初始化拆分出来的处理器
        this.dragDropHandler = new TimelineDragAndDropHandler(model, this::markDataChanged);
        this.navigationHandler = new TimelineNavigationHandler(model, viewportState);
        this.trackController = new TimelineTrackController(model, commandHistory, this::markDataChanged);

        // 3. 直接传递 this 作为回调对象（简洁的回调注入）
        this.interactionHandler.setCallbacks(this);
        TimelineContextMenuFactory menuFactory = TimelineContextMenuFactory.forPanel(this, model, commandHistory);
        this.interactionHandler.setMenuFactory(menuFactory);
        this.controlBar = new TimelineControlBar(model, viewportState, commandHistory, this, navigationHandler);

        // 4. 初始化自动保存管理器
        this.autoSave = new AutoSaveManager(model);

        // 注册容器-时间线关联服务
        DirectorServices.get().containerTimeline().setTimelineModel(model);
        DirectorServices.get().containerTimeline().setAudioSync(audioService);

        model.setAudioLoadHook(audioService);
        model.setClipSoundCollector(audioService);
        model.setTrackPlaybackListener(
                com.director.ui.timeline.playback.TimelineAudioController.getInstance());
        model.setPlaybackLifecycle(TimelineCameraController.getInstance()::onTimelineUiClosed);
        
        // 初始化音频服务（自动收集声音事件）
        audioService.setTimelineModel(model);
        
        // 初始化音频控制器（播放时触发声音）
        com.director.ui.timeline.playback.TimelineAudioController.getInstance().setTimelineModel(model);

        // 注册片段方块控制器，根据播放头位置控制片段方块显示
        com.director.timeline.playback.block.TimelineClipBlockController.getInstance().setTimelineModel(model);
        TimelineCameraController.getInstance().init(model);
        // ⭐ 注册时间轨道控制器，控制世界时间和太阳角度
        TimelineWorldController.getInstance().init(model);
        // ⭐ 注册季节轨道控制器，控制季节颜色和气候
        com.director.timeline.playback.season.TimelineSeasonController.getInstance().init(model);
        // ⭐ 演员轨道控制器 v2：绑定 TimelineModel 和 ActorRegistry
        // ⭐ 天气轨道控制器：v1.0 不再需要 init()，改为通过 bindActiveTrack() 绑定轨道
        // 注册模型变更监听器，用于自动激活唯一的天气轨道并同步脏状态（含自动生成的音频轨道/事件）
        model.addModelChangeListener(changeType -> {
            com.director.timeline.playback.weather.TimelineWeatherController.getInstance().checkAndAutoActivate();
            if (model.isSuppressPersistenceWrites()) {
                return;
            }
            // Phase 2.8-B / B01: actor & asset edits emit "model_changed" via markDirty().
            // Mark workspace dirty so AutoSave / Reload / close-guard see unsaved edits even when
            // TimelineModel's 1s save throttle skips the immediate disk write.
            // Use autoSave.markDirty() only — markDataChanged() would double-bump editRevision.
            if ("model_changed".equals(changeType)
                    || "timeline_reset".equals(changeType)
                    || "project_restored".equals(changeType)) {
                autoSave.markDirty();
                return;
            }
            if ("track_added".equals(changeType)
                    || "track_removed".equals(changeType)
                    || "track_moved".equals(changeType)
                    || "audio_generated".equals(changeType)) {
                markDataChanged();
            }
        });
        // 初始化时检查并自动激活唯一的天气轨道
        com.director.timeline.playback.weather.TimelineWeatherController.getInstance().checkAndAutoActivate();

        // 注册容器监听器，用于同步容器名称变更到时间线片段
        DirectorServices.get().containers().addListener(this);

        // 初始化对话框
        ClipRenameDialog.initialize(model, commandHistory);
        ClipLengthDialog.initialize(commandHistory, model);
        ClipBindingDialog.initialize(model, commandHistory, this::markDataChanged);
        TrackRenameDialog.initialize(model, commandHistory, this::markDataChanged);

        // ⭐ v1.2 改进：在 TimelinePanel 初始化时绑定 Orchestrator（生命周期节点）
        // 这避免了每帧 bindModel，确保模型绑定只在生命周期节点发生
        com.director.ui.timeline.playback.PlaybackOrchestrator.get().bindModel(model);
    }

    private static boolean isExporting() {
        return com.director.export.video.VideoExportManager.getInstance().isExporting();
    }

    private void resetLocalRulerInteractions() {
        rangeDrag = RangeDrag.NONE;
        rulerClickStartX = -1f;
        rulerClickStartY = -1f;
        draggedMarker = null;
        markerDragStartX = -1f;
        lastFocusedInlineTrack = null;
    }

    /**
     * 是否有进行中的时间线交互（拖动片段、框选、入/出点拖动、标记拖动等），供 ShortcutDispatcher 路由 Esc。
     */
    public boolean isInteractionActive() {
        return interactionManager.isInteracting()
                || renderer.isActorKeyInteractionActive()
                || rangeDrag != RangeDrag.NONE
                || draggedMarker != null;
    }

    /**
     * 取消进行中的时间线交互（Esc 快捷键）。
     */
    public void cancelInteraction() {
        resetLocalRulerInteractions();
        renderer.cancelActorKeyInteraction();
        interactionHandler.cancelAllInteractionsSilently();
    }

    @Override
    public String getPanelName() {
        return PanelId.TIMELINE;
    }

    @Override
    public String getWindowName() {
        return PanelWindows.timeline();
    }

    @Override
    public void setVisible(boolean visible) {
        boolean wasVisible = isVisible();
        super.setVisible(visible);
        if (wasVisible && !visible) {
            onContentUnavailable();
        }
    }

    @Override
    protected void onContentUnavailable() {
        isTimelinePanelFocused = false;
        resetLocalRulerInteractions();
        rulerContextMenu = null;
        renderer.cancelActorKeyInteraction();
        interactionHandler.cancelAllInteractionsSilently();
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        isTimelinePanelFocused = false;
        resetLocalRulerInteractions();
        rulerContextMenu = null;

        LOGGER.debug("[TimelinePanel] 开始清理面板资源");
        renderer.cancelActorKeyInteraction();

        // 1. 静默取消所有交互（不通知 CameraController）
        interactionHandler.cancelAllInteractionsSilently();

        // 2. 强制 UI 状态归零
        model.setScrubbing(false);
        // 不改 isPlaying，由上层控制

        // 3. 清理监听器，防止内存泄漏
        try {
            DirectorServices.get().containers().removeListener(this);
            LOGGER.debug("[TimelinePanel] 已移除容器监听器");
        } catch (Exception e) {
            LOGGER.warn("[TimelinePanel] 移除容器监听器失败: {}", e.getMessage());
        }

        // 4. 清理音频服务资源
        if (audioService != null) {
            try {
                audioService.dispose();
                LOGGER.debug("[TimelinePanel] 已清理音频服务");
            } catch (Exception e) {
                LOGGER.warn("[TimelinePanel] 清理音频服务失败: {}", e.getMessage());
            }
        }

        LOGGER.debug("[TimelinePanel] 面板资源清理完成");
    }
    
    private boolean disposed = false;

    @Override
    protected int getWindowFlags() {
        return ImGuiWindowFlags.NoCollapse;
    }

    @Override
    protected void doRender() {
        // ✅ 只有时间线面板聚焦时才启用时间线快捷键上下文，避免影响其他面板输入
        // 注意：ImGui.isWindowFocused() 必须在 ImGui.begin() 之后调用（已在 AbstractPanel.render() 中确保）
        boolean focused = ImGui.isWindowFocused(ImGuiFocusedFlags.RootAndChildWindows);
        
        // ⭐ v1.1：更新焦点状态（供 ShortcutContext / ShortcutDispatcher 使用，如 Delete、播放等键盘快捷键）
        // 仅用 focused：键盘快捷键在窗口（或其子窗口）有焦点时即可生效，不要求鼠标悬停；
        // 否则选中片段/关键帧后鼠标移开再按 Delete 会无反应。
        isTimelinePanelFocused = focused;
        
        // 调试日志（仅在 trace 级别）
        if (LOGGER.isTraceEnabled() && focused) {
            LOGGER.trace("[TimelinePanel] 窗口聚焦状态已更新: focused={}", true);
        }

        // ⚠️ 播放子系统 tick 已迁移到 DirectorScreen.tick()（Facade 架构）
        // 所有播放相关的 Controller 更新现在通过 commands.playback().tick(deltaTime) 统一处理
        // 这确保了播放逻辑不依赖于 TimelinePanel 的可见性，与 Menu/Toolbar/Shortcut 的行为一致
        
        // 3. 渲染控制栏（优先给专职的组件）
        renderControlBar();

        // 4. 渲染时间线画布
        renderTimelineCanvas();

        // 5. 渲染新建轨道菜单（委托给 TrackController）
        trackController.renderAddTrackMenu();

        // 6. 上下文菜单现在在子窗口内渲染（见 renderTimelineCanvas 方法）
        // 这样可以确保 popup 在正确的窗口上下文中间显示

        renderDetachedEditors();

        // 7. 自动保存：开关和间隔统一从 DirectorConfig 读取
        autoSave.tick();
    }

    private void renderDetachedEditors() {
        renderDetachedWindow(cameraGraphOpen, com.director.i18n.DirectorLang.Timeline.CAMERA_GRAPH_TITLE,
                "###DirectorCameraGraph", UITheme.scaled(640f), UITheme.scaled(280f),
                UITheme.scaled(24f), UITheme.scaled(40f), open -> cameraGraphOpen = open,
                () -> cameraGraphEditor.render(model, commandHistory,
                        TimelineViewRange.start(viewportState.getScrollX(), viewportState.getPixelsPerSecond()),
                        TimelineViewRange.end(viewportState.getScrollX(), cachedContentW,
                                viewportState.getPixelsPerSecond(), model.getDuration())));
        renderDetachedWindow(historyOpen, com.director.i18n.DirectorLang.Timeline.COMMAND_HISTORY_TITLE,
                "###DirectorTimelineHistory", UITheme.scaled(420f), UITheme.scaled(320f),
                UITheme.scaled(24f), UITheme.scaled(340f), open -> historyOpen = open,
                () -> historyStrip.render(commandHistory));
    }

    /** A movable window. It is not a child of the timeline, so the timeline keeps its own height. */
    private void renderDetachedWindow(boolean open, String titleKey, String windowId, float width, float height,
                                      float xOffset, float yOffset, java.util.function.Consumer<Boolean> setOpen,
                                      Runnable content) {
        if (!open) return;
        String title = com.director.i18n.DirectorI18n.translate(titleKey) + windowId;
        ImGui.setNextWindowSize(width, height, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowPos(ImGui.getWindowPosX() + xOffset, ImGui.getWindowPosY() + yOffset, ImGuiCond.FirstUseEver);
        detachedWindowOpenBuf.set(true);
        com.director.ui.imgui.ImGuiStateChecker.recordBegin("Panel", title);
        try {
            if (ImGui.begin(title, detachedWindowOpenBuf, 0)) {
                boolean exporting = isExporting();
                if (exporting) ImGui.beginDisabled();
                try {
                    content.run();
                } finally {
                    if (exporting) ImGui.endDisabled();
                }
            }
        } finally {
            ImGui.end();
            com.director.ui.imgui.ImGuiStateChecker.recordEnd("Panel", title);
        }
        if (!detachedWindowOpenBuf.get()) setOpen.accept(false);
    }

    // ⚠️ updatePlayback() 方法已迁移到 PlaybackCommandsImpl.tick()（Facade 架构）
    // 播放系统 tick 现在通过 commands.playback().tick(deltaTime) 统一处理
    // 这确保了播放逻辑不依赖于 TimelinePanel 的可见性，与 Menu/Toolbar/Shortcut 的行为一致
    // 
    // 自动跟随功能（ensurePlayheadVisible）保留在 TimelinePanel 中，因为它是 UI 视图相关的功能
    // 需要在播放 tick 后调用，这可以通过监听播放状态变化来实现

    /**
     * 存储的可视区域参数（用于自动跟随功能）
     * 这些值在 renderTimelineCanvas() 中更新，用于自动跟随功能
     */
    private float cachedContentX = 0f;
    private float cachedContentW = 0f;
    private static final float PLAYHEAD_MARGIN = 50f; // 播放头距离可见区域边缘的最小距离（像素）

    /**
     * 确保播放头始终在可见区域内（自动跟随功能）
     *
     * <p>类似于 Premiere Pro 等专业视频编辑软件，播放时标记始终不跑出屏幕外。
     * 如果播放头超出可见范围，自动调整 scrollX 使播放头保持在可见区域内。
     *
     * <p>v9.0 优化：防止与用户手动导航冲突
     * <ul>
     *   <li>如果用户正在拖动滚动条、平移视图或进行其他交互，暂停自动跟随</li>
     *   <li>避免用户在查看其他区域时被强制拉回播放头位置，导致画面抖动或操作失效</li>
     * </ul>
     */
    private void ensurePlayheadVisible() {
        // 只有在有效区域时才执行自动跟随
        if (cachedContentW <= 0) {
            return;
        }

        // ⭐ v9.0 优化：防止与用户手动导航冲突
        // 如果用户按下了鼠标（可能在拖动滚动条、平移视图或进行其他交互），临时禁用自动跟随
        // 这允许用户在播放过程中自由查看其他区域，而不会被强制拉回播放头位置
        if (ImGui.isMouseDown(ImGuiMouseButton.Left) ||
                ImGui.isMouseDown(ImGuiMouseButton.Middle) ||
                ImGui.isMouseDown(ImGuiMouseButton.Right)) {
            return;
        }

        // 检查是否有任何活跃的 ImGui 控件（如滑块、输入框等）。
        // 普通 hover 不应暂停自动跟随，否则鼠标停在时间线面板上时播放头会跑出视野。
        if (ImGui.isAnyItemActive()) {
            return;
        }

        // 委托给 NavigationHandler 处理
        navigationHandler.ensurePlayheadVisible(cachedContentX, cachedContentW, PLAYHEAD_MARGIN);
    }

    private boolean isPlaybackActive() {
        if (commands != null && commands.playback() != null) {
            return commands.playback().isPlaying();
        }
        return model != null && model.isPlaying();
    }

    /**
     * 标记数据已修改（委托给 AutoSaveManager，并递增持久化编辑版本号 C3-01）
     */
    public void markDataChanged() {
        if (model != null) {
            model.bumpEditRevision();
        }
        autoSave.markDirty();
    }

    /** 当前工作区是否存在未保存的时间线修改。 */
    public boolean isDirty() {
        return autoSave.isDirty();
    }

    /** 工程已成功落盘或完成安全切换后清除 dirty 状态。 */
    public void clearDirty() {
        autoSave.clearDirty();
    }

    /** C3-01: 仅当保存期间未发生新编辑时清除工作区 dirty。 */
    public void clearDirtyIfRevisionMatches(long expectedEditRevision) {
        autoSave.clearDirtyIfRevisionMatches(expectedEditRevision);
    }

    /**
     * 工程正式切换成功后复用既有清理逻辑，清理旧工程的拖拽、剪贴板、撤销栈、选中与演员临时态（Task H）。
     */
    public void onProjectSwitchedCleanup() {
        clearWorkspaceEditingState();
        autoSave.clearDirty();
        rebindActorRuntimeAfterReset();
    }

    /** PRE-02 & G3-E: rebind actor runtime and release stale DoF GPU resources on project new/open. */
    private void rebindActorRuntimeAfterReset() {
        try {
            com.director.actor.runtime.ActorRuntimeController.getInstance()
                    .bind(model, com.director.actor.ActorRegistryManager.getInstance());
        } catch (Throwable ignored) {
            // Headless / early bootstrap may lack a client runtime.
        }
        try {
            com.director.client.camera.CameraDepthOfField.requestCloseOnRenderThread(
                    net.minecraft.client.MinecraftClient.getInstance());
        } catch (Throwable ignored) {
            // Headless tests may have no MinecraftClient instance.
        }
    }

    /**
     * 重置时间线与容器关联（供菜单项“新建动画”调用）。
     * <p>C.2.1-R1：磁盘域全部写入并落盘 COMMITTED（或等价 WRJ 晋升）之前，不破坏内存编辑会话；
     * 失败时回滚磁盘并保留 Dirty / Undo / 工程绑定 / 路径几何。</p>
     */
    public boolean resetWorkspace(boolean clearContainers) {
        if (com.director.persistence.ProjectWorldHandoffCoordinator.isProjectSwitchBlocked()) {
            com.director.core.container.ContainerStatusFeedback.show(
                    com.director.persistence.ProjectWorldHandoffCoordinator.blockedOperationMessage("新建工程"));
            return false;
        }
        String sessionToken = com.director.persistence.ProjectWorldBinding.currentSessionToken();
        long handoffId = com.director.persistence.ProjectWorldHandoffCoordinator.reserveHandoff(
                com.director.persistence.ProjectWorldBinding.captureCurrent(),
                model.getProjectRevision(),
                "new_project_reset");
        if (handoffId < 0) {
            com.director.core.container.ContainerStatusFeedback.show(
                    com.director.persistence.ProjectWorldHandoffCoordinator.blockedOperationMessage("新建工程"));
            return false;
        }
        boolean prevPlaying = model.isPlaying();
        boolean committedReset = false;
        /** C.2.1-Final: durable proof succeeded — cleanup/runtime faults must not pre-commit rollback. */
        boolean durableProofEstablished = false;
        java.util.List<com.director.core.container.Container> oldContainers = java.util.List.of();
        java.util.List<com.director.core.container.visibility.ContainerVisibilityService.HandoffContainerDescriptor> handoffDescriptors = java.util.List.of();
        java.nio.file.Path worldDirectorDir = null;
        String restoreBatchId = null;
        com.director.persistence.WorldRestoreJournal.JournalRecord preparedJournal = null;
        try {
            if (prevPlaying) {
                model.setPlaying(false);
            }
            oldContainers = new java.util.ArrayList<>(DirectorServices.get().containers().getAllContainers());
            handoffDescriptors = com.director.core.container.visibility.ContainerVisibilityService
                    .captureRestoreDescriptors(oldContainers, clearContainers);
            java.nio.file.Path worldSave = com.director.util.WorldIdentifier.getWorldSavePath();
            if (worldSave != null) {
                worldDirectorDir = worldSave.toAbsolutePath().normalize().resolve("director");
                restoreBatchId = java.util.UUID.randomUUID().toString();
                if (!com.director.persistence.ProjectLoadTransaction.beginResetTransaction(worldDirectorDir, restoreBatchId)) {
                    if (prevPlaying) model.setPlaying(true);
                    com.director.persistence.ProjectWorldHandoffCoordinator.abortBeforeCommit(
                            handoffId, "存在未解决工程事务或无法创建新建工程恢复备份");
                    com.director.core.container.ContainerStatusFeedback.show(
                            "新建工程失败：无法创建恢复点，已保留当前工程");
                    return false;
                }
                preparedJournal = com.director.persistence.WorldRestoreJournal.fromDescriptors(
                        restoreBatchId, handoffId,
                        com.director.persistence.ProjectWorldBinding.captureCurrent(),
                        "active_workspace", "new_project",
                        com.director.persistence.WorldRestoreJournal.JournalState.PREPARED,
                        handoffDescriptors);
                if (!preparedJournal.containers().isEmpty()) {
                    com.director.persistence.WorldRestoreJournal.save(worldDirectorDir, preparedJournal);
                    com.director.persistence.ProjectWorldHandoffCoordinator.attachJournal(
                            handoffId, worldDirectorDir, restoreBatchId);
                } else {
                    preparedJournal = null;
                }
            }

            // A) Disk-only timeline reset — keep live model / Dirty / Undo until COMMITTED proof.
            java.nio.file.Path timelineTarget = model.getRecoveredTimelineFile() != null
                    ? model.getRecoveredTimelineFile()
                    : com.director.timeline.persistence.TimelineModelPersistence.getTimelineFileForGuard();
            if (!model.isSuppressPersistenceWrites() && timelineTarget != null
                    && !com.director.timeline.persistence.TimelineModelPersistence.resetProjectFile(timelineTarget)) {
                // C.2.1-Final: always use IN_PROGRESS bak rollback (AtomicFileWriter keeps mains intact on
                // false, but clearing the journal without recover would discard recovery evidence).
                abortResetBeforeCommit(worldDirectorDir, restoreBatchId, preparedJournal, handoffId, prevPlaying,
                        "无法重置时间线存档", true);
                return false;
            }

            // A) Disk-only empty path snapshot — memory path library stays until irreversible commit.
            if (worldDirectorDir != null
                    && !com.director.persistence.ProjectLoadTransaction.commitEmptyActorPathsForReset(worldDirectorDir)) {
                handleResetDiskRollback(worldDirectorDir, restoreBatchId, preparedJournal, handoffId, prevPlaying,
                        "无法提交空路径快照");
                return false;
            }

            // A) Disk-only empty actor registry — memory actors stay until irreversible commit (C.2.2).
            if (worldDirectorDir != null
                    && !com.director.persistence.ProjectLoadTransaction.commitEmptyActorRegistryForReset(worldDirectorDir)) {
                handleResetDiskRollback(worldDirectorDir, restoreBatchId, preparedJournal, handoffId, prevPlaying,
                        "无法提交空演员注册表快照");
                return false;
            }

            // B) Persistent COMMITTED proof (or WRJ promote as alternate proof when containers restore).
            // Stages: (1) durable proof (2) best-effort txn cleanup (3) irreversible runtime — never conflate.
            if (worldDirectorDir != null && restoreBatchId != null) {
                boolean proofWritten = com.director.persistence.ProjectLoadTransaction.writeResetCommitProof(
                        worldDirectorDir, restoreBatchId);
                boolean restorePromoted = false;
                if (preparedJournal != null) {
                    try {
                        com.director.persistence.WorldRestoreJournal.save(worldDirectorDir, preparedJournal.withState(
                                com.director.persistence.WorldRestoreJournal.JournalState.COMMITTED_PENDING_RESTORE, 0, 0, null));
                        restorePromoted = true;
                        if (!proofWritten) {
                            LOGGER.warn("[TimelinePanel] COMMITTED 证明写入失败，但恢复日志已晋升为 COMMITTED_PENDING_RESTORE (batchId={})",
                                    restoreBatchId);
                        }
                    } catch (Exception promoteErr) {
                        LOGGER.warn("[TimelinePanel] 新建工程恢复日志晋升失败 (proofWritten={}): {}",
                                proofWritten, promoteErr.getMessage());
                    }
                }
                boolean durableCommitOk = proofWritten || restorePromoted;
                if (!durableCommitOk) {
                    handleResetDiskRollback(worldDirectorDir, restoreBatchId, preparedJournal, handoffId, prevPlaying,
                            "无法写入新建工程提交证明");
                    return false;
                }
                durableProofEstablished = true;

                // Post-durable cleanup only — failure must not revoke durableCommitOk / trigger pre-commit rollback.
                try {
                    if (restorePromoted) {
                        // WRJ is authority; safe to drop txn journal (same contract as project-switch Stage 5).
                        com.director.persistence.ProjectLoadTransaction.clearResetCommitProof(
                                worldDirectorDir, restoreBatchId);
                    } else if (preparedJournal == null && proofWritten) {
                        com.director.persistence.ProjectLoadTransaction.clearResetCommitProof(
                                worldDirectorDir, restoreBatchId);
                    } else if (proofWritten && preparedJournal != null) {
                        // Keep COMMITTED pending_switch until a later WRJ promote (C2-R1 crash window).
                        LOGGER.warn("[TimelinePanel] 保留 COMMITTED pending_switch.json：WRJ 尚未晋升 (batchId={})",
                                restoreBatchId);
                    }
                } catch (Exception cleanupErr) {
                    LOGGER.warn("[TimelinePanel] 持久化提交后清理事务证明失败（提交事实仍有效，下次启动可安全清理）: {}",
                            cleanupErr.getMessage());
                }
            } else {
                // No world dir — nothing to prove on disk; runtime clear is the only step.
                durableProofEstablished = true;
            }

            // C) Irreversible runtime commit — only after durable proof.
            committedReset = true;
            model.resetInMemoryToDefaults();
            com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
            com.director.persistence.ProjectLoadTransaction.applyInMemoryPathClearAfterResetCommit();
            com.director.persistence.ProjectLoadTransaction.applyInMemoryActorClearAfterResetCommit();
            com.director.persistence.ProjectWorldHandoffCoordinator.markFileTransactionCommitted(
                    handoffId, model.getProjectRevision());
            com.director.ui.commands.impl.ProjectCommandsImpl.clearActiveProjectArchive();
            clearWorkspaceEditingState();
            rebindActorRuntimeAfterReset();
            if (clearContainers) {
                DirectorServices.get().containers().clear();
            }
            com.director.persistence.ProjectLoadTransaction.submitWorldRestoreHandoff(
                    handoffId, sessionToken, handoffDescriptors, oldContainers, clearContainers);
            return true;
        } catch (Throwable err) {
            if (durableProofEstablished && !committedReset) {
                // Durable proof already exists — finish runtime handoff; never pre-commit rollback.
                try {
                    committedReset = true;
                    model.resetInMemoryToDefaults();
                    com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
                    com.director.persistence.ProjectLoadTransaction.applyInMemoryPathClearAfterResetCommit();
                    com.director.persistence.ProjectLoadTransaction.applyInMemoryActorClearAfterResetCommit();
                    com.director.persistence.ProjectWorldHandoffCoordinator.markFileTransactionCommitted(
                            handoffId, model.getProjectRevision());
                    com.director.ui.commands.impl.ProjectCommandsImpl.clearActiveProjectArchive();
                    clearWorkspaceEditingState();
                    rebindActorRuntimeAfterReset();
                    if (clearContainers) {
                        DirectorServices.get().containers().clear();
                    }
                    com.director.persistence.ProjectLoadTransaction.submitWorldRestoreHandoff(
                            handoffId, sessionToken, handoffDescriptors, oldContainers, clearContainers);
                    com.director.persistence.ProjectWorldHandoffCoordinator.markDegraded(
                            handoffId,
                            "新建工程持久化已提交，但运行时交接补全时异常："
                                    + (err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName()),
                            handoffDescriptors);
                    return true;
                } catch (Throwable postErr) {
                    com.director.persistence.ProjectWorldHandoffCoordinator.markDegraded(
                            handoffId,
                            "新建工程持久化已提交，运行时交接失败："
                                    + (postErr.getMessage() != null ? postErr.getMessage() : postErr.getClass().getSimpleName()),
                            handoffDescriptors);
                    return true;
                }
            }
            if (!committedReset) {
                if (worldDirectorDir != null && restoreBatchId != null) {
                    var outcome = com.director.persistence.ProjectLoadTransaction
                            .rollbackIncompleteResetInProcess(worldDirectorDir);
                    if (outcome == com.director.persistence.ProjectLoadTransaction.RecoveryOutcome.RECOVERED
                            && preparedJournal != null) {
                        com.director.persistence.WorldRestoreJournal.deleteIfMatches(worldDirectorDir, restoreBatchId);
                    }
                }
                if (prevPlaying) {
                    try {
                        model.setPlaying(true);
                    } catch (Throwable ignored) {
                    }
                }
                com.director.persistence.ProjectWorldHandoffCoordinator.abortBeforeCommit(
                        handoffId, err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName());
                com.director.core.container.ContainerStatusFeedback.show(
                        "新建工程初始化交接失败，已保留当前工程");
                return false;
            }
            com.director.persistence.ProjectWorldHandoffCoordinator.markDegraded(
                    handoffId,
                    "新建工程提交后恢复旧世界方块异常：" + (err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName()),
                    handoffDescriptors);
            return true;
        } finally {
            com.director.persistence.ProjectLoadTransaction.clearActiveResetBatchThreadLocal();
        }
    }

    private void abortResetBeforeCommit(
            java.nio.file.Path worldDirectorDir,
            String restoreBatchId,
            com.director.persistence.WorldRestoreJournal.JournalRecord preparedJournal,
            long handoffId,
            boolean prevPlaying,
            String userMessage,
            boolean attemptDiskRollback) {
        if (attemptDiskRollback && worldDirectorDir != null) {
            handleResetDiskRollback(worldDirectorDir, restoreBatchId, preparedJournal, handoffId, prevPlaying, userMessage);
            return;
        }
        if (worldDirectorDir != null && restoreBatchId != null) {
            if (preparedJournal != null) {
                com.director.persistence.WorldRestoreJournal.deleteIfMatches(worldDirectorDir, restoreBatchId);
            }
            com.director.persistence.ProjectLoadTransaction.clearResetCommitProof(worldDirectorDir, restoreBatchId);
        }
        if (prevPlaying) {
            model.setPlaying(true);
        }
        com.director.persistence.ProjectWorldHandoffCoordinator.abortBeforeCommit(handoffId, userMessage);
        com.director.core.container.ContainerStatusFeedback.show("新建工程失败：" + userMessage + "，已保留当前工程");
    }

    /**
     * C.2.1-R1: Roll back disk domains after pre-COMMITTED failure. Memory session is intentionally
     * left untouched (no loadFromFile). Branch on RecoveryOutcome.
     */
    private void handleResetDiskRollback(
            java.nio.file.Path worldDirectorDir,
            String restoreBatchId,
            com.director.persistence.WorldRestoreJournal.JournalRecord preparedJournal,
            long handoffId,
            boolean prevPlaying,
            String userMessage) {
        var outcome = com.director.persistence.ProjectLoadTransaction.RecoveryOutcome.NO_PENDING;
        if (worldDirectorDir != null) {
            outcome = com.director.persistence.ProjectLoadTransaction.rollbackIncompleteResetInProcess(worldDirectorDir);
        }
        if (outcome == com.director.persistence.ProjectLoadTransaction.RecoveryOutcome.RECOVERED) {
            if (worldDirectorDir != null && restoreBatchId != null && preparedJournal != null) {
                com.director.persistence.WorldRestoreJournal.deleteIfMatches(worldDirectorDir, restoreBatchId);
            }
            if (prevPlaying) {
                model.setPlaying(true);
            }
            com.director.persistence.ProjectWorldHandoffCoordinator.abortBeforeCommit(
                    handoffId, userMessage + " (recovered)");
            com.director.core.container.ContainerStatusFeedback.show(
                    "新建工程失败：" + userMessage + "，已回滚磁盘并保留当前编辑会话");
            return;
        }
        if (outcome == com.director.persistence.ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED) {
            if (prevPlaying) {
                model.setPlaying(true);
            }
            com.director.persistence.ProjectWorldHandoffCoordinator.abortBeforeCommit(
                    handoffId, userMessage + " (recovery_failed)");
            com.director.core.container.ContainerStatusFeedback.show(
                    "新建工程失败：" + userMessage + "，磁盘恢复失败已锁定写入，请勿覆盖恢复现场");
            return;
        }
        if (prevPlaying) {
            model.setPlaying(true);
        }
        com.director.persistence.ProjectWorldHandoffCoordinator.abortBeforeCommit(
                handoffId, userMessage + " (no_pending)");
        com.director.core.container.ContainerStatusFeedback.show(
                "新建工程失败：" + userMessage + "，已保留当前编辑会话");
    }

    /**
     * 存档切换时调用：清空并加载“当前存档”的时间线数据（如无存档则保持空白）。
     */
    private void clearWorkspaceEditingState() {
        cancelInteraction();
        commandHistory.clear();
        clipboard.clear();
        if (DirectorServices.isInitialized()) {
            DirectorServices.get().uiSelection().clearSelection();
        }
        com.director.ui.properties.PropertyContextService.get().clear();
        com.director.ui.actor.selection.ActorSelectionHub.clearSelection();
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
        com.director.ui.actor.pose.ActorAnimationEditingLifecycle.resetProjectScopedPanels();
        com.director.ui.actor.pose.ActorAnimationAssetPanel.clearPendingModals();
        com.director.ui.actor.placement.ActorPlacementController.getInstance().cancelPlacement();
        com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().cancel();
        com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
        com.director.ui.actor.path.ActorPathController.getInstance().resetForProjectSwitch();
        com.director.ui.lighting.PointLightController.get().stop();
        com.director.client.gizmo.GizmoRenderEvents.cancelActiveWorldGizmoDrag(
                com.director.client.gizmo.GizmoManager.get());
        try {
            com.director.actor.preview.ActorPreviewManager.getInstance().clear();
        } catch (Throwable ignored) {
            // Preview may be unavailable in headless tests.
        }
    }

    public void reloadForCurrentWorld() {
        clearWorkspaceEditingState();
        var runtime=com.director.actor.runtime.ActorRuntimeController.getInstance();
        boolean enabled=runtime.isEnabled();
        runtime.setEnabled(false);
        try {
            model.reloadForCurrentWorld();
            DirectorServices.get().containerTimeline().remapContainerReferences();
        } finally {
            runtime.bind(model,com.director.actor.ActorRegistryManager.getInstance());
            runtime.setEnabled(enabled);
        }
        com.director.actor.model.texture.CustomModelResourceWarmup.scheduleForCurrentWorld();
    }

    /**
     * 立即落盘一次（用于关闭 Director 界面前的兜底保存）。
     *
     * @return 是否成功写入存档
     */
    public boolean saveNow() {
        cancelInteraction();
        autoSave.flushNow();
        boolean saved = model.save();
        return com.director.actor.ActorRegistryManager.saveImmediately() && saved;
    }

    /**
     * 渲染控制栏（优先给专职的组件）
     */
    private void renderControlBar() {
        controlBar.render();
    }

    /**
     * 安全地推送剪裁区域（防止边缘情况崩溃）
     *
     * <p>性能优化：如果用户将窗口调整得非常小（如高度小于 Header 高度），
     * trackViewportHeight 可能接近 0。虽然做 Math.max(10f, ...) 的保护，
     * 但 pushClipRect 如果接收到 min > max 的坐标（如在极端布局计算错误
     * 或窗口最小化闪屏间），会导致 ImGui 内部崩溃或画布异常。
     *
     * @param drawList ImGui 绘制列表
     * @param x1 剪裁区域左上角 X
     * @param y1 剪裁区域左上角 Y
     * @param x2 剪裁区域右下角 X
     * @param y2 剪裁区域右下角 Y
     */
    private void pushClipRectSafe(ImDrawList drawList, float x1, float y1, float x2, float y2) {
        if (x2 <= x1 || y2 <= y1) {
            // 如果区域无效，推送一个空的剪裁区域（剪裁掉所有内容），防止 ImGui 报错
            // 或者推送一个 1x1 的安全区域
            drawList.pushClipRect(x1, y1, x1 + 1f, y1 + 1f);
        } else {
            drawList.pushClipRect(x1, y1, x2, y2);
        }
    }

    /**
     * 新版时间线画布（v8.0）：
     * - 上方：时间标记 + 轨道标题区域（固定）
     * - 下方：轨道区域子窗口（垂直滚动）
     * - Ctrl + 滚动：缩放（垂直鼠标）
     * - Shift + 滚动：水平滚动（scrollX）
     */
    private record TimelineCanvasLayout(
            float winX,
            float winY,
            float winW,
            float availH,
            float headerHeight,
            float trackViewportHeight,
            float contentX,
            float contentW,
            float trackRegionTop
    ) {
    }

    private void renderGroupIsolationBreadcrumb() {
        var folders = renderer.getActorGroupFolders();
        if (!folders.isInGroupIsolation()) return;
        var group = folders.getIsolatedGroup();
        if (group == null) {
            folders.exitGroup();
            return;
        }
        int memberCount = com.director.ui.actor.group.ActorGroupTimelineCommandService.getInstance()
                .resolveGroupTracks(model, group).size();

        // Compact single-line height matching the toolbar row right above, with vertically centered button text
        ImGui.pushStyleVar(imgui.flag.ImGuiStyleVar.WindowPadding, 6f, 3f);
        ImGui.pushStyleVar(imgui.flag.ImGuiStyleVar.FramePadding, 8f, 3f);
        ImGui.pushStyleVar(imgui.flag.ImGuiStyleVar.ItemSpacing, 8f, 0f);
        float barHeight = ImGui.getFrameHeight() + 6f;
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.ChildBg, 0.09f, 0.16f, 0.22f, 0.96f);
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Border, 0.22f, 0.62f, 0.85f, 0.70f);
        ImGui.beginChild("##ActorGroupBreadcrumb", 0f, barHeight, true,
                ImGuiWindowFlags.NoScrollbar | ImGuiWindowFlags.NoScrollWithMouse);
        try {
            if (ImGui.button(com.director.i18n.DirectorI18n.translate("gui.director.timeline.actor_group.breadcrumb_back"))) {
                folders.exitGroup();
                viewportState.setScrollY(0f);
            }
            ImGui.sameLine();
            ImGui.alignTextToFramePadding();
            ImGui.textColored(0.70f, 0.89f, 0.99f, 1.0f,
                    com.director.i18n.DirectorI18n.translate("gui.director.timeline.actor_group.breadcrumb_path",
                            group.getName(), memberCount));
            ImGui.sameLine();
            if (ImGui.button(com.director.i18n.DirectorI18n.translate("gui.director.timeline.actor_group.menu_inspect")
                    + "##breadcrumbInspect")) {
                DirectorServices.get().uiSelection().clearSelection();
                com.director.ui.actor.gizmo.ActorGizmoController.getInstance().clearTarget();
                com.director.ui.properties.PropertyContextService.get().inspectActorObject(group);
            }
        } finally {
            ImGui.endChild();
            ImGui.popStyleColor(2);
            ImGui.popStyleVar(3);
        }
    }

    private void renderTimelineCanvas() {
        renderGroupIsolationBreadcrumb();
        ImDrawList drawList = ImGui.getWindowDrawList();
        TimelineCanvasLayout layout = computeTimelineCanvasLayout();
        boolean skipDividerDrag = shouldSkipDividerDragForKeyframes(layout);

        prepareTimelineCanvasFrame(layout, skipDividerDrag);
        renderTimelineCanvasHeader(layout, drawList);
        handleRulerInteractions(layout.winY(), layout.contentX(), layout.contentW());
        navigationHandler.handleMouseWheel(
                layout.winX(), layout.winY(), layout.winW(),
                layout.headerHeight(), layout.trackViewportHeight()
        );
        navigationHandler.handleMiddlePan(
                layout.winX(), layout.winY(), layout.winW(),
                layout.headerHeight() + layout.trackViewportHeight()
        );

        if (layout.trackViewportHeight() <= 0f) {
            ImGui.setCursorScreenPos(layout.winX(), layout.winY() + layout.headerHeight());
            return;
        }

        renderTimelineTrackRegion(layout, drawList);
        renderTimelinePlayheadOverlay(layout, drawList);
        ImGui.setCursorScreenPos(layout.winX(), layout.trackRegionTop() + layout.trackViewportHeight());
    }

    private TimelineCanvasLayout computeTimelineCanvasLayout() {
        float winX = ImGui.getCursorScreenPosX();
        float winY = ImGui.getCursorScreenPosY();
        float winW = ImGui.getContentRegionAvailX();
        float availH = ImGui.getContentRegionAvailY();
        float headerHeight = TimelineRenderer.getHeaderHeight();
        float trackViewportHeight = Math.max(10f, availH - headerHeight);
        float contentX = winX + TimelineRenderer.getLeftLabelWidth();
        float contentW = winW - TimelineRenderer.getLeftLabelWidth();
        float trackRegionTop = winY + headerHeight;
        return new TimelineCanvasLayout(
                winX, winY, winW, availH,
                headerHeight, trackViewportHeight,
                contentX, contentW, trackRegionTop
        );
    }

    private boolean shouldSkipDividerDragForKeyframes(TimelineCanvasLayout layout) {
        float mouseX = ImGui.getMousePosX();
        float mouseY = ImGui.getMousePosY();
        float dividerX = layout.winX() + TimelineRenderer.getLeftLabelWidth();
        float dividerHitWidth = 4f;

        if (mouseX < dividerX - dividerHitWidth || mouseX > dividerX + dividerHitWidth) {
            return false;
        }
        if (mouseY < layout.trackRegionTop() || mouseY > layout.trackRegionTop() + layout.trackViewportHeight()) {
            return false;
        }

        TimelineHitResult quickHit = TimelineHitTest.compute(
                renderer, model,
                mouseX, mouseY,
                layout.contentX(), layout.trackRegionTop(),
                layout.contentW(), layout.trackViewportHeight(),
                viewportState.getScrollY(),
                null
        );
        return quickHit.type() == TimelineHitResult.HitType.KEYFRAME
                || quickHit.type() == TimelineHitResult.HitType.AUTOMATION_KEYFRAME;
    }

    private void prepareTimelineCanvasFrame(TimelineCanvasLayout layout, boolean skipDividerDrag) {
        renderer.updateLeftSectionWidth(layout.winX(), layout.winY(), layout.availH(), skipDividerDrag);
        cachedContentX = layout.contentX();
        cachedContentW = layout.contentW();
        if (playheadFollow && isPlaybackActive()) {
            ensurePlayheadVisible();
        }
        renderer.beginFrame(layout.winX(), layout.winY(), layout.winW(), layout.availH());
    }

    private void renderTimelineCanvasHeader(TimelineCanvasLayout layout, ImDrawList drawList) {
        pushClipRectSafe(
                drawList,
                layout.winX(), layout.winY(),
                layout.winX() + layout.winW(), layout.winY() + layout.headerHeight()
        );
        try {
            renderer.renderTimelineHeader(drawList, layout.winX(), layout.winY(), layout.winW());
        } finally {
            drawList.popClipRect();
        }
    }

    private void renderTimelineTrackRegion(TimelineCanvasLayout layout, ImDrawList drawList) {
        float trackHeight = TimelineRenderer.getTrackHeight();
        float trackGap = TimelineRenderer.getTrackGap();
        float rowHeight = trackHeight + trackGap;
        float totalTracksHeight = renderer.prepareTrackRows();
        var io = ImGui.getIO();
        float localY = io.getMousePosY() - layout.trackRegionTop();
        boolean resizeActor = io.getKeyAlt() && !io.getKeyCtrl() && !io.getKeyShift()
                && Math.abs(io.getMouseWheel()) >= 0.01f && localY >= 0f && localY < layout.trackViewportHeight()
                && io.getMousePosX() >= layout.winX() && io.getMousePosX() < layout.winX() + layout.winW()
                && ImGui.isWindowHovered(ImGuiHoveredFlags.ChildWindows)
                && renderer.resizeActorRow(localY + viewportState.getScrollY(), io.getMouseWheel());
        if (resizeActor) totalTracksHeight = renderer.prepareTrackRows();

        ImGui.setCursorScreenPos(layout.winX(), layout.trackRegionTop());
        ImGui.beginChild("##TimelineTrackRegion", layout.winW(), layout.trackViewportHeight(), false, resizeActor ? ImGuiWindowFlags.NoScrollWithMouse : ImGuiWindowFlags.None);
        try {
            float totalTracksHeightWithPadding = totalTracksHeight + DUMMY_SCROLL_PADDING;
            if (totalTracksHeightWithPadding > layout.trackViewportHeight()) {
                ImGui.setCursorPos(0, totalTracksHeightWithPadding);
                ImGui.dummy(1.0f, 1.0f);
                ImGui.setCursorPos(0, 0);
            }

            float scrollY = resizeActor ? viewportState.getScrollY() : ImGui.getScrollY();
            if (resizeActor) ImGui.setScrollY(scrollY);
            viewportState.setScrollY(scrollY);

            pushClipRectSafe(
                    drawList,
                    layout.winX(), layout.trackRegionTop(),
                    layout.winX() + layout.winW(), layout.trackRegionTop() + layout.trackViewportHeight()
            );
            try {
                renderer.renderTrackArea(
                        drawList, layout.winX(), layout.trackRegionTop(), layout.winW(), layout.trackViewportHeight()
                );
                renderTimelineTrackOverlays(layout, drawList, scrollY, rowHeight);
            } finally {
                drawList.popClipRect();
            }

            renderTimelineTrackEditors(layout, scrollY);
            renderTimelineTrackDialogs();
            renderTimelineTrackInteractions(layout, scrollY, totalTracksHeight);
        } finally {
            ImGui.endChild();
        }
    }

    private void renderTimelineTrackOverlays(
            TimelineCanvasLayout layout,
            ImDrawList drawList,
            float scrollY,
            float rowHeight
    ) {
        if (dropTargetTrackIndex >= 0) {
            float y = layout.trackRegionTop() - scrollY + renderer.getMath().trackContentY(dropTargetTrackIndex);
            renderer.renderDropHighlight(drawList, layout.contentX(), y, layout.contentW());
        }
        renderer.renderSnapGuide(
                drawList,
                layout.contentX(), layout.trackRegionTop(),
                layout.contentW(), layout.trackViewportHeight()
        );
    }

    private void renderTimelineTrackEditors(TimelineCanvasLayout layout, float scrollY) {
        renderInlineEdit(layout.winX(), layout.trackRegionTop(), scrollY);
    }

    private void renderTimelineTrackDialogs() {
        TrackRenameDialog.renderPopupIfNeeded();
        ClipRenameDialog.renderIfNeeded();
        ClipBindingDialog.renderIfNeeded();
        ClipLengthDialog.renderIfNeeded();
    }

    private void renderTimelineTrackInteractions(
            TimelineCanvasLayout layout,
            float scrollY,
            float totalTracksHeight
    ) {
        ImGui.setCursorPos(0, 0);
        float buttonHeight = Math.max(layout.trackViewportHeight(), totalTracksHeight + 100f);
        ImGui.invisibleButton("##TimelineCanvas", layout.winW(), buttonHeight);
        boolean canvasHovered = ImGui.isItemHovered();
        boolean rightClickedOnCanvas = canvasHovered && ImGui.isMouseClicked(ImGuiMouseButton.Right);

        dropTargetTrackIndex = dragDropHandler.handleDragDropTarget(
                layout.trackRegionTop(), scrollY, layout.contentX(), renderer.getMath()
        );
        boolean actorRowClick = renderer.handleFlowKeys(canvasHovered)
                || renderer.handleActorGroupFolderInteraction(canvasHovered)
                || interactionHandler.handleActionPaintGesture(canvasHovered, layout.contentX(),
                layout.trackRegionTop(), layout.trackViewportHeight(), scrollY)
                || renderer.handleActorIntervalSummary(canvasHovered)
                || renderer.handleActorRowClick(layout.winX(), layout.contentX(),
                layout.winX() + layout.winW(), layout.trackRegionTop(), layout.trackViewportHeight(), scrollY);
        if (!actorRowClick) interactionHandler.handleCanvasInteractions(
                layout.contentX(), layout.trackRegionTop(),
                layout.contentW(), layout.trackViewportHeight(),
                scrollY, canvasHovered, rightClickedOnCanvas
        );

        if (interactionHandler.isTrackReorderDragging()) {
            float scrollDelta = com.director.ui.timeline.interaction.TimelineTrackDragHandler.computeAutoScrollDelta(
                    ImGui.getIO().getMousePosY(),
                    layout.trackRegionTop(),
                    layout.trackViewportHeight(),
                    ImGui.getIO().getDeltaTime());
            if (Math.abs(scrollDelta) > 0.01f) {
                float maxScroll = Math.max(0f, ImGui.getScrollMaxY());
                float nextScrollY = clamp(scrollY + scrollDelta, 0f, maxScroll);
                ImGui.setScrollY(nextScrollY);
                viewportState.setScrollY(nextScrollY);
                scrollY = nextScrollY;
            }
        }

        ImDrawList drawList = ImGui.getWindowDrawList();
        pushClipRectSafe(
                drawList,
                layout.winX(), layout.trackRegionTop(),
                layout.winX() + layout.winW(), layout.trackRegionTop() + layout.trackViewportHeight()
        );
        try {
            interactionHandler.renderActionPaintPreview(drawList, layout.contentX(), layout.trackRegionTop(), scrollY);
            interactionHandler.renderMarqueeOverlay(drawList);
            interactionHandler.renderTrackReorderOverlay(
                    drawList,
                    layout.winX(), layout.winW(),
                    layout.trackRegionTop(), layout.trackViewportHeight(),
                    scrollY);
        } finally {
            drawList.popClipRect();
        }

        renderer.renderActorIntervalMenu();
        interactionHandler.updateMenuState();
        TimelineContextMenu activeMenu = interactionHandler.getActiveContextMenu();
        if (activeMenu != null) {
            activeMenu.render();
        }
    }

    private void renderTimelinePlayheadOverlay(TimelineCanvasLayout layout, ImDrawList drawList) {
        float trackAreaBottom = layout.trackRegionTop() + layout.trackViewportHeight();
        pushClipRectSafe(
                drawList,
                layout.contentX(), layout.winY(),
                layout.contentX() + layout.contentW(), trackAreaBottom
        );
        try {
            renderPlaybackRangeGuides(
                    drawList, layout.contentX(), layout.winY(), layout.contentW(), trackAreaBottom
            );
            renderer.renderPlayhead(
                    drawList, layout.contentX(), layout.winY(), layout.contentW(), layout.availH()
            );
        } finally {
            drawList.popClipRect();
        }
    }

    private void renderPlaybackRangeGuides(
            ImDrawList drawList,
            float contentX,
            float rulerTop,
            float contentW,
            float trackAreaBottom
    ) {
        if (model == null || contentW <= 0f) {
            return;
        }

        boolean hasIn = model.hasInPoint();
        boolean hasOut = model.hasOutPoint();
        if (!hasIn && !hasOut) {
            return;
        }

        float duration = model.getDuration();
        if (duration <= 0f) {
            return;
        }

        float inPoint = rangeDrag == RangeDrag.IN ? rangeDragTime : model.getInPoint();
        float outPoint = rangeDrag == RangeDrag.OUT ? rangeDragTime : model.getOutPoint();
        boolean overlap = hasIn && hasOut && Math.abs(inPoint - outPoint) < 0.001f;
        if (model.isLoopEnabled() && hasIn && hasOut && !overlap) {
            float left = clamp(renderer.timeToX(Math.min(inPoint, outPoint), contentX), contentX, contentX + contentW);
            float right = clamp(renderer.timeToX(Math.max(inPoint, outPoint), contentX), contentX, contentX + contentW);
            if (right - left > 1f) {
                drawList.addRectFilled(left, rulerTop, right, trackAreaBottom, TimelineColors.rgba(80, 210, 120, 36));
            }
        }

        if (hasIn) {
            renderPlaybackRangeGuide(
                    drawList,
                    contentX,
                    contentW,
                    rulerTop,
                    trackAreaBottom,
                    inPoint,
                    "IN",
                    true,
                    TimelineColors.rgba(80, 210, 120, 210),
                    0f
            );
        }

        if (hasOut) {
            float scaledTagH = Math.max(UITheme.scaled(RANGE_TAG_HEIGHT), ImGui.getTextLineHeight() + UITheme.scaled(2f));
            renderPlaybackRangeGuide(
                    drawList,
                    contentX,
                    contentW,
                    rulerTop,
                    trackAreaBottom,
                    outPoint,
                    "OUT",
                    false,
                    TimelineColors.rgba(255, 185, 70, 210),
                    overlap ? (scaledTagH + UITheme.scaled(2f)) : 0f
            );
        }
    }

    private void renderPlaybackRangeGuide(
            ImDrawList drawList,
            float contentX,
            float contentW,
            float rulerTop,
            float trackAreaBottom,
            float time,
            String label,
            boolean placeRight,
            int lineColor,
            float tagYOffset
    ) {
        float x = renderer.timeToX(time, contentX);
        float maxX = contentX + contentW;
        if (x < contentX - 2f || x > maxX + 2f) {
            return;
        }

        float xAligned = (float) Math.floor(x) + 0.5f;

        // 竖线（阴影 + 主线），与播放头/吸附线风格一致。
        drawList.addRectFilled(xAligned - 1.5f, rulerTop, xAligned + 1.5f, trackAreaBottom, TimelineColors.rgba(0, 0, 0, 70));
        drawList.addRectFilled(xAligned - 0.5f, rulerTop, xAligned + 0.5f, trackAreaBottom, lineColor);

        float tagW = Math.max(UITheme.scaled(RANGE_TAG_WIDTH), ImGui.calcTextSize(label).x + UITheme.scaled(8f));
        float tagH = Math.max(UITheme.scaled(RANGE_TAG_HEIGHT), ImGui.getTextLineHeight() + UITheme.scaled(2f));
        float tagGap = UITheme.scaled(RANGE_TAG_GAP);
        float tagTop = rulerTop + UITheme.scaled(2f) + tagYOffset;
        float tagBottom = tagTop + tagH;
        float tagLeft = placeRight
                ? xAligned + tagGap
                : xAligned - tagGap - tagW;
        tagLeft = clamp(tagLeft, contentX, maxX - tagW);
        float tagRight = tagLeft + tagW;

        int tagBg = TimelineColors.adjustAlpha(lineColor, 55);
        int tagBorder = TimelineColors.adjustAlpha(lineColor, 200);
        float rounding = UITheme.scaled(2.0f);
        drawList.addRectFilled(tagLeft, tagTop, tagRight, tagBottom, tagBg, rounding);
        drawList.addRect(tagLeft, tagTop, tagRight, tagBottom, tagBorder, rounding, 0, 1.0f);
        float textX = tagLeft + (tagW - ImGui.calcTextSize(label).x) * 0.5f;
        float textY = tagTop + (tagH - ImGui.getTextLineHeight()) * 0.5f;
        drawList.addText(textX, textY, TimelineColors.COLOR_TEXT_LIGHT, label);
    }

    /**
     * 处理刻度尺区域交互（点击跳转播放头，拖动播放头）
     *
     * <p>功能：
     * <ul>
     *   <li>在底部三角上点击：播放头跳转到点击位置</li>
     *   <li>点击播放头手柄：开始拖动播放头</li>
     *   <li>拖动播放头：实时更新播放头位置</li>
     * </ul>
     *
     * <p>⭐ 关键修复 (v3.2)：
     * <ul>
     *   <li>左键按下时：通知 TimelineCameraController.beginScrubbing()</li>
     *   <li>左键松开时：通知 TimelineCameraController.endScrubbing()</li>
     *   <li>让"拖动播放头"状态与相机状态机同步，避免 PREVIEW/GAME 来回切换</li>
     * </ul>
     *
     * @param winY 窗口 Y 坐标
     * @param contentX 内容区域 X 起点（底部三角起点）
     * @param contentW 内容区域宽度
     */
    private void handleRulerInteractions(float winY, float contentX, float contentW) {
        // ⭐ v9.0 优化：添加可见性检查，防止布局异常
        // 如果内容区域宽度过小（可能窗口被压缩得很窄），不处理交互
        if (contentW < RULER_INTERACTION_MIN_WIDTH) {
            return;
        }

        float rulerHeight = TimelineRenderer.getRulerHeight();
        float rulerBottom = winY + rulerHeight;

        // 刻度尺区域（只包含内容区域，不包含左侧标签）
        float rulerX2 = contentX + contentW;

        // ⭐ v9.0 更新：手柄现在在刻度尺内（顶部与底部三角对齐），不需要扩展交互区域
        ImGui.setCursorScreenPos(contentX, winY);
        // ⭐ 优化：添加实例哈希避免 ID 冲突（虽然当前是单例，但为未来扩展预留）
        ImGui.invisibleButton("##TimelineRuler" + System.identityHashCode(this), contentW, rulerHeight);

        float mouseX = ImGui.getIO().getMousePosX();
        float mouseY = ImGui.getIO().getMousePosY();

        // 检查鼠标是否在刻度尺区域内
        boolean isInRulerArea = mouseX >= contentX && mouseX <= rulerX2 &&
                mouseY >= winY && mouseY <= rulerBottom;

        boolean hovered = ImGui.isItemHovered();

        // 视频导出中锁定时间标尺交互（防止误点跳转播放头、修改入/出点或拖动标记）
        if (isExporting()) {
            resetLocalRulerInteractions();
            return;
        }

        // ⭐ 修复：区分点击时间标尺和拖动播放头（仅当标尺真正悬停且未被弹出菜单/上层面板遮挡时响应）
        if (ImGui.isMouseClicked(ImGuiMouseButton.Left) && hovered) {
            RangeDrag handle = hitRangeHandle(mouseX, mouseY, contentX, winY, contentW);
            if (handle != RangeDrag.NONE) {
                rangeDrag = handle;
                rangeDragIn = model.hasInPoint() ? model.getInPoint() : null;
                rangeDragOut = model.hasOutPoint() ? model.getOutPoint() : null;
                rangeDragPlayhead = model.getCurrentTime();
                rangeDragTime = handle == RangeDrag.IN ? model.getInPoint() : model.getOutPoint();
                rangeDragOriginX = mouseX;
                rulerClickStartX = -1f;
                rulerClickStartY = -1f;
            } else {
                rulerClickStartX = mouseX;
                rulerClickStartY = mouseY;
                if (commands != null && commands.playback() != null && commands.playback().isPlaying()) {
                    commands.playback().pause();
                }
            }
        }

        if (rangeDrag != RangeDrag.NONE && ImGui.isMouseDown(ImGuiMouseButton.Left)
                && Math.abs(mouseX - rangeDragOriginX) > DRAG_THRESHOLD) {
            float raw = renderer.xToTime(mouseX, contentX);
            TimelineSnapping.Result snap = TimelineSnapping.snapTime(model, raw, null, null, 0f);
            float time = clamp(snap.snappedTime, 0f, model.getDuration());
            if (rangeDrag == RangeDrag.IN && model.hasOutPoint()) time = Math.min(time, model.getOutPoint());
            if (rangeDrag == RangeDrag.OUT && model.hasInPoint()) time = Math.max(time, model.getInPoint());
            rangeDragTime = time;
        }
        
        // 检测是否真的拖动（鼠标移动超过阈值）
        if (ImGui.isMouseDown(ImGuiMouseButton.Left) && rulerClickStartX >= 0f) {
            float deltaX = Math.abs(mouseX - rulerClickStartX);
            float deltaY = Math.abs(mouseY - rulerClickStartY);
            
            if (deltaX > DRAG_THRESHOLD || deltaY > DRAG_THRESHOLD) {
                if (!model.isScrubbing()) {
                    interactionHandler.startPlayheadDrag(rulerClickStartX, contentX);
                }
                rulerClickStartX = -1f;
            }
        }
        
        // 左键松开时处理
        if (ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            if (rangeDrag != RangeDrag.NONE) {
                commitRangeDrag();
            } else if (rulerClickStartX >= 0f) {
                float clickTime = renderer.xToTime(rulerClickStartX, contentX);
                if (commands != null && commands.playback() != null) {
                    commands.playback().seek(clickTime);
                    LOGGER.debug("[TimelinePanel] 点击时间标尺，跳转到 {}s (通过 Facade)", clickTime);
                } else {
                    interactionHandler.clickTimeRuler(rulerClickStartX, contentX);
                    LOGGER.debug("[TimelinePanel] 点击时间标尺，跳转到 {}s (降级方案)", clickTime);
                }
            }
            rulerClickStartX = -1f;
            rulerClickStartY = -1f;
        }
        
        // ⭐ 右键点击时间标尺：检测标记或打开空白菜单（仅当标尺未被上层面板/弹窗遮挡时响应）
        if (ImGui.isMouseClicked(ImGuiMouseButton.Right) && hovered) {
            com.director.timeline.model.TimelineMarker clickedMarker = hitTestMarker(mouseX, mouseY, contentX, winY, rulerHeight);
            if (clickedMarker != null) {
                draggedMarker = clickedMarker;
                markerDragStartX = mouseX;
                model.selectItem(clickedMarker, false);
                DirectorServices.get().uiSelection().setCurrentSelection(clickedMarker);
                LOGGER.debug("[TimelinePanel] 右键点击标记，开始拖动: {}", clickedMarker.getName());
            } else {
                float clickTime = renderer.xToTime(mouseX, contentX);
                TimelineContextMenuFactory menuFactory = TimelineContextMenuFactory.forPanel(this, model, commandHistory);
                rulerContextMenu = menuFactory.createEmptyAreaMenu(clickTime);
                if (rulerContextMenu != null) {
                    rulerContextMenu.open();
                }
            }
        }
        
        // ⭐ 右键拖动标记
        if (ImGui.isMouseDown(ImGuiMouseButton.Right) && draggedMarker != null) {
            float deltaX = Math.abs(mouseX - markerDragStartX);
            if (deltaX > DRAG_THRESHOLD) {
                if (!interactionHandler.isDraggingMarker()) {
                    interactionHandler.startMarkerDrag(draggedMarker, markerDragStartX, contentX);
                }
                interactionHandler.updateMarkerDrag(mouseX, contentX);
            }
        }
        
        // ⭐ 右键松开：结束拖动
        if (ImGui.isMouseReleased(ImGuiMouseButton.Right)) {
            if (draggedMarker != null) {
                float deltaX = Math.abs(mouseX - markerDragStartX);
                if (deltaX > DRAG_THRESHOLD) {
                    interactionHandler.endMarkerDrag();
                }
                draggedMarker = null;
                markerDragStartX = -1f;
            }
        }

        // 渲染右键标尺空白区菜单（确保与 open() 位于同一窗口上下文）
        if (rulerContextMenu != null) {
            rulerContextMenu.render();
        }
    }
    
    /**
     * 检测鼠标是否点击了标记
     */
    private com.director.timeline.model.TimelineMarker hitTestMarker(
            float mouseX, float mouseY, float contentX, float rulerTop, float rulerHeight) {
        if (model == null) {
            return null;
        }
        
        float centerY = rulerTop + rulerHeight * 0.5f;
        float hitRadius = UITheme.scaled(6.0f);
        
        java.util.List<com.director.timeline.model.TimelineMarker> markers = model.getMarkers();
        if (markers == null || markers.isEmpty()) {
            return null;
        }
        
        for (com.director.timeline.model.TimelineMarker marker : markers) {
            if (marker == null) continue;
            
            float markerTime = marker.getTime();
            float mx = renderer.timeToX(markerTime, contentX);  // ⭐ 修复：应该是 timeToX 而不是 xToTime
            float mxAligned = (float) Math.floor(mx) + 0.5f;
            
            // 计算距离
            float dx = mouseX - mxAligned;
            float dy = mouseY - centerY;
            float distSq = dx * dx + dy * dy;
            
            if (distSq <= hitRadius * hitRadius) {
                return marker;  // 命中标记
            }
        }
        
        return null;
    }

    /**
     * 双击处理关键帧添加/删除
     *
     * <p>边缘检查：
     * <ul>
     *   <li>检查轨道是否锁定</li>
     *   <li>检查片段是否有值</li>
     * </ul>
     */
    private void handleKeyframeDoubleClick(TimelineClip clip, float mouseX, float contentX) {
        if (isExporting()) {
            return;
        }
        if (clip == null) {
            LOGGER.warn("[TimelinePanel] 双击关键帧失败：目标片段为 null");
            return;
        }

        TimelineTrack track = model.findTrackForClip(clip);
        if (track != null && track.isLocked()) {
            LOGGER.debug("[TimelinePanel] 轨道已锁定，跳过双击关键帧操作: {}", track.getName());
            return;
        }

        final float clickTime = clamp(model.screenToTime(mouseX, contentX),
                clip.getStartTime(), clip.getEndTime());

        if (clip instanceof com.director.lighting.LightTimelineClip) {
            com.director.ui.lighting.PointLightParameterEditing.finish();
            var existing=clip.findKeyframeAt(clickTime,KEYFRAME_TOLERANCE);
            if(existing!=null) commandHistory.executeCommand(new RemoveClipKeyframeCommand(model,track,clip,existing));
            else {
                var command=new AddKeyframeCommand(model,clip,clickTime);commandHistory.executeCommand(command);
                var key=command.getLightKeyframe();
                if(key!=null) {
                    model.setPlaying(false);model.setCurrentTime(key.getTime());model.selectItem(key,false);
                    com.director.core.DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.KEYFRAME,key);
                }
            }
            markDataChanged();return;
        }

        if (track != null && track.getType() == TrackType.AUDIO) {
            com.director.timeline.model.clip.ClipKeyframe existing =
                    clip.findKeyframeAt(clickTime, KEYFRAME_TOLERANCE);
            if (existing != null) {
                RemoveClipKeyframeCommand cmd = new RemoveClipKeyframeCommand(model, track, clip, existing);
                commandHistory.executeCommand(cmd);
                markDataChanged();
                LOGGER.debug("[TimelinePanel] 删除音频音量关键帧 at {}s (片段: {})",
                        String.format("%.2f", existing.getTime()), clip.getLabel());
            } else {
                float volume = com.director.ui.timeline.audio.TimelineAudioService.getInstance()
                        .getVolumeAtTimeForClip(clip, clickTime);
                AudioClipKeyframe audioKeyframe = new AudioClipKeyframe(clickTime, TimelineInterpolation.LINEAR, volume);
                AddClipKeyframeCommand cmd = new AddClipKeyframeCommand(model, track, clip, audioKeyframe);
                commandHistory.executeCommand(cmd);
                markDataChanged();
                LOGGER.debug("[TimelinePanel] 添加音频音量关键帧 at {}s (片段: {})",
                        String.format("%.2f", clickTime), clip.getLabel());
            }
            return;
        }

        // ⭐ 特殊处理 EntityTimelineClip：创建 EntityClipKeyframe
        if (clip instanceof com.director.timeline.model.entity.EntityTimelineClip entityTimelineClip) {
            com.director.timeline.model.entity.EntityClip entityClip = entityTimelineClip.getEntityClip();
            
            // 查找是否已存在关键帧
            com.director.timeline.model.entity.EntityClipKeyframe existing = 
                entityClip.findKeyframeAt(clickTime, KEYFRAME_TOLERANCE);
            
            if (existing != null) {
                // 删除关键帧
                commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(model,
                        "Remove actor keyframe", () -> entityClip.restoreKeyframe(existing),
                        () -> entityClip.removeKeyframe(existing.getId())));
                markDataChanged();
                LOGGER.debug("[TimelinePanel] 删除 EntityClipKeyframe at {}s (片段: {})",
                        String.format("%.2f", clickTime), clip.getLabel());
            } else {
                // 创建 EntityClipKeyframe
                EntityClipKeyframe keyframe = getEntityClipKeyframe(clickTime, track);

                commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(model,
                        "Add actor keyframe", () -> entityClip.removeKeyframe(keyframe.getId()),
                        () -> entityClip.addKeyframe(keyframe)));
                markDataChanged();
                LOGGER.debug("[TimelinePanel] 添加 EntityClipKeyframe at {}s (片段: {})",
                        String.format("%.2f", clickTime), clip.getLabel());
            }
            return;
        }

        com.director.timeline.model.clip.ClipKeyframe existingKf =
                clip.findKeyframeAt(clickTime, KEYFRAME_TOLERANCE);

        if (existingKf != null) {
            RemoveKeyframeCommand cmd = new RemoveKeyframeCommand(model, clip, existingKf.getTime());
            commandHistory.executeCommand(cmd);
            markDataChanged();
            LOGGER.debug("[TimelinePanel] 删除关键帧 at {}s (片段: {})",
                    String.format("%.2f", existingKf.getTime()), clip.getLabel());
        } else {
            AddKeyframeCommand cmd = new AddKeyframeCommand(model, clip, clickTime);
            commandHistory.executeCommand(cmd);
            markDataChanged();
            LOGGER.debug("[TimelinePanel] 添加关键帧 at {}s (片段: {})",
                    String.format("%.2f", clickTime), clip.getLabel());
        }
    }

    private static @NotNull EntityClipKeyframe getEntityClipKeyframe(float clickTime, TimelineTrack track) {
        EntityClipKeyframe keyframe =
            new EntityClipKeyframe(clickTime);

        // 采样当前状态作为初始值
        if (track != null && track.getType() == TrackType.ACTOR) {
            com.director.timeline.model.entity.ActorTrack actorTrack =
                track.getActorTrackPayload();
            if (actorTrack != null) {
                com.director.timeline.playback.entity.EntityClipSampler sampler =
                    new com.director.timeline.playback.entity.EntityClipSampler(actorTrack);
                com.director.timeline.playback.entity.EntitySample sample =
                    sampler.sampleAt(clickTime);
                if (sample != null && sample.enabled) {
                    keyframe.setPosition(sample.position.x, sample.position.y, sample.position.z);
                    keyframe.setRotation(sample.rotation.x, sample.rotation.y, sample.rotation.z);
                    keyframe.setScale(sample.scale.x, sample.scale.y, sample.scale.z);
                }
            }
        }
        return keyframe;
    }

    private void renderInlineEdit(float winX, float trackRegionTop, float scrollY) {
        if (isExporting()) {
            if (TrackRenameDialog.isEditingAny()) {
                TrackRenameDialog.finishInlineEdit(false);
            }
            lastFocusedInlineTrack = null;
            return;
        }
        if (!TrackRenameDialog.isEditingAny()) {
            lastFocusedInlineTrack = null;
            return;
        }

        TimelineTrack editingTrack = TrackRenameDialog.getEditingTrack();
        if (editingTrack == null) {
            TrackRenameDialog.finishInlineEdit(false);
            lastFocusedInlineTrack = null;
            return;
        }

        int trackIndex = model.getTracks().indexOf(editingTrack);
        if (trackIndex < 0) {
            TrackRenameDialog.finishInlineEdit(false);
            lastFocusedInlineTrack = null;
            return;
        }

        float trackY = trackRegionTop - scrollY + renderer.getMath().trackContentY(trackIndex);

        float nameX = winX + UITheme.scaled(TRACK_EDIT_OFFSET_X);
        float nameY = trackY + UITheme.scaled(TRACK_EDIT_OFFSET_Y);
        float inputWidth = TimelineRenderer.getLeftLabelWidth() - UITheme.scaled(TRACK_EDIT_WIDTH_SUBTRACT);

        if (inputWidth < UITheme.scaled(TRACK_EDIT_MIN_WIDTH)) {
            return;
        }

        ImGui.setCursorScreenPos(nameX, nameY);
        ImGui.pushItemWidth(inputWidth);
        boolean enterPressed;
        try {
            // 仅在进入编辑首帧聚焦，避免每帧强制聚焦打断光标定位
            if (lastFocusedInlineTrack != editingTrack) {
                ImGui.setKeyboardFocusHere();
                lastFocusedInlineTrack = editingTrack;
            }
            enterPressed = ImGui.inputText("##TrackNameEdit", TrackRenameDialog.getInlineBuffer(),
                    ImGuiInputTextFlags.EnterReturnsTrue);
        } finally {
            ImGui.popItemWidth();
        }

        if (enterPressed) {
            TrackRenameDialog.finishInlineEdit(true);
            lastFocusedInlineTrack = null;
        } else if (ImGui.isKeyPressed(ImGuiKey.Escape)) {
            TrackRenameDialog.finishInlineEdit(false);
            lastFocusedInlineTrack = null;
        } else if (ImGui.isMouseClicked(ImGuiMouseButton.Left) && !ImGui.isItemHovered()) {
            TrackRenameDialog.finishInlineEdit(true);
            lastFocusedInlineTrack = null;
        }
    }

    /**
     * 剪切选中的片段（快捷键，供 Facade 调用）
     */
    public void cutSelected() {
        if (isExporting()) return;
        if(renderer.handleActorKeyCommand("cut")) return;
        TimelineClip selectedClip = model.getSelectedClip();
        if (selectedClip == null) return;

        TimelineTrack track = model.findTrackForClip(selectedClip);
        if (track != null) {
            int undoBefore = commandHistory.getUndoSize();
            clipboard.cut(selectedClip, track, model, commandHistory);
            if (commandHistory.getUndoSize() != undoBefore) {
                markDataChanged();
            }
        }
    }

    /**
     * 复制选中的片段（快捷键，供 Facade 调用）
     */
    public void copySelected() {
        if(renderer.handleActorKeyCommand("copy")) return;
        java.util.List<com.director.timeline.model.camera.path.CameraPathClip> selectedPaths = new java.util.ArrayList<>();
        for (Object item : model.getSelectedItems()) {
            if (item instanceof com.director.timeline.model.camera.path.CameraPathClip pathClip) {
                selectedPaths.add(pathClip);
            }
        }
        if (!selectedPaths.isEmpty()) {
            clipboard.copyPathClips(selectedPaths);
            return;
        }
        TimelineClip selectedClip = model.getSelectedClip();
        if (selectedClip == null) return;

        clipboard.copy(selectedClip);
    }

    /**
     * 粘贴片段（快捷键，供 Facade 调用）
     */
    public void paste() {
        if (isExporting()) return;
        if(renderer.handleActorKeyCommand("paste")) return;
        int undoBefore = commandHistory.getUndoSize();
        clipboard.paste(model, commandHistory);
        if (commandHistory.getUndoSize() != undoBefore) {
            markDataChanged();
        }
    }

    /** 当前时间线可见且存在可删除的选中片段、关键帧或标记。 */
    public boolean hasDeletableSelection() {
        return !isExporting() && isVisible() && model != null && !model.getSelectedItems().isEmpty();
    }

    /**
     * 删除选中的项（公共方法，供 Facade 调用）
     */
    public void deleteSelected() {
        if (isExporting()) return;
        if(renderer.handleActorKeyCommand("delete")) return;
        java.util.List<Object> items = model.getSelectedItems();
        if (items == null || items.isEmpty()) {
            return;
        }

        // ✅ 一次性删除应该只产生一条历史记录，撤销也只需一步
        var result = commandHistory.executeCommand(
                new com.director.ui.timeline.commands.BatchDeleteSelectionCommand(model, items));
        if (result == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            markDataChanged();
        }
    }

    /**
     * 执行时间线命令（公共方法，供 Facade 调用）。
     */
    public void executeCommand(TimelineCommand command) {
        if (isExporting() || command == null) {
            return;
        }
        commandHistory.executeCommand(command);
        markDataChanged();
    }
    
    /**
     * 撤销最近一次操作（公共方法，供 Facade 调用）
     */
    public void undo() {
        if (isExporting()) return;
        commandHistory.undo();
    }
    
    /**
     * 重做上一次撤销的操作（公共方法，供 Facade 调用）
     */
    public void redo() {
        if (isExporting()) return;
        commandHistory.redo();
    }


    // ========== 回调接口实现（TimelineInteractionHandler.InteractionCallbacks） ==========

    @Override
    public void onKeyframeDoubleClick(TimelineClip clip, float mouseX, float contentX) {
        handleKeyframeDoubleClick(clip, mouseX, contentX);
    }

    @Override
    public void onClipInteractionFinished(TimelineClip clip, float originalStartTime, float originalEndTime) {
        // ⭐ 修复：使用显式传参 old 值构造函数
        // originalStartTime/originalEndTime 是拖动开始时的值（旧值）
        // clip.getStartTime()/getEndTime() 是拖动结束时的值（新值）
        float currentStartTime = clip.getStartTime();
        float currentEndTime = clip.getEndTime();

        // 只有位置真正改变时才创建命令
        if (Math.abs(currentStartTime - originalStartTime) > 0.001f ||
                Math.abs(currentEndTime - originalEndTime) > 0.001f) {
            // ⭐ 修复：使用显式传参 old 值构造函数，避免从已修改的 clip 中读取错的值
            MoveClipCommand cmd = new MoveClipCommand(
                    model,
                    new ClipAdapter(clip),
                    originalStartTime,  // old 值：拖动开始时的位置
                    originalEndTime,     // old 值：拖动开始时的位置
                    currentStartTime,    // new 值：拖动结束时的位置（当前值）
                    currentEndTime       // new 值：拖动结束时的位置（当前值）
            );
            commandHistory.executeCommand(cmd);
            model.markDurationDirty(); // 片段时间修改可能影响总时长
            markDataChanged();
            LOGGER.info("[TimelinePanel] 完成片段移动操作 (片段: {}, 时间: {}s-{}s -> {}s-{}s)",
                    clip.getLabel(), originalStartTime, originalEndTime, currentStartTime, currentEndTime);
        } else {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[TimelinePanel] 片段位置未修改，跳过命令创建");
            }
        }
    }

    @Override
    public void onDataChanged() {
        markDataChanged();
    }

    @Override
    public void setHoveredTrack(TimelineTrack track) {
        // 留空接口实现，但不再存储状态（由 InteractionHandler 内部管理）
    }

    public void requestClipRename(TimelineClip clip) {
        ClipRenameDialog.open(clip);
    }

    public void requestClipContainerBinding(TimelineClip clip) {
        ClipBindingDialog.open(clip);
    }

    public void requestGroupDeleteConfirmation(java.util.UUID groupId) {
        if (renderer != null && groupId != null) {
            renderer.getActorGroupFolders().requestDeleteConfirmation(groupId);
        }
    }


    @Override
    public void onAddKeyframeToTrack(TimelineTrack track) {
        if (isExporting() || track == null) {
            return;
        }

        TrackType type = track.getType();
        if (type == TrackType.CONTAINER) {
            LOGGER.warn("[TimelinePanel] 容器轨道不支持轨道级关键帧，请使用片段内的动画配置 (轨道: {})", track.getName());
            return;
        }

        float time = clamp(model.getCurrentTime(), 0f, model.getDuration());
        String timeLabel = String.format("%.2f", time);

        if (tryAddCameraKeyframe(track, time, timeLabel)
                || tryAddWeatherKeyframe(track, time, timeLabel)
                || tryAddTimeKeyframe(track, time, timeLabel)
                || tryAddEntityKeyframe(track, time, timeLabel)
                || tryAddSeasonKeyframe(track, time, timeLabel)) {
            return;
        }

        addClipKeyframeAtPlayhead(track, time);
        markDataChanged();
    }

    private void executeAutomationKeyframeAdd(
            TimelineTrack track,
            TimelineSelectable keyframe,
            Runnable rebuildSampler
    ) {
        commandHistory.executeCommand(new AddAutomationKeyframeCommand(model, track, keyframe));
        rebuildSampler.run();
        markDataChanged();
    }

    private boolean tryAddCameraKeyframe(TimelineTrack track, float time, String timeLabel) {
        if (!track.getType().supportsCameraPath()) {
            return false;
        }

        TimelineCameraController cameraController = TimelineCameraController.getInstance();
        if (!cameraController.isAddKeyframeTargetValid(track)) {
            return true;
        }

        // Phase 2.12-B: 支持从轨道头「添加关键帧」按钮直接向当前时间点的正交相机片段添加关键帧（含 Undo/Redo）
        com.director.timeline.model.camera.path.OrthoPathClip orthoClip = findOrthoPathClipAt(track, time);
        if (orthoClip != null) {
            float maxTime = Math.max(orthoClip.getStartTime(), orthoClip.getEndTime() - 0.001f);
            float kfTime = Math.clamp(time, orthoClip.getStartTime(), maxTime);
            var before = orthoClip.copy();
            var cur = orthoClip.sampleState(kfTime);
            orthoClip.upsertKeyframeFromState(
                    kfTime,
                    cur.targetCenter(),
                    cur.yaw(),
                    cur.pitch(),
                    cur.orthoHalfHeight(),
                    orthoClip.isManualClippingPlanes(),
                    cur.nearPlane(),
                    cur.farPlane()
            );
            var after = orthoClip.copy();
            commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(
                    model,
                    "Add Ortho Camera Keyframe",
                    () -> {
                        orthoClip.setKeyframes(before.getKeyframes());
                        cameraController.previewAt(kfTime);
                    },
                    () -> {
                        orthoClip.setKeyframes(after.getKeyframes());
                        cameraController.previewAt(kfTime);
                    }
            ));
            markDataChanged();
            return true;
        }

        if (!CameraRuntime.getInstance().isPlayerOwner()) {
            LOGGER.warn("[TimelinePanel] 当前非玩家模式，跳过摄像机关键帧捕捉");
            return true;
        }

        CustomPathClip customPathClip = track.findCustomPathClipAt(time);
        if (customPathClip == null) {
            LOGGER.warn(
                    "[TimelinePanel] 摄像机关键帧只能添加到自定义路径片段内，请先创建自定义路径片段 (轨道: {})",
                    track.getName()
            );
            return true;
        }

        CameraKeyframe keyframe = new CameraKeyframe("Camera @" + timeLabel, time);
        if (!com.director.ui.camera.path.CameraCaptureFeedback.capture(keyframe)) {
            LOGGER.warn("[TimelinePanel] 摄像机状态捕获失败，取消添加关键帧");
            return true;
        }

        commandHistory.executeCommand(new AddCameraPathKeyframeCommand(model, customPathClip, keyframe));
        markDataChanged();
        return true;
    }

    private static com.director.timeline.model.camera.path.OrthoPathClip findOrthoPathClipAt(TimelineTrack track, float time) {
        if (track == null) return null;
        for (var clip : track.getCameraPathClips()) {
            if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip ortho
                    && ortho.isEnabled()
                    && time >= ortho.getStartTime()
                    && time <= ortho.getEndTime()) {
                return ortho;
            }
        }
        return null;
    }

    private boolean tryAddWeatherKeyframe(TimelineTrack track, float time, String timeLabel) {
        if (!track.getType().supportsWeatherControl()) {
            return false;
        }

        TimelineWeatherController weatherController = TimelineWeatherController.getInstance();
        if (!weatherController.isAddKeyframeTargetValid(track)) {
            return true;
        }

        executeAutomationKeyframeAdd(
                track,
                new WeatherKeyframe("Weather @" + timeLabel, time),
                weatherController::rebuildFromActiveTrack
        );
        return true;
    }

    private boolean tryAddTimeKeyframe(TimelineTrack track, float time, String timeLabel) {
        if (!track.getType().supportsTimeControl()) {
            return false;
        }

        TimelineWorldController timeController = TimelineWorldController.getInstance();
        if (!timeController.isAddKeyframeTargetValid(track)) {
            return true;
        }

        executeAutomationKeyframeAdd(
                track,
                getTimeKeyframe(timeLabel, time),
                timeController::rebuildFromActiveTrack
        );
        return true;
    }

    private boolean tryAddEntityKeyframe(TimelineTrack track, float time, String timeLabel) {
        if (track.getType() != TrackType.ACTOR) return false;
        var key = com.director.ui.actor.pose.ActorRootKeyframeEditing.insertAtPlayhead(model, track);
        if (key != null) markDataChanged();
        else LOGGER.debug("[TimelinePanel] 当前演员片段不可写入整体关键帧，请检查播放状态、锁定和路径控制");
        return true;
    }

    private boolean tryAddSeasonKeyframe(TimelineTrack track, float time, String timeLabel) {
        if (!track.getType().supportsSeasonControl()) {
            return false;
        }

        TimelineSeasonController seasonController = TimelineSeasonController.getInstance();
        if (!seasonController.isAddKeyframeTargetValid(track)) {
            return true;
        }

        executeAutomationKeyframeAdd(
                track,
                new SeasonKeyframe("Season @" + timeLabel, time),
                seasonController::rebuildFromActiveTrack
        );
        return true;
    }

    private void addClipKeyframeAtPlayhead(TimelineTrack track, float time) {
        TimelineClip targetClip = track.findClipAtTime(time);
        if (targetClip == null) {
            TimelineClip selected = model.getSelectedClip();
            if (selected != null && model.findTrackForClip(selected) == track) {
                targetClip = selected;
            }
        }

        if (targetClip == null) {
            LOGGER.warn(
                    "[TimelinePanel] Failed to add keyframe: track {} has no editable clip at current time",
                    track.getName()
            );
            return;
        }

        float clampedTime = clamp(time, targetClip.getStartTime(), targetClip.getEndTime());
        if(targetClip instanceof com.director.lighting.LightTimelineClip) {
            if(time<targetClip.getStartTime() || time>targetClip.getEndTime()) return;
            com.director.ui.lighting.PointLightParameterEditing.finish();
            var command=new AddKeyframeCommand(model,targetClip,clampedTime);commandHistory.executeCommand(command);
            var key=targetClip.findKeyframeAt(clampedTime,1e-4f);
            if(key!=null) {
                model.setPlaying(false);model.selectItem(key,false);
                com.director.core.DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.KEYFRAME,key);
            }
        } else commandHistory.executeCommand(new AddKeyframeCommand(model, targetClip, clampedTime));
    }

    private static @NotNull TimeKeyframe getTimeKeyframe(String timeLabel, float time) {
        MinecraftClient client = MinecraftClient.getInstance();
        long currentWorldTime = 6000L; // 默认正午
        if (client != null && client.world != null) {
            currentWorldTime = client.world.getTimeOfDay();
        }

        TimeKeyframe timeKeyframe =
            new TimeKeyframe("Time @" + timeLabel, time);
        // 只记录时间-of-day（0~23999），使用 floorMod 避免负数世界时间产生负 tick
        timeKeyframe.setWorldTimeTicks(Math.floorMod(currentWorldTime, 24000L));
        return timeKeyframe;
    }

    @Override
    public void onToggleTrackLock(TimelineTrack track) {
        if (track == null) return;
        executeCommand(new ToggleTrackLockCommand(model, track));
    }

    @Override
    public void onToggleActorRowHeight(TimelineTrack track) {
        renderer.toggleActorRowHeight(track);
    }

    @Override
    public void onOpenActorQuickAdd(TimelineTrack track) {
        renderer.openActorQuickAddMenu(track);
    }

    public void onToggleTrackVisible(TimelineTrack track) {
        if (track == null) return;
        if (track.getType() == TrackType.ACTOR) {
            executeCommand(new ToggleTrackMuteCommand(model, track));
            return;
        }
        executeCommand(new SetTrackVisibleCommand(model, track, !track.isVisible()));
    }


    // ========== 回调接口实现（TimelineControlBar.Callbacks） ==========

    @Override
    public void onAddTrackClicked() {
        // 委托给 TrackController
        trackController.openMenu();
    }

    @Override
    public void onDeleteSelectedClicked() {
        deleteSelected();
    }

    @Override
    public void onFitToViewClicked() {
        float availableWidth = cachedContentW > 0f
                ? cachedContentW
                : ImGui.getContentRegionAvailX() - TimelineRenderer.getLeftLabelWidth();
        navigationHandler.fitToView(availableWidth);
    }

    @Override
    public boolean isCameraGraphOpen() { return cameraGraphOpen; }

    @Override
    public void onCameraGraphToggled() { cameraGraphOpen = !cameraGraphOpen; }

    @Override
    public boolean isHistoryOpen() { return historyOpen; }

    @Override
    public void onHistoryToggled() { historyOpen = !historyOpen; }

    @Override
    public boolean isPlayheadFollowEnabled() { return playheadFollow; }

    @Override
    public void onPlayheadFollowToggled() { playheadFollow = !playheadFollow; }
    
    /**
     * 设置命令门面（供依赖注入使用）
     */
    @Override
    public void setCommands(com.director.ui.commands.UICommandFacade commands) {
        this.commands = commands;
        // 同时传递给 TimelineControlBar（如果已创建）
        if (controlBar != null) {
            controlBar.setCommands(commands);
        }
    }
    
    /**
     * 滚动到播放头位置（不缩放，只调整滚动位置）
     * 供命令门面调用
     */
    public void scrollToPlayhead() {
        if (navigationHandler == null) {
            return;
        }
        
        // 动态计算内容区域（如果缓存值无效，使用当前窗口尺寸）
        float contentX;
        float contentW;
        
        if (cachedContentW > 0) {
            // 使用缓存值（更准确，因为是在渲染时计算的）
            contentX = cachedContentX;
            contentW = cachedContentW;
        } else {
            // 兜底：使用当前窗口尺寸
            float winW = ImGui.getContentRegionAvailX();
            contentX = TimelineRenderer.getLeftLabelWidth();
            contentW = winW - TimelineRenderer.getLeftLabelWidth();
        }
        
        if (contentW > 0) {
            navigationHandler.ensurePlayheadVisible(contentX, contentW, PLAYHEAD_MARGIN);
        }
    }
    
    /**
     * 缩放到适应视图（显示所有内容）
     * 供命令门面调用
     */
    public void zoomToFit() {
        if (navigationHandler != null) {
            float availableWidth = cachedContentW > 0f
                    ? cachedContentW
                    : ImGui.getContentRegionAvailX() - TimelineRenderer.getLeftLabelWidth();
            navigationHandler.fitToView(availableWidth);
        }
    }

    public void zoomBySteps(float wheel) {
        if (navigationHandler == null) return;
        float contentX = cachedContentX > 0f ? cachedContentX : TimelineRenderer.getLeftLabelWidth();
        float pivot = contentX + Math.max(0f, cachedContentW) * 0.5f;
        navigationHandler.zoomByWheel(wheel, pivot, contentX);
    }

    // ========== 工具方法 ==========

    /** Tag or ruler line of an existing in/out point. The closer handle wins. */
    private RangeDrag hitRangeHandle(float mouseX, float mouseY, float contentX, float winY, float contentW) {
        if (model == null || contentW <= 0f || (!model.hasInPoint() && !model.hasOutPoint())) {
            return RangeDrag.NONE;
        }
        float rulerBottom = winY + TimelineRenderer.getRulerHeight();
        boolean inRuler = mouseY >= winY && mouseY <= rulerBottom;
        float inPoint = model.getInPoint();
        float outPoint = model.getOutPoint();
        boolean overlap = model.hasInPoint() && model.hasOutPoint() && Math.abs(inPoint - outPoint) < 0.001f;
        float scaledTagH = Math.max(UITheme.scaled(RANGE_TAG_HEIGHT), ImGui.getTextLineHeight() + UITheme.scaled(2f));
        RangeDrag best = RangeDrag.NONE;
        float bestDistance = Float.MAX_VALUE;
        if (model.hasInPoint()) {
            float distance = rangeHandleDistance(mouseX, mouseY, contentX, contentW, winY, inPoint, "IN", true, 0f, inRuler);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = RangeDrag.IN;
            }
        }
        if (model.hasOutPoint()) {
            float offset = overlap ? scaledTagH + UITheme.scaled(2f) : 0f;
            float distance = rangeHandleDistance(mouseX, mouseY, contentX, contentW, winY, outPoint, "OUT", false, offset, inRuler);
            if (distance < bestDistance) {
                best = RangeDrag.OUT;
            }
        }
        return best;
    }

    private float rangeHandleDistance(
            float mouseX,
            float mouseY,
            float contentX,
            float contentW,
            float rulerTop,
            float time,
            String label,
            boolean placeRight,
            float tagYOffset,
            boolean inRuler
    ) {
        float x = renderer.timeToX(time, contentX);
        float maxX = contentX + contentW;
        if (x < contentX - 2f || x > maxX + 2f) {
            return Float.MAX_VALUE;
        }
        float xAligned = (float) Math.floor(x) + 0.5f;
        float tagW = Math.max(UITheme.scaled(RANGE_TAG_WIDTH), ImGui.calcTextSize(label).x + UITheme.scaled(8f));
        float tagH = Math.max(UITheme.scaled(RANGE_TAG_HEIGHT), ImGui.getTextLineHeight() + UITheme.scaled(2f));
        float tagGap = UITheme.scaled(RANGE_TAG_GAP);
        float tagTop = rulerTop + UITheme.scaled(2f) + tagYOffset;
        float tagBottom = tagTop + tagH;
        float tagLeft = placeRight
                ? xAligned + tagGap
                : xAligned - tagGap - tagW;
        tagLeft = clamp(tagLeft, contentX, maxX - tagW);
        float tagRight = tagLeft + tagW;
        if (mouseX >= tagLeft && mouseX <= tagRight && mouseY >= tagTop && mouseY <= tagBottom) {
            return 0f;
        }
        float lineDistance = Math.abs(mouseX - xAligned);
        if (inRuler && lineDistance <= UITheme.scaled(5f)) {
            return lineDistance;
        }
        return Float.MAX_VALUE;
    }

    /** One undo step. A click that does not move the point is not recorded. */
    private void commitRangeDrag() {
        RangeDrag kind = rangeDrag;
        float time = rangeDragTime;
        Float beforeIn = rangeDragIn;
        Float beforeOut = rangeDragOut;
        float playhead = rangeDragPlayhead;
        rangeDrag = RangeDrag.NONE;
        if (model == null || kind == RangeDrag.NONE) {
            return;
        }
        float original = kind == RangeDrag.IN
                ? (beforeIn != null ? beforeIn : time)
                : (beforeOut != null ? beforeOut : time);
        if (Math.abs(time - original) < 0.0001f) {
            return;
        }
        String description = kind == RangeDrag.IN ? "移动入点" : "移动出点";
        executeCommand(new StateChangeCommand(model, description, () -> {
            model.clearInOut();
            if (beforeIn != null) model.setInPoint(beforeIn);
            if (beforeOut != null) model.setOutPoint(beforeOut);
            model.setCurrentTime(playhead);
        }, () -> {
            if (kind == RangeDrag.IN) model.setInPoint(time);
            else model.setOutPoint(time);
        }));
    }

    private float clamp(float v, float a, float b) {
        return Math.max(a, Math.min(b, v));
    }

    @Override
    public int getPriority() {
        return 200;
    }
    
    /**
     * 获取 TimelineModel（供命令门面使用）
     * 
     * @return TimelineModel 实例
     */
    @Override
    public TimelineModel getModel() {
        return model;
    }
    
    /**
     * 获取 TimelineModel（别名方法，供外部统一访问）
     * 与 getModel() 等价，提供更明确的语义
     */
    public TimelineModel getTimelineModel() {
        return model;
    }

    // ========== 容器监听器接口实现 ===========

    @Override
    public void onContainerAdded(Container container) {
        // 容器添加时不需要特殊处理
    }

    @Override
    public void onContainerRemoved(Container container) {
        // 容器删除时已在DeleteContainersCommand中删除了对应的片段
    }

    @Override
    public void onContainerMoved(Container container, Container newParent) {
        // 容器移动时不需要特殊处理
    }

    @Override
    public void onSelectionChanged(java.util.Set<Container> selected) {
        // 容器选择变更时不需要特殊处理
    }

    @Override
    public void onContainerRenamed(Container container, String oldName, String newName) {
        // ⭐ 功能：容器重命名时，同步到时间线上的片段
        if (container == null || newName == null) {
            return;
        }

        var timelineService = DirectorServices.get().containerTimeline();
        timelineService.updateClipNamesForContainer(container.getId(), newName);
        markDataChanged();

        LOGGER.info("[TimelinePanel] 容器 {} 重命名已同步到时间线片段: {} -> {}",
                container.getName(), oldName, newName);
    }

    @Override
    public void onActiveContainerChanged(Container oldActive, Container newActive) {
        // 激活容器变更时不需要特殊处理
    }
}
