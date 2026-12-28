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

/** Live-previewable light rig controls with right-click reset to defaults and atomic Undo. */
final class LightRigControls {
    private PointLight source;
    private final ImString name=new ImString(256);
    private boolean nameActive;
    private final ImBoolean spot=new ImBoolean();
    private final float[] angle={45},softness={.3f},size={0};
    private final float[] spotYaw={0},spotPitch={0};
    private UUID target;

    void render(PointLight light,boolean locked) {
        if (light == null) return;
        var model=PointLightEditor.model();
        if (model == null) return;
        Object selPayload = com.director.core.DirectorServices.isInitialized()
                ? com.director.core.DirectorServices.get().uiSelection().getSelectionPayload() : null;
        float currentTime = model.getCurrentTime();
        PointLight effective = LightEditContext.resolveEffectiveLight(model, light.id(), selPayload, currentTime);
        if (effective == null) effective = light;
        if(!light.equals(source)) {
            source=light;
            if (!nameActive) name.set(light.name());
            spot.set(light.rig().spotlight());
            angle[0]=light.rig().angle();softness[0]=light.rig().softness();size[0]=light.rig().emitterSize();
            target=light.rig().actorId();
        }
        spotYaw[0] = effective.yaw();
        spotPitch[0] = effective.pitch();
        if (locked) PointLightParameterEditing.finish();
        ImGui.beginDisabled(locked);

        boolean previewChanged = false;
        boolean sliderActive = false;
        boolean commitImmediate = false;
        UUID previousTarget = light.rig().actorId();

        PropertyRow.field(LightsPanel.tr("name"));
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

        boolean supportsSpotlight = light.type() != LightType.LINE;
        if (!supportsSpotlight) spot.set(false);
        ImGui.beginDisabled(!supportsSpotlight);
        PropertyRow.label(LightsPanel.tr("spotlight"));
        if (ImGui.checkbox("##light_rig_spot", spot)) {
            previewChanged = true;
            commitImmediate = true;
        }
        if (!supportsSpotlight && ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip("线光源暂不支持聚光模式");
        }
        ImGui.endDisabled();

        ImGui.beginDisabled(!supportsSpotlight || !spot.get());
        PropertyRow.field(LightsPanel.tr("cone_angle"));
        previewChanged |= ImGui.sliderFloat("##light_rig_angle", angle, 1, 175, "%.1f");
        sliderActive |= ImGui.isItemActive();
        commitImmediate |= ImGui.isItemDeactivatedAfterEdit();
        if (!locked && LightParameterControls.resetOnRightClick(angle, 45f)) {
            previewChanged = true; commitImmediate = true;
        }

        PropertyRow.field(LightsPanel.tr("cone_softness"));
        previewChanged |= ImGui.sliderFloat("##light_rig_softness", softness, 0, 1, "%.2f");
        sliderActive |= ImGui.isItemActive();
        commitImmediate |= ImGui.isItemDeactivatedAfterEdit();
        if (!locked && LightParameterControls.resetOnRightClick(softness, 0.3f)) {
            previewChanged = true; commitImmediate = true;
        }

        // Show spotlight direction controls directly under Enable Spotlight / Cone / Softness
        boolean dirChanged = false;
        boolean dirActive = false;
        boolean dirCommit = false;
        if (supportsSpotlight && spot.get()) {
            PropertyRow.field(LightsPanel.tr("yaw"));
            dirChanged |= ImGui.sliderFloat("##light_rig_yaw", spotYaw, -180, 180, "%.1f");
            dirActive |= ImGui.isItemActive();
            dirCommit |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && LightParameterControls.resetOnRightClick(spotYaw, 0f)) {
                dirChanged = true; dirCommit = true;
            }
            PropertyRow.field(LightsPanel.tr("pitch"));
            dirChanged |= ImGui.sliderFloat("##light_rig_pitch", spotPitch, -90, 90, "%.1f");
            dirActive |= ImGui.isItemActive();
            dirCommit |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && LightParameterControls.resetOnRightClick(spotPitch, 0f)) {
                dirChanged = true; dirCommit = true;
            }
            float spx = ImGui.getStyle().getItemSpacing().x;
            float halfW = Math.max(com.director.ui.theme.UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
            float btnH = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
            if (ImGui.button("对齐当前视角##rig_align_cam", halfW, btnH)) {
                var client = net.minecraft.client.MinecraftClient.getInstance();
                if (client != null && client.gameRenderer != null && client.gameRenderer.getCamera() != null) {
                    var cam = client.gameRenderer.getCamera();
                    float w = (-cam.getYaw()) % 360f;
                    if (w >= 180f) w -= 360f;
                    if (w < -180f) w += 360f;
                    spotYaw[0] = w;
                    spotPitch[0] = Math.max(-90f, Math.min(90f, cam.getPitch()));
                    dirChanged = true; dirCommit = true;
                }
            }
            ImGui.sameLine();
            boolean pickingAim = PointLightController.get().isAimPicking();
            if (ImGui.button((pickingAim ? "取消拾取目标" : "拾取照射目标") + "##rig_pick_aim", halfW, btnH)) {
                if (pickingAim) PointLightController.get().cancelAimPicking();
                else PointLightController.get().startAimPicking();
            }
        }
        ImGui.endDisabled();

