package com.director.ui.panels;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.aware.ICommandsAware;
import com.director.ui.aware.IPanelRegistryAware;
import com.director.ui.commands.UICommandFacade;
import com.director.ui.di.IPanelRegistry;
import com.director.ui.theme.UITheme;
import com.director.ui.tools.EditorTool;
import com.director.ui.tools.ToolGroup;
import com.director.ui.tools.ToolRegistry;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImVec2;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiStyleVar;

/**
 * Director Toolbar - Facade-based implementation
 * <p>
 * 职责：将用户点击翻译成 Facade 命令。统一采用纯图标正方形工具按钮 + 分组竖线 +
 * 底部激活指示条 + 规范换行 Tooltip，并随 {@link UITheme#getUiScale()} 等比缩放。
 *
 * <p><strong>🚫 禁止导入的业务类（架构防护）：</strong>
 * <ul>
 *   <li>{@code TimelineModel} - 必须通过 Facade 访问</li>
 *   <li>{@code BlockAnimationEngine} - 必须通过 Facade 访问</li>
 *   <li>{@code PlaybackOrchestrator} - 必须通过 Facade 访问</li>
 * </ul>
 */
public class ToolbarPanel extends AbstractPanel implements IPanelRegistryAware, ICommandsAware {

    private final ToolRegistry toolRegistry;
    @SuppressWarnings("unused")
    private IPanelRegistry panelRegistry;
    private UICommandFacade commands;

    /** 100% 缩放下的工具按钮基准边长。 */
    private static final float BASE_BUTTON_SIZE = 32f;
    private static final float ACTIVE_ACCENT_HEIGHT = 2.0f;
    private static final float DIVIDER_THICKNESS = 1.0f;
    private static final float TOOLTIP_MAX_WIDTH_EM = 22.0f;

    private static final ToolGroup[] GROUPS = {ToolGroup.SELECTION, ToolGroup.ACTOR, ToolGroup.WORLD, ToolGroup.TIMELINE};
    private static final com.director.client.gizmo.GizmoMode[] ACTOR_GIZMO_MODES = {
            com.director.client.gizmo.GizmoMode.TRANSLATE,
            com.director.client.gizmo.GizmoMode.ROTATE,
            com.director.client.gizmo.GizmoMode.SCALE,
            com.director.client.gizmo.GizmoMode.LOOK_AT
    };
    private static final String[] ACTOR_TOOL_LABELS = {"move", "rotate", "scale", "look"};
    private static final String[] ACTOR_TOOL_HINTS = {"transform_hint", "rotate_hint", "scale_hint", "look_hint"};

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static float buttonSize() {
        return Math.max(24f, UITheme.scaled(BASE_BUTTON_SIZE));
    }

    private static float elementSpacing() {
        return Math.max(2f, UITheme.scaled(UITheme.Spacing.ELEMENT_SPACING));
    }

    public ToolbarPanel() {
        this.toolRegistry = ToolRegistry.get();
    }

    @Override
    public String getPanelName() {
        return PanelId.TOOLBAR;
    }

    @Override
    public String getWindowName() {
        return PanelWindows.toolbar();
    }

    @Override
    public int getPriority() {
        return 20;
    }

    @Override
    protected int getWindowFlags() {
        return imgui.flag.ImGuiWindowFlags.NoCollapse;
    }

    @Override
    protected boolean shouldShowHiddenPlaceholderIndicator() {
        return false;
    }

