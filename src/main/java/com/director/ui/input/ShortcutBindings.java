package com.director.ui.input;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;

import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import org.lwjgl.glfw.GLFW;

/**
 * 快捷键绑定映射 - 将按键映射到 ShortcutAction
 * 
 * <p>职责：
 * <ul>
 *   <li>定义按键到动作的映射关系（纯数据）</li>
 *   <li>不包含任何业务逻辑</li>
 *   <li>不调用 Facade 或业务类</li>
 * </ul>
 * 
 * <p>设计原则：
 * <ul>
 *   <li>只存储映射关系，不执行任何操作</li>
 *   <li>使用 GLFW 键码作为标准</li>
 *   <li>支持未来扩展（用户自定义快捷键）</li>
 * </ul>
 * 
 * @author Director Team
 * @version 1.0
 */
public final class ShortcutBindings {
    
    private static final Map<Integer, ShortcutAction> KEY_BINDINGS = new HashMap<>();
    
    /**
     * 带修饰键的快捷键绑定
     * Key: 键码，Value: Map<修饰键组合, ShortcutAction>
     * 修饰键组合使用位标志：Ctrl=1, Shift=2, Alt=4
     */
    private static final Map<Integer, Map<Integer, ShortcutAction>> MODIFIER_BINDINGS = new HashMap<>();
    
    static {
        initializeKeyBindings();
    }
    
    private ShortcutBindings() {
        throw new UnsupportedOperationException("ShortcutBindings 是工具类，不能实例化");
    }
    
    /**
     * 初始化快捷键绑定
     */
    private static void initializeKeyBindings() {
        // ==================== 项目操作 ====================
        registerModifierBinding(GLFW.GLFW_KEY_N, 1, ShortcutAction.PROJECT_NEW);
        registerModifierBinding(GLFW.GLFW_KEY_O, 1, ShortcutAction.PROJECT_RELOAD);
        registerModifierBinding(GLFW.GLFW_KEY_S, 1, ShortcutAction.PROJECT_SAVE);
        registerModifierBinding(GLFW.GLFW_KEY_S, 3, ShortcutAction.PROJECT_SAVE_AS);
        registerModifierBinding(GLFW.GLFW_KEY_Q, 1, ShortcutAction.ACTOR_KEY_POSE);
        registerModifierBinding(GLFW.GLFW_KEY_LEFT_BRACKET, 1, ShortcutAction.ACTOR_KEY_PREVIOUS);
        registerModifierBinding(GLFW.GLFW_KEY_RIGHT_BRACKET, 1, ShortcutAction.ACTOR_KEY_NEXT);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_F1, ShortcutAction.HELP_SHORTCUTS);

