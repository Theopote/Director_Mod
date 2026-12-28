package com.director.ui.panels;

import com.director.core.DirectorServices;
import com.director.core.selection.SelectionManager;
import com.director.core.selection.SelectionState;
import com.director.core.selection.history.SelectionHistoryManager;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiFocusedFlags;
import imgui.flag.ImGuiSelectableFlags;
import imgui.flag.ImGuiTableBgTarget;
import imgui.flag.ImGuiTableColumnFlags;
import imgui.flag.ImGuiTableFlags;
import imgui.flag.ImGuiWindowFlags;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SelectionHistoryPanel v2.0
 * <p>
 * 模块化选择历史面板：
 * - 工具栏（撤销/重做、起止跳转、带确认清空）
 * - 高 DPI 自适应水平时间线视图（节点着色与呼吸动画）
 * - 可滚动表头冻结历史列表（整行点击跳转）
 * - 实时同步 SelectionHistoryManager 的设置项
 */
public class SelectionHistoryPanel extends AbstractPanel {

    public static final String PANEL_NAME = PanelId.SELECTION_HISTORY;
    private static final Logger LOGGER = LoggerFactory.getLogger(SelectionHistoryPanel.class);

    // ========== 依赖 ==========
    private final SelectionHistoryManager historyManager;
    private final SelectionManager selectionManager;

    // ========== UI 组件 ==========
    private final ToolbarSection toolbar;
    private final TimelineSection timeline;
    private final TableSection table;
    private final SettingsSection settings;

    // ========== 时间格式化与弹窗 ==========
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final String CLEAR_CONFIRM_POPUP_ID = "清空选择历史确认##confirmClearSelHistory";

    // ========== 构造函数 ==========
    public SelectionHistoryPanel() {
        this.historyManager = SelectionHistoryManager.getInstance();
        this.selectionManager = DirectorServices.get().selection();

        this.toolbar = new ToolbarSection();
        this.timeline = new TimelineSection();
        this.table = new TableSection();
        this.settings = new SettingsSection();

        initDefaultVisible(false);  // 默认布局不打开，需从菜单「选择历史」打开
        LOGGER.info("[SelectionHistoryPanel] 初始化选择历史面板 v2.0");
    }

    // ========== 面板接口 ==========
    @Override
    public String getPanelName() { return PANEL_NAME; }

    @Override
    public String getWindowName() { return PanelWindows.selectionHistory(); }

    @Override
    public int getPriority() { return 40; }

    @Override
    protected int getWindowFlags() { return super.getWindowFlags(); }

    @Override
    protected void doRender() {
        handleKeyboardShortcuts();

        List<SelectionHistoryManager.SelectionHistoryInfo> entries = historyManager.getHistoryInfo();
        int currentPos = 0;
        for (var info : entries) {
            if (info.isCurrent()) {
                currentPos = info.getIndex() + 1;
                break;
            }
        }

        if (Card.begin("selHistory1", Icons.TARGET + " 工具栏")) {
            toolbar.render();
        }
        Card.end();

        if (Card.begin("selHistory2", Icons.LINK + " 时间线视图")) {
            timeline.render(entries);
        }
        Card.end();

        String listTitle = entries.isEmpty()
                ? Icons.LAYERS + " 历史列表 (0)"
                : Icons.LAYERS + " 历史列表 (" + currentPos + "/" + entries.size() + ")";
        if (Card.begin("selHistory3", listTitle)) {
            table.render(entries);
        }
        Card.end();

        if (Card.begin("selHistory4", Icons.SETTINGS + " 设置", false)) {
            settings.render();
        }
        Card.end();
    }

