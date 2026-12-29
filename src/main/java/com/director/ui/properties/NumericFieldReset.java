package com.director.ui.properties;

import com.director.i18n.ActorPropertyAdapterI18n;
import imgui.ImGui;
import imgui.flag.ImGuiMouseButton;

/** Right-click on a drag or slider restores one neutral value. Text fields keep their edit menu. */
public final class NumericFieldReset {
    private NumericFieldReset() {}

    public static boolean requested() {
        try {
            return ImGui.isItemClicked(ImGuiMouseButton.Right) && !ImGui.isItemActive();
        } catch (Throwable unavailable) {
            // Headless / no ImGui context — treat as no gesture.
            return false;
        }
    }

    public static boolean apply(float[] value, float fallback) {
        // Equality first — headless tests can assert no-op without touching ImGui.
        if (value == null || value.length == 0 || value[0] == fallback) return false;
        if (!requested()) return false;
        value[0] = fallback;
        return true;
    }

    public static boolean apply(int[] value, int fallback) {
        if (value == null || value.length == 0 || value[0] == fallback) return false;
        if (!requested()) return false;
        value[0] = fallback;
        return true;
    }

    public static boolean applyVec(float[] values, float... fallbacks) {
        if (values == null || fallbacks == null || values.length != fallbacks.length) return false;
        boolean needsReset = false;
        for (int i = 0; i < values.length; i++) {
            if (values[i] != fallbacks[i]) { needsReset = true; break; }
        }
        if (!needsReset || !requested()) return false;
        System.arraycopy(fallbacks, 0, values, 0, values.length);
        return true;
    }

    public static boolean applyAll(float[] values, float fallback) {
        if (values == null) return false;
        boolean needsReset = false;
        for (float v : values) {
            if (v != fallback) { needsReset = true; break; }
        }
        if (!needsReset || !requested()) return false;
        boolean changed = false;
        for (int i = 0; i < values.length; i++) {
            if (values[i] != fallback) {
                values[i] = fallback;
                changed = true;
            }
        }
        return changed;
    }

    public static void tip(String shown) {
        hover(null, shown);
    }

    public static void hover(String detail, String shown) {
        try {
            if (!ImGui.isItemHovered()) return;
            String reset = ActorPropertyAdapterI18n.tr("gui.director.actor.numeric.reset_tip", shown);
            ImGui.setTooltip(detail == null || detail.isBlank() ? reset : detail + "\n" + reset);
        } catch (Throwable ignored) {
            // Headless / no ImGui context.
        }
    }
}
