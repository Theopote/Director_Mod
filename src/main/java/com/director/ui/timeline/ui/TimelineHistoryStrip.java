package com.director.ui.timeline.ui;

import com.director.ui.timeline.commands.TimelineCommandHistory;
import imgui.ImGui;
import imgui.flag.ImGuiCol;

/** Lists the recent undo stack and the grayed redo future. Clicking a row jumps there. */
public final class TimelineHistoryStrip {
    private boolean open;

    public void render(TimelineCommandHistory history) {
        if (history == null) return;
        if (ImGui.smallButton(open ? "历史 ▾" : "历史 ▸")) open = !open;
        ImGui.sameLine();
        ImGui.textDisabled(history.canUndo() ? "当前可撤销" : "没有可撤销操作");
        if (!open) return;
        if (!ImGui.beginChild("##timelineHistory", 0f, 132f, true)) {
            ImGui.endChild();
            return;
        }
        var rows = history.visibleHistory(30);
        if (rows.isEmpty()) ImGui.textDisabled("还没有操作");
        for (int index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            if (row.future()) ImGui.pushStyleColor(ImGuiCol.Text, 0.55f, 0.55f, 0.55f, 1f);
            String label = row.description() + "##history" + index;
            if (ImGui.selectable(label, row.current())) history.jump(row.distance());
            if (row.future()) ImGui.popStyleColor();
        }
        ImGui.endChild();
    }
}
