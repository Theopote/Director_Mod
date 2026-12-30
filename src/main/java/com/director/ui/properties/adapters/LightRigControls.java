package com.director.ui.properties.adapters;

import com.director.lighting.*;
import com.director.ui.lighting.PointLightController;
import com.director.ui.lighting.PointLightEditor;
import com.director.ui.lighting.PointLightParameterEditing;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.PropertyRow;
import imgui.ImGui;
import imgui.type.*;

import java.util.*;

/**
 * Live-previewable object-level light rig controls (name, spotlight toggle, emitter size, actor/camera binding).
 * Phase 2.10-E.1 (E1-01): Animatable spotlight cone & orientation controls live exclusively in
 * {@link LightParameterControls} to eliminate duplicate controls and clarify property ownership.
 */
final class LightRigControls {
    private PointLight source;
    private final ImString name = new ImString(256);
    private boolean nameActive;
    private final ImBoolean spot = new ImBoolean();
    private final float[] size = {0};
    private UUID target;

    void render(PointLight light, boolean locked) {
        if (light == null) return;
        var model = PointLightEditor.model();
        if (model == null) return;
        boolean sameLight = source != null && source.id().equals(light.id());
        if (!sameLight || !light.equals(source)) {
            source = light;
            if (!sameLight || !nameActive) {
                name.set(light.name());
                if (!sameLight) nameActive = false;
            }
            spot.set(light.rig().spotlight());
            size[0] = light.rig().emitterSize();
            target = light.rig().actorId();
        }
        if (locked) PointLightParameterEditing.finish();

        boolean previewChanged = false;
        boolean sliderActive = false;
        boolean commitImmediate = false;
        UUID previousTarget = light.rig().actorId();

        ImGui.beginDisabled(locked);
        try {
            PropertyRow.field(LightsPanel.tr("name"));
            ImGui.pushID(light.id().toString());
            try {
                ImGui.inputText("##light_rig_name", name);
                nameActive = ImGui.isItemActive();
                if (ImGui.isItemDeactivatedAfterEdit() && !locked) {
                    String trimmed = name.get().trim();
                    if (!trimmed.isEmpty() && !trimmed.equals(light.name())) {
                        PointLightController.get().cancelDrag();
                        var next = light.named(trimmed);
                        PointLightEditor.change(model, light, next);
                        source = next;
                        light = next;
                    } else {
                        name.set(light.name());
                    }
                }
            } finally {
                ImGui.popID();
            }

            boolean supportsSpotlight = light.type() != LightType.LINE;
            if (!supportsSpotlight) spot.set(false);
            ImGui.beginDisabled(!supportsSpotlight);
            try {
                PropertyRow.label(LightsPanel.tr("spotlight"));
                if (ImGui.checkbox("##light_rig_spot", spot)) {
                    previewChanged = true;
                    commitImmediate = true;
                }
                if (!supportsSpotlight && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                    ImGui.setTooltip(LightsPanel.tr("line_no_spotlight"));
                }
            } finally {
                ImGui.endDisabled();
            }

            PropertyRow.field(LightsPanel.tr("emitter_size"));
            previewChanged |= ImGui.sliderFloat("##light_rig_size", size, 0, 8, "%.2f");
            sliderActive |= ImGui.isItemActive();
            commitImmediate |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && LightParameterControls.resetOnRightClick(size, 0f)) {
                previewChanged = true;
                commitImmediate = true;
            }

            var ids = new ArrayList<UUID>();
            var labels = new ArrayList<String>();
            ids.add(null);
            labels.add(LightsPanel.tr("follow_none"));
            ids.add(LightAttachments.CAMERA);
            labels.add(LightsPanel.tr("follow_camera"));
            for (var track : model.getTracks()) {
                var actor = track.getActorTrackPayload();
                if (actor == null || actor.getActorRef() == null) continue;
                UUID id = actor.getActorRef().getActorId();
                if (!ids.contains(id)) {
                    ids.add(id);
                    labels.add(actor.getDisplayName());
                }
            }
            if (target != null && !ids.contains(target)) {
                ids.add(target);
                labels.add(LightsPanel.tr("follow_missing"));
            }
            int resolvedIdx = Math.max(0, ids.indexOf(target));
            var index = new ImInt(resolvedIdx);
            PropertyRow.field(LightsPanel.tr("follow"));
            if (ImGui.combo("##light_rig_follow", index, labels.toArray(String[]::new))) {
                int picked = Math.max(0, Math.min(index.get(), ids.size() - 1));
                target = ids.get(picked);
                previewChanged = true;
                commitImmediate = true;
            }
            ImGui.textWrapped(LightsPanel.tr("rig_hint"));

            if (previewChanged && !locked) {
                float safeSize = Float.isFinite(size[0]) ? Math.max(0f, Math.min(8f, size[0])) : light.rig().emitterSize();
                var nextRig = new LightRig(spot.get(), light.rig().angle(), light.rig().softness(), safeSize, target);
                var next = light.withRig(nextRig);
                if (!Objects.equals(target, previousTarget)) {
                    if (target == null) {
                        // Unbinding from actor/camera: keep current world-space transform instead of teleporting to (0,0,0).
                        var worldLight = LightAttachments.resolve(model, light);
                        if (worldLight != null) {
                            next = worldLight.withRig(nextRig);
                        } else {
                            var client = net.minecraft.client.MinecraftClient.getInstance();
                            if (client != null && client.player != null) {
                                var pos = client.player.getEntityPos();
                                next = next.at(pos.x, pos.y + 1.5, pos.z);
                            }
                        }
                    } else {
                        next = next.at(0, 0, 0);
                    }
                }
                if (!next.equals(light)) {
                    PointLightController.get().cancelDrag();
                    PointLightParameterEditing.preview(model, next);
                    source = next;
                }
            }
            if (commitImmediate || !sliderActive) {
                PointLightParameterEditing.finishParameterEdits();
            }
        } finally {
            ImGui.endDisabled();
        }
    }
}
