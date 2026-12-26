package com.director.ui.actor.pose;

import com.director.actor.prop.PropEventParameters;
import com.director.timeline.model.entity.EntityActionClip;
import imgui.ImGui;
import java.util.Map;

/** Shared controls; callers commit their existing event parameter transaction. */
public final class ActorGripControls {
    private ActorGripControls() {}

    public static void render(Map<String, Object> params) {
        render(null, params);
    }

    public static void render(EntityActionClip.ActionType type, Map<String, Object> params) {
        String slotKey = type == EntityActionClip.ActionType.SWITCH_PROP
                ? "newSlot"
                : type == EntityActionClip.ActionType.ATTACH_PROP
                        ? "slot"
                        : (params.containsKey("newSlot") ? "newSlot" : "slot");
        String slot = String.valueOf(params.getOrDefault(slotKey, ""));
        if (!"BOTH_HANDS".equals(slot)) {
            PropEventParameters.GRIP_KEYS.forEach(params::remove);
            ImGui.textDisabled(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.switch_hint"));
            return;
        }
        boolean enabled = Boolean.TRUE.equals(params.get("gripEnabled"));
        if (ImGui.checkbox(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.enabled") + "##gripEnabled", enabled)) {
            enabled = !enabled;
            params.put("gripEnabled", enabled);
        }
        if (!enabled) return;
        float[] weight = {value(params, "gripWeight", 1)};
        boolean wChanged = ImGui.sliderFloat(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.weight") + "##gripWeight", weight, 0, 1);
        if (com.director.ui.properties.NumericFieldReset.apply(weight, 1f)) wChanged = true;
        com.director.ui.properties.NumericFieldReset.tip("1");
        if (wChanged) params.put("gripWeight", Math.clamp(weight[0], 0f, 1f));
        vector(params, "rightGrip", com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.right"), -.25f, 0, 0);
        vector(params, "leftGrip", com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.left"), .25f, 0, 0);
        vector(params, "elbowPole", com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.pole"), 0, -1, -1);
        ImGui.textWrapped(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.grip.hint"));
    }

    private static void vector(Map<String, Object> p, String key, String label, float x, float y, float z) {
        float[] v = {value(p, key + "X", x), value(p, key + "Y", y), value(p, key + "Z", z)};
        boolean changed = ImGui.dragFloat3(label + "##" + key, v, 0.02f, -4f, 4f, "%.2f");
        if (com.director.ui.properties.NumericFieldReset.requested()) {
            v[0] = x; v[1] = y; v[2] = z;
            changed = true;
        }
        com.director.ui.properties.NumericFieldReset.tip(String.format("%.2f, %.2f, %.2f", x, y, z));
        if (changed) {
            p.put(key + "X", v[0]);
            p.put(key + "Y", v[1]);
            p.put(key + "Z", v[2]);
        }
    }

    private static float value(Map<String, Object> p, String key, float fallback) {
        return p.get(key) instanceof Number n ? n.floatValue() : fallback;
    }
}
