package com.director.ui.properties.adapters;

import com.director.lighting.LightEditContext;
import com.director.lighting.LightType;
import com.director.lighting.PointLight;
import com.director.ui.lighting.PointLightController;
import com.director.ui.panels.LightsPanel;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.type.ImBoolean;
import net.minecraft.client.MinecraftClient;

/** Shared controls for scene defaults and animated light values (including spotlight cone & aim). */
final class LightParameterControls {
    private PointLight source;
    private final float[] position = new float[3], brightness = new float[1], range = new float[1], falloff = new float[1];
    private final ImBoolean enabled = new ImBoolean();
    private final float[] width = new float[1], height = new float[1], yaw = new float[1], pitch = new float[1];
    private final float[] coneAngle = new float[1], coneSoftness = new float[1];

    public void render(PointLight current, boolean locked, java.util.function.Consumer<PointLight> preview, Runnable finish) {
        if (!current.equals(source)) {
            finish.run();
            source = current;
            position[0] = (float) current.x(); position[1] = (float) current.y(); position[2] = (float) current.z();
            brightness[0] = current.brightness(); range[0] = current.range(); falloff[0] = current.falloff();
            enabled.set(current.enabled()); width[0] = current.width(); height[0] = current.height();
            yaw[0] = current.yaw(); pitch[0] = current.pitch();
            coneAngle[0] = current.rig().angle(); coneSoftness[0] = current.rig().softness();
        }
        if (locked) finish.run();

        boolean changed = false;
        boolean active = false;
        boolean finished = false;
        boolean showAreaSize = current.type() == LightType.AREA;
        boolean showSpotlightCone = current.type() != LightType.LINE && current.rig().spotlight();
        boolean showOrientation = showAreaSize || showSpotlightCone;

        ImGui.beginDisabled(locked);
        try {
            PropertyRow.label(LightsPanel.tr("enabled"));
            changed = ImGui.checkbox("##light_enabled", enabled);
            active = ImGui.isItemActive();
            finished = ImGui.isItemDeactivatedAfterEdit();
            PropertyRow.field(LightsPanel.tr("position"));
            changed |= ImGui.inputFloat3("##light_position", position);
            active |= ImGui.isItemActive(); finished |= ImGui.isItemDeactivatedAfterEdit();
            PropertyRow.field(LightsPanel.tr("brightness"));
            changed |= ImGui.sliderFloat("##light_brightness", brightness, 0, 15);
            active |= ImGui.isItemActive(); finished |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && resetOnRightClick(brightness, 15f)) { changed = true; finished = true; }
            PropertyRow.field(LightsPanel.tr("range"));
            changed |= ImGui.sliderFloat("##light_range", range, 1, 32);
            active |= ImGui.isItemActive(); finished |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && resetOnRightClick(range, 8f)) { changed = true; finished = true; }
            PropertyRow.field(LightsPanel.tr("falloff"));
            changed |= ImGui.sliderFloat("##light_falloff", falloff, .25f, 4);
            active |= ImGui.isItemActive(); finished |= ImGui.isItemDeactivatedAfterEdit();
            if (!locked && resetOnRightClick(falloff, 1f)) { changed = true; finished = true; }

            if (showAreaSize) {
                PropertyRow.field(LightsPanel.tr("width"));
                changed |= ImGui.sliderFloat("##light_width", width, .1f, 64);
                active |= ImGui.isItemActive();
                finished |= ImGui.isItemDeactivatedAfterEdit();
                if (!locked && resetOnRightClick(width, 2f)) { changed = true; finished = true; }
                PropertyRow.field(LightsPanel.tr("height"));
                changed |= ImGui.sliderFloat("##light_height", height, .1f, 64);
                active |= ImGui.isItemActive();
                finished |= ImGui.isItemDeactivatedAfterEdit();
                if (!locked && resetOnRightClick(height, 2f)) { changed = true; finished = true; }
            }
            if (showSpotlightCone) {
                PropertyRow.field(LightsPanel.tr("cone_angle"));
                changed |= ImGui.sliderFloat("##light_cone_angle", coneAngle, 1, 175, "%.1f");
                active |= ImGui.isItemActive();
                finished |= ImGui.isItemDeactivatedAfterEdit();
                if (!locked && resetOnRightClick(coneAngle, 45f)) { changed = true; finished = true; }
                PropertyRow.field(LightsPanel.tr("cone_softness"));
                changed |= ImGui.sliderFloat("##light_cone_softness", coneSoftness, 0, 1, "%.2f");
                active |= ImGui.isItemActive();
                finished |= ImGui.isItemDeactivatedAfterEdit();
                if (!locked && resetOnRightClick(coneSoftness, 0.3f)) { changed = true; finished = true; }
            }
            if (showOrientation) {
                PropertyRow.field(LightsPanel.tr("yaw"));
                changed |= ImGui.sliderFloat("##light_yaw", yaw, -180, 180, "%.1f");
                active |= ImGui.isItemActive();
                finished |= ImGui.isItemDeactivatedAfterEdit();
                if (!locked && resetOnRightClick(yaw, 0f)) { changed = true; finished = true; }
                PropertyRow.field(LightsPanel.tr("pitch"));
                changed |= ImGui.sliderFloat("##light_pitch", pitch, -90, 90, "%.1f");
                active |= ImGui.isItemActive();
                finished |= ImGui.isItemDeactivatedAfterEdit();
                if (!locked && resetOnRightClick(pitch, 0f)) { changed = true; finished = true; }

                // Aim helpers: Align to current camera view / Pick world aim target
                float spx = ImGui.getStyle().getItemSpacing().x;
                float halfW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx) * 0.5f);
                float btnH = UITheme.Spacing.BUTTON_HEIGHT;
                if (ImGui.button(LightsPanel.tr("align_to_camera") + "##light_align_cam", halfW, btnH)) {
                    var client = MinecraftClient.getInstance();
                    if (client != null && client.gameRenderer != null && client.gameRenderer.getCamera() != null) {
                        PointLightController.get().cancelDrag();
                        var cam = client.gameRenderer.getCamera();
                        yaw[0] = wrapDegrees(-cam.getYaw());
                        pitch[0] = Math.max(-90f, Math.min(90f, cam.getPitch()));
                        changed = true;
                        finished = true;
                    }
                }
                ImGui.sameLine();
                boolean pickingAim = PointLightController.get().isAimPicking();
                if (ImGui.button((pickingAim ? LightsPanel.tr("cancel_pick_aim") : LightsPanel.tr("pick_aim_target")) + "##light_pick_aim", halfW, btnH)) {
                    if (pickingAim) PointLightController.get().cancelAimPicking();
                    else PointLightController.get().startAimPicking();
                }
                if (pickingAim) {
                    ImGui.textDisabled(LightsPanel.tr("aim_pick_hint"));
                }
            }
        } finally {
            ImGui.endDisabled();
        }
        ImGui.textDisabled(LightsPanel.tr("white"));

        if (changed && !locked) {
            boolean validPosition = Float.isFinite(position[0]) && Float.isFinite(position[1]) && Float.isFinite(position[2])
                    && Math.abs(position[0]) <= 30_000_000 && Math.abs(position[1]) <= 30_000_000 && Math.abs(position[2]) <= 30_000_000;
            PointLight next = validPosition ? current.at(
                    position[0] == (float) current.x() ? current.x() : position[0],
                    position[1] == (float) current.y() ? current.y() : position[1],
                    position[2] == (float) current.z() ? current.z() : position[2]) : current;
            brightness[0] = bounded(brightness[0], 0, 15, current.brightness());
            range[0] = bounded(range[0], 1, 32, current.range());
            falloff[0] = bounded(falloff[0], .25f, 4, current.falloff());
            next = next.settings(brightness[0], range[0], falloff[0], enabled.get());
            if (showAreaSize || showOrientation) {
                float w = showAreaSize ? bounded(width[0], .1f, 64, current.width()) : current.width();
                float h = showAreaSize ? bounded(height[0], .1f, 64, current.height()) : current.height();
                float y = showOrientation ? bounded(yaw[0], -180, 180, current.yaw()) : current.yaw();
                float p = showOrientation ? bounded(pitch[0], -90, 90, current.pitch()) : current.pitch();
                next = next.area(w, h, y, p);
            }
            if (showSpotlightCone) {
                float a = bounded(coneAngle[0], 1f, 175f, current.rig().angle());
                float s = bounded(coneSoftness[0], 0f, 1f, current.rig().softness());
                next = next.withRig(next.rig().withCone(a, s));
            }
            preview.accept(next);
            source = next;
        }
        if (finished || !active) finish.run();
    }

    /**
     * Phase 2.10-E.1 (E1-03): Compact single-line edit context indicator driven solely by
     * {@link LightEditContext.EditContextInfo}. No large colored banner or duplicated logic.
     */
    static void renderEditContextLine(LightEditContext.EditContextInfo ctx) {
        if (ctx == null) return;
        String text = switch (ctx.context()) {
            case BASE_OBJECT -> LightsPanel.tr("ctx_base_object");
            case UNKEYED_CLIP_BASE -> LightsPanel.tr("ctx_unkeyed_clip");
            case ANIMATED_CLIP_AUTO_KEY -> LightsPanel.tr("ctx_auto_key", ctx.timestamp());
            case ANIMATED_CLIP_OUTSIDE -> LightsPanel.tr("ctx_clip_outside");
            case KEYFRAME -> LightsPanel.tr("ctx_keyframe", ctx.timestamp());
            case MULTI_SELECT -> LightsPanel.tr("ctx_multi_select", ctx.selectionCount());
        };
        if (ctx.context() == LightEditContext.EditContext.ANIMATED_CLIP_OUTSIDE) {
            float[] warn = UITheme.toFloatArrayPublic(UITheme.Semantic.WARNING);
            ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, warn[0], warn[1], warn[2], warn[3]);
            try {
                ImGui.textWrapped(text);
            } finally {
                ImGui.popStyleColor();
            }
        } else {
            ImGui.textDisabled(text);
        }
    }

    private static float wrapDegrees(float deg) {
        float wrapped = deg % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }

    private static float bounded(float value, float min, float max, float fallback) {
        return Float.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback;
    }

    static boolean resetOnRightClick(float[] arr, float defaultValue) {
        if (ImGui.isItemHovered() && ImGui.isMouseClicked(imgui.flag.ImGuiMouseButton.Right)) {
            if (Math.abs(arr[0] - defaultValue) > 1e-5f) {
                arr[0] = defaultValue;
                return true;
            }
        }
        return false;
    }
}
