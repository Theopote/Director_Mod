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
            size[0]=light.rig().emitterSize();
            target=light.rig().actorId();
        }
        angle[0] = effective.rig().angle();
        softness[0] = effective.rig().softness();
        spotYaw[0] = effective.yaw();
        spotPitch[0] = effective.pitch();
        // D-05: Determine whether animated spotlight controls (angle/softness/yaw/pitch) are blocked
        // when a keyed clip is selected and playhead is outside its interval.
        boolean selectedClipOutside = selPayload instanceof LightTimelineClip selClip
                && light.id().equals(selClip.lightId())
                && !selClip.getClipKeyframes().isEmpty()
                && (currentTime < selClip.getStartTime() || currentTime > selClip.getEndTime());
        if (locked) PointLightParameterEditing.finish();
        ImGui.beginDisabled(locked);

        boolean previewChanged = false;
        boolean sliderActive = false;
        boolean commitImmediate = false;
        boolean coneDirChanged = false;
        boolean coneDirActive = false;
        boolean coneDirCommit = false;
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

        ImGui.beginDisabled(!supportsSpotlight || !spot.get() || selectedClipOutside);
        PropertyRow.field(LightsPanel.tr("cone_angle"));
        coneDirChanged |= ImGui.sliderFloat("##light_rig_angle", angle, 1, 175, "%.1f");
        coneDirActive |= ImGui.isItemActive();
        coneDirCommit |= ImGui.isItemDeactivatedAfterEdit();
        if (!locked && !selectedClipOutside && LightParameterControls.resetOnRightClick(angle, 45f)) {
            coneDirChanged = true; coneDirCommit = true;
        }

        PropertyRow.field(LightsPanel.tr("cone_softness"));
        coneDirChanged |= ImGui.sliderFloat("##light_rig_softness", softness, 0, 1, "%.2f");
        coneDirActive |= ImGui.isItemActive();
        coneDirCommit |= ImGui.isItemDeactivatedAfterEdit();
        if (!locked && !selectedClipOutside && LightParameterControls.resetOnRightClick(softness, 0.3f)) {
            coneDirChanged = true; coneDirCommit = true;
        }

        // Show spotlight direction controls directly under Enable Spotlight / Cone / Softness
        if (supportsSpotlight && spot.get()) {
            PropertyRow.field(LightsPanel.tr("yaw"));
            coneDirChanged |= ImGui.sliderFloat("##light_rig_yaw", spotYaw, -180, 180, "%.1f");
            coneDirActive |= ImGui.isItemActive();
            coneDirCommit |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && !selectedClipOutside && LightParameterControls.resetOnRightClick(spotYaw, 0f)) {
                coneDirChanged = true; coneDirCommit = true;
            }
            PropertyRow.field(LightsPanel.tr("pitch"));
            coneDirChanged |= ImGui.sliderFloat("##light_rig_pitch", spotPitch, -90, 90, "%.1f");
            coneDirActive |= ImGui.isItemActive();
            coneDirCommit |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && !selectedClipOutside && LightParameterControls.resetOnRightClick(spotPitch, 0f)) {
                coneDirChanged = true; coneDirCommit = true;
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
                    coneDirChanged = true; coneDirCommit = true;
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
        if (supportsSpotlight && spot.get() && selectedClipOutside) {
            ImGui.textDisabled("播放头在片段范围外，无法写入动画方向/张角");
        }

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
            float safeSize = Float.isFinite(size[0]) ? Math.max(0f, Math.min(8f, size[0])) : light.rig().emitterSize();
            var nextRig = new LightRig(spot.get(), light.rig().angle(), light.rig().softness(), safeSize, target);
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
        if (coneDirChanged && !locked && !selectedClipOutside) {
            float safeAngle = Float.isFinite(angle[0]) ? Math.max(1f, Math.min(175f, angle[0])) : effective.rig().angle();
            float safeSoft = Float.isFinite(softness[0]) ? Math.max(0f, Math.min(1f, softness[0])) : effective.rig().softness();
            float safeYaw = Float.isFinite(spotYaw[0]) ? Math.max(-180f, Math.min(180f, spotYaw[0])) : effective.yaw();
            float safePitch = Float.isFinite(spotPitch[0]) ? Math.max(-90f, Math.min(90f, spotPitch[0])) : effective.pitch();
            PointLight updatedEffective = effective
                    .area(effective.width(), effective.height(), safeYaw, safePitch)
                    .withRig(effective.rig().withCone(safeAngle, safeSoft));
            // D-05: Route through unified Phase 2.10-C edit target resolution
            if (LightEditContext.isPinnedToSelectedKeyframe(model, light.id(), selPayload, currentTime)) {
                LightKeyframe lk = (LightKeyframe) selPayload;
                for (var t : model.getTracks()) for (var c : t.getClips()) {
                    if (c instanceof LightTimelineClip lc && lc.getClipKeyframes().contains(lk)
                            && !LightEditContext.isClipEditLocked(model, t, lc)) {
                        PointLightController.get().cancelDrag();
                        PointLightParameterEditing.previewKey(model, lc, lk, updatedEffective);
                        break;
                    }
                }
            } else {
                var res = LightEditContext.resolveAutoKeyTarget(model, light.id(), selPayload, currentTime);
                if (res.status() == LightEditContext.AutoKeyStatus.TARGET) {
                    PointLightController.get().cancelDrag();
                    PointLightParameterEditing.previewAutoKey(model, res.track(), res.clip(), currentTime, updatedEffective);
                } else if (res.status() == LightEditContext.AutoKeyStatus.NONE) {
                    PointLight updatedBase = light
                            .area(light.width(), light.height(), safeYaw, safePitch)
                            .withRig(light.rig().withCone(safeAngle, safeSoft));
                    if (!updatedBase.equals(light)) {
                        PointLightController.get().cancelDrag();
                        PointLightParameterEditing.preview(model, updatedBase);
                        source = updatedBase;
                    }
                }
            }
        }
        if ((commitImmediate || coneDirCommit) || (!sliderActive && !coneDirActive)) {
            PointLightParameterEditing.finishParameterEdits();
        }
        ImGui.endDisabled();
    }
}
