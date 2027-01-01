package com.director.ui;

import com.director.core.DirectorServices;
import com.director.client.DirectorClientController;
import com.director.client.RenderOverrideSnapshots;
import com.director.client.gizmo.GizmoManager;
import com.director.client.renderer.SelectionRenderer;
import com.director.client.renderer.ToolPreviewManager;
import com.director.client.renderer.pipeline.DirectorRendererRegistry;
import com.director.ui.cursor.ImGuiCursorController;
import com.director.ui.di.UIConfiguration;
import com.director.ui.di.UIConfigurationBuilder;
import com.director.ui.imgui.DirectorStyleScope;
import com.director.ui.imgui.ImGuiRenderer;
import com.director.ui.input.InputFocusManager;
import com.director.world.snapshot.WorldSnapshotManager;
import imgui.ImGui;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 🎥 DirectorScreen v5.1
 * - 统一清理：cleanupRenderSystems()
 * - 渲染注册表自检：RendererRegistry 状态检查与补挂载
 * - ContainerRenderer 延迟启用：onDisplayed() 中启用、removed()/close() 中关闭
 * - 降噪日志：常规帧日志降至 trace 级
 * - 初始化与退出职责分层：removed() 与 close() 各司其职
 */
public class DirectorScreen extends Screen {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorScreen.class);

    private final MinecraftClient client;
    private DirectorUIManager uiManager;
    
    /**
     * 获取 UIManager 实例（供 KeyboardMixin 分发快捷键）。
     *
     * @return UIManager 实例，如果未初始化则返回 null
     */
    public DirectorUIManager getUIManager() {
        return uiManager;
    }

    public boolean isInitializationFailed() {
        return initializationFailed;
    }

    private ButtonWidget errorReturnButton;
    private boolean initializationFailed = false;
    private boolean isInitialized = false;
    private boolean directorModeActive = false;
    private long lastModeResyncMs = 0L;
    private boolean closeCleanupDone = false;
    private boolean detachedWindowClosePending = false;
    private boolean deferredCloseRequested = false;
    private boolean deferredRemovalCleanup = false;
    private boolean frameInProgress = false;
    private WorldSnapshotManager snapshotManager;
    private UISessionState uiSessionState;
    private static volatile PendingRestoreState pendingRestoreState;

    private static final class UISessionState {
        private final com.director.timeline.playback.camera.CameraSample cameraSample;
        private final long worldTime;
        private final long worldTimeOfDay;
        private final float rainGradient;
        private final float thunderGradient;
        private final boolean raining;
        private final Long serverWorldTimeOfDay;
        private final Boolean serverDoDaylightCycle;

        private UISessionState(
            com.director.timeline.playback.camera.CameraSample cameraSample,
            long worldTime,
            long worldTimeOfDay,
            float rainGradient,
            float thunderGradient,
            boolean raining,
            Long serverWorldTimeOfDay,
            Boolean serverDoDaylightCycle
        ) {
            this.cameraSample = cameraSample;
            this.worldTime = worldTime;
            this.worldTimeOfDay = worldTimeOfDay;
            this.rainGradient = rainGradient;
            this.thunderGradient = thunderGradient;
            this.raining = raining;
            this.serverWorldTimeOfDay = serverWorldTimeOfDay;
            this.serverDoDaylightCycle = serverDoDaylightCycle;
        }
    }

    private static final class PendingRestoreState {
        private final long worldTime;
        private final long worldTimeOfDay;
        private final Long serverWorldTimeOfDay;
        private final Boolean serverDoDaylightCycle;
        private final long sessionGeneration;
        private final String worldId;
        private int ticksRemaining;

        private PendingRestoreState(
            long worldTime,
            long worldTimeOfDay,
            Long serverWorldTimeOfDay,
            Boolean serverDoDaylightCycle,
            long sessionGeneration,
            String worldId,
            int ticksRemaining
        ) {
            this.worldTime = worldTime;
            this.worldTimeOfDay = worldTimeOfDay;
            this.serverWorldTimeOfDay = serverWorldTimeOfDay;
            this.serverDoDaylightCycle = serverDoDaylightCycle;
            this.sessionGeneration = sessionGeneration;
            this.worldId = worldId;
            this.ticksRemaining = ticksRemaining;
        }
    }

    public DirectorScreen() {
        super(Text.literal("Director"));
        this.client = MinecraftClient.getInstance();
        LOGGER.info("[Director] 创建新的 DirectorScreen");
    }

    @Override
    protected void init() {
        super.init();
        
        if (client != null && client.mouse != null) {
            client.mouse.unlockCursor();
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[Director] 🖱️ 鼠标光标已解锁");
            }
        }

        if (isInitialized) {
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[Director] 已初始化，跳过");
            }
            return;
        }

        if (!DirectorServices.get().imgui().isInitialized()) {
            LOGGER.error("[Director] ImGui 未初始化，UI 无法显示");
            markInitializationFailed();
            return;
        }

        try {
            com.director.ui.imgui.ImGuiStateChecker.forceCleanupStack("DirectorScreen.init 清理");
        } catch (Exception e) {
            LOGGER.warn("[Director] 清理 ImGui 状态时发生错误", e);
        }

        try {
            UIConfiguration config = UIConfigurationBuilder.builder()
                .withMinecraftClient(client)
                .withDefaultPanels()
                .build();
            this.uiManager = config.createUIManager();
            this.isInitialized = true;
            LOGGER.info("[Director] UI 管理器初始化成功");
            
            // UIManager 创建阶段已经完成当前世界布局与工程数据同步。
        } catch (Exception e) {
            LOGGER.error("[Director] UI 管理器初始化失败: {}", e.getMessage(), e);
            this.uiManager = null;
            markInitializationFailed();
        }

        try {
            initializeSelectionSystem();
            LOGGER.info("[Director] 选择工具系统初始化完成");
        } catch (Exception e) {
            LOGGER.error("[Director] 选择工具系统初始化失败", e);
        }
    }

    private void markInitializationFailed() {
        initializationFailed = true;
        // Must be a Screen child so vanilla click routing works; ImGui hover is unavailable.
        errorReturnButton = ButtonWidget.builder(Text.literal("返回游戏"), button -> forceCloseAfterInitFailure())
                .dimensions(width / 2 - 60, height / 2 + 50, 120, 20)
                .build();
        addDrawableChild(errorReturnButton);
        try {
            InputFocusManager.getInstance().setDirectorScreenActive(false);
        } catch (Exception e) {
            LOGGER.warn("[Director] Failed to release input focus after init failure", e);
        }
    }

    /** Error-screen close must not be blocked by a stuck ImGui frame/stack (DIR-036-02). */
    private void forceCloseAfterInitFailure() {
        deferredCloseRequested = false;
        frameInProgress = false;
        try {
            com.director.ui.imgui.ImGuiStateChecker.forceCleanupStack("DirectorScreen init-failure close");
        } catch (Exception e) {
            LOGGER.warn("[Director] ImGui stack cleanup on init-failure close failed", e);
        }
        performCloseCleanup("init-failure");
        super.close();
    }

    @Override
    public void onDisplayed() {
        super.onDisplayed();
        if (initializationFailed) {
            return;
        }
        if (com.director.client.camera.PlayerCameraRecorder.retains(this)) {
            activateScreenState();
            return;
        }
        LOGGER.info("[Director] 🎬 进入导演模式界面");
        activateScreenState();
        enterDirectorMode();
        DirectorRendererRegistry rendererRegistry = DirectorRendererRegistry.get();
        if (!rendererRegistry.isInitialized()) {
            LOGGER.warn("[Director] 渲染注册表未激活，尝试重新初始化");
            rendererRegistry.ensureInitialized();
        }
        // ContainerRenderer 已删除
        
        // 激活 UI 相关快捷键上下文
        try {
            com.director.ui.input.ShortcutInitializer.activateUIContexts();
        } catch (Exception e) {
            LOGGER.warn("[Director] 激活 UI 快捷键上下文失败", e);
        }
    }

    private void activateScreenState() {
        InputFocusManager.getInstance().setDirectorScreenActive(true);
        DirectorClientController.getInstance().activateDirectorMode();

        if (client != null && client.mouse != null) {
            client.mouse.unlockCursor();
            LOGGER.info("[Director] 鼠标光标已解锁");
        }
    }


    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        if (initializationFailed || !isInitialized) {
            renderErrorScreen(context, mouseX, mouseY, delta);
            return;
        }

        ImGuiRenderer imGuiRenderer = null;
        boolean frameStarted = false;
        boolean panelsRendered = false;
        try {
            imGuiRenderer = DirectorServices.get().imgui();
            if (imGuiRenderer.consumeDetachedWindowCloseRequest(this)) {
                imGuiRenderer.closeDetachedDirectorWindow(this);
                detachedWindowClosePending = true;
                return;
            }

            imGuiRenderer.updateDisplaySize();
            if (!imGuiRenderer.beginFrame()) {
                LOGGER.warn("[Director] ImGui frame failed to start, skipping UI render this frame");
                return;
            }
            frameStarted = true;
            frameInProgress = true;

            if (uiManager != null) {
                InputFocusManager.getInstance().beginFrame();
                try (DirectorStyleScope scope = DirectorStyleScope.enter()) {
                    com.director.ui.actor.pose.SoloRehearsal.beginPass();
                    com.director.ui.actor.pose.SequenceRoutePreview.clear();
                    com.director.ui.properties.adapters.VoxelAnimationPreview.beginPanelPass();
                    try { uiManager.render(); panelsRendered = true; }
                    finally {
                        com.director.ui.actor.pose.SoloRehearsal.endPass();
                        com.director.ui.properties.adapters.VoxelAnimationPreview.endPanelPass();
                        com.director.ui.properties.tool.SelectionReplacementPanel.endPanelPass();
                    }
                }
            } else {
                LOGGER.warn("[Director] UIManager为空，跳过UI渲染");
            }

            InputFocusManager.getInstance().update();
            com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().updateFromUi();
            com.director.ui.actor.placement.ActorPlacementController.getInstance().update();
            var pointPicker=com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance();
            boolean wasPicking=pointPicker.isPicking();
            pointPicker.update();
            com.director.ui.lighting.PointLightController.get().update();
            if (!com.director.export.video.VideoExportManager.getInstance().isExporting()
                    && !com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().isDragging()
                    && !wasPicking && !pointPicker.isPicking()) {
                if (!com.director.ui.lighting.PointLightController.get().isActive()) {
                    if (!com.director.client.gizmo.VoxelGizmo.update()) {
                        com.director.client.gizmo.ParticleEmitterGizmo.update();
                    }
                }
                com.director.client.gizmo.GizmoRenderEvents.frameInteraction();
            }
            ImGuiCursorController.get().applyToImGui();
        } catch (Exception e) {
            LOGGER.error("[Director] UI渲染异常", e);
            try {
                com.director.ui.imgui.ImGuiStateChecker.forceCleanupStack("DirectorScreen异常恢复");
            } catch (Exception cleanupException) {
                LOGGER.error("[Director] 清理ImGui状态时发生异常", cleanupException);
            }
        } finally {
            try {
                if (!panelsRendered) {
                    com.director.ui.properties.adapters.VoxelAnimationPreview.clearGeometry();
                    com.director.ui.properties.adapters.VoxelAnimationPreview.clear();
                    com.director.ui.properties.adapters.VoxelPlacementDialog.clearPreview();
                }
                if (frameStarted && imGuiRenderer != null) {
                    imGuiRenderer.endFrame();
                }
            } finally {
                frameInProgress = false;
                if (deferredRemovalCleanup) {
                    deferredRemovalCleanup = false;
                    performCloseCleanup("removed");
                }
            }
        }
    }


    @Override
    public boolean shouldCloseOnEsc() {
        return initializationFailed;
    }
    
    /**
     * 控制当打开Director界面时游戏是否暂停
     * 返回false确保游戏继续运行，允许"幽灵相机"模式工作
     */
    @Override
    public boolean shouldPause() {
        return false; // 不暂停游戏，让游戏继续tick
    }
    
    /**
     * Screen 层键盘事件：仅将 ImGui 文本输入交给父类，快捷键由 {@link com.director.mixin.KeyboardMixin} 统一分发。
     */
    @Override
    public boolean keyPressed(KeyInput input) {
        if (initializationFailed && input.key() == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        if (DirectorServices.get().imgui().shouldCapturePrimaryKeyboard()) {
            return super.keyPressed(input);
        }
        return false;
    }

    /**
     * 处理鼠标点击事件
     * 根据鼠标位置决定是否处理UI事件
     */
    @Override
    public boolean mouseClicked(Click click, boolean doubleClick) {
        // Init-failure path: no ImGui hover; route vanilla widgets (返回游戏).
        if (initializationFailed || !isInitialized) {
            return super.mouseClicked(click, doubleClick);
        }
        if (isMouseOverDirectorGui(click.x(), click.y())) {
            return super.mouseClicked(click, doubleClick);
        }
        return false; // 不拦截游戏鼠标事件
    }
    
    /**
     * 处理鼠标移动事件
     * 允许ImGui处理鼠标移动
     */
    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        if (isMouseOverDirectorGui(mouseX, mouseY)) {
            super.mouseMoved(mouseX, mouseY);
        }
    }
    
    @Override
    public void removed() {
        com.director.ui.properties.tool.SelectionReplacementPanel.clearPreview();
        super.removed();
        if (com.director.client.camera.PlayerCameraRecorder.retains(this)) return;
        if (frameInProgress) {
            deferredRemovalCleanup = true;
        } else {
            performCloseCleanup("removed");
        }
    }
    
    @Override
    public boolean mouseDragged(Click click, double deltaX, double deltaY) {
        if (isMouseOverDirectorGui(click.x(), click.y())) {
            return true;
        }
        return super.mouseDragged(click, deltaX, deltaY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (isMouseOverDirectorGui(mouseX, mouseY)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }
    
    /**
     * Whether the pointer is over Director UI (panels / items / popups).
     * Uses geometric hover and active-item state — not sticky WantCaptureMouse alone.
     * {@code mouseX}/{@code mouseY} are reserved for future DPI-aware hit tests; ImGui
     * already consumes cursor position via the GLFW feed path.
     */
    /**
     * Scene-vs-UI hit test for Director. Coordinates are accepted for API stability with
     * Screen mouse callbacks; geometric hover comes from the last ImGui frame via
     * {@link com.director.ui.imgui.ImGuiRenderer#isPointerOverDirectorUi()} (panel hover /
     * item hover / active item / open popup), not sticky {@code WantCaptureMouse} alone.
     */
    public boolean isMouseOverDirectorGui(double mouseX, double mouseY) {
        return DirectorServices.get().imgui().isPointerOverDirectorUi();
    }

    /**
     * 重写renderBackground方法，阻止Minecraft Screen基类渲染半透明背景
     * 这是解决半透明背景问题的关键修复
     */
    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        // 完全禁用背景渲染，让Minecraft世界可见
        // 不再渲染任何背景颜色
    }

    /**
     * 窗口尺寸更新（防止每帧更新）
     */
    @Override
    public void resize(MinecraftClient client, int width, int height) {
        super.resize(client, width, height);
        if (LOGGER.isTraceEnabled()) {
            LOGGER.trace("[Director] 窗口大小变更: {}x{}", width, height);
        }
        DirectorServices.get().imgui().updateDisplaySize();
    }

    /**
     * 初始化选择工具系统
     */
    private void initializeSelectionSystem() {
        LOGGER.info("[Director] 初始化选择工具系统...");

        DirectorRendererRegistry registry = DirectorRendererRegistry.get();
        if (!registry.isInitialized()) {
            LOGGER.warn("[Director] ⚠️ 渲染注册表未初始化，正在初始化...");
            registry.ensureInitialized();
        }

        com.director.core.selection.SelectionManager selectionManager =
            DirectorServices.get().selection();
        if (selectionManager == null) {
            LOGGER.error("[Director] SelectionManager 为空，无法初始化");
            return;
        }

        if (!selectionManager.hasCurrentTool() && client.world != null) {
            // 统一入口：通过 ToolRegistry 激活默认工具，避免多处直接 setCurrentTool
            com.director.ui.tools.ToolRegistry.get().activate("box");
            if (selectionManager.hasCurrentTool()) {
                LOGGER.info("[Director] ✅ 当前工具: {}",
                    selectionManager.getCurrentToolDisplayName());
            } else {
                LOGGER.warn("[Director] ⚠️ 设置默认工具失败");
            }
        } else if (selectionManager.hasCurrentTool() && LOGGER.isTraceEnabled()) {
            LOGGER.trace("[Director] 当前工具: {}",
                selectionManager.getCurrentToolDisplayName());
        }

        SelectionRenderer.getInstance().setEnabled(true);
    }
    
    @Override
    public void close() {
        if (frameInProgress || com.director.ui.imgui.ImGuiStateChecker.getStackDepth() > 0) {
            deferredCloseRequested = true;
            return;
        }
        performCloseCleanup("close");
        super.close();
    }

    public void prepareRecording() {
        com.director.ui.properties.adapters.VoxelAnimationPreview.clearGeometry();
        com.director.ui.properties.adapters.VoxelAnimationPreview.clear();
        com.director.ui.properties.adapters.VoxelPlacementDialog.clearPreview();
        com.director.client.gizmo.VoxelGizmo.stop();
        com.director.client.gizmo.ParticleEmitterGizmo.stop();
        persistWorkspaceBeforeShutdown();
    }

    private boolean recordingWorldChanged;

    public void closeAfterRecording(boolean sameWorld) {
        recordingWorldChanged = !sameWorld;
        if (!sameWorld) {
            snapshotManager = null;
            uiSessionState = null;
        }
        performCloseCleanup("recording interrupted");
    }

    private void performCloseCleanup(String source) {
        if (closeCleanupDone) {
            return;
        }
        closeCleanupDone = true;
        com.director.client.DirectorClient.markDirectorScreenClosed();

        try {
            DirectorServices.get().imgui().closeDetachedDirectorWindow(this);
        } catch (Exception e) {
            LOGGER.warn("[Director] 关闭外置 Director 窗口失败", e);
        }

        // 在清理世界/渲染状态之前优先落盘，避免关闭流程导致世界路径不可用。
        com.director.ui.properties.adapters.VoxelAnimationPreview.clearGeometry();
        com.director.ui.properties.adapters.VoxelAnimationPreview.clear();
        com.director.ui.properties.adapters.VoxelPlacementDialog.clearPreview();
        com.director.client.gizmo.VoxelGizmo.stop();
        com.director.client.gizmo.ParticleEmitterGizmo.stop();
        com.director.ui.lighting.PointLightController.get().stop();
        com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().cancel();
        com.director.ui.actor.placement.ActorPlacementController.getInstance().cancelPlacement();
        com.director.ui.actor.pose.SequenceRoutePreview.clear();
        com.director.ui.actor.pose.ActorAnimationAssetPanel.clearPendingModals();
        com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().cancel();
        if (!recordingWorldChanged) persistWorkspaceBeforeShutdown();

        // 样式隔离已改为 DirectorStyleScope（每帧 push/pop），不再需要上下文切换或恢复

        LOGGER.info("[Director] 🧭 退出导演模式界面 (source={})", source);

        // DIR-036-03 / DIR-040-01: stop timeline & pending container visibility writes BEFORE
        // season+world restore so server-side playback tasks cannot write blocks while/after
        // season restore runs. Also restore any animation-hidden/partially-built container blocks
        // back to their original Minecraft world state so closing a project leaves no half-built residue.
        try {
            if (!recordingWorldChanged && DirectorServices.isInitialized()) {
                // 关闭界面时仅恢复时间线临时隐藏/半拆建的容器，不破坏用户手动隐藏的容器状态（ARC-R1-01）
                com.director.persistence.ProjectLoadTransaction.restoreContainersToOriginalWorldState(
                        DirectorServices.get().containers().getAllContainers(), false);
            } else {
                var visibility = DirectorServices.isInitialized() ? DirectorServices.get().visibilityOrNull() : null;
                if (visibility != null) {
                    visibility.cancelTimelineWorkOnClose();
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[Director] 关闭界面恢复容器原始方块或取消可见性任务时出错", e);
        }
        try {
            com.director.timeline.playback.camera.TimelineCameraController.getInstance().onTimelineUiClosed();
            LOGGER.info("[Director] 已通知 TimelineCameraController 关闭窗口");
        } catch (Exception e) {
            LOGGER.warn("[Director] 通知 TimelineCameraController 关闭窗口时出错", e);
        }
        try {
            com.director.core.container.visibility.BlockVisualStateManager.getInstance().finishFrame();
        } catch (Exception e) {
            LOGGER.warn("[Director] finishFrame on close failed", e);
        }

        // ⭐ 时间轨道系统：关闭窗口时清理时间控制器状态
        try {
            com.director.timeline.playback.time.TimelineWorldController.getInstance().clear();
            LOGGER.info("[Director] 已清理 TimelineWorldController 状态");
        } catch (Exception e) {
            LOGGER.warn("[Director] 清理 TimelineWorldController 状态时出错", e);
        }

        // ⭐ 天气轨道系统：关闭窗口时清理天气控制器状态（停止新环境写入）
        try {
            com.director.timeline.playback.weather.TimelineWeatherController.getInstance().clear();
            LOGGER.info("[Director] 已清理 TimelineWeatherController 状态");
        } catch (Exception e) {
            LOGGER.warn("[Director] 清理 TimelineWeatherController 状态时出错", e);
        }

        // World restore + season clear (via forceDeactivate inside exitDirectorMode)
        exitDirectorMode();

        // 关闭 UI：必须强制停用（否则 controller 会因 UI 打开而忽略 soft-deactivate）
        DirectorClientController.getInstance().forceDeactivateDirectorMode();

        // ⭐ 季节轨道系统：幂等二次清理（记录已在 SeasonWorldEffects.clear 中恢复）
        try {
            com.director.timeline.playback.season.TimelineSeasonController.getInstance().clear();
            LOGGER.info("[Director] 已清理 TimelineSeasonController 状态");
        } catch (Exception e) {
            LOGGER.warn("[Director] 清理 TimelineSeasonController 状态时出错", e);
        }

        RenderOverrideSnapshots.clearAll();

        cleanupRenderSystems(true);
        InputFocusManager.getInstance().setDirectorScreenActive(false);

        // 停用 UI 相关快捷键上下文
        try {
            com.director.ui.input.ShortcutInitializer.deactivateUIContexts();
        } catch (Exception e) {
            LOGGER.warn("[Director] 停用 UI 快捷键上下文失败", e);
        }

        if (client != null && client.mouse != null && (client.currentScreen == null || client.currentScreen == this)) {
            client.mouse.lockCursor();
            LOGGER.info("[Director] 鼠标光标已锁定，恢复游戏状态");
        }

        if (uiManager != null) {
            try {
                uiManager.dispose();
                if (LOGGER.isTraceEnabled()) {
                    LOGGER.trace("[Director] UI 管理器资源已释放");
                }
            } catch (Exception e) {
                LOGGER.warn("[Director] 释放UI管理器资源时发生错误", e);
            } finally {
                uiManager = null;
            }
        }

        try {
            // 关闭屏幕可能发生在一次 ImGui 帧的中途：强行清空会让后续正常的 End 误报。
            // 这里改为“检查+必要时清理”，避免制造新的 End 不匹配错误。
            com.director.ui.imgui.ImGuiStateChecker.checkStackState("DirectorScreen.close 清理");
        } catch (Exception e) {
            LOGGER.warn("[Director] 清理 ImGui 状态时发生错误", e);
        }

        try {
            com.director.ui.layout.DockSpaceLayoutBuilder.resetLayoutState();
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("[Director] DockSpace 布局状态已重置");
            }
        } catch (Exception e) {
            LOGGER.warn("[Director] 重置DockSpace布局状态时发生错误", e);
        }

        initializationFailed = false;
        isInitialized = false;

        LOGGER.info("[Director] DirectorScreen 已关闭，恢复游戏输入模式");
    }

    private void persistWorkspaceBeforeShutdown() {
        // 在关闭前保存当前世界的布局
        try {
            com.director.ui.layout.LayoutPersistenceManager layoutManager =
                com.director.ui.layout.LayoutPersistenceManager.getInstance();
            layoutManager.saveLayout();
            layoutManager.saveImGuiIni();
            LOGGER.info("[Director] 已保存当前世界的布局配置");
        } catch (Exception e) {
            LOGGER.warn("[Director] 保存布局配置失败: {}", e.getMessage(), e);
        }

        // 关闭前兜底保存：确保“关 UI / 关游戏”都能恢复到上次工作区
        if (!com.director.core.container.persistence.ContainerPersistence.saveForCurrentWorld(
                DirectorServices.get().containers())) {
            LOGGER.warn("[Director] 关闭前保存容器数据失败");
        }
        try {
            if (uiManager != null) {
                com.director.ui.panels.TimelinePanel timelinePanel =
                    uiManager.getPanelRegistry().getPanel(com.director.ui.panels.TimelinePanel.class);
                if (timelinePanel != null && !timelinePanel.saveNow()) {
                    LOGGER.warn("[Director] 关闭前保存时间线数据失败");
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[Director] 保存时间线数据失败: {}", e.getMessage(), e);
        }
        com.director.persistence.PersistenceUserNotifier.notifySaveFailureIfNeeded(client);
    }
    
    /**
     * 渲染错误屏幕
     * 当ImGui初始化失败或UI管理器初始化失败时显示
     */
    private void renderErrorScreen(DrawContext context, int mouseX, int mouseY, float delta) {
        // 渲染半透明背景
        context.fill(0, 0, width, height, 0x80000000);
        
        // 渲染错误信息
        String errorText = "Director UI 初始化失败";
        String detailText = "请检查日志获取详细信息";
        String retryText = "按ESC键或点击下方按钮返回游戏";
        
        int centerX = width / 2;
        int centerY = height / 2;
        
        // 绘制错误信息
        context.drawCenteredTextWithShadow(
            client.textRenderer,
            Text.literal(errorText),
            centerX,
            centerY - 20,
            0xFF0000
        );
        
        context.drawCenteredTextWithShadow(
            client.textRenderer,
            Text.literal(detailText),
            centerX,
            centerY,
            0xFFFFFF
        );
        
        context.drawCenteredTextWithShadow(
            client.textRenderer,
            Text.literal(retryText),
            centerX,
            centerY + 20,
            0xAAAAAA
        );
        if (errorReturnButton != null) {
            errorReturnButton.render(context, mouseX, mouseY, delta);
        }
    }
    
    /**
     * 🎬 进入导演模式
     * 直接集成到DirectorScreen中，无需额外的启动按钮
     */
    private void enterDirectorMode() {
        if (directorModeActive) {
            LOGGER.warn("[Director] 导演模式已经激活");
            return;
        }

        if (client == null || client.world == null) {
            LOGGER.error("[Director] 无法进入导演模式：世界未加载");
            return;
        }

        LOGGER.info("[Director] 🎬 进入导演模式...");
        directorModeActive = true;

        try {
            captureUiSessionState();

            // ⭐ Actor 运行时：进入导演模式时启用（确保重新打开 UI 后演员可用）
            // Phase 2.8-B-R1: session ownership flag — independent of currentScreen.
            try {
                com.director.actor.runtime.ActorRuntimeController.getInstance().setEditorSessionActive(true);
            } catch (Exception e) {
                LOGGER.warn("[Director] 启用 ActorRuntimeController 失败", e);
            }

            // 1️⃣ 冻结世界时间与实体
            freezeWorld();

            // 2️⃣ 创建世界快照
            snapshotManager = new WorldSnapshotManager(client.world);
            snapshotManager.captureSnapshot();
            LOGGER.info("[Director] 世界快照已创建");

            LOGGER.info("[Director] ✅ 导演模式设置完成！");
        } catch (Exception e) {
            LOGGER.error("[Director] 进入导演模式失败", e);
            directorModeActive = false;
        }
    }

    /**
     * 🧭 退出导演模式 v2.0
     */
    private void exitDirectorMode() {
        if (!directorModeActive) {
            return;
        }

        LOGGER.info("[Director] 🧭 退出导演模式...");

        try {
            // ⭐ Actor 运行时：关闭导演模式时清空所有演员预览（回到原版）
            // 放在最前面：即使世界已卸载也要清理残留预览实体
            // Phase 2.8-B-R1: clear editor ownership only. Export retain keeps runtime enabled
            // without inspecting currentScreen; ExportTimelineSnapshot ends export ownership.
            try {
                com.director.actor.runtime.ActorRuntimeController.getInstance().setEditorSessionActive(false);
                if (com.director.actor.runtime.ActorRuntimeController.getInstance().isExportSessionActive()) {
                    LOGGER.info("[Director] 导出进行中，保留 ActorRuntimeController 启用态");
                }
            } catch (Exception e) {
                LOGGER.warn("[Director] 禁用 ActorRuntimeController 失败", e);
            }

            if (client.world != null) {
                if (LOGGER.isTraceEnabled()) {
                    LOGGER.trace("[Director] 实体保持自由移动");
                }

                // DIR-036-03: restore session/world snapshot before season clear so retained
                // snow ownership can still remove temporary snow reintroduced by intermediate state.
                if (snapshotManager != null) {
                    snapshotManager.restoreSnapshot();
                    LOGGER.info("[Director] 世界快照恢复完成");
                }

                // 强制停用：恢复输入并清除季节积雪/结冰（必须在时间轴停止之后）
                DirectorClientController.getInstance().forceDeactivateDirectorMode();
                if (LOGGER.isTraceEnabled()) {
                    LOGGER.trace("[Director] 时间流动恢复");
                }

                restoreUiSessionState();
            }

            directorModeActive = false;
            LOGGER.info("[Director] ✅ 导演模式退出完成");

        } catch (Exception e) {
            LOGGER.error("[Director] 退出导演模式失败", e);
        }
    }

    /**
     * 🌍 冻结世界 v2.2
     * 暂停世界时间流逝，让植物停止生长
     * 注意：不冻结实体，让所有实体（包括动物）自由移动，避免颤抖和闪烁问题
     */
    private void freezeWorld() {
        try {
            if (client.world != null) {
                // 🔹 1️⃣ 固定当前时间（通过World直接设置）
                long fixedTime = client.world.getTimeOfDay();
                client.world.setTime(fixedTime, fixedTime, false);
                if (LOGGER.isTraceEnabled()) {
                    LOGGER.trace("[Director] 世界时间已冻结 (tick={})", fixedTime);
                    LOGGER.trace("[Director] 实体保持自由移动，避免颤抖和闪烁");
                }

                // 🔹 3️⃣ 启用 mixin 拦截（tickTime / doRandomBlockDisplayTicks）
                // 通过ClientWorldMixin拦截世界时间更新，实现时间冻结
                DirectorClientController.getInstance().activateDirectorMode();

                LOGGER.info("[Director] 🌍 世界冻结完成 - 时间已冻结，实体自由移动");
            }
        } catch (Exception e) {
            LOGGER.error("[Director] 冻结世界失败", e);
        }
    }

    private void captureUiSessionState() {
        if (client == null || client.world == null) {
            return;
        }
        try {
            var cameraSample = com.director.timeline.playback.camera.CameraAccessor.sampleFromGameCamera(client);
            long worldTime = client.world.getTime();
            long worldTimeOfDay = client.world.getTimeOfDay();
            float rain = client.world.getRainGradient(1.0f);
            float thunder = client.world.getThunderGradient(1.0f);
            boolean raining = client.world.isRaining();

            Long serverTimeOfDay = null;
            Boolean serverDoDaylightCycle = null;
            var server = client.getServer();
            if (server != null) {
                var serverWorld = server.getOverworld();
                if (serverWorld != null) {
                    serverTimeOfDay = serverWorld.getTimeOfDay();
                    serverDoDaylightCycle = serverWorld.getGameRules()
                        .getBoolean(net.minecraft.world.GameRules.DO_DAYLIGHT_CYCLE);
                }
            }

            uiSessionState = new UISessionState(
                cameraSample,
                worldTime,
                worldTimeOfDay,
                rain,
                thunder,
                raining,
                serverTimeOfDay,
                serverDoDaylightCycle
            );
            LOGGER.info(
                "[Director] 已捕获 UI 会话前状态: worldTime={}, timeOfDay={}, rain={}, thunder={}, raining={}, serverTimeOfDay={}, serverDoDaylightCycle={}",
                worldTime, worldTimeOfDay, rain, thunder, raining, serverTimeOfDay, serverDoDaylightCycle
            );
        } catch (Exception e) {
            LOGGER.warn("[Director] 捕获 UI 会话前状态失败", e);
            uiSessionState = null;
        }
    }

    private void restoreUiSessionState() {
        if (uiSessionState == null || client == null || client.world == null) {
            return;
        }
        try {
            // 先恢复相机视角，再恢复世界时间与天气，尽量回到打开 UI 前状态。
            if (uiSessionState.cameraSample != null) {
                com.director.timeline.playback.camera.CameraAccessor.applyOrientationToPlayer(
                    client, uiSessionState.cameraSample
                );
                com.director.timeline.playback.camera.CameraRuntime.getInstance()
                    .updateCurrentSample(uiSessionState.cameraSample);
            }

            // 单人世界优先恢复服务端权威时间与昼夜规则，避免客户端被下一次同步包覆盖。
            var server = client.getServer();
            if (server != null && uiSessionState.serverWorldTimeOfDay != null) {
                var serverWorld = server.getOverworld();
                if (serverWorld != null) {
                    if (uiSessionState.serverDoDaylightCycle != null) {
                        serverWorld.getGameRules()
                            .get(net.minecraft.world.GameRules.DO_DAYLIGHT_CYCLE)
                            .set(uiSessionState.serverDoDaylightCycle, server);
                    }
                    serverWorld.setTimeOfDay(uiSessionState.serverWorldTimeOfDay);
                }
            }

            client.world.setTime(uiSessionState.worldTime, uiSessionState.worldTimeOfDay, false);
            client.world.setRainGradient(uiSessionState.rainGradient);
            client.world.setThunderGradient(uiSessionState.thunderGradient);
            client.world.getLevelProperties().setRaining(uiSessionState.raining);

            LOGGER.info(
                "[Director] 已恢复 UI 会话前状态: worldTime={}, timeOfDay={}, rain={}, thunder={}, raining={}",
                uiSessionState.worldTime,
                uiSessionState.worldTimeOfDay,
                uiSessionState.rainGradient,
                uiSessionState.thunderGradient,
                uiSessionState.raining
            );

            // 关闭 UI 后做短期二次校正，抵消异步同步把时间再次改写的情况。
            scheduleDeferredRestore(uiSessionState);
        } catch (Exception e) {
            LOGGER.warn("[Director] 恢复 UI 会话前状态失败", e);
        } finally {
            uiSessionState = null;
        }
    }

    private static void scheduleDeferredRestore(UISessionState state) {
        if (state == null) {
            return;
        }
        pendingRestoreState = new PendingRestoreState(
            state.worldTime,
            state.worldTimeOfDay,
            state.serverWorldTimeOfDay,
            state.serverDoDaylightCycle,
            com.director.client.WorldPlaySession.currentGeneration(),
            com.director.util.WorldIdentifier.getCurrentWorldId(),
            40
        );
    }

    /** 清除延迟世界时间恢复任务，防止退出存档或切换世界/维度后污染新世界。 */
    public static void clearPendingRestore() {
        pendingRestoreState = null;
    }

    /** 仅供回归测试检查延迟恢复任务是否处于活跃状态。 */
    public static boolean hasPendingRestore() {
        return pendingRestoreState != null;
    }

    /** 仅供回归测试构造挂起的延迟恢复任务以验证跨世界失效。 */
    public static void schedulePendingRestoreForTests(long sessionGeneration, String worldId) {
        pendingRestoreState = new PendingRestoreState(100L, 1000L, 1000L, Boolean.TRUE, sessionGeneration, worldId, 40);
    }

    public static void tickPendingRestore(MinecraftClient client) {
        PendingRestoreState state = pendingRestoreState;
        if (state == null || client == null || client.world == null) {
            return;
        }

        long currentGen = com.director.client.WorldPlaySession.currentGeneration();
        String currentWorldId = com.director.util.WorldIdentifier.getCurrentWorldId();
        if (state.sessionGeneration != currentGen
                || !java.util.Objects.equals(state.worldId, currentWorldId)) {
            pendingRestoreState = null;
            return;
        }

        if (client.currentScreen instanceof DirectorScreen) {
            return;
        }

        try {
            var server = client.getServer();
            if (server != null && state.serverWorldTimeOfDay != null) {
                var serverWorld = server.getOverworld();
                if (serverWorld != null) {
                    if (state.serverDoDaylightCycle != null) {
                        serverWorld.getGameRules()
                            .get(net.minecraft.world.GameRules.DO_DAYLIGHT_CYCLE)
                            .set(state.serverDoDaylightCycle, server);
                    }
                    serverWorld.setTimeOfDay(state.serverWorldTimeOfDay);
                }
            }
            client.world.setTime(state.worldTime, state.worldTimeOfDay, false);
        } catch (Exception e) {
            LOGGER.debug("[Director] 延迟时间校正失败", e);
        }

        state.ticksRemaining--;
        if (state.ticksRemaining <= 0) {
            pendingRestoreState = null;
        }
    }

    /**
     * 生命周期安全检查（failsafe）
     * 防止模式状态不同步（UI开着但controller未激活）
     */
    @Override
    public void tick() {
        super.tick();

        if (deferredCloseRequested) {
            deferredCloseRequested = false;
            close();
            return;
        }

        if (detachedWindowClosePending) {
            detachedWindowClosePending = false;
            if (client != null && client.currentScreen == this) {
                client.setScreen(null);
            }
            return;
        }

        com.director.timeline.playback.weather.TimelineWeatherController.getInstance()
            .forceDisableVanillaWeather();

        // failsafe：节流，避免异常状态下每 tick 打日志/反复激活
        if (directorModeActive && !DirectorClientController.getInstance().isDirectorModeActive()) {
            long now = System.currentTimeMillis();
            if (now - lastModeResyncMs > 2000L) {
                lastModeResyncMs = now;
                LOGGER.warn("[Director] 检测到模式状态不同步，重新激活 Director 模式");
                DirectorClientController.getInstance().activateDirectorMode();
            }
        }

        DirectorRendererRegistry registry = DirectorRendererRegistry.get();
        if (!registry.isInitialized()) {
            LOGGER.warn("[Director] 渲染注册表失效，尝试补挂载");
            registry.ensureInitialized();
        }

        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) return;

        // Universal scene object pointer tool (lights, line anchors, actor paths, actors)
        com.director.ui.tools.SceneObjectPickController.getInstance().update();

        com.director.ui.lighting.PointLightController.get().update();
        if (com.director.ui.lighting.PointLightController.get().isActive()) {
            com.director.client.gizmo.GizmoRenderEvents.tickInteraction();
            return;
        }

        if (com.director.client.gizmo.VoxelGizmo.update()) return;
        if (com.director.client.gizmo.ParticleEmitterGizmo.update()) return;

        // Camera path edit tool: world-space anchor picking and Gizmo movement.
        com.director.ui.camera.path.CameraPathEditController.getInstance().update();

        // ⭐ Actor Gizmo：跟随预览实体并确保 TransformApplier 就绪（须在交互 tick 之前，且在相机路径之后）
        com.director.ui.actor.gizmo.ActorGizmoController.getInstance().update();

        // ⭐ Actor Group Gizmo：选中演员组时在编队中心激活整组移动/旋转 Gizmo 与地面落点预览
        com.director.ui.actor.group.ActorGroupGizmoController.getInstance().update();

        // ⭐ Actor Bone Gizmo：Pose 工具下跟随选中骨骼并接管旋转环
        com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().update();

        // ⭐ Gizmo 交互（平移/旋转手柄拖拽）
        com.director.client.gizmo.GizmoRenderEvents.tickInteraction();

        // ⭐ Actor 选择系统：每帧更新点击检测
        com.director.ui.actor.pick.ActorPickController.getInstance().update();

        // ⭐ Actor 放置系统：每帧更新（鼠标附着预览和右键放置）
        com.director.ui.actor.placement.ActorPlacementController.getInstance().update();

        // ⭐ Actor 路径工具：每帧更新（路径点采集与预览）
        com.director.ui.actor.path.ActorPathController.getInstance().update();

        // ⭐ Actor LookAt Gizmo 系统：每帧更新（LOOK_AT 模式下处理世界点击）
        com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance().update();

        // ⭐ Marker 拖拽系统：每帧更新（LOOK_AT 模式下拖拽 Marker）
        com.director.ui.actor.lookat.MarkerDragController.getInstance().update();
        
        // ⚠️ 播放系统 tick 已迁移到 PlaybackOrchestrator（在 UIManager.updateAnimationSystem() 中调用）
        // 这确保了播放系统在任何情况下（面板隐藏/失焦）都保持一致
        // 播放驱动现在由 UIManager 统一管理，不再依赖 DirectorScreen.tick()
    }

    private void cleanupRenderSystems(boolean full) {
        try {
            SelectionRenderer.getInstance().clearAll();
        } catch (Exception e) {
            LOGGER.warn("[Director] 清理 SelectionRenderer 状态失败", e);
        }
        try {
            ToolPreviewManager.getInstance().clearPreview();
        } catch (Exception e) {
            LOGGER.warn("[Director] 清理工具预览失败", e);
        }
        // ContainerRenderer 已删除
        try {
            GizmoManager.get().deactivate();
        } catch (Exception e) {
            LOGGER.warn("[Director] 停用 Gizmo 失败", e);
        }

        if (full) {
            try {
                DirectorServices.get().selection().clearSelection();
            } catch (Exception e) {
                LOGGER.warn("[Director] 清除选区失败", e);
            }
        }
    }
}