    // ========== 快捷键处理 ==========
    private void handleKeyboardShortcuts() {
        if (!shouldHandleKeyboardShortcuts(
                ImGui.isWindowFocused(ImGuiFocusedFlags.RootAndChildWindows),
                ImGui.getIO().getWantTextInput())) {
            return;
        }
        boolean ctrl = ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_CONTROL) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_CONTROL);
        boolean shift = ImGui.isKeyDown(GLFW.GLFW_KEY_LEFT_SHIFT) || ImGui.isKeyDown(GLFW.GLFW_KEY_RIGHT_SHIFT);

        if (ctrl && ImGui.isKeyPressed(GLFW.GLFW_KEY_Z)) {
            if (shift) {
                toolbar.performRedo();
            } else {
                toolbar.performUndo();
            }
        }

        if (ctrl && ImGui.isKeyPressed(GLFW.GLFW_KEY_Y)) {
            toolbar.performRedo();
        }
    }

    static boolean shouldHandleKeyboardShortcuts(boolean windowFocused, boolean wantTextInput) {
        return windowFocused && !wantTextInput;
    }

    // ========== UI Section: 工具栏 ==========
    private class ToolbarSection {
        void render() {
            boolean canUndo = historyManager.canUndo();
            boolean canRedo = historyManager.canRedo();
            boolean hasHistory = historyManager.getHistorySize() > 0;

            float spacing = UITheme.Spacing.SMALL;
            float avail = ImGui.getContentRegionAvailX();
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;

            // 第 1 行：撤销 / 重做（2 列等宽）
            float row1W = Math.max(UITheme.scaled(64.0f), (avail - spacing) * 0.5f);
            ImGui.beginDisabled(!canUndo);
            try {
                if (ImGui.button(Icons.UNDO + " 撤销##histUndo", row1W, btnH)) {
                    performUndo();
                }
            } finally {
                ImGui.endDisabled();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip("撤销上一步选择 (Ctrl+Z)");
            }

            ImGui.sameLine(0f, spacing);
            ImGui.beginDisabled(!canRedo);
            try {
                if (ImGui.button(Icons.REDO + " 重做##histRedo", row1W, btnH)) {
                    performRedo();
                }
            } finally {
                ImGui.endDisabled();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip("重做下一步选择 (Ctrl+Y / Ctrl+Shift+Z)");
            }

            // 第 2 行：回到开始 / 回到最新 / 清空（3 列等宽）
            float row2W = Math.max(UITheme.scaled(56.0f), (avail - spacing * 2f) / 3f);
            ImGui.beginDisabled(!hasHistory);
            try {
                if (ImGui.button("回到开始##histStart", row2W, btnH)) {
                    navigateToHistory(0);
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("跳转到第 1 条历史记录");
                }

                ImGui.sameLine(0f, spacing);
                if (ImGui.button("回到最新##histEnd", row2W, btnH)) {
                    navigateToHistory(historyManager.getHistorySize() - 1);
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("跳转到最新一条历史记录");
                }

                ImGui.sameLine(0f, spacing);
                if (ImGui.button(Icons.DELETE + " 清空##histClear", row2W, btnH)) {
                    ImGui.openPopup(CLEAR_CONFIRM_POPUP_ID);
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("清空全部选择历史");
                }
            } finally {
                ImGui.endDisabled();
            }

            renderClearConfirmModal();
        }

        private void renderClearConfirmModal() {
            var center = ImGui.getMainViewport().getCenter();
            ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
            int flags = ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings;
            if (ImGui.beginPopupModal(CLEAR_CONFIRM_POPUP_ID, flags)) {
                try {
                    ImGui.pushTextWrapPos(ImGui.getCursorPosX() + UITheme.scaled(300.0f));
                    try {
                        ImGui.textWrapped("确认清空全部选择历史记录？清空后将无法撤销或恢复之前的选择状态。");
                    } finally {
                        ImGui.popTextWrapPos();
                    }
                    ImGui.spacing();
                    float btnW = UITheme.scaled(100.0f);
                    if (ImGui.button("确认清空##confirmClearHistory", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                        historyManager.clearHistory();
                        LOGGER.info("[SelectionHistoryPanel] 清空历史");
                        ImGui.closeCurrentPopup();
                    }
                    ImGui.sameLine();
                    if (ImGui.button("取消##cancelClearHistory", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                        ImGui.closeCurrentPopup();
                    }
                } finally {
                    ImGui.endPopup();
                }
            }
        }

        void performUndo() {
            if (!historyManager.canUndo()) {
                LOGGER.warn("[SelectionHistoryPanel] 无法撤销操作");
                return;
            }
            SelectionState state = historyManager.undo();
            if (state != null) applyState(state);
        }

        void performRedo() {
            if (!historyManager.canRedo()) {
                LOGGER.warn("[SelectionHistoryPanel] 无法重做操作");
                return;
            }
            SelectionState state = historyManager.redo();
            if (state != null) applyState(state);
        }

        void navigateToHistory(int index) {
            index = Math.max(0, Math.min(index, historyManager.getHistorySize() - 1));
            SelectionState state = historyManager.jumpToHistory(index);
            if (state != null) applyState(state);
        }
    }

    // ========== UI Section: 时间线视图 ==========
    private class TimelineSection {
        void render(List<SelectionHistoryManager.SelectionHistoryInfo> entries) {
            if (entries.isEmpty()) {
                UITheme.label("无历史记录", UITheme.DarkTheme.TEXT_DISABLED);
                return;
            }

            float childHeight = UITheme.scaled(80.0f);
            if (ImGui.beginChild("timeline", 0f, childHeight, true, ImGuiWindowFlags.HorizontalScrollbar)) {
                var drawList = ImGui.getWindowDrawList();
                float padX = UITheme.scaled(20.0f);
                float startX = ImGui.getCursorScreenPosX() + padX;
                float y = ImGui.getCursorScreenPosY() + UITheme.scaled(34.0f);

                float stepMin = UITheme.scaled(35.0f);
                float radiusMin = UITheme.scaled(4.5f);
                float radiusCurrent = UITheme.scaled(6.5f);
                float breathingAmp = UITheme.scaled(1.5f);
                float ringOffset = UITheme.scaled(2.0f);
                float lineThickness = UITheme.scaled(1.5f);
                float ringThickness = UITheme.scaled(2.0f);
                float hitSize = UITheme.scaled(18.0f);
                float hitHalf = hitSize * 0.5f;

                float availWidth = Math.max(0f, ImGui.getContentRegionAvailX() - padX * 2f);
                float step = Math.max(stepMin, availWidth / Math.max(1, entries.size() - 1));

                // 先绘制所有连线
                for (int i = 1; i < entries.size(); i++) {
                    float cx = startX + i * step;
                    float prevCx = startX + (i - 1) * step;
                    drawList.addLine(prevCx, y, cx, y, 0xFF606060, lineThickness);
                }

                // 再绘制所有节点
                float lastCx = startX;
                for (int i = 0; i < entries.size(); i++) {
                    var info = entries.get(i);
                    boolean isCurrent = info.isCurrent();

                    int color = OperationType.getColor(info.getOperation());
                    float cx = startX + i * step;
                    lastCx = cx;

                    float baseRadius = isCurrent ? radiusCurrent : radiusMin;
                    float radius = baseRadius;
                    if (isCurrent && settings.isBreathingAnimationEnabled()) {
                        float breathingFactor = (float) (Math.sin(ImGui.getTime() * 5.0) * 0.5 + 0.5);
                        radius = baseRadius + breathingFactor * breathingAmp;
                    }

                    drawList.addCircleFilled(cx, y, radius, color);

                    if (isCurrent && settings.isBreathingAnimationEnabled()) {
                        float breathingAlpha = (float) (Math.sin(ImGui.getTime() * 5.0) * 0.3 + 0.7);
                        int outlineColor = adjustColorAlpha(breathingAlpha);
                        drawList.addCircle(cx, y, radius + ringOffset, outlineColor, 0, ringThickness);
                    } else if (isCurrent) {
                        drawList.addCircle(cx, y, radius + ringOffset, 0xFFFFFFFF, 0, ringThickness);
                    }

                    ImGui.setCursorScreenPos(cx - hitHalf, y - hitHalf);
                    ImGui.invisibleButton("node_" + i, hitSize, hitSize);

                    if (ImGui.isItemHovered()) {
                        ImGui.beginTooltip();
                        UITheme.label("操作: " + info.getOperation(), UITheme.DarkTheme.TEXT_SELECTED);
                        UITheme.label("工具: " + info.getToolId(), UITheme.DarkTheme.TEXT_DISABLED);
                        UITheme.label("时间: " + formatTime(info.getTimestamp()), UITheme.DarkTheme.TEXT_DISABLED);
                        ImGui.endTooltip();
                    }

                    if (ImGui.isItemClicked()) {
                        toolbar.navigateToHistory(i);
                    }
                }

                // 为末节点呼吸光环预留右侧滚动留白
                ImGui.setCursorScreenPos(lastCx + hitHalf, y - hitHalf);
                ImGui.dummy(padX, hitSize);
            }
            ImGui.endChild();
        }
    }

    // ========== UI Section: 表格列表 ==========
    private class TableSection {
        void render(List<SelectionHistoryManager.SelectionHistoryInfo> entries) {
            if (entries.isEmpty()) {
                UITheme.label("无历史记录", UITheme.DarkTheme.TEXT_DISABLED);
                return;
            }

            float tableHeight = Math.min(
                    UITheme.scaled(220.0f),
                    Math.max(UITheme.scaled(90.0f), (entries.size() + 1) * ImGui.getFrameHeightWithSpacing() + UITheme.scaled(8.0f))
            );
            int tableFlags = ImGuiTableFlags.Borders | ImGuiTableFlags.RowBg | ImGuiTableFlags.Resizable | ImGuiTableFlags.ScrollY;
            if (ImGui.beginTable("historyTable", 3, tableFlags, 0f, tableHeight)) {
                ImGui.tableSetupScrollFreeze(0, 1);
                ImGui.tableSetupColumn("#", ImGuiTableColumnFlags.WidthFixed, UITheme.scaled(48.0f));
                ImGui.tableSetupColumn("描述", ImGuiTableColumnFlags.WidthStretch);
                int timeFlags = ImGuiTableColumnFlags.WidthFixed
                        | (settings.isTimestampsEnabled() ? 0 : ImGuiTableColumnFlags.DefaultHide);
                ImGui.tableSetupColumn("时间", timeFlags, UITheme.scaled(90.0f));
                ImGui.tableHeadersRow();

                // Bound ImGui build lacks AllowOverlap; SpanAllColumns is enough for row select.
                int selFlags = ImGuiSelectableFlags.SpanAllColumns;
                for (SelectionHistoryManager.SelectionHistoryInfo info : entries) {
                    ImGui.tableNextRow();

                    if (info.isCurrent()) {
                        ImGui.tableSetBgColor(ImGuiTableBgTarget.RowBg0, ImGui.getColorU32(0.25f, 0.35f, 0.55f, 0.65f));
                    }

                    ImGui.tableSetColumnIndex(0);
                    String indexText = info.isCurrent() ? Icons.PLAY + " " + (info.getIndex() + 1) : "  " + (info.getIndex() + 1);
                    if (ImGui.selectable(indexText + "##histRow_" + info.getIndex(), info.isCurrent(), selFlags)) {
                        toolbar.navigateToHistory(info.getIndex());
                    }

                    ImGui.tableSetColumnIndex(1);
                    String descText = Icons.CLOCK + " " + info.getOperation();
                    UITheme.label(descText, UITheme.DarkTheme.TEXT);

                    if (settings.isTimestampsEnabled()) {
                        ImGui.tableSetColumnIndex(2);
                        UITheme.label(formatTime(info.getTimestamp()), UITheme.DarkTheme.TEXT_DISABLED);
                    }
                }

                ImGui.endTable();
            }
        }
    }

    // ========== UI Section: 设置 ==========
    private class SettingsSection {
        private boolean showTimestamps = true;
        private boolean breathingAnimation = true;
        private final int[] maxSizeBuf = new int[1];

        void render() {
            boolean autoSaveHistory = historyManager.isEnabled();
            PropertyRow.label("自动保存历史");
            if (ImGui.checkbox("##autoSaveHistory", autoSaveHistory)) {
                boolean next = !autoSaveHistory;
                historyManager.setEnabled(next);
                LOGGER.debug("[SelectionHistoryPanel] 自动保存历史: {}", next);
            }

            PropertyRow.field("最大历史记录数");
            maxSizeBuf[0] = historyManager.getMaxHistorySize();
            if (ImGui.sliderInt("##maxHistorySize", maxSizeBuf, 10, 500)) {
                historyManager.setMaxHistorySize(maxSizeBuf[0]);
                LOGGER.debug("[SelectionHistoryPanel] 最大历史记录数: {}", maxSizeBuf[0]);
            }

            PropertyRow.label("显示时间戳");
            if (ImGui.checkbox("##showTimestamps", showTimestamps)) {
                showTimestamps = !showTimestamps;
                LOGGER.debug("[SelectionHistoryPanel] 显示时间戳: {}", showTimestamps);
            }

            PropertyRow.label("呼吸动画效果");
            if (ImGui.checkbox("##breathingAnim", breathingAnimation)) {
                breathingAnimation = !breathingAnimation;
                LOGGER.debug("[SelectionHistoryPanel] 呼吸动画效果: {}", breathingAnimation);
            }
        }

        boolean isTimestampsEnabled() { return showTimestamps; }
        boolean isBreathingAnimationEnabled() { return breathingAnimation; }
    }

    // ========== 操作类型枚举 ==========
    private enum OperationType {
        ADD(0xFF78DC78, "add"),
        REMOVE(0xFFDC7878, "remove", "subtract"),
        FILTER(0xFFDCC878, "filter"),
        MODIFY(0xFF788CDC, "modify"),
        OTHER(0xFF969696);

        private final int color;
        private final String[] keywords;

        OperationType(int color, String... keywords) {
            this.color = color;
            this.keywords = keywords;
        }

        static int getColor(String operation) {
            if (operation == null) return OTHER.color;
            String lower = operation.toLowerCase(Locale.ROOT);
            for (OperationType type : values()) {
                for (String keyword : type.keywords) {
                    if (lower.contains(keyword)) return type.color;
                }
            }
            return OTHER.color;
        }
    }

    // ========== 核心方法 ==========
    private void applyState(SelectionState state) {
        if (state == null) {
            LOGGER.warn("[SelectionHistoryPanel] 尝试应用一个空的历史状态");
            return;
        }

        if (selectionManager == null) {
            LOGGER.error("[SelectionHistoryPanel] SelectionManager 未初始化，无法应用状态");
            return;
        }

        try {
            Set<BlockPos> blocks = state.getSelectedBlocks();
            if (blocks == null) {
                LOGGER.warn("[SelectionHistoryPanel] 历史状态缺少方块数据");
                return;
            }

            selectionManager.clearSelection();
            selectionManager.addAllToSelection(blocks);

            LOGGER.info("[SelectionHistoryPanel] 成功应用历史状态，包含 {} 个方块", state.size());
        } catch (Exception e) {
            LOGGER.error("[SelectionHistoryPanel] 应用选择状态时发生严重错误", e);
        }
    }

    private String formatTime(long timestamp) {
        return TIME_FORMATTER.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()));
    }

    private int adjustColorAlpha(float alpha) {
        int r = (-1 >> 16) & 0xFF;
        int g = (-1 >> 8) & 0xFF;
        int b = 0xFF;
        int a = (int) (alpha * 255);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