    @Override
    protected void doRender() {
        toolRegistry.initializeIfNeeded();
        toolRegistry.ensureDefaultTool(ToolRegistry.SCENE_SELECT_TOOL_ID);

        float spacing = elementSpacing();
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, spacing, spacing);
        try {
            float width = ImGui.getContentRegionAvailX();
            layoutTools(toolRegistry, width, true);
            layoutActorModes(toolRegistry, width, true);
        } finally {
            ImGui.popStyleVar();
        }
    }

    /** Calculates the initial height for the default dock node using the rendered row layout. */
    public float preferredDockHeight(float dockWidth) {
        ToolRegistry registry = toolRegistry;
        registry.initializeIfNeeded();
        float padding = UITheme.scaled(UITheme.Spacing.PANEL_PADDING) * 2f;
        float width = Math.max(1f, dockWidth - padding);
        return ImGui.getFrameHeight() + padding
                + layoutTools(registry, width, false) + layoutActorModes(registry, width, false);
    }

    private float layoutTools(ToolRegistry registry, float width, boolean render) {
        float btnSize = buttonSize();
        float spacing = elementSpacing();
        ButtonRows rows = new ButtonRows(width, btnSize, spacing);

        if (render) {
            ImGui.pushStyleVar(
                    ImGuiStyleVar.FramePadding,
                    UITheme.Spacing.ICON_BUTTON_PADDING_X,
                    UITheme.Spacing.ICON_BUTTON_PADDING_Y
            );
        }
        try {
            for (ToolGroup group : GROUPS) {
                boolean firstInGroup = true;
                for (EditorTool tool : registry.getToolsByGroup(group)) {
                    if (tool == null || ToolRegistry.isPlaceholderToolId(tool.id())) {
                        continue;
                    }
                    float gap = rows.place(btnSize, firstInGroup);
                    if (render) {
                        placeButton(gap, firstInGroup, btnSize);
                        renderToolButton(tool, group, Math.min(btnSize, rows.width), btnSize);
                    }
                    firstInGroup = false;
                }
            }
        } finally {
            if (render) {
                ImGui.popStyleVar();
            }
        }
        return rows.height();
    }

    private float layoutActorModes(ToolRegistry registry, float width, boolean render) {
        if (!ToolRegistry.ACTOR_SELECT_TOOL_ID.equals(registry.getActiveNonSelectionToolId())) {
            return 0f;
        }
        var activeMode = com.director.ui.actor.gizmo.ActorGizmoController.getInstance().getPreferredMode();
        float modeBtnHeight = UITheme.Spacing.BUTTON_HEIGHT;
        float spacing = elementSpacing();
        ButtonRows rows = new ButtonRows(width, modeBtnHeight, spacing);

        if (render) {
            ImGui.separator();
            ImGui.textDisabled(tr("gui.director.actor.tools.whole"));
        }
        for (int i = 0; i < ACTOR_GIZMO_MODES.length; i++) {
            String label = tr("gui.director.actor.tools." + ACTOR_TOOL_LABELS[i]);
            float buttonWidth = textButtonWidth(label, modeBtnHeight);
            float gap = rows.place(buttonWidth, false);
            if (render) {
                placeButton(gap, false, modeBtnHeight);
                com.director.client.gizmo.GizmoMode buttonMode = ACTOR_GIZMO_MODES[i];
                boolean selected = activeMode == buttonMode;
                if (toolButton(label + "##actor_gizmo_" + buttonMode.name(),
                        Math.min(buttonWidth, rows.width), modeBtnHeight, selected, true)) {
                    activateActorGizmoMode(buttonMode);
                }
                if (ImGui.isItemHovered()) {
                    renderActorModeTooltip(label, tr("gui.director.actor.tools." + ACTOR_TOOL_HINTS[i]));
                }
            }
        }
        return rows.height() + ImGui.getTextLineHeight() + 3f * spacing + 1f;
    }

    private static float textButtonWidth(String label, float minWidth) {
        float padX = UITheme.scaled(UITheme.Spacing.BUTTON_PADDING_X);
        return Math.max(minWidth, ImGui.calcTextSize(label).x + 2f * padX);
    }

    private static void placeButton(float gap, boolean groupStart, float btnHeight) {
        if (gap <= 0f) {
            return;
        }
        ImGui.sameLine(0f, gap);
        if (groupStart) {
            float x = ImGui.getCursorScreenPosX() - gap * 0.5f;
            float y = ImGui.getCursorScreenPosY();
            ImGui.getWindowDrawList().addLine(
                    x, y + 4f,
                    x, y + btnHeight - 4f,
                    ImGui.getColorU32(ImGuiCol.Separator),
                    DIVIDER_THICKNESS
            );
        }
    }

    private void renderToolButton(EditorTool tool, ToolGroup group, float width, float height) {
        boolean active = commands != null && commands.tools() != null
                ? commands.tools().isToolActive(tool.id()) : tool.isActive();
        boolean enabled = tool.isEnabled();
        if (toolButton(tool.icon() + "##ToolbarPanel_tool_" + tool.id(), width, height, active, enabled)) {
            activateTool(tool.id());
        }
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            renderToolTooltip(tool, group, enabled);
        }
    }

    private static boolean toolButton(String label, float width, float height, boolean active, boolean enabled) {
        if (!enabled) {
            ImGui.beginDisabled();
        }
        if (active) {
            float[] fill = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
            float[] border = UITheme.toFloatArrayPublic(UITheme.Semantic.INFO);
            ImGui.pushStyleColor(ImGuiCol.Button, fill[0], fill[1], fill[2], fill[3]);
            ImGui.pushStyleColor(ImGuiCol.Border, border[0], border[1], border[2], border[3]);
            ImGui.pushStyleVar(ImGuiStyleVar.FrameBorderSize, 1f);
        }
        boolean clicked;
        try {
            clicked = ImGui.button(label, width, height) && enabled;
        } finally {
            if (active) {
                ImGui.popStyleVar();
                ImGui.popStyleColor(2);
            }
            if (!enabled) {
                ImGui.endDisabled();
            }
        }

        if (active) {
            ImVec2 min = ImGui.getItemRectMin();
            ImVec2 max = ImGui.getItemRectMax();
            ImDrawList dl = ImGui.getWindowDrawList();
            float inset = 2.0f;
            int accentColor = toAbgr(UITheme.Semantic.INFO);
            dl.addRectFilled(
                    min.x + inset,
                    max.y - ACTIVE_ACCENT_HEIGHT,
                    max.x - inset,
                    max.y,
                    accentColor,
                    1.0f
            );
        }
        return clicked;
    }

    private static int toAbgr(int rgba) {
        int r = (rgba >> 24) & 0xFF;
        int g = (rgba >> 16) & 0xFF;
        int b = (rgba >> 8) & 0xFF;
        int a = rgba & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    private void activateTool(String id) {
        if (commands != null && commands.tools() != null) {
            commands.tools().activateTool(id);
        }
    }

    private void activateActorGizmoMode(com.director.client.gizmo.GizmoMode mode) {
        activateTool(ToolRegistry.ACTOR_SELECT_TOOL_ID);
        com.director.ui.actor.gizmo.ActorGizmoController.getInstance().setPreferredMode(mode);
    }

    private static final class ButtonRows {
        private final float width;
        private final float rowHeight;
        private final float spacing;
        private int count;
        private float usedWidth;

        private ButtonRows(float width, float rowHeight, float spacing) {
            this.width = Math.max(1f, width);
            this.rowHeight = rowHeight;
            this.spacing = spacing;
        }

        private float place(float desiredWidth, boolean groupStart) {
            float buttonWidth = Math.min(desiredWidth, width);
            float gap = groupStart ? 2.5f * spacing : spacing;
            if (count == 0 || usedWidth + gap + buttonWidth > width) {
                count++;
                usedWidth = buttonWidth;
                return 0f;
            }
            usedWidth += gap + buttonWidth;
            return gap;
        }

        private float height() {
            return count * rowHeight + Math.max(0, count - 1) * spacing;
        }
    }

    private void renderToolTooltip(EditorTool tool, ToolGroup group, boolean enabled) {
        if (tool == null) return;
        String shortcut = com.director.ui.input.ShortcutBindings.getToolShortcutText(tool.id());
        ImGui.beginTooltip();
        ImGui.pushTextWrapPos(ImGui.getFontSize() * TOOLTIP_MAX_WIDTH_EM);
        try {
            ImGui.textUnformatted(tool.getDisplayName());
            if (shortcut != null && !shortcut.isBlank()) {
                ImGui.sameLine();
                ImGui.textDisabled("[" + shortcut + "]");
            }
            ImGui.textDisabled(group.getDisplayName() + (enabled ? "" : " · 当前不可用"));

            String usage = simplifyUsage(tool.getDescription());
            if (!usage.isBlank()) {
                ImGui.separator();
                ImGui.textWrapped(usage);
            }
        } finally {
            ImGui.popTextWrapPos();
            ImGui.endTooltip();
        }
    }

    private static void renderActorModeTooltip(String title, String hint) {
        ImGui.beginTooltip();
        ImGui.pushTextWrapPos(ImGui.getFontSize() * TOOLTIP_MAX_WIDTH_EM);
        try {
            ImGui.textUnformatted(title);
            if (hint != null && !hint.isBlank()) {
                ImGui.separator();
                ImGui.textDisabled(hint);
            }
        } finally {
            ImGui.popTextWrapPos();
            ImGui.endTooltip();
        }
    }

    private String simplifyUsage(String description) {
        if (description == null) {
            return "";
        }
        String s = description.replace('\n', ' ').trim();
        if (s.isEmpty()) {
            return "";
        }
        int cut = firstSentenceCutIndex(s);
        return cut > 0 ? s.substring(0, cut).trim() : s;
    }

    private int firstSentenceCutIndex(String s) {
        int idx = -1;
        char[] marks = new char[] {'。', '.', '；', ';', '！', '!', '？', '?'};
        for (char mark : marks) {
            int i = s.indexOf(mark);
            if (i >= 0 && (idx < 0 || i < idx)) {
                idx = i + 1;
            }
        }
        return idx;
    }

    @Override
    public void setCommands(UICommandFacade commands) {
        this.commands = commands;
    }

    @Override
    public void setPanelRegistry(IPanelRegistry panelRegistry) {
        this.panelRegistry = panelRegistry;
    }
}
