package com.director.ui.input;

import com.director.ui.commands.UICommandFacade;
import com.director.ui.camera.path.CameraPathEditController;
import imgui.ImGui;
import imgui.ImGuiIO;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 快捷键分发器 - 统一的快捷键处理入口
 * 
 * <p>职责：
 * <ul>
 *   <li>接收键盘输入事件</li>
 *   <li>将按键映射到 ShortcutAction</li>
 *   <li>通过 ShortcutActions 分发到 Facade</li>
 *   <li>统一所有快捷键的处理流程</li>
 * </ul>
 * 
 * <p>设计原则：
 * <ul>
 *   <li>Shortcut 是第三个 Facade Client（与 Menu / Toolbar 并列）</li>
 *   <li>只调用 Facade，不直接调用业务类</li>
 *   <li>不维护业务状态</li>
 *   <li>支持未来扩展（宏、自动化等）</li>
 * </ul>
 * 
 * <p>架构地位：
 * <pre>
 * MenuBarPanel     ─┐
 * ToolbarPanel     ├─▶ UICommandFacade ─▶ Engine / Model / Managers
 * ShortcutDispatcher ─┘
 * </pre>
 * 
 * @author Director Team
 * @version 1.0
 */
public class ShortcutDispatcher {
    
    private static final Logger LOGGER = LoggerFactory.getLogger(ShortcutDispatcher.class);
    
    private final UICommandFacade commands;
    private final com.director.ui.di.IPanelRegistry panelRegistry;
    
    
    /**
     * 构造函数
     * 
     * @param commands Facade 命令接口
     * @param panelRegistry 面板注册表（用于检查面板焦点）
     */
    public ShortcutDispatcher(UICommandFacade commands, com.director.ui.di.IPanelRegistry panelRegistry) {
        this.commands = commands;
        this.panelRegistry = panelRegistry;
        if (commands == null) {
            LOGGER.warn("[ShortcutDispatcher] 传入的 commands 为 null");
        }
    }
    
    /**
     * 处理 GLFW 键盘事件
     * 
     * @param key GLFW 键码
     * @param action GLFW 动作（PRESS, RELEASE, REPEAT）
     * @param modifiers 修饰键（Ctrl, Shift, Alt）
     */
    public void handleGLFWKeyEvent(int key, int action, int modifiers) {
        if (com.director.export.video.VideoExportManager.getInstance().blockEditingDuringExport()) return;
        // 只处理按下事件，忽略释放和重复
        boolean navigationRepeat = action == GLFW.GLFW_REPEAT
                && (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT
                    || key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN);
        if (action != GLFW.GLFW_PRESS && !navigationRepeat) {
            return;
        }
        
        // GLFW_REPEAT is filtered above; distinct presses must remain responsive.

        // ⭐ 添加日志：记录所有按键事件（便于调试）
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[ShortcutDispatcher] 收到按键事件: key={} (GLFW), action=PRESS, modifiers={}", key, modifiers);
        }
        
        // 上下文检查
        ImGuiIO io = ImGui.getIO();
        boolean shouldHandle = ShortcutContext.shouldHandleShortcut(io, panelRegistry);
        if (!shouldHandle) {
            // 添加调试日志（debug 级别，便于排查问题）
            boolean textInput = ShortcutContext.isTextInputContext(io);
            boolean timelineFocused = panelRegistry != null && com.director.ui.panels.TimelinePanel.isFocused();
            boolean timelineVisible = panelRegistry != null && panelRegistry.getPanel(com.director.ui.panels.TimelinePanel.class) != null && panelRegistry.getPanel(com.director.ui.panels.TimelinePanel.class).isVisible();
            LOGGER.debug("[ShortcutDispatcher] 快捷键被上下文检查拒绝: key={} (GLFW), textInput={}, timelineVisible={}, timelineFocused={}", 
                key, textInput, timelineVisible, timelineFocused);
            return;
        }
        
        // 提取修饰键状态
        boolean ctrlPressed = (modifiers & GLFW.GLFW_MOD_CONTROL) != 0;
        boolean shiftPressed = (modifiers & GLFW.GLFW_MOD_SHIFT) != 0;
        boolean altPressed = (modifiers & GLFW.GLFW_MOD_ALT) != 0;
        
