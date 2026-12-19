package com.director.ui.timeline.ui;

import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImString;

import java.util.Locale;

/** Lists the recent undo stack and the grayed redo future. Clicking a row jumps there. */
public final class TimelineHistoryStrip {
    private static final int MAX_VISIBLE_ROWS = 100;
    private final ImString filter = new ImString(128);

    public void render(TimelineCommandHistory history) {
        if (history == null) return;

        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            InlineNotice.drawReason("视频导出中，历史跳转已锁定");
            ImGui.spacing();
        }

        // 顶部快捷操作栏：撤销 / 重做（2 列等宽）
        float spacing = UITheme.Spacing.SMALL;
        float btnW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spacing) * 0.5f);
        float btnH = UITheme.Spacing.BUTTON_HEIGHT;

        ImGui.beginDisabled(exporting || !history.canUndo());
        try {
            if (ImGui.button(Icons.UNDO + " " + DirectorI18n.translate(DirectorLang.Menu.EDIT_UNDO) + "##histStripUndo", btnW, btnH)) {
                history.undo();
            }
        } finally {
            ImGui.endDisabled();
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(DirectorI18n.translate(DirectorLang.Menu.EDIT_UNDO) + " (Ctrl+Z)");
        }

        ImGui.sameLine(0f, spacing);
        ImGui.beginDisabled(exporting || !history.canRedo());
        try {
            if (ImGui.button(Icons.REDO + " " + DirectorI18n.translate(DirectorLang.Menu.EDIT_REDO) + "##histStripRedo", btnW, btnH)) {
                history.redo();
            }
        } finally {
            ImGui.endDisabled();
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(DirectorI18n.translate(DirectorLang.Menu.EDIT_REDO) + " (Ctrl+Y / Ctrl+Shift+Z)");
        }

        // 全宽过滤输入框 + 条件显示一键清空按钮
        boolean hasFilter = !filter.get().isBlank();
        float clearBtnSize = ImGui.getFrameHeight();
        float inputW = hasFilter
                ? Math.max(UITheme.scaled(64f), ImGui.getContentRegionAvailX() - clearBtnSize - spacing)
                : -1f;
        ImGui.setNextItemWidth(inputW);
        ImGui.inputTextWithHint("##timelineHistoryFilter",
                DirectorI18n.translate(DirectorLang.Timeline.HISTORY_FILTER), filter);
        if (hasFilter) {
            ImGui.sameLine(0f, spacing);
            if (ImGui.button(Icons.DELETE + "##clearHistoryFilter", clearBtnSize, clearBtnSize)) {
                filter.set("");
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip("清空过滤条件");
            }
        }

        String statusHint = history.canUndo()
                ? DirectorI18n.translate(DirectorLang.Timeline.HISTORY_CAN_UNDO)
                : DirectorI18n.translate(DirectorLang.Timeline.HISTORY_NOTHING);
        ImGui.textDisabled(String.format(Locale.ROOT, "%s (%d/%d)",
                statusHint, history.getUndoSize(), history.getRedoSize()));

        float height = Math.max(UITheme.scaled(48f), ImGui.getContentRegionAvailY());
        if (ImGui.beginChild("##timelineHistory", 0f, height, true)) {
            try {
                var rows = history.visibleHistory(MAX_VISIBLE_ROWS);
                String query = filter.get().trim().toLowerCase(Locale.ROOT);
                int shown = 0;
                for (int index = 0; index < rows.size(); index++) {
                    var row = rows.get(index);
                    String description = row.description() == null ? "" : row.description();
                    if (!query.isEmpty() && !description.toLowerCase(Locale.ROOT).contains(query)) {
                        continue;
                    }
                    shown++;
                    boolean future = row.future();
                    boolean current = row.current();
                    if (future) {
                        ImGui.pushStyleColor(ImGuiCol.Text, 0.55f, 0.55f, 0.55f, 1f);
                    }
                    boolean clicked;
                    try {
                        String prefix = current ? Icons.PLAY + " " : "   ";
                        String label = prefix + description + "##history" + index;
                        clicked = ImGui.selectable(label, current);
                    } finally {
                        if (future) {
                            ImGui.popStyleColor();
                        }
                    }

                    if (ImGui.isItemHovered()) {
                        ImGui.beginTooltip();
                        ImGui.pushTextWrapPos(UITheme.scaled(320f));
                        ImGui.textUnformatted(description);
                        int steps = Math.abs(row.distance());
                        if (current) {
                            ImGui.textDisabled("当前状态");
                        } else if (future) {
                            ImGui.textDisabled(String.format(Locale.ROOT, "点击重做 %d 步", steps));
                        } else if (steps > 0) {
                            ImGui.textDisabled(String.format(Locale.ROOT, "点击撤销 %d 步", steps));
                        }
                        ImGui.popTextWrapPos();
                        ImGui.endTooltip();
                    }

                    if (clicked && !exporting) {
                        history.jump(row.distance());
                        break;
                    }
                }
                if (shown == 0) {
                    ImGui.textDisabled(DirectorI18n.translate(DirectorLang.Timeline.HISTORY_EMPTY));
                }
            } finally {
                ImGui.endChild();
            }
        } else {
            ImGui.endChild();
        }
    }
}
