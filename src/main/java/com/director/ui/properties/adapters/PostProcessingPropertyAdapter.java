package com.director.ui.properties.adapters;

import com.director.export.video.VideoExportManager;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyReflection;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * 后处理属性适配器 v5.0 - Director Properties System
 * <p>
 * 为 Director 后处理配置对象提供专用属性编辑器，按 5 张功能卡片组织：
 * <ul>
 *   <li>效果预设与重置（2×2 带高亮的快捷预设 + 确认重置）</li>
 *   <li>色调与颜色分级（色调映射模式、曝光、对比度、饱和度）</li>
 *   <li>Bloom 泛光（总开关与强度/阈值联动门控）</li>
 *   <li>景深 DOF（总开关与焦距联动门控）</li>
 *   <li>屏幕空间效果（SSAO、SSR）</li>
 * </ul>
 */
public class PostProcessingPropertyAdapter implements IPropertyAdapter<Object> {
    private static final Logger LOGGER = LoggerFactory.getLogger(PostProcessingPropertyAdapter.class);
    private static final String RESET_CONFIRM_POPUP_ID = "重置后处理确认##confirmResetPostProcessing";

    private record EffectPreset(
            String name,
            int toneMapMode,
            float exposure,
            float contrast,
            float saturation,
            boolean bloomEnabled,
            float bloomIntensity,
            float bloomThreshold
    ) {}

    private static final String[] TONEMAP_MODES = {
        "Linear（线性）",
        "ACES（电影级）",
        "Reinhard（经典）",
        "Filmic（胶片感）"
    };

    private static final EffectPreset[] EFFECT_PRESETS = {
        new EffectPreset("游戏（清晰）", 0, 1.00f, 1.10f, 1.05f, false, 0.60f, 1.20f),
        new EffectPreset("电影（柔和）", 1, 1.05f, 1.15f, 0.95f, true,  0.80f, 1.00f),
        new EffectPreset("写实（自然）", 3, 1.00f, 1.05f, 1.00f, true,  0.40f, 1.30f),
        new EffectPreset("梦幻（鲜艳）", 2, 1.15f, 1.05f, 1.30f, true,  1.50f, 0.80f)
    };

    private final InlineNotice actionNotice = new InlineNotice();
    private final float[] tmpFloat = new float[1];
    private final ImInt modeIdxBuf = new ImInt(0);