        // ==================== 播放控制 ====================
        KEY_BINDINGS.put(GLFW.GLFW_KEY_ENTER, ShortcutAction.PLAY_PAUSE);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_KP_ENTER, ShortcutAction.PLAY_PAUSE);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_HOME, ShortcutAction.GO_TO_START);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_END, ShortcutAction.GO_TO_END);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_L, ShortcutAction.TOGGLE_LOOP);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_LEFT, ShortcutAction.TIMELINE_STEP_BACK);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_RIGHT, ShortcutAction.TIMELINE_STEP_FORWARD);
        registerModifierBinding(GLFW.GLFW_KEY_LEFT, 2, ShortcutAction.TIMELINE_PREVIOUS_EDIT);
        registerModifierBinding(GLFW.GLFW_KEY_RIGHT, 2, ShortcutAction.TIMELINE_NEXT_EDIT);
        registerModifierBinding(GLFW.GLFW_KEY_UP, 4, ShortcutAction.TIMELINE_MOVE_TRACK_UP);
        registerModifierBinding(GLFW.GLFW_KEY_DOWN, 4, ShortcutAction.TIMELINE_MOVE_TRACK_DOWN);
        registerModifierBinding(GLFW.GLFW_KEY_K, 1, ShortcutAction.TIMELINE_SPLIT_CLIP);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_M, ShortcutAction.TIMELINE_ADD_MARKER);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_LEFT_BRACKET, ShortcutAction.TIMELINE_PREVIOUS_MARKER);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_RIGHT_BRACKET, ShortcutAction.TIMELINE_NEXT_MARKER);
        
        // ==================== 工具切换 ====================
        KEY_BINDINGS.put(GLFW.GLFW_KEY_1, ShortcutAction.TOOL_SELECT);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_2, ShortcutAction.TOOL_BOX_SELECT);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_3, ShortcutAction.TOOL_WAND);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_4, ShortcutAction.TOOL_BRUSH);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_5, ShortcutAction.TOOL_FACE);
        
        KEY_BINDINGS.put(GLFW.GLFW_KEY_V, ShortcutAction.TOOL_SELECT);
        KEY_BINDINGS.put(GLFW.GLFW_KEY_B, ShortcutAction.TOOL_BOX_SELECT);
        // S 留给摄像机后退等世界导航，不绑定快捷键。
        // 演员工具 / Gizmo 模式暂不分配任何快捷键（请用工具栏切换）。

        KEY_BINDINGS.put(GLFW.GLFW_KEY_TAB, ShortcutAction.TOOL_NEXT);
        // 注意：Shift 键通常作为修饰键，需要特殊处理
        
        // ==================== 选择操作模式 ====================
        KEY_BINDINGS.put(GLFW.GLFW_KEY_EQUAL, ShortcutAction.SELECTION_MODE_ADD);      // + 键
        KEY_BINDINGS.put(GLFW.GLFW_KEY_MINUS, ShortcutAction.SELECTION_MODE_SUBTRACT);  // - 键
        KEY_BINDINGS.put(GLFW.GLFW_KEY_0, ShortcutAction.SELECTION_MODE_INTERSECT);
        
        // ==================== 选择操作 ====================
        // Delete 键：根据上下文决定是清除选择还是删除时间线项
        // 在 ShortcutActions 中会根据上下文处理
        
        // ==================== 时间线操作（带修饰键） ====================
        // Ctrl+Z: 撤销
        registerModifierBinding(GLFW.GLFW_KEY_Z, 1, ShortcutAction.TIMELINE_UNDO); // Ctrl = 1
        // Ctrl+Y: 重做
        registerModifierBinding(GLFW.GLFW_KEY_Y, 1, ShortcutAction.TIMELINE_REDO); // Ctrl = 1
        // Ctrl+X/C/V: 剪切/复制/粘贴
        registerModifierBinding(GLFW.GLFW_KEY_X, 1, ShortcutAction.TIMELINE_CUT);
        registerModifierBinding(GLFW.GLFW_KEY_C, 1, ShortcutAction.TIMELINE_COPY);
        registerModifierBinding(GLFW.GLFW_KEY_V, 1, ShortcutAction.TIMELINE_PASTE);
        // Esc：由 ShortcutDispatcher 按交互状态路由到 TIMELINE_CANCEL_INTERACTION 或 CLEAR_SELECTION
        // 无修饰 Delete：由 ShortcutDispatcher 按 Container/Timeline 焦点路由到 CONTAINER_DELETE 或 TIMELINE_DELETE，此处不绑定
        // Ctrl+Delete：映射到 TIMELINE_DELETE（需时间线焦点，与裸 Delete 在时间线聚焦时等效）
        registerModifierBinding(GLFW.GLFW_KEY_DELETE, 1, ShortcutAction.TIMELINE_DELETE);
    }
    
    /**
     * 注册带修饰键的快捷键绑定
     * 
     * @param key GLFW 键码
     * @param modifierFlags 修饰键标志（Ctrl=1, Shift=2, Alt=4，可以组合）
     * @param action 快捷键动作
     */
    private static void registerModifierBinding(int key, int modifierFlags, ShortcutAction action) {
        MODIFIER_BINDINGS.computeIfAbsent(key, k -> new HashMap<>()).put(modifierFlags, action);
    }
    
    /**
     * 根据按键获取对应的快捷键动作（无修饰键）
     * 
     * @param key GLFW 键码
     * @return 对应的 ShortcutAction，如果没有绑定则返回 null
     */
    public static ShortcutAction getAction(int key) {
        return KEY_BINDINGS.get(key);
    }
    
    /**
     * 根据按键和修饰键获取对应的快捷键动作
     * 
     * @param key GLFW 键码
     * @param ctrl Ctrl 键是否按下
     * @param shift Shift 键是否按下
     * @param alt Alt 键是否按下
     * @return 对应的 ShortcutAction，如果没有绑定则返回 null
     */
    public static ShortcutAction getAction(int key, boolean ctrl, boolean shift, boolean alt) {
        // 先检查带修饰键的绑定
        Map<Integer, ShortcutAction> modifierMap = MODIFIER_BINDINGS.get(key);
        if (modifierMap != null) {
            int modifierFlags = (ctrl ? 1 : 0) | (shift ? 2 : 0) | (alt ? 4 : 0);
            ShortcutAction action = modifierMap.get(modifierFlags);
            if (action != null) {
                return action;
            }
        }
        
        // 如果没有修饰键，检查无修饰键的绑定
        if (!ctrl && !shift && !alt) {
            return KEY_BINDINGS.get(key);
        }
        
        return null;
    }
    
    /**
     * 获取所有快捷键绑定（用于显示帮助信息等）
     * 
     * @return 按键到动作的映射副本
     */
    public static Map<Integer, ShortcutAction> getAllBindings() {
        return new HashMap<>(KEY_BINDINGS);
    }
    
    /**
     * 检查指定按键是否已绑定快捷键
     * 
     * @param key GLFW 键码
     * @return true 如果已绑定，false 如果未绑定
     */
    public static boolean isBound(int key) {
        return KEY_BINDINGS.containsKey(key);
    }
    
    /**
     * 根据工具 ID 获取对应的快捷键显示文本（用于 Tooltip 等）
     * 
     * @param toolId 工具 ID
     * @return 快捷键显示文本（如 "1" 或 "V"），如果没有绑定则返回 null
     */
    public static String getToolShortcutText(String toolId) {
        if (toolId == null) {
            return null;
        }
        
        // 映射工具 ID 到 ShortcutAction（演员工具暂无快捷键）
        ShortcutAction action = switch (toolId) {
            case "click" -> ShortcutAction.TOOL_SELECT;
            case "box" -> ShortcutAction.TOOL_BOX_SELECT;
            case "wand" -> ShortcutAction.TOOL_WAND;
            case "brush" -> ShortcutAction.TOOL_BRUSH;
            case "face" -> ShortcutAction.TOOL_FACE;
            default -> null;
        };
        
        if (action == null) {
            return null;
        }
        
        // 查找对应的按键（优先数字键，再字母键）
        String fromDigit = null;
        String fromLetter = null;
        for (var entry : KEY_BINDINGS.entrySet()) {
            if (entry.getValue() != action) {
                continue;
            }
            int key = entry.getKey();
            if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) {
                fromDigit = glfwKeyToString(key);
            } else {
                fromLetter = glfwKeyToString(key);
            }
        }
        if (fromDigit != null && fromLetter != null) {
            return fromDigit + " / " + fromLetter;
        }
        return fromDigit != null ? fromDigit : fromLetter;
    }
    
    /**
     * 将 GLFW 键码转换为显示文本
     * 
     * @param key GLFW 键码
     * @return 显示文本
     */
    private static String glfwKeyToString(int key) {
        return switch (key) {
            case GLFW.GLFW_KEY_SPACE -> "Space";
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> "Enter";
            case GLFW.GLFW_KEY_TAB -> "Tab";
            case GLFW.GLFW_KEY_DELETE -> "Delete";
            case GLFW.GLFW_KEY_HOME -> "Home";
            case GLFW.GLFW_KEY_END -> "End";
            case GLFW.GLFW_KEY_F1 -> "F1";
            case GLFW.GLFW_KEY_1 -> "1";
            case GLFW.GLFW_KEY_2 -> "2";
            case GLFW.GLFW_KEY_3 -> "3";
            case GLFW.GLFW_KEY_4 -> "4";
            case GLFW.GLFW_KEY_5 -> "5";
            case GLFW.GLFW_KEY_0 -> "0";
            case GLFW.GLFW_KEY_V -> "V";
            case GLFW.GLFW_KEY_B -> "B";
            case GLFW.GLFW_KEY_L -> "L";
            case GLFW.GLFW_KEY_N -> "N";
            case GLFW.GLFW_KEY_O -> "O";
            case GLFW.GLFW_KEY_Z -> "Z";
            case GLFW.GLFW_KEY_Y -> "Y";
            case GLFW.GLFW_KEY_EQUAL -> "+";
            case GLFW.GLFW_KEY_MINUS -> "-";
            default -> "Key" + key;
        };
    }
    
    /**
     * 获取所有快捷键的格式化列表（按分类组织）
     * 
     * @return 分类的快捷键列表，Key 为分类名称，Value 为该分类下的快捷键列表（格式：快捷键 -> 描述）
     */
    public static Map<String, List<String>> getAllShortcutsByCategory() {
        Map<String, List<String>> categories = new LinkedHashMap<>();

        List<String> file = new ArrayList<>();
        file.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_N, DirectorLang.Shortcuts.DESC_PROJECT_NEW));
        file.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_O, DirectorLang.Shortcuts.DESC_PROJECT_RELOAD));
        file.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_S, DirectorLang.Shortcuts.DESC_PROJECT_SAVE));
        categories.put(tr(DirectorLang.Shortcuts.CATEGORY_FILE), file);

        List<String> playback = new ArrayList<>();
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_ENTER, DirectorLang.Shortcuts.DESC_PLAY_PAUSE));
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_HOME, DirectorLang.Shortcuts.DESC_GO_TO_START));
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_END, DirectorLang.Shortcuts.DESC_GO_TO_END));
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_L, DirectorLang.Shortcuts.DESC_TOGGLE_LOOP));
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_I, DirectorLang.Shortcuts.DESC_SET_IN));
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_O, DirectorLang.Shortcuts.DESC_SET_OUT));
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_LEFT_RIGHT, DirectorLang.Shortcuts.DESC_STEP_FRAME));
        playback.add(formatShortcut(DirectorLang.Shortcuts.KEY_SHIFT_LEFT_RIGHT, DirectorLang.Shortcuts.DESC_JUMP_EDIT));
        categories.put(tr(DirectorLang.Shortcuts.CATEGORY_PLAYBACK), playback);

        List<String> tools = new ArrayList<>();
        tools.add(formatShortcut(DirectorLang.Shortcuts.KEY_1_OR_V, DirectorLang.Shortcuts.DESC_TOOL_SELECT));
        tools.add(formatShortcut(DirectorLang.Shortcuts.KEY_2_OR_B, DirectorLang.Shortcuts.DESC_TOOL_BOX_SELECT));
        tools.add(formatShortcut(DirectorLang.Shortcuts.KEY_3, DirectorLang.Shortcuts.DESC_TOOL_WAND));
        tools.add(formatShortcut(DirectorLang.Shortcuts.KEY_4, DirectorLang.Shortcuts.DESC_TOOL_BRUSH));
        tools.add(formatShortcut(DirectorLang.Shortcuts.KEY_5, DirectorLang.Shortcuts.DESC_TOOL_FACE));
        tools.add(formatShortcut(DirectorLang.Shortcuts.KEY_TAB, DirectorLang.Shortcuts.DESC_TOOL_NEXT));
        categories.put(tr(DirectorLang.Shortcuts.CATEGORY_TOOLS), tools);

        List<String> selection = new ArrayList<>();
        selection.add(formatShortcut(DirectorLang.Shortcuts.KEY_PLUS, DirectorLang.Shortcuts.DESC_SELECTION_ADD));
        selection.add(formatShortcut(DirectorLang.Shortcuts.KEY_MINUS, DirectorLang.Shortcuts.DESC_SELECTION_SUBTRACT));
        selection.add(formatShortcut(DirectorLang.Shortcuts.KEY_0, DirectorLang.Shortcuts.DESC_SELECTION_INTERSECT));
        categories.put(tr(DirectorLang.Shortcuts.CATEGORY_SELECTION_MODE), selection);

        List<String> timeline = new ArrayList<>();
        timeline.add(tr("gui.director.shortcuts.pose_key_help"));
        timeline.add(tr("gui.director.shortcuts.pose_navigation_help"));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_EQUALS_MINUS, DirectorLang.Shortcuts.DESC_TIMELINE_ZOOM));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_ALT_UP_DOWN, DirectorLang.Shortcuts.DESC_MOVE_TRACK));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_ALT_WHEEL, DirectorLang.Shortcuts.DESC_ACTOR_ROW_HEIGHT));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_K, DirectorLang.Shortcuts.DESC_SPLIT_CLIP));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_M, DirectorLang.Shortcuts.DESC_ADD_MARKER));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_BRACKETS, DirectorLang.Shortcuts.DESC_JUMP_MARKER));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_Z, DirectorLang.Shortcuts.DESC_TIMELINE_UNDO));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_Y, DirectorLang.Shortcuts.DESC_TIMELINE_REDO));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_X, DirectorLang.Shortcuts.DESC_TIMELINE_CUT));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_C, DirectorLang.Shortcuts.DESC_TIMELINE_COPY));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_V, DirectorLang.Shortcuts.DESC_TIMELINE_PASTE));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_DELETE, DirectorLang.Shortcuts.DESC_DELETE_FOCUS_ROUTED));
        timeline.add(formatShortcut(DirectorLang.Shortcuts.KEY_CTRL_DELETE, DirectorLang.Shortcuts.DESC_TIMELINE_DELETE_MODIFIED));
        categories.put(tr(DirectorLang.Shortcuts.CATEGORY_TIMELINE), timeline);

        List<String> ui = new ArrayList<>();
        ui.add(formatShortcut(DirectorLang.Shortcuts.KEY_F1, DirectorLang.Shortcuts.DESC_HELP_SHORTCUTS));
        ui.add(formatShortcut(DirectorLang.Shortcuts.KEY_ESC, DirectorLang.Shortcuts.DESC_CANCEL_OR_CLEAR));
        categories.put(tr(DirectorLang.Shortcuts.CATEGORY_UI), ui);

        return categories;
    }

    private static String formatShortcut(String shortcutKey, String descriptionKey) {
        return String.format("%-20s - %s", tr(shortcutKey), tr(descriptionKey));
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }
}