        PropertyRow.field(LightsPanel.tr("emitter_size"));
        previewChanged |= ImGui.sliderFloat("##light_rig_size", size, 0, 8, "%.2f");
        sliderActive |= ImGui.isItemActive();
        commitImmediate |= ImGui.isItemDeactivatedAfterEdit();
        if (!locked && LightParameterControls.resetOnRightClick(size, 0f)) {
            previewChanged = true; commitImmediate = true;
        }

        var ids=new ArrayList<UUID>();var labels=new ArrayList<String>();
        ids.add(null);labels.add(LightsPanel.tr("follow_none"));
        ids.add(LightAttachments.CAMERA);labels.add(LightsPanel.tr("follow_camera"));
        for(var track:model.getTracks()) {
            var actor=track.getActorTrackPayload();
            if(actor==null || actor.getActorRef()==null) continue;
            UUID id=actor.getActorRef().getActorId();
            if(!ids.contains(id)) {ids.add(id);labels.add(actor.getDisplayName());}
        }
        if(target!=null && !ids.contains(target)) {ids.add(target);labels.add(LightsPanel.tr("follow_missing"));}
        int resolvedIdx = Math.max(0, ids.indexOf(target));
        var index=new ImInt(resolvedIdx);
        PropertyRow.field(LightsPanel.tr("follow"));
        if(ImGui.combo("##light_rig_follow",index,labels.toArray(String[]::new))) {
            int picked = Math.max(0, Math.min(index.get(), ids.size() - 1));
            target=ids.get(picked);
            previewChanged = true;
            commitImmediate = true;
        }
        ImGui.textWrapped(LightsPanel.tr("rig_hint"));

        if (previewChanged && !locked) {
            float safeAngle = Float.isFinite(angle[0]) ? Math.max(1f, Math.min(175f, angle[0])) : light.rig().angle();
            float safeSoft = Float.isFinite(softness[0]) ? Math.max(0f, Math.min(1f, softness[0])) : light.rig().softness();
            float safeSize = Float.isFinite(size[0]) ? Math.max(0f, Math.min(8f, size[0])) : light.rig().emitterSize();
            var nextRig = new LightRig(spot.get(), safeAngle, safeSoft, safeSize, target);
            var next = light.withRig(nextRig);
            if (!Objects.equals(target, previousTarget)) {
                next = next.at(0, 0, 0);
            }
            if (!next.equals(light)) {
                PointLightController.get().cancelDrag();
                PointLightParameterEditing.preview(model, next);
                source = next;
            }
        }
        if (dirChanged && !locked) {
            float safeYaw = Float.isFinite(spotYaw[0]) ? Math.max(-180f, Math.min(180f, spotYaw[0])) : effective.yaw();
            float safePitch = Float.isFinite(spotPitch[0]) ? Math.max(-90f, Math.min(90f, spotPitch[0])) : effective.pitch();
            var res = LightEditContext.resolveAutoKeyTarget(model, light.id(), selPayload, currentTime);
            if (res.status() == LightEditContext.AutoKeyStatus.TARGET) {
                PointLight aimed = effective.area(effective.width(), effective.height(), safeYaw, safePitch);
                PointLightController.get().cancelDrag();
                PointLightParameterEditing.previewAutoKey(model, res.track(), res.clip(), currentTime, aimed);
            } else if (res.status() == LightEditContext.AutoKeyStatus.NONE) {
                PointLight aimed = light.area(light.width(), light.height(), safeYaw, safePitch);
                if (!aimed.equals(light)) {
                    PointLightController.get().cancelDrag();
                    PointLightParameterEditing.preview(model, aimed);
                    source = aimed;
                }
            }
        }
        if ((commitImmediate || dirCommit) || (!sliderActive && !dirActive)) {
            PointLightParameterEditing.finish();
        }
        ImGui.endDisabled();
    }
}