    @Override
    public boolean renderProperties(Object profile) {
        if (profile == null) {
            UITheme.spacingLarge();
            UITheme.label("后处理配置为 null", UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        final boolean[] modifiedRef = {false};
        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            InlineNotice.drawReason("视频导出中，后处理参数已锁定");
            ImGui.spacing();
        }
        actionNotice.render(profile);

        ImGui.beginDisabled(exporting);
        try {
            // ========== 1. 效果预设与重置 ==========
            boolean presetOpen = Card.begin("post_processing.quick_actions", Icons.STAR + " 效果预设与重置", true);
            try {
                if (presetOpen) {
                    int activePreset = findMatchingEffectPreset(profile);
                    float spacing = UITheme.Spacing.SMALL;
                    float btnW = Math.max(UITheme.scaled(64.0f), (ImGui.getContentRegionAvailX() - spacing) * 0.5f);

                    for (int i = 0; i < EFFECT_PRESETS.length; i++) {
                        if (i % 2 == 1) {
                            ImGui.sameLine(0f, spacing);
                        }
                        EffectPreset preset = EFFECT_PRESETS[i];
                        if (renderPresetButton(preset.name(), "##postPreset_" + i, i == activePreset, btnW)) {
                            if (applyEffectPreset(profile, preset)) {
                                modifiedRef[0] = true;
                                actionNotice.clear();
                                LOGGER.info("[PostProcessingPropertyAdapter] 应用后处理预设: {}", preset.name());
                            } else {
                                actionNotice.show(profile, InlineNotice.Level.WARNING, "无法应用后处理预设：目标对象不支持相关属性写入");
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            ImGui.setTooltip(String.format(
                                    Locale.ROOT,
                                    "%s\n色调映射: %s\n曝光 %.2f · 对比度 %.2f · 饱和度 %.2f\nBloom: %s",
                                    preset.name(),
                                    TONEMAP_MODES[preset.toneMapMode()],
                                    preset.exposure(),
                                    preset.contrast(),
                                    preset.saturation(),
                                    preset.bloomEnabled()
                                            ? String.format(Locale.ROOT, "开启 (强度 %.2f / 阈值 %.2f)", preset.bloomIntensity(), preset.bloomThreshold())
                                            : "关闭"
                            ));
                        }
                    }

                    ImGui.spacing();
                    if (ImGui.button(Icons.REFRESH + " 重置为默认##resetPostBtn", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                        ImGui.openPopup(RESET_CONFIRM_POPUP_ID);
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("重置所有后处理参数为默认值");
                    }
                    renderResetConfirmModal(profile, modifiedRef);
                }
            } finally {
                Card.end();
            }

            // ========== 2. 色调与颜色分级（合并原「色调映射」与「颜色分级」） ==========
            boolean gradingOpen = Card.begin("post_processing.grading", Icons.PALETTE + " 色调与颜色分级", true);
            try {
                if (gradingOpen) {
                    int rawMode = PropertyReflection.getInt(profile, "toneMapMode", "getToneMapMode", 0);
                    int clampedMode = Math.max(0, Math.min(rawMode, TONEMAP_MODES.length - 1));
                    modeIdxBuf.set(clampedMode);
                    PropertyRow.field("色调映射模式");
                    if (ImGui.combo("##色调映射模式", modeIdxBuf, TONEMAP_MODES)) {
                        int nextMode = Math.max(0, Math.min(modeIdxBuf.get(), TONEMAP_MODES.length - 1));
                        if (PropertyReflection.setInt(profile, "toneMapMode", "setToneMapMode", nextMode)) {
                            modifiedRef[0] = true;
                            LOGGER.debug("[PostProcessingPropertyAdapter] 色调映射已更新: {}", TONEMAP_MODES[nextMode]);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("HDR 到 LDR 的转换算法");
                    }

                    tmpFloat[0] = PropertyReflection.getFloat(profile, "exposure", "getExposure", 1.0f);
                    PropertyRow.field("曝光");
                    if (ImGui.dragFloat("##曝光", tmpFloat, 0.05f, 0.0f, 5.0f, "%.2f")) {
                        if (PropertyReflection.setFloat(profile, "exposure", "setExposure", tmpFloat[0])) {
                            modifiedRef[0] = true;
                            LOGGER.debug("[PostProcessingPropertyAdapter] 曝光已更新: {}", tmpFloat[0]);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("整体亮度");
                    }

                    tmpFloat[0] = PropertyReflection.getFloat(profile, "contrast", "getContrast", 1.0f);
                    PropertyRow.field("对比度");
                    if (ImGui.dragFloat("##对比度", tmpFloat, 0.05f, 0.1f, 3.0f, "%.2f")) {
                        if (PropertyReflection.setFloat(profile, "contrast", "setContrast", tmpFloat[0])) {
                            modifiedRef[0] = true;
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("明暗对比度");
                    }

                    tmpFloat[0] = PropertyReflection.getFloat(profile, "saturation", "getSaturation", 1.0f);
                    PropertyRow.field("饱和度");
                    if (ImGui.dragFloat("##饱和度", tmpFloat, 0.05f, 0.0f, 2.0f, "%.2f")) {
                        if (PropertyReflection.setFloat(profile, "saturation", "setSaturation", tmpFloat[0])) {
                            modifiedRef[0] = true;
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("颜色饱和度");
                    }
                }
            } finally {
                Card.end();
            }

            // ========== 3. Bloom 泛光 ==========
            boolean bloomOpen = Card.begin("post_processing.bloom", Icons.LIGHTNING + " Bloom 泛光", true);
            try {
                if (bloomOpen) {
                    boolean currentBloom = PropertyReflection.getBoolean(profile, "bloomEnabled", "isBloomEnabled", false);
                    PropertyRow.label("启用 Bloom");
                    if (ImGui.checkbox("##启用 Bloom", currentBloom)) {
                        boolean next = !currentBloom;
                        if (PropertyReflection.setBoolean(profile, "bloomEnabled", "setBloomEnabled", next)) {
                            currentBloom = next;
                            modifiedRef[0] = true;
                            LOGGER.debug("[PostProcessingPropertyAdapter] Bloom 已更新: {}", next);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("为高亮区域添加光晕效果");
                    }

                    ImGui.beginDisabled(!currentBloom);
                    try {
                        tmpFloat[0] = PropertyReflection.getFloat(profile, "bloomIntensity", "getBloomIntensity", 1.0f);
                        PropertyRow.field("Bloom 强度");
                        if (ImGui.dragFloat("##Bloom 强度", tmpFloat, 0.05f, 0.0f, 5.0f, "%.2f")) {
                            if (PropertyReflection.setFloat(profile, "bloomIntensity", "setBloomIntensity", tmpFloat[0])) {
                                modifiedRef[0] = true;
                                LOGGER.debug("[PostProcessingPropertyAdapter] Bloom 强度已更新: {}", tmpFloat[0]);
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            ImGui.setTooltip("泛光效果的强度");
                        }

                        tmpFloat[0] = PropertyReflection.getFloat(profile, "bloomThreshold", "getBloomThreshold", 1.0f);
                        PropertyRow.field("Bloom 阈值");
                        if (ImGui.dragFloat("##Bloom 阈值", tmpFloat, 0.05f, 0.0f, 5.0f, "%.2f")) {
                            if (PropertyReflection.setFloat(profile, "bloomThreshold", "setBloomThreshold", tmpFloat[0])) {
                                modifiedRef[0] = true;
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            ImGui.setTooltip("亮度超过此值的区域才会产生泛光");
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            } finally {
                Card.end();
            }

            // ========== 4. 景深 DOF ==========
            boolean dofOpen = Card.begin("post_processing.dof", Icons.CAMERA + " 景深", false);
            try {
                if (dofOpen) {
                    boolean currentDOF = PropertyReflection.getBoolean(profile, "depthOfField", "isDepthOfField", false);
                    PropertyRow.label("启用景深");
                    if (ImGui.checkbox("##启用景深", currentDOF)) {
                        boolean next = !currentDOF;
                        if (PropertyReflection.setBoolean(profile, "depthOfField", "setDepthOfField", next)) {
                            currentDOF = next;
                            modifiedRef[0] = true;
                            LOGGER.debug("[PostProcessingPropertyAdapter] 景深已更新: {}", next);
                        }
                    }

                    ImGui.beginDisabled(!currentDOF);
                    try {
                        tmpFloat[0] = PropertyReflection.getFloat(profile, "focusDistance", "getFocusDistance", 10.0f);
                        PropertyRow.field("焦距");
                        if (ImGui.dragFloat("##焦距", tmpFloat, 0.5f, 0.1f, 100.0f, "%.1f")) {
                            if (PropertyReflection.setFloat(profile, "focusDistance", "setFocusDistance", tmpFloat[0])) {
                                modifiedRef[0] = true;
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            ImGui.setTooltip("焦点距离");
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            } finally {
                Card.end();
            }

            // ========== 5. 屏幕空间效果 ==========
            boolean screenSpaceOpen = Card.begin("post_processing.screen_space", Icons.LAYERS + " 屏幕空间效果", false);
            try {
                if (screenSpaceOpen) {
                    boolean currentSSAO = PropertyReflection.getBoolean(profile, "ssaoEnabled", "isSSAOEnabled", false);
                    PropertyRow.label("SSAO（环境光遮蔽）");
                    if (ImGui.checkbox("##SSAO（环境光遮蔽）", currentSSAO)) {
                        if (PropertyReflection.setBoolean(profile, "ssaoEnabled", "setSSAOEnabled", !currentSSAO)) {
                            modifiedRef[0] = true;
                        }
                    }

                    boolean currentSSR = PropertyReflection.getBoolean(profile, "ssrEnabled", "isSSREnabled", false);
                    PropertyRow.label("SSR（屏幕空间反射）");
                    if (ImGui.checkbox("##SSR（屏幕空间反射）", currentSSR)) {
                        if (PropertyReflection.setBoolean(profile, "ssrEnabled", "setSSREnabled", !currentSSR)) {
                            modifiedRef[0] = true;
                        }
                    }
                }
            } finally {
                Card.end();
            }

        } catch (Exception e) {
            LOGGER.error("[PostProcessingPropertyAdapter] 渲染后处理属性时出错", e);
            InlineNotice.draw(InlineNotice.Level.ERROR, "渲染出错: " + e.getMessage());
        } finally {
            ImGui.endDisabled();
        }

        return modifiedRef[0];
    }

    private boolean renderPresetButton(String label, String idSuffix, boolean active, float width) {
        if (active) {
            float[] accent = UITheme.toFloatArrayPublic(UITheme.Semantic.INFO);
            ImGui.pushStyleColor(ImGuiCol.Button, accent[0], accent[1], accent[2], 0.80f);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, accent[0], accent[1], accent[2], 0.92f);
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, accent[0], accent[1], accent[2], 1.0f);
        }
        try {
            return ImGui.button(label + idSuffix, width, UITheme.Spacing.BUTTON_HEIGHT);
        } finally {
            if (active) {
                ImGui.popStyleColor(3);
            }
        }
    }

    private boolean applyEffectPreset(Object profile, EffectPreset preset) {
        boolean any = false;
        any |= PropertyReflection.setInt(profile, "toneMapMode", "setToneMapMode", preset.toneMapMode());
        any |= PropertyReflection.setFloat(profile, "exposure", "setExposure", preset.exposure());
        any |= PropertyReflection.setFloat(profile, "contrast", "setContrast", preset.contrast());
        any |= PropertyReflection.setFloat(profile, "saturation", "setSaturation", preset.saturation());
        any |= PropertyReflection.setBoolean(profile, "bloomEnabled", "setBloomEnabled", preset.bloomEnabled());
        any |= PropertyReflection.setFloat(profile, "bloomIntensity", "setBloomIntensity", preset.bloomIntensity());
        any |= PropertyReflection.setFloat(profile, "bloomThreshold", "setBloomThreshold", preset.bloomThreshold());
        return any;
    }

    private int findMatchingEffectPreset(Object profile) {
        int mode = PropertyReflection.getInt(profile, "toneMapMode", "getToneMapMode", -1);
        float exposure = PropertyReflection.getFloat(profile, "exposure", "getExposure", Float.NaN);
        float contrast = PropertyReflection.getFloat(profile, "contrast", "getContrast", Float.NaN);
        float saturation = PropertyReflection.getFloat(profile, "saturation", "getSaturation", Float.NaN);
        boolean bloom = PropertyReflection.getBoolean(profile, "bloomEnabled", "isBloomEnabled", false);
        float bloomIntensity = PropertyReflection.getFloat(profile, "bloomIntensity", "getBloomIntensity", Float.NaN);
        float bloomThreshold = PropertyReflection.getFloat(profile, "bloomThreshold", "getBloomThreshold", Float.NaN);

        for (int i = 0; i < EFFECT_PRESETS.length; i++) {
            EffectPreset p = EFFECT_PRESETS[i];
            if (mode == p.toneMapMode()
                    && bloom == p.bloomEnabled()
                    && Math.abs(exposure - p.exposure()) < 0.02f
                    && Math.abs(contrast - p.contrast()) < 0.02f
                    && Math.abs(saturation - p.saturation()) < 0.02f
                    && (!bloom || (Math.abs(bloomIntensity - p.bloomIntensity()) < 0.02f
                            && Math.abs(bloomThreshold - p.bloomThreshold()) < 0.02f))) {
                return i;
            }
        }
        return -1;
    }

    private void renderResetConfirmModal(Object profile, boolean[] modifiedRef) {
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        int flags = ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings;
        if (ImGui.beginPopupModal(RESET_CONFIRM_POPUP_ID, flags)) {
            try {
                ImGui.pushTextWrapPos(ImGui.getCursorPosX() + UITheme.scaled(300.0f));
                try {
                    ImGui.textWrapped("确认将所有后处理参数恢复为默认值？");
                } finally {
                    ImGui.popTextWrapPos();
                }
                ImGui.spacing();
                float btnW = UITheme.scaled(100.0f);
                if (ImGui.button("确认重置##confirmResetPost", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    if (PropertyReflection.invokeVoid(profile, "resetToDefault")) {
                        modifiedRef[0] = true;
                        actionNotice.clear();
                        LOGGER.info("[PostProcessingPropertyAdapter] 后处理已重置");
                    } else {
                        actionNotice.show(profile, InlineNotice.Level.WARNING, "当前后处理对象不支持一键重置");
                    }
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button("取消##cancelResetPost", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endPopup();
            }
        }
    }

    @Override
    public Class<Object> getTargetType() {
        return Object.class;
    }

    @Override
    public String getAdapterName() {
        return "后处理属性编辑器";
    }

    @Override
    public boolean supports(Object target) {
        if (target == null) return false;

        String className = target.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        return className.contains("postprocess") ||
               className.contains("posteffect");
    }
}
