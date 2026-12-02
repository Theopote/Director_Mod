package com.director.ui.timeline.ui;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.util.UIUtils;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiInputTextFlags;
import imgui.flag.ImGuiKey;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.ImString;

import java.util.OptionalDouble;

final class TimelineTimecodeField {
    private final ImString draft = UIUtils.createInputBuffer(32);
    private boolean editing;
    private boolean focusRequested;
    private boolean edited;
    private boolean invalid;

    boolean drag(String id, float[] value, float speed, float min, float max) {
        return render(id, value, speed, min, max, false);
    }

    boolean slider(String id, float[] value, float min, float max) {
        return render(id, value, 0f, min, max, true);
    }

    private boolean render(String id, float[] value, float speed, float min, float max, boolean slider) {
        boolean invalidStylePushed = invalid;
        if (invalidStylePushed) {
            ImGui.pushStyleColor(ImGuiCol.FrameBg, 0.45f, 0.12f, 0.12f, 1f);
        }
        try {
            if (editing) {
                return renderInput(id, value, min, max);
            }
            String display = TimelineTimecode.format(value[0]);
            int flags = ImGuiSliderFlags.NoInput | ImGuiSliderFlags.NoRoundToFormat;
            boolean changed = slider
                    ? ImGui.sliderFloat(id, value, min, max, display, flags)
                    : ImGui.dragFloat(id, value, speed, min, max, display, flags);
            if (changed) {
                invalid = false;
            }
            if (ImGui.isItemHovered()
                    && (ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left)
                    || ImGui.getIO().getKeyCtrl() && ImGui.isMouseClicked(ImGuiMouseButton.Left))) {
                draft.set(TimelineTimecode.format(value[0]));
                editing = true;
                edited = false;
                invalid = false;
                focusRequested = true;
            }
            return changed;
        } finally {
            if (invalidStylePushed) {
                ImGui.popStyleColor();
            }
        }
    }

    private boolean renderInput(String id, float[] value, float min, float max) {
        if (focusRequested) {
            ImGui.setKeyboardFocusHere();
            focusRequested = false;
        }
        UIUtils.exposeInputBufferCapacity(draft);
        edited |= ImGui.inputText(id + "_input", draft, ImGuiInputTextFlags.AutoSelectAll);
        boolean active = ImGui.isItemActive();
        boolean deactivated = ImGui.isItemDeactivated();
        int escapeKey = ImGui.getKeyIndex(ImGuiKey.Escape);
        if ((active || deactivated) && escapeKey >= 0 && ImGui.isKeyPressed(escapeKey)) {
            editing = false;
            invalid = false;
            return false;
        }
        int enterKey = ImGui.getKeyIndex(ImGuiKey.Enter);
        boolean enter = (active || deactivated) && enterKey >= 0 && ImGui.isKeyPressed(enterKey);
        if (!enter && !deactivated) {
            return false;
        }
        if (!edited) {
            editing = false;
            invalid = false;
            return false;
        }
        OptionalDouble parsed = TimelineTimecode.parse(UIUtils.readInputBuffer(draft));
        if (parsed.isEmpty() || parsed.getAsDouble() < min || parsed.getAsDouble() > max) {
            invalid = true;
            if (enter) {
                focusRequested = true;
            } else {
                editing = false;
            }
            return false;
        }
        value[0] = (float) parsed.getAsDouble();
        editing = false;
        invalid = false;
        return true;
    }

    void showTooltip(String hint, float min, float max) {
        if (invalid && (ImGui.isItemHovered() || ImGui.isItemActive())) {
            ImGui.setTooltip(DirectorI18n.translate(DirectorLang.Timeline.TIMECODE_INVALID,
                    TimelineTimecode.format(min), TimelineTimecode.format(max)));
        } else if (ImGui.isItemHovered()) {
            ImGui.setTooltip(hint);
        }
    }
}
