package com.director.ui.imgui;

import com.director.ui.DirectorScreen;
import com.director.ui.window.DetachedDirectorWindow;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.flag.ImGuiConfigFlags;
import imgui.internal.ImGuiContext;
import imgui.gl3.ImGuiImplGl3;
import imgui.glfw.ImGuiImplGlfw;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.Window;
import org.jetbrains.annotations.ApiStatus;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL20;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Director ImGui渲染器
 * 基于MasterPlanner的优秀设计，统一管理ImGui的生命周期
 */
public class ImGuiRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ImGuiRenderer.class);
    private static volatile ImGuiRenderer INSTANCE;
    private static final Object LOCK = new Object();

    private ImGuiImplGlfw imGuiGlfw;
    private ImGuiImplGl3 imGuiGl3;
    /**
     * Owned ImGui context wrapper. imgui-java's {@link ImGui#createContext()} /
     * {@link ImGui#getCurrentContext()} mutate a shared static wrapper; we copy the
     * native pointer into our own instance so other ImGui mods cannot overwrite it.
     */
    private ImGuiContext directorContext;
    private final DetachedDirectorWindow detachedDirectorWindow = new DetachedDirectorWindow();
    private long windowHandle;
    private long backendWindowHandle;
    private boolean initialized;
    private boolean frameInProgress;
    private boolean drawDataReady;
    private boolean externalViewportsEnabled = false;
    private float activeUiScale = com.director.config.DirectorConfig.DEFAULT_UI_SCALE;
    private volatile float pendingUiScale = Float.NaN;
    private String activeGlslVersion = "#version 150";
    /**
     * 主窗口不安装 GLFW 回调，改为由 Keyboard/Mouse Mixin 单次投递，避免与 Minecraft
     * 或其他 ImGui 模组的回调链叠层导致每个字符入队两次（如 123→112233）。
     * 分离窗口是独立 GLFW 窗口，可安全安装回调。
     */
    private static boolean shouldInstallGlfwCallbacks(long targetWindowHandle, long primaryWindowHandle) {
        return targetWindowHandle != 0L && targetWindowHandle != primaryWindowHandle;
    }

    // perf (throttled)
    private long lastPerfLogMs = 0L;
    private long lastRenderNs = 0L;

    private ImGuiRenderer() {}

    /**
     * 创建单例实例（在 {@link com.director.core.DirectorServices#initializeClient()} 中调用，幂等）。
     * OpenGL 后端须在 {@link #init()} 中于 {@code CLIENT_STARTED} 之后初始化。
     */
    public static void initialize() {
        if (INSTANCE != null) {
            return;
        }
        synchronized (LOCK) {
            if (INSTANCE == null) {
                INSTANCE = new ImGuiRenderer();
            }
        }
    }

    /**
     * @deprecated 请使用 {@link com.director.core.DirectorServices#get()}{@code .imgui()}
     */
    @Deprecated
    public static ImGuiRenderer getInstance() {
        if (INSTANCE == null) {
            throw new IllegalStateException(
                    "[ImGuiRenderer] Not initialized — call DirectorServices.initializeClient()");
        }
        return INSTANCE;
    }

    /** 供 {@link com.director.core.DirectorServices} 客户端启动装配；业务代码请用 {@link com.director.core.DirectorServices#get()}{@code .imgui()}。 */
    @ApiStatus.Internal
    public static ImGuiRenderer requireInitialized() {
        if (INSTANCE == null) {
            throw new IllegalStateException(
                    "[ImGuiRenderer] Not initialized — call DirectorServices.initializeClient()");
        }
        return INSTANCE;
    }

    public void init() {
        if (initialized) {
            LOGGER.debug("ImGui already initialized, skipping initialization");
            return;
        }

        try {
            LOGGER.info("[Director] Starting ImGui initialization...");

            // 获取Minecraft窗口
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.getWindow() == null) {
                LOGGER.error("[Director] Minecraft client or window is null");
                throw new RuntimeException("Minecraft client not initialized");
            }

            // 获取窗口句柄
            windowHandle = client.getWindow().getHandle();
            backendWindowHandle = windowHandle;
            if (windowHandle == 0) {
                LOGGER.error("[Director] Invalid window handle");
                throw new RuntimeException("Invalid window handle");
            }

            // 确保在主线程中执行
            if (!client.isOnThread()) {
                LOGGER.error("[Director] ImGui initialization must be done on the main thread");
                throw new RuntimeException("Not on main thread");
            }

            // 初始化 ImGui - 始终创建并设置上下文（无 Treefactory 时 getCurrentContext 为 null，必须创建）
            // CRITICAL: imgui-java returns a mutable static wrapper; copy the native ptr into an owned
            // instance so other ImGui mods calling createContext()/getCurrentContext() cannot overwrite it.
            // Otherwise newFrame reads the wrong context viewport (PlatformHandle=0 -> NPE in glfwGetWindowAttrib).
            ImGuiContext sharedWrapper = ImGui.createContext();
            if (sharedWrapper == null || sharedWrapper.ptr == 0L) {
                throw new RuntimeException("[Director] ImGui.createContext() 返回 null");
            }
            directorContext = new ImGuiContext(sharedWrapper.ptr);
            ImGui.setCurrentContext(directorContext);

            // 配置 ImGui IO
            ImGuiIO io = ImGui.getIO();
            
            // 启用 ImGui 配置文件保存，用于持久化布局（按世界区分）
            updateIniPath(io);
            
            // 启用键盘导航和停靠功能
            // ⚠️ 多视口支持（ViewportsEnable）暂时禁用
            // 原因：在Minecraft环境中，多视口功能不稳定，会导致：
            // 1. UI闪烁（OpenGL上下文切换冲突）
            // 2. 鼠标输入失效（输入事件被Minecraft拦截）
            // 3. 渲染错误（OpenGL状态不一致）
            // 
            // 如果需要启用多视口，取消下面的注释，但请注意可能存在的问题
            int configFlags = ImGuiConfigFlags.NavEnableKeyboard
                | ImGuiConfigFlags.DockingEnable;
            io.setConfigFlags(configFlags);
            // configFlags |= ImGuiConfigFlags.ViewportsEnable;  // 多视口支持（暂时禁用）
            io.setConfigFlags(configFlags);

            // 初始化字体（读取已保存的界面缩放倍率）
            activeUiScale = ImGuiFontManager.clampScale(com.director.config.DirectorConfig.getUiScale());
            pendingUiScale = Float.NaN;
            initializeFonts(io, activeUiScale);
            applyConfigFlags(io);

            // 不在此处设置样式；DirectorStyleScope 在每帧渲染时临时 push 样式，渲染后 pop，避免影响 Treefactory 等模组

            // 初始化 GLFW 实现（主窗口不安装回调，输入由 Mixin 单次转发）
            LOGGER.debug("[Director] Initializing GLFW implementation...");
            imGuiGlfw = new ImGuiImplGlfw();
            boolean installCallbacks = shouldInstallGlfwCallbacks(windowHandle, windowHandle);
            if (!imGuiGlfw.init(windowHandle, installCallbacks)) {
                LOGGER.error("[Director] Failed to initialize GLFW implementation");
                throw new RuntimeException("ImGui GLFW implementation init failed");
            }
            LOGGER.info("[Director] ImGui GLFW backend ready (installCallbacks={}, input via Mixin on primary window)",
                    installCallbacks);

            // 初始化 OpenGL3 实现
            LOGGER.debug("[Director] Initializing OpenGL3 implementation...");
            imGuiGl3 = new ImGuiImplGl3();
            // 关键：Minecraft 1.21.x 使用 Core Profile，但实际 GLSL 版本取决于显卡/驱动。
            // 如果这里写死过高的版本（例如 410），在只支持 150/330 的环境会直接导致 ImGui shader 编译失败 → 画面“什么都没有”。
            String glsl = pickGlslVersionString();
            activeGlslVersion = glsl;
            LOGGER.info("[Director] Initializing ImGui GL3 backend with {}", glsl);
            // 关键修复（1.21.x 常见坑）：
            // Minecraft 渲染/截图/纹理上传流程可能遗留 GL_UNPACK_* 状态（尤其 UNPACK_ROW_LENGTH），
            // 会直接把 ImGui 的 font atlas 上传“写花”，表现为文字/图标像二维码碎片。
            // 在创建 ImGui device objects（包含 fonts texture）前强制重置像素存储参数。
            resetPixelStoreStateForImGuiTextureUpload();
            imGuiGl3.init(glsl);

            // 标记初始化完成
            initialized = true;
            frameInProgress = false;
            LOGGER.info("[Director] ImGui初始化完成");
        } catch (Exception e) {
            LOGGER.error("[Director] ImGui initialization failed", e);
            dispose();  // 清理资源
            throw e;
        }
    }

    private void initializeFonts(ImGuiIO io, float uiScale) {
        try {
            ImGuiFontManager.initializeFonts(io, uiScale);
            LOGGER.info("[Director] 字体初始化完成 (scale={}%)", Math.round(uiScale * 100f));
        } catch (Exception e) {
            LOGGER.error("[Director] 字体初始化失败", e);
            io.getFonts().addFontDefault();
            io.getFonts().build();
        }
    }

    /**
     * 请求在下一帧开始前热重载界面缩放（安全重建字体图集与 GL3 字体纹理）。
     */
    public void requestUiScale(float uiScale) {
        float clamped = ImGuiFontManager.clampScale(uiScale);
        pendingUiScale = clamped;
        com.director.ui.theme.UITheme.setUiScale(clamped);
    }

    /**
     * 若 ImGuiRenderer 已初始化，则排队触发界面缩放热重载；未初始化（如单测环境）时仅同步 UITheme 缩放值。
     */
    public static void requestUiScaleIfInitialized(float uiScale) {
        float clamped = ImGuiFontManager.clampScale(uiScale);
        com.director.ui.theme.UITheme.setUiScale(clamped);
        ImGuiRenderer instance = INSTANCE;
        if (instance != null) {
            instance.requestUiScale(clamped);
        }
    }

    private void applyPendingUiScaleIfNeeded(ImGuiIO io) {
        float target = pendingUiScale;
        if (!Float.isFinite(target)) {
            return;
        }
        pendingUiScale = Float.NaN;
        if (Math.abs(target - activeUiScale) <= 1e-4f) {
            return;
        }
        if (imGuiGl3 == null) {
            return;
        }
        LOGGER.info("[Director] 热重载界面缩放: {}% -> {}%", Math.round(activeUiScale * 100f), Math.round(target * 100f));
        initializeFonts(io, target);
        // 重建 GL3 设备对象与字体纹理前必须重置 GL_UNPACK_*，防止与 Minecraft 纹理上传状态冲突导致花屏
        imGuiGl3.dispose();
        imGuiGl3 = new ImGuiImplGl3();
        resetPixelStoreStateForImGuiTextureUpload();
        imGuiGl3.init(activeGlslVersion);
        activeUiScale = target;
    }
    /**
     * 开始新的ImGui帧
     */
    private void applyConfigFlags(ImGuiIO io) {
        if (io == null) {
            return;
        }

        int flags = io.getConfigFlags();
        flags |= ImGuiConfigFlags.NavEnableKeyboard;
        flags |= ImGuiConfigFlags.DockingEnable;

        if (externalViewportsEnabled) {
            flags |= ImGuiConfigFlags.ViewportsEnable;
        } else {
            flags &= ~ImGuiConfigFlags.ViewportsEnable;
        }

        io.setConfigFlags(flags);
    }

    /**
     * @return true if a new ImGui frame was started; false if callers must skip UI rendering
     */
    public boolean beginFrame() {
        synchronized (LOCK) {
            if (!initialized || frameInProgress) {
                LOGGER.debug("[Director] Skipping beginFrame - initialized: {}, frameInProgress: {}", initialized, frameInProgress);
                return false;
            }

            try {
                LOGGER.debug("[Director] Beginning ImGui frame...");
                activateDirectorContext();
                ensurePlatformBackendForNewFrame();

                // 检查并更新INI文件路径（如果世界已切换）
                checkAndUpdateIniPath();

                ImGuiIO io = ImGui.getIO();
                applyPendingUiScaleIfNeeded(io);
                if (detachedDirectorWindow.isOpen()) {
                    detachedDirectorWindow.prepareFrame(io);
                }

                imGuiGlfw.newFrame();
                ImGui.newFrame();
                
                // 合并模式：不需要推送字体，ImGui自动使用默认字体（已包含中文）
                // 之前的pushFont逻辑已移除，因为使用合并模式

                frameInProgress = true;
                LOGGER.debug("[Director] ImGui frame started successfully");
                return true;
            } catch (Exception e) {
                LOGGER.error("[Director] Failed to begin frame", e);
                frameInProgress = false;
                try {
                    reinitialize();
                } catch (Exception reinitError) {
                    LOGGER.error("[Director] ImGui reinitialize after beginFrame failure also failed", reinitError);
                }
                // Do not start UI rendering on this frame — WithinFrameScope would assert.
                return false;
            }
        }
    }

    /**
     * 主窗口输入由 Mixin 单次转发；分离窗口已自带 GLFW 回调，勿再转发以免双倍字符。
     */
    public boolean shouldFeedMinecraftInput(long window) {
        return isPrimaryWindowInputActive() && imGuiGlfw != null && window == windowHandle;
    }

    public boolean isPrimaryWindowInputActive() {
        return initialized && windowHandle != 0L && !detachedDirectorWindow.isOpen();
    }

    public boolean isDetachedDirectorWindowOpen() {
        return detachedDirectorWindow.isOpen();
    }

    public boolean shouldCapturePrimaryMouse() {
        if (!isPrimaryWindowInputActive() || !isPrimaryWindowHovered()) {
            return false;
        }
        try {
            activateDirectorContext();
            ImGuiIO io = ImGui.getIO();
            float x = io.getMousePosX();
            float y = io.getMousePosY();
            return io.getWantCaptureMouse()
                    && x >= 0.0f && y >= 0.0f
                    && x < io.getDisplaySizeX() && y < io.getDisplaySizeY();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Geometric / interaction hover for scene-vs-UI routing.
     * Unlike {@link #shouldCapturePrimaryMouse()}, this does not treat a sticky
     * {@code WantCaptureMouse} alone as "over UI" after the pointer leaves panels.
     */
    public boolean isPointerOverDirectorUi() {
        if (!isPrimaryWindowInputActive() || !isPrimaryWindowHovered()) {
            return false;
        }
        try {
            activateDirectorContext();
            if (com.director.ui.input.InputFocusManager.getInstance().isPanelHoveredRaw()) {
                return true;
            }
            if (ImGui.isAnyItemHovered() || ImGui.isAnyItemActive()) {
                return true;
            }
            // Context menus / modal popups: block scene while open and ImGui wants the mouse.
            if (ImGui.isPopupOpen("", imgui.flag.ImGuiPopupFlags.AnyPopup)) {
                return ImGui.getIO().getWantCaptureMouse();
            }
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Pure geometric panel/popup hit-test for UI-to-world drag handoff (Phase 2.8-G.3.4-R1).
     * Unlike {@link #isPointerOverDirectorUi()}, this intentionally does NOT treat the source
     * widget's {@code ImGui.isAnyItemActive()} as "still over UI" once the cursor moves over
     * the Minecraft 3D viewport, while still blocking drops onto any Director panel, menu bar,
     * or popup.
     */
    public boolean isPointerOverDirectorPanels() {
        if (!isPrimaryWindowInputActive() || !isPrimaryWindowHovered()) {
            return false;
        }
        try {
            activateDirectorContext();
            var focus = com.director.ui.input.InputFocusManager.getInstance();
            if (focus.isPanelHoveredGeometricRaw() || focus.isPanelHoveredRaw()) {
                return true;
            }
            // Top main menu bar band
            float mouseY = ImGui.getIO().getMousePosY();
            if (mouseY >= 0f && mouseY <= ImGui.getFrameHeight()) {
                return true;
            }
            if (ImGui.isPopupOpen("", imgui.flag.ImGuiPopupFlags.AnyPopup)) {
                return true;
            }
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean isPrimaryWindowTextInputActive() {
        if (!isPrimaryWindowInputActive() || !isPrimaryWindowFocused()) {
            return false;
        }
        try {
            activateDirectorContext();
            return ImGui.getIO().getWantTextInput();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean shouldCapturePrimaryKeyboard() {
        if (!isPrimaryWindowInputActive() || !isPrimaryWindowFocused()) {
            return false;
        }
        try {
            activateDirectorContext();
            ImGuiIO io = ImGui.getIO();
            return io.getWantTextInput() || io.getWantCaptureKeyboard();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public boolean isPrimaryWindowHovered() {
        return windowHandle != 0L
                && GLFW.glfwGetWindowAttrib(windowHandle, GLFW.GLFW_HOVERED) == GLFW.GLFW_TRUE;
    }

    public boolean isPrimaryWindowFocused() {
        return windowHandle != 0L
                && GLFW.glfwGetWindowAttrib(windowHandle, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE;
    }

    public void feedKeyEvent(long window, int key, int scancode, int action, int mods) {
        if (!shouldFeedMinecraftInput(window)) {
            return;
        }
        activateDirectorContext();
        imGuiGlfw.keyCallback(window, key, scancode, action, mods);
    }

    public boolean feedCharEvent(long window, int codepoint) {
        if (!shouldFeedMinecraftInput(window) || codepoint <= 0) {
            return false;
        }
        activateDirectorContext();
        imGuiGlfw.charCallback(window, codepoint);
        return true;
    }

    public void feedMouseButtonEvent(long window, int button, int action, int mods) {
        if (!shouldFeedMinecraftInput(window)) {
            return;
        }
        activateDirectorContext();
        imGuiGlfw.mouseButtonCallback(window, button, action, mods);
    }

    public void feedScrollEvent(long window, double horizontal, double vertical) {
        if (!shouldFeedMinecraftInput(window)) {
            return;
        }
        activateDirectorContext();
        imGuiGlfw.scrollCallback(window, horizontal, vertical);
    }

    private void activateDirectorContext() {
        if (directorContext != null && directorContext.isValidPtr()) {
            ImGui.setCurrentContext(directorContext);
        }
    }

    /**
     * ImGuiImplGlfw.updateMousePosAndButtons() calls glfwGetWindowAttrib on every
     * viewport's PlatformHandle. If the handle is 0 (wrong context / cleared backend),
     * LWJGL throws NPE. Re-bind before newFrame as a hard guard.
     */
    private void ensurePlatformBackendForNewFrame() {
        if (imGuiGlfw == null) {
            throw new IllegalStateException("ImGui GLFW backend is not initialized");
        }

        long handle = resolveActiveWindowHandle();
        if (handle == 0L) {
            throw new IllegalStateException("No valid GLFW window handle for ImGui");
        }

        imgui.ImGuiViewport mainViewport = ImGui.getMainViewport();
        if (mainViewport.getPlatformHandle() != handle) {
            LOGGER.warn("[Director] Main viewport PlatformHandle mismatch (was={}, expected={}); rebinding",
                    mainViewport.getPlatformHandle(), handle);
            mainViewport.setPlatformHandle(handle);
        }

        // Orphan secondary viewports with null handles also crash ImGuiImplGlfw.
        imgui.ImGuiPlatformIO platformIO = ImGui.getPlatformIO();
        int viewportCount = platformIO.getViewportsSize();
        for (int i = 0; i < viewportCount; i++) {
            imgui.ImGuiViewport viewport = platformIO.getViewports(i);
            if (viewport != null && viewport.getPlatformHandle() == 0L) {
                LOGGER.warn("[Director] Viewport[{}] had null PlatformHandle; binding to {}", i, handle);
                viewport.setPlatformHandle(handle);
            }
        }
    }

    private long resolveActiveWindowHandle() {
        if (detachedDirectorWindow.isOpen()) {
            long detached = detachedDirectorWindow.getWindowHandle();
            if (detached != 0L) {
                return detached;
            }
        }

        if (backendWindowHandle != 0L) {
            return backendWindowHandle;
        }

        if (windowHandle != 0L) {
            return windowHandle;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null && client.getWindow() != null) {
            long current = client.getWindow().getHandle();
            if (current != 0L) {
                windowHandle = current;
                backendWindowHandle = current;
                return current;
            }
        }
        return 0L;
    }

    // updateInput 已废弃：输入由 ImGuiImplGlfw 维护，手动覆盖易导致 1.21.x 坐标/缩放不一致问题。

    /**
     * 结束ImGui帧并渲染
     */
    public void endFrame() {
        synchronized (LOCK) {
            if (!initialized || !frameInProgress) {
                LOGGER.debug("[Director] Skipping endFrame - initialized: {}, frameInProgress: {}", initialized, frameInProgress);
                return;
            }

            try {
                LOGGER.debug("[Director] Ending ImGui frame...");
                activateDirectorContext();
                
                drawDataReady = false;
                ImGui.render();
                drawDataReady = true;
                
                LOGGER.debug("[Director] ImGui frame ended successfully");
            } catch (Exception e) {
                LOGGER.error("[Director] Failed to end frame", e);
                frameInProgress = false;
                drawDataReady = false;
                try {
                    reinitialize();
                } catch (Exception reinitError) {
                    LOGGER.error("[Director] ImGui reinitialize after endFrame failure also failed", reinitError);
                }
            } finally {
                frameInProgress = false;
            }
        }
    }

    /**
     * 在“帧末 swap 前”绘制 ImGui（1.21.x 新渲染管线下更稳定）。
     * 典型调用点：注入到 RenderSystem.flipFrame(HEAD)。
     */
    public void renderPendingDrawData() {
        synchronized (LOCK) {
            if (!initialized || !drawDataReady || imGuiGl3 == null) {
                return;
            }
            try {
                RenderSystem.assertOnRenderThread();
                activateDirectorContext();
                final long t0 = System.nanoTime();
                
                // 保存当前OpenGL状态（多视口会切换上下文）
                int[] viewport = new int[4];
                GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
                boolean scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
                
                // 避免被 Minecraft 的 RenderType scissor 影响
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                imgui.ImDrawData drawData = ImGui.getDrawData();
                if (detachedDirectorWindow.isOpen()) {
                    detachedDirectorWindow.renderDrawData(drawData, imGuiGl3);
                } else if (drawData != null && drawData.getCmdListsCount() > 0) {
                    imGuiGl3.renderDrawData(drawData);
                }
                
                // 多视口支持：渲染额外的平台窗口（拖出主窗口的面板）
                // ⚠️ 警告：在Minecraft环境中，多视口功能可能不稳定
                // 原因：Minecraft完全控制OpenGL上下文，多视口需要切换上下文，可能导致：
                // 1. UI闪烁（上下文切换冲突）
                // 2. 鼠标输入失效（输入事件被Minecraft拦截）
                // 3. 渲染错误（OpenGL状态不一致）
                // 
                // 如果遇到这些问题，建议暂时禁用多视口功能（移除ViewportsEnable标志）
                if (isExternalViewportsEnabled()) {
                    try {
                        // 恢复主窗口的OpenGL状态（为上下文切换做准备）
                        GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
                        if (scissorEnabled) {
                            GL11.glEnable(GL11.GL_SCISSOR_TEST);
                        }
                        
                        final long previousGlfwContext = GLFW.glfwGetCurrentContext();
                        ImGui.updatePlatformWindows();

                        // 渲染所有额外的视口窗口
                        // 注意：这会切换OpenGL上下文，可能与Minecraft的渲染系统冲突
                        ImGui.renderPlatformWindowsDefault();
                        
                        // 恢复主窗口的OpenGL上下文和状态
                        // renderPlatformWindowsDefault应该会自动恢复，但为了安全起见手动恢复
                        if (previousGlfwContext != 0L) {
                            GLFW.glfwMakeContextCurrent(previousGlfwContext);
                        }
                        GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
                        if (scissorEnabled) {
                            GL11.glEnable(GL11.GL_SCISSOR_TEST);
                        } else {
                            GL11.glDisable(GL11.GL_SCISSOR_TEST);
                        }
                    } catch (Exception viewportException) {
                        LOGGER.error("[Director] 多视口渲染失败，可能由于OpenGL上下文冲突。建议禁用多视口功能。", viewportException);
                        // 恢复基本状态
                        try {
                            GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
                            if (scissorEnabled) {
                                GL11.glEnable(GL11.GL_SCISSOR_TEST);
                            } else {
                                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                            }
                        } catch (Exception ignored) {}
                    }
                }

                lastRenderNs = System.nanoTime() - t0;
            } catch (Exception e) {
                LOGGER.error("[Director] Failed to render pending ImGui draw data", e);
            } finally {
                drawDataReady = false;
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastPerfLogMs > 5000L) {
                    lastPerfLogMs = nowMs;
                    double lastMs = lastRenderNs / 1_000_000.0;
                    if (lastMs >= 8.0) {
                        LOGGER.warn("[Perf][ImGui] renderDrawData last={}ms", String.format("%.2f", lastMs));
                    } else if (LOGGER.isDebugEnabled()) {
                        LOGGER.debug("[Perf][ImGui] renderDrawData last={}ms", String.format("%.2f", lastMs));
                    }
                }
            }
        }
    }

    public boolean hasPendingDrawData() {
        return drawDataReady;
    }

    public boolean isExternalViewportsEnabled() {
        return externalViewportsEnabled
            && initialized
            && (ImGui.getIO().getConfigFlags() & ImGuiConfigFlags.ViewportsEnable) != 0;
    }

    public void openDetachedDirectorWindow(final DirectorScreen screen) {
        if (!initialized) {
            return;
        }
        detachedDirectorWindow.open(screen);
    }

    public void closeDetachedDirectorWindow(final DirectorScreen screen) {
        detachedDirectorWindow.close(screen);
    }

    public boolean isDetachedDirectorOpen(final DirectorScreen screen) {
        return detachedDirectorWindow.isDetached(screen);
    }

    public boolean consumeDetachedWindowCloseRequest(final DirectorScreen screen) {
        return detachedDirectorWindow.consumeCloseRequested(screen);
    }

    public void bindPlatformBackendToWindow(final long newWindowHandle) {
        if (!initialized || newWindowHandle == 0L || backendWindowHandle == newWindowHandle) {
            return;
        }

        activateDirectorContext();
        try {
            if (imGuiGlfw != null) {
                imGuiGlfw.dispose();
                imGuiGlfw = null;
            }
        } catch (Exception e) {
            LOGGER.error("[Director] Rebinding ImGui GLFW backend dispose failed; refusing to reinstall callbacks", e);
            return;
        }

        boolean installCallbacks = shouldInstallGlfwCallbacks(newWindowHandle, windowHandle);
        imGuiGlfw = new ImGuiImplGlfw();
        if (!imGuiGlfw.init(newWindowHandle, installCallbacks)) {
            throw new RuntimeException("ImGui GLFW backend rebind failed");
        }
        backendWindowHandle = newWindowHandle;
        LOGGER.info("[Director] ImGui GLFW backend rebound to {} (installCallbacks={})",
                newWindowHandle, installCallbacks);
    }

    public void restorePrimaryPlatformBackend() {
        if (!initialized || windowHandle == 0L) {
            return;
        }
        bindPlatformBackendToWindow(windowHandle);
    }
    
    /**
     * 清理资源
     */
    public void dispose() {
        synchronized (LOCK) {
            if (!initialized) {
                return;
            }

            try {
                if (frameInProgress) {
                    endFrame();
                }

                // Close detached window while platform backend is still valid.
                detachedDirectorWindow.cleanup();

                if (imGuiGl3 != null) {
                    imGuiGl3.dispose();
                    imGuiGl3 = null;
                }

                if (imGuiGlfw != null) {
                    imGuiGlfw.dispose();
                    imGuiGlfw = null;
                }

                if (directorContext != null && directorContext.isValidPtr()) {
                    try {
                        activateDirectorContext();
                        ImGui.destroyContext(directorContext);
                    } catch (Exception e) {
                        LOGGER.warn("[Director] Failed to destroy ImGui context: {}", e.toString());
                    }
                }
                directorContext = null;
                initialized = false;
                frameInProgress = false;
                drawDataReady = false;
                windowHandle = 0;
                backendWindowHandle = 0;
                LOGGER.info("[Director] ImGui resources cleaned up");
            } catch (Exception e) {
                LOGGER.error("[Director] Error cleaning up ImGui resources", e);
            }
        }
    }

    private void reinitialize() {
        synchronized (LOCK) {
            LOGGER.info("[Director] Attempting to reinitialize ImGui renderer...");
            dispose();
            init();
        }
    }

    /**
     * 更新显示尺寸
     */
    public void updateDisplaySize() {
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.getWindow() == null) {
                return;
            }

            Window window = client.getWindow();

            // 检查窗口句柄是否发生变化
            long currentWindowHandle = window.getHandle();
            if (currentWindowHandle != windowHandle) {
                LOGGER.info("[Director] Window handle changed, reinitializing GLFW");
                windowHandle = currentWindowHandle;
                if (!detachedDirectorWindow.isOpen()) {
                    try {
                        bindPlatformBackendToWindow(windowHandle);
                    } catch (Exception e) {
                        LOGGER.error("[Director] Failed to reinitialize GLFW", e);
                        return;
                    }
                }
                LOGGER.info("[Director] ImGui GLFW callbacks reinstalled");
            }

            // 1.21.x：不要使用 getScaledWidth/Height（GUI 缩放），那会导致 ImGui DisplaySize 与 framebuffer 不一致，
            // 进而出现“绘制了但全在屏幕外/被裁剪”的典型现象。
            int winW = Math.max(1, window.getWidth());
            int winH = Math.max(1, window.getHeight());
            int fbW = Math.max(1, window.getFramebufferWidth());
            int fbH = Math.max(1, window.getFramebufferHeight());
            ImGuiIO io = ImGui.getIO();
            io.setDisplaySize(winW, winH);
            io.setDisplayFramebufferScale((float) fbW / winW, (float) fbH / winH);

            LOGGER.debug("[Director] Updated display size win={}x{} fb={}x{}", winW, winH, fbW, fbH);
        } catch (Exception e) {
            LOGGER.error("[Director] Failed to update display size", e);
        }

    }

    public boolean isInitialized() {
        return initialized;
    }
    
    /**
     * 更新ImGui INI文件路径（按世界区分）
     */
    private void updateIniPath(ImGuiIO io) {
        try {
            com.director.ui.layout.LayoutPersistenceManager layoutManager = 
                com.director.ui.layout.LayoutPersistenceManager.getInstance();
            java.nio.file.Path iniPath = layoutManager.getImGuiIniPath();
            String iniPathStr = iniPath.toString().replace('\\', '/');
            io.setIniFilename(iniPathStr);
            LOGGER.info("[Director] ImGui INI文件路径: {}", iniPathStr);
        } catch (Exception e) {
            LOGGER.warn("[Director] 无法获取世界特定的INI路径，使用默认路径: {}", e.getMessage());
            io.setIniFilename("config/director/imgui.ini");
        }
    }
    
    /**
     * 检查并更新INI文件路径（如果世界已切换）
     */
    public void checkAndUpdateIniPath() {
        if (!initialized) {
            return;
        }
        
        try {
            if (com.director.util.WorldIdentifier.hasWorldChanged()) {
                LOGGER.info("[Director] 检测到世界切换，更新ImGui INI文件路径");
                ImGuiIO io = ImGui.getIO();
                updateIniPath(io);
                com.director.util.WorldIdentifier.clearCache();
            }
        } catch (Exception e) {
            LOGGER.warn("[Director] 检查世界切换失败: {}", e.getMessage());
        }
    }

    /**
     * 根据当前 OpenGL/GLSL 能力选择 ImGui GL3 backend 的 shader version 字符串。
     * 这是解决“升级后 UI 不显示”的高频原因：shader 版本写死过高/过低导致编译失败。
     */
    private static String pickGlslVersionString() {
        try {
            String glVersion = GL11.glGetString(GL11.GL_VERSION);
            String slVersion = GL11.glGetString(GL20.GL_SHADING_LANGUAGE_VERSION);
            LOGGER.info("[Director] OpenGL={}, GLSL={}", glVersion, slVersion);

            // 粗略提取 GLSL 主版本（如 "4.60" / "3.30" / "1.50"）
            int major = 0;
            int minor = 0;
            if (slVersion != null) {
                String[] parts = slVersion.trim().split("[^0-9.]+")[0].split("\\.");
                if (parts.length >= 1) major = Integer.parseInt(parts[0]);
                if (parts.length >= 2) minor = Integer.parseInt(parts[1]);
            }

            // GLSL 1.50 ~ OpenGL 3.2 core（Minecraft 常见下限）
            if (major <= 1) {
                return "#version 150";
            }
            // 3.30+ 更常见（现代驱动）
            if (major == 3) {
                return "#version 330 core";
            }
            // 4.x
            if (major >= 4) {
                // 4.10+ 用 410，否则用 330 core
                if (major > 4 || minor >= 10) return "#version 410 core";
                return "#version 330 core";
            }
        } catch (Throwable t) {
            // OpenGL 能力探测：驱动/上下文异常时不应阻断 UI 初始化
        }
        // 最保守 fallback
        return "#version 150";
    }

    /**
     * 重置像素存储（pack/unpack）参数，避免 font atlas 上传受 Minecraft 残留状态影响。
     *
     * <p>症状：ImGui 面板正常，但所有文字/图标呈现“二维码/乱码碎片”。</p>
     */
    private static void resetPixelStoreStateForImGuiTextureUpload() {
        try {
            RenderSystem.assertOnRenderThread();
            // unpack
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL12.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL12.GL_UNPACK_SKIP_ROWS, 0);
            // pack（顺手统一一下，避免后续 readPixels/截图互相污染）
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glPixelStorei(GL12.GL_PACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL12.GL_PACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL12.GL_PACK_SKIP_ROWS, 0);
            LOGGER.debug("[Director] Reset GL pixel store state for ImGui texture upload");
        } catch (Throwable t) {
            // GL 状态重置在渲染线程边界执行；失败时降级继续，避免整帧 UI 崩溃
            LOGGER.warn("[Director] Failed to reset GL pixel store state (continuing anyway): {}", t.toString());
        }
    }
}
