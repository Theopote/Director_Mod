package com.director.ui.input;

import com.director.core.DirectorServices;
import com.director.ui.imgui.ImGuiRenderer;
import net.minecraft.client.MinecraftClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 输入焦点管理器：只有鼠标悬停在 Director UI 上时才拦截键盘/鼠标，否则让 Minecraft 继续接收输入。
 */
public class InputFocusManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(InputFocusManager.class);
    private static volatile InputFocusManager instance;

    private volatile boolean directorScreenActive = false;
    private volatile boolean shouldCaptureMouse = false;
    private volatile boolean shouldCaptureKeyboard = false;
    private volatile boolean allowGameInput = true;
    private volatile boolean panelHoveredThisFrame = false;
    private volatile boolean panelHoveredGeometricThisFrame = false;

    private static final boolean DEBUG = Boolean.getBoolean("director.input.debug");

    private InputFocusManager() {
        LOGGER.info("[InputFocus] 输入焦点管理器初始化");
    }

    public static InputFocusManager getInstance() {
        if (instance == null) {
            synchronized (InputFocusManager.class) {
                if (instance == null) {
                    instance = new InputFocusManager();
                }
            }
        }
        return instance;
    }

    public void beginFrame() {
        panelHoveredThisFrame = false;
        panelHoveredGeometricThisFrame = false;
    }

    public void recordPanelHover() {
        panelHoveredThisFrame = true;
    }

    /** Geometric panel hover (includes AllowWhenBlockedByActiveItem for UI-to-world drags). */
    public void recordPanelHoverGeometric() {
        panelHoveredGeometricThisFrame = true;
    }

    public void update() {
        if (!directorScreenActive) {
            shouldCaptureMouse = false;
            shouldCaptureKeyboard = false;
            allowGameInput = true;
            return;
        }

        try {
            ImGuiRenderer renderer = DirectorServices.get().imgui();
            boolean primaryActive = renderer.isPrimaryWindowInputActive();
            boolean mouseOverGui = primaryActive
                    && renderer.isPrimaryWindowHovered()
                    && panelHoveredThisFrame;
            boolean imguiWantsMouse = primaryActive && renderer.shouldCapturePrimaryMouse();
            boolean imguiWantsKeyboard = primaryActive && renderer.shouldCapturePrimaryKeyboard();

            shouldCaptureMouse = mouseOverGui || imguiWantsMouse;
            shouldCaptureKeyboard = primaryActive
                    && renderer.isPrimaryWindowFocused()
                    && (mouseOverGui || imguiWantsKeyboard);
            allowGameInput = !shouldCaptureMouse && !shouldCaptureKeyboard;

            if (DEBUG) {
                LOGGER.trace("[InputFocus] update: primaryActive={}, hover={}, wantMouse={}, wantKeyboard={}, captureMouse={}, captureKeyboard={}, allowGame={}",
                        primaryActive,
                        mouseOverGui,
                        imguiWantsMouse,
                        imguiWantsKeyboard,
                        shouldCaptureMouse,
                        shouldCaptureKeyboard,
                        allowGameInput);
            }
        } catch (Exception e) {
            shouldCaptureMouse = false;
            shouldCaptureKeyboard = false;
            allowGameInput = true;
            LOGGER.error("[InputFocus] 更新焦点状态失败", e);
        }
    }

    public void setDirectorScreenActive(boolean active) {
        if (this.directorScreenActive == active) {
            return;
        }
        this.directorScreenActive = active;

        if (!active) {
            shouldCaptureMouse = false;
            shouldCaptureKeyboard = false;
            allowGameInput = true;

            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.mouse != null) {
                client.mouse.lockCursor();
            }
        } else {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.mouse != null) {
                client.mouse.unlockCursor();
            }
        }
    }

    public boolean shouldCaptureKeyboard() {
        boolean result = directorScreenActive
                && shouldCaptureKeyboard
                && DirectorServices.get().imgui().isPrimaryWindowInputActive();
        if (DEBUG) {
            LOGGER.trace("[InputFocus] shouldCaptureKeyboard: active={}, capture={}, result={}",
                    directorScreenActive, shouldCaptureKeyboard, result);
        }
        return result;
    }

    public boolean isPanelHovered() {
        return directorScreenActive
                && DirectorServices.get().imgui().isPrimaryWindowInputActive()
                && DirectorServices.get().imgui().isPrimaryWindowHovered()
                && panelHoveredThisFrame;
    }

    /** Raw panel-hover flag from the last ImGui frame (no window-attribute gates). */
    public boolean isPanelHoveredRaw() {
        return panelHoveredThisFrame;
    }

    /** Geometric panel-hover flag from the last ImGui frame (ignores active-item blocking). */
    public boolean isPanelHoveredGeometricRaw() {
        return panelHoveredGeometricThisFrame;
    }

    /**
     * True when scene tools must not consume the current pointer position.
     * Prefer this over {@link com.director.ui.imgui.ImGuiRenderer#shouldCapturePrimaryMouse()}
     * for hit-testing scene vs UI.
     */
    public boolean shouldBlockScenePointer() {
        if (!directorScreenActive) {
            return false;
        }
        return DirectorServices.get().imgui().isPointerOverDirectorUi();
    }
}
