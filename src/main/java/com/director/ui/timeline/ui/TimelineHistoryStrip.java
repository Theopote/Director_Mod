package com.director.ui.timeline.ui;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImString;

import java.util.Locale;

/** Lists the recent undo stack and the grayed redo future. Clicking a row jumps there. */
public final class TimelineHistoryStrip {
    private final ImString filter = new ImString(128);

    public void render(TimelineCommandHistory history) {
        if (history == null) return;
        ImGui.inputTextWithHint("##timelineHistoryFilter",
                DirectorI18n.translate(DirectorLang.Timeline.HISTORY_FILTER), filter);
        ImGui.textDisabled(history.canUndo()
                ? DirectorI18n.translate(DirectorLang.Timeline.HISTORY_CAN_UNDO)
                : DirectorI18n.translate(DirectorLang.Timeline.HISTORY_NOTHING));
        float height = Math.max(20f, ImGui.getContentRegionAvailY());
        if (!ImGui.beginChild("##timelineHistory", 0f, height, true)) {
            ImGui.endChild();
            return;
        }
        var rows = history.visibleHistory(30);
        String query = filter.get().trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (int index = 0; index < rows.size(); index++) {
            var row = rows.get(index);
            String description = row.description() == null ? "" : row.description();
            if (!query.isEmpty() && !description.toLowerCase(Locale.ROOT).contains(query)) continue;
            shown++;
            if (row.future()) ImGui.pushStyleColor(ImGuiCol.Text, 0.55f, 0.55f, 0.55f, 1f);
            String label = description + "##history" + index;
            if (ImGui.selectable(label, row.current())) history.jump(row.distance());
            if (row.future()) ImGui.popStyleColor();
        }
        if (shown == 0) ImGui.textDisabled(DirectorI18n.translate(DirectorLang.Timeline.HISTORY_EMPTY));
        ImGui.endChild();
    }
}