        // 无修饰 Delete：按焦点路由到 CONTAINER_DELETE 或 TIMELINE_DELETE；带修饰的 Delete 仍走 ShortcutBindings -> TIMELINE_DELETE
        // Esc：时间线有进行中交互时取消交互，否则清除选区
        ShortcutAction shortcut;
        boolean allowUnfocusedTimelineDelete = false;
        if (key == GLFW.GLFW_KEY_ESCAPE && !ctrlPressed && !shiftPressed && !altPressed) {
            if (com.director.ui.panels.TimelinePanel.isFocused()
                    && panelRegistry != null) {
                com.director.ui.panels.TimelinePanel timelinePanel =
                        panelRegistry.getPanel(com.director.ui.panels.TimelinePanel.class);
                if (timelinePanel != null && timelinePanel.isInteractionActive()) {
                    shortcut = ShortcutAction.TIMELINE_CANCEL_INTERACTION;
                } else {
                    shortcut = ShortcutAction.CLEAR_SELECTION;
                }
            } else {
                shortcut = ShortcutAction.CLEAR_SELECTION;
            }
        } else if (!ctrlPressed && !shiftPressed && !altPressed
                && com.director.ui.panels.TimelinePanel.isFocused()
                && (key == GLFW.GLFW_KEY_EQUAL || key == GLFW.GLFW_KEY_KP_ADD
                    || key == GLFW.GLFW_KEY_MINUS || key == GLFW.GLFW_KEY_KP_SUBTRACT)) {
            shortcut = (key == GLFW.GLFW_KEY_MINUS || key == GLFW.GLFW_KEY_KP_SUBTRACT)
                    ? ShortcutAction.TIMELINE_ZOOM_OUT : ShortcutAction.TIMELINE_ZOOM_IN;
        } else if (!ctrlPressed && !shiftPressed && !altPressed
                && com.director.ui.panels.TimelinePanel.isFocused()
                && (key == GLFW.GLFW_KEY_I || key == GLFW.GLFW_KEY_O)) {
            shortcut = key == GLFW.GLFW_KEY_I ? ShortcutAction.SET_IN_POINT : ShortcutAction.SET_OUT_POINT;
        } else if (key == GLFW.GLFW_KEY_DELETE && !ctrlPressed && !shiftPressed && !altPressed) {
            com.director.ui.panels.TimelinePanel timelinePanel = panelRegistry == null ? null
                    : panelRegistry.getPanel(com.director.ui.panels.TimelinePanel.class);
            com.director.ui.panels.ContainerPanel containerPanel = panelRegistry == null ? null
                    : panelRegistry.getPanel(com.director.ui.panels.ContainerPanel.class);
            boolean containerFocused = com.director.ui.panels.ContainerPanel.isContainerTreeFocused()
                    && (containerPanel == null || containerPanel.isVisible());
            if (com.director.ui.panels.TimelinePanel.isFocused()) {
                shortcut = ShortcutAction.TIMELINE_DELETE;
            } else if (containerFocused) {
                shortcut = ShortcutAction.CONTAINER_DELETE;
            } else if (CameraPathEditController.getInstance().isActive() && !ImGui.isAnyItemActive()) {
                CameraPathEditController.getInstance().requestDeleteSelectedKeyframes();
                return;
            } else if (timelinePanel != null && timelinePanel.hasDeletableSelection() && !ImGui.isAnyItemActive()) {
                shortcut = ShortcutAction.TIMELINE_DELETE;
                allowUnfocusedTimelineDelete = true;
            } else {
                shortcut = null;
            }
        } else {
            shortcut = ShortcutBindings.getAction(key, ctrlPressed, shiftPressed, altPressed);
        }

        boolean globalHistory = allowGlobalHistoryShortcut(
                shortcut,
                com.director.ui.panels.ContainerPanel.isContainerTreeFocused(),
                ImGui.isAnyItemActive());
        if (shortcut != null && requiresTimelineFocus(shortcut)
                && !com.director.ui.panels.TimelinePanel.isFocused()
                && !globalHistory
                && !allowUnfocusedTimelineDelete) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[ShortcutDispatcher] 时间线快捷键需要 Timeline 焦点，已忽略: action={}", shortcut);
            }
            return;
        }
        
        if (shortcut == null) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[ShortcutDispatcher] 未找到快捷键绑定: key={}, ctrl={}, shift={}, alt={}", 
                    key, ctrlPressed, shiftPressed, altPressed);
            }
            return;
        }
        
        
        LOGGER.info("[ShortcutDispatcher] ✅ 处理快捷键: action={}, key={} (GLFW)", shortcut, key);
        
        // 分发到 Facade
        ShortcutActions.dispatch(shortcut, commands);
    }

    /**
     * Undo/Redo (Ctrl+Z / Ctrl+Y) operates globally across Properties, Viewport, Actor, Curve, and Timeline panels
     * whenever no ImGui widget is actively capturing input and the Container tree is not focused.
     */
    static boolean allowGlobalHistoryShortcut(
            ShortcutAction shortcut, boolean containerTreeFocused, boolean anyItemActive) {
        return (shortcut == ShortcutAction.TIMELINE_UNDO || shortcut == ShortcutAction.TIMELINE_REDO)
                && !containerTreeFocused
                && !anyItemActive;
    }

    private static boolean requiresTimelineFocus(ShortcutAction action) {
        return switch (action) {
            case TIMELINE_UNDO, TIMELINE_REDO, TIMELINE_DELETE, TIMELINE_CUT, TIMELINE_COPY, TIMELINE_PASTE,
                 TIMELINE_CANCEL_INTERACTION, PLAY_PAUSE, GO_TO_START, GO_TO_END,
                 SET_IN_POINT, SET_OUT_POINT, TIMELINE_ZOOM_IN, TIMELINE_ZOOM_OUT,
                 TIMELINE_STEP_BACK, TIMELINE_STEP_FORWARD, TIMELINE_PREVIOUS_EDIT, TIMELINE_NEXT_EDIT,
                 TIMELINE_MOVE_TRACK_UP, TIMELINE_MOVE_TRACK_DOWN, TIMELINE_SPLIT_CLIP,
                 TIMELINE_ADD_MARKER, TIMELINE_PREVIOUS_MARKER, TIMELINE_NEXT_MARKER -> true;
            default -> false;
        };
    }
    
    // 注意：ImGui 的键码系统不支持数字键和大部分字母键
    // 所有快捷键处理都通过 GLFW 事件（handleGLFWKeyEvent）进行
    // 这样可以确保所有按键都能正确处理
}