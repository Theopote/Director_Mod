package com.director.ui.properties.adapters;

import com.director.i18n.CameraPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyReflection;
import com.director.ui.properties.PropertyAdapterRegistry;
import com.director.ui.theme.UITheme;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import imgui.flag.ImGuiHoveredFlags;
import imgui.type.ImString;
import imgui.type.ImBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 相机属性适配器 v4.9 - Director Properties System
 */
public class CameraPropertyAdapter implements IPropertyAdapter<Object> {
    private static final Logger LOGGER = LoggerFactory.getLogger(CameraPropertyAdapter.class);

    private static final float[] FOV_PRESETS = {60.0f, 70.0f, 90.0f, 110.0f};
    private final ImString animationNameBuffer = new ImString("", 256);
    private Object lastCamera;

    @Override
    public boolean renderProperties(Object camera) {
        if (camera == null) {
            UITheme.spacingLarge();
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.NULL_CAMERA),
                    UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        var model = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        boolean readOnly = com.director.export.video.VideoExportManager.getInstance().isExporting()
                || (model != null && (model.isPlaying() || model.isScrubbing()));

        final boolean[] modifiedRef = {false};

        UITheme.title(Icons.CAMERA + " "
                + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.TITLE));

        ImGui.beginDisabled(readOnly);
        try {
            if (Card.begin("camera.section_transform", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.SECTION_TRANSFORM))) {
                Object position = PropertyReflection.readProperty(camera, "position", "getPosition");
                if (position != null) {
                    var posAdapter = PropertyAdapterRegistry.getAdapterFor(position);
                    if (posAdapter != null) {
                        UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.POSITION),
                                UITheme.DarkTheme.TEXT);
                        if (posAdapter.renderProperties(position)) {
                            modifiedRef[0] = true;
                        }
                    }
                }

                UITheme.spacingSmall();

                Object rotation = PropertyReflection.readProperty(camera, "rotation", "getRotation");
                if (rotation != null) {
                    var rotAdapter = PropertyAdapterRegistry.getAdapterFor(rotation);
                    if (rotAdapter != null) {
                        UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.ROTATION),
                                UITheme.DarkTheme.TEXT);
                        if (rotAdapter.renderProperties(rotation)) {
                            modifiedRef[0] = true;
                        }
                    }
                }
            }
            Card.end();

            if (Card.begin("camera.section_projection", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.SECTION_PROJECTION))) {
                float currentFOV = PropertyReflection.getFloat(camera, "fov", "getFov", 70.0f);
                float[] fov = {currentFOV};
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.FOV));
                if (ImGui.dragFloat("##camera_fov",
                        fov, 0.5f, 5.0f, 170.0f, "%.1f°", imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                    if (PropertyReflection.setFloat(camera, "fov", "setFov", fov[0])) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[CameraPropertyAdapter] FOV已更新: {}", fov[0]);
                    }
                }
                if (com.director.ui.properties.NumericFieldReset.apply(fov, 70.0f)) {
                    if (PropertyReflection.setFloat(camera, "fov", "setFov", 70.0f)) {
                        modifiedRef[0] = true;
                    }
                }
                com.director.ui.properties.NumericFieldReset.hover(
                        CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.FOV_TOOLTIP), "70.0°");

                UITheme.spacingSmall();
                UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.FOV_PRESETS),
                        UITheme.DarkTheme.TEXT);
                String[] fovPresetNames = CameraPropertyAdapterI18n.fovPresetLabels();
                float fovSpx = ImGui.getStyle().getItemSpacing().x;
                float fovBtnW = Math.max(UITheme.scaled(40f), (ImGui.getContentRegionAvailX() - fovSpx) * 0.5f);
                for (int i = 0; i < FOV_PRESETS.length; i++) {
                    ImGui.pushID("fov_" + i);
                    if (ImGui.button(fovPresetNames[i], fovBtnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                        if (PropertyReflection.setFloat(camera, "fov", "setFov", FOV_PRESETS[i])) {
                            modifiedRef[0] = true;
                            LOGGER.debug("[CameraPropertyAdapter] 应用FOV预设: {}", FOV_PRESETS[i]);
                        }
                    }
                    if ((i + 1) % 2 != 0 && i < FOV_PRESETS.length - 1) {
                        ImGui.sameLine();
                    }
                    ImGui.popID();
                }

                UITheme.spacingSmall();

                float currentNear = PropertyReflection.getFloat(camera, "nearPlane", "getNearPlane", 0.1f);
                float[] nearPlane = {currentNear};
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.NEAR));
                if (ImGui.dragFloat("##camera_near",
                        nearPlane, 0.01f, 0.05f, 10.0f, "%.2f", imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                    if (PropertyReflection.setFloat(camera, "nearPlane", "setNearPlane", nearPlane[0])) {
                        float farVal = PropertyReflection.getFloat(camera, "farPlane", "getFarPlane", 1000.0f);
                        if (farVal < nearPlane[0] + 0.1f) {
                            PropertyReflection.setFloat(camera, "farPlane", "setFarPlane", nearPlane[0] + 0.1f);
                        }
                        modifiedRef[0] = true;
                        LOGGER.debug("[CameraPropertyAdapter] 近裁剪面已更新: {}", nearPlane[0]);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.NEAR_TOOLTIP));
                }

                float currentFar = PropertyReflection.getFloat(camera, "farPlane", "getFarPlane", 1000.0f);
                float minFar = Math.max(1.0f, nearPlane[0] + 0.1f);
                float[] farPlane = {Math.max(minFar, currentFar)};
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.FAR));
                if (ImGui.dragFloat("##camera_far",
                        farPlane, 10.0f, minFar, 10000.0f, "%.0f", imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                    if (PropertyReflection.setFloat(camera, "farPlane", "setFarPlane", farPlane[0])) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[CameraPropertyAdapter] 远裁剪面已更新: {}", farPlane[0]);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.FAR_TOOLTIP));
                }
            }
            Card.end();

            if (Card.begin("camera.section_lens", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.SECTION_LENS), false)) {
                boolean currentDOF = PropertyReflection.getBoolean(camera, "depthOfFieldEnabled", "isDepthOfFieldEnabled", false);
                ImBoolean enableDOF = new ImBoolean(currentDOF);
                PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.DOF_ENABLED));
                if (ImGui.checkbox("##camera_dof_enabled", enableDOF)) {
                    if (PropertyReflection.setBoolean(camera, "depthOfFieldEnabled", "setDepthOfFieldEnabled", enableDOF.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[CameraPropertyAdapter] 景深已更新: {}", enableDOF.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.DOF_TOOLTIP));
                }

                ImGui.beginDisabled(!enableDOF.get());
                try {
                    float currentFocus = PropertyReflection.getFloat(camera, "focusDistance", "getFocusDistance", 10.0f);
                    float[] focusDistance = {currentFocus};
                    PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.FOCUS));
                    if (ImGui.dragFloat("##camera_focus",
                            focusDistance, 0.5f, 0.1f, 2000.0f, "%.1f",
                            imgui.flag.ImGuiSliderFlags.AlwaysClamp | imgui.flag.ImGuiSliderFlags.Logarithmic)) {
                        if (PropertyReflection.setFloat(camera, "focusDistance", "setFocusDistance", focusDistance[0])) {
                            modifiedRef[0] = true;
                            LOGGER.debug("[CameraPropertyAdapter] 焦距已更新: {}", focusDistance[0]);
                        }
                    }
                    if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                        ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.FOCUS_TOOLTIP));
                    }

                    float currentAperture = PropertyReflection.getFloat(camera, "aperture", "getAperture", 2.8f);
                    float[] aperture = {currentAperture};
                    PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.APERTURE));
                    if (ImGui.dragFloat("##camera_aperture",
                            aperture, 0.1f, 1.4f, 22.0f, "f/%.1f", imgui.flag.ImGuiSliderFlags.AlwaysClamp)) {
                        if (PropertyReflection.setFloat(camera, "aperture", "setAperture", aperture[0])) {
                            modifiedRef[0] = true;
                            LOGGER.debug("[CameraPropertyAdapter] 光圈已更新: {}", aperture[0]);
                        }
                    }
                    if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
                        ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.APERTURE_TOOLTIP));
                    }
                } finally {
                    ImGui.endDisabled();
                }
            }
            Card.end();

            if (Card.begin("camera.section_animation", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.SECTION_ANIMATION), false)) {
                String currentName = PropertyReflection.getString(camera, "animationName", "getAnimationName", "");
                if (camera != lastCamera) {
                    animationNameBuffer.set(currentName != null ? currentName : "");
                    lastCamera = camera;
                }
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.ANIMATION_NAME));
                ImGui.inputText("##camera_animation_name", animationNameBuffer);
                boolean animNameActive = ImGui.isItemActive();
                if (ImGui.isItemDeactivatedAfterEdit()) {
                    String nextName = animationNameBuffer.get();
                    if (!nextName.equals(currentName) && PropertyReflection.setString(camera, "animationName", "setAnimationName", nextName)) {
                        modifiedRef[0] = true;
                    }
                } else if (!animNameActive && currentName != null && !animationNameBuffer.get().equals(currentName)) {
                    animationNameBuffer.set(currentName);
                }

                float currentDuration = PropertyReflection.getFloat(camera, "animationDuration", "getAnimationDuration", 5.0f);
                float[] duration = {currentDuration};
                PropertyRow.field(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.ANIMATION_DURATION));
                if (ImGui.dragFloat("##camera_animation_duration",
                        duration, 0.1f, 0.1f, 300.0f)) {
                    if (PropertyReflection.setFloat(camera, "animationDuration", "setAnimationDuration", duration[0])) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[CameraPropertyAdapter] 动画持续时间已更新: {}", duration[0]);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(
                            DirectorLang.Properties.AdapterCamera.Object.ANIMATION_DURATION_TOOLTIP));
                }

                boolean currentLoop = PropertyReflection.getBoolean(camera, "loop", "isLoop", false);
                ImBoolean loop = new ImBoolean(currentLoop);
                PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.LOOP));
                if (ImGui.checkbox("##camera_loop", loop)) {
                    if (PropertyReflection.setBoolean(camera, "loop", "setLoop", loop.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[CameraPropertyAdapter] 循环播放已更新: {}", loop.get());
                    }
                }

                boolean currentSmooth = PropertyReflection.getBoolean(camera, "smoothInterpolation", "isSmoothInterpolation", true);
                ImBoolean smooth = new ImBoolean(currentSmooth);
                PropertyRow.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.SMOOTH));
                if (ImGui.checkbox("##camera_smooth", smooth)) {
                    if (PropertyReflection.setBoolean(camera, "smoothInterpolation", "setSmoothInterpolation", smooth.get())) {
                        modifiedRef[0] = true;
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.SMOOTH_TOOLTIP));
                }
            }
            Card.end();

            if (Card.begin("camera.section_quick_actions", CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineCommon.QUICK_ACTIONS))) {
                float spx = ImGui.getStyle().getItemSpacing().x;
                float btnW = Math.max(UITheme.scaled(60f), (ImGui.getContentRegionAvailX() - spx * 2f) / 3f);
                float btnH = UITheme.Spacing.BUTTON_HEIGHT;
                if (ImGui.button(Icons.REFRESH + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.RESET),
                        btnW, btnH)) {
                    if (PropertyReflection.invokeVoid(camera, "reset") || PropertyReflection.invokeVoid(camera, "resetToDefault")) {
                        modifiedRef[0] = true;
                        LOGGER.info("[CameraPropertyAdapter] 相机已重置");
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.RESET_TOOLTIP));
                }

                ImGui.sameLine();
                if (ImGui.button(Icons.CLIPBOARD + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.COPY),
                        btnW, btnH)) {
                    ImGui.setClipboardText(String.valueOf(camera));
                    LOGGER.info("[CameraPropertyAdapter] 已复制相机设置到剪贴板");
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.COPY_TOOLTIP));
                }

                ImGui.sameLine();
                if (ImGui.button(Icons.HAND + " "
                        + CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.ALIGN_PLAYER),
                        btnW, btnH)) {
                    if (PropertyReflection.invokeVoid(camera, "alignToPlayer")) {
                        modifiedRef[0] = true;
                        LOGGER.info("[CameraPropertyAdapter] 相机已对齐到玩家");
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.ALIGN_PLAYER_TOOLTIP));
                }
            }
            Card.end();

        } catch (Exception e) {
            LOGGER.error("[CameraPropertyAdapter] 渲染相机属性时出错", e);
            UITheme.label(CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterTimelineCommon.RENDER_ERROR, e.getMessage()),
                    UITheme.DarkTheme.TEXT_DISABLED);
        } finally {
            ImGui.endDisabled();
        }

        return modifiedRef[0];
    }

    @Override
    public Class<Object> getTargetType() {
        return Object.class;
    }

    @Override
    public int getPriority() {
        return 60;
    }

    @Override
    public String getAdapterName() {
        return CameraPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterCamera.Object.ADAPTER_NAME);
    }

    @Override
    public boolean supports(Object target) {
        if (target == null) {
            return false;
        }

        String className = target.getClass().getSimpleName().toLowerCase();
        return className.contains("camera");
    }
}
