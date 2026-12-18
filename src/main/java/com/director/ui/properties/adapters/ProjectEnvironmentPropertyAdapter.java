package com.director.ui.properties.adapters;

import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyReflection;
import com.director.ui.theme.UITheme;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import imgui.type.ImBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 项目环境属性适配器 v4.9 - Director Properties System
 * 
 * <p>为 Director 项目环境对象提供专用属性编辑器。
 * 
 * <h3>项目环境（ProjectEnvironment）</h3>
 * <p>ProjectEnvironment 控制整个场景的视觉环境，包括：
 * <ul>
 *   <li>光照系统 - 环境光、天空光、光照方向</li>
 *   <li>天气系统 - 雨雪、雾效、昼夜循环</li>
 *   <li>渲染控制 - 阴影、后处理、曝光</li>
 *   <li>可视层控制 - 透明方块、实体、粒子</li>
 * </ul>
 * 
 * <h3>支持的属性</h3>
 * <ul>
 *   <li>💡 光照系统（环境光、天空光、光照方向、曝光）</li>
 *   <li>🌤 天气系统（雨雪、雾浓度、昼夜循环、时间）</li>
 *   <li>🎨 渲染控制（阴影、后处理、抗锯齿）</li>
 *   <li>🪟 可视层控制（透明方块、实体、粒子）</li>
 *   <li>⚡ 快捷操作（重置、预设、导入导出）</li>
 * </ul>
 * 
 * <h3>UI 特性</h3>
 * <ul>
 *   <li>折叠式分组 - 清晰的属性分类</li>
 *   <li>颜色拾取器 - 环境光、天空颜色</li>
 *   <li>实时预览 - 当前值显示</li>
 *   <li>环境预设 - 白天、黄昏、夜晚等</li>
 *   <li>智能提示 - Tooltip 说明</li>
 * </ul>
 * 
 * <h3>注意事项</h3>
 * <p>由于环境系统可能尚未完整实现，此适配器采用通用 Object 类型，
 * 使用反射和类型检查来动态渲染属性。
 * 
 * @author Director Team
 * @version 4.9
 * @since 2025-10-16
 */
public class ProjectEnvironmentPropertyAdapter implements IPropertyAdapter<Object> {
    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectEnvironmentPropertyAdapter.class);
    
    // 环境预设（去除 Emoji 避免在自定义图标字体下渲染为方框）
    private static final String[] ENV_PRESETS = {
        "白天（明亮）",
        "黄昏（暖色）",
        "夜晚（暗淡）",
        "阴天（柔和）",
        "雾天（朦胧）",
        "雨天（灰暗）"
    };
    
    // 时间预设（Minecraft ticks）
    private static final int[] TIME_PRESETS = {
        6000,   // 正午
        12000,  // 黄昏
        18000,  // 午夜
        0       // 日出
    };
    
    private static final String[] TIME_PRESET_NAMES = {
        "正午 (6000)",
        "黄昏 (12000)",
        "午夜 (18000)",
        "日出 (0)"
    };

    @Override
    public boolean renderProperties(Object env) {
        if (env == null) {
            UITheme.spacingLarge();
            UITheme.label("项目环境为 null", UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        final boolean[] modifiedRef = {false};

        // 标题
        UITheme.title("项目环境属性编辑器");
        
        try {
            // ========== 光照系统 ==========
            if (Card.begin("project.environment.lighting", "光照系统")) {
                // 环境光颜色
                float[] ambientColor = PropertyReflection.getFloatArray(env, "ambientColor", "getAmbientColor");
                if (ambientColor == null || ambientColor.length < 4) {
                    ambientColor = new float[]{0.7f, 0.7f, 0.7f, 1.0f};
                }
                
                PropertyRow.field("环境光颜色");
                if (ImGui.colorEdit4("##环境光颜色", ambientColor)) {
                    if (PropertyReflection.setFloatArray(env, "ambientColor", "setAmbientColor", ambientColor)) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 环境光颜色已更新");
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("场景的基础光照颜色");
                }
                
                // 天空光颜色
                float[] skyColor = PropertyReflection.getFloatArray(env, "skyColor", "getSkyColor");
                if (skyColor == null || skyColor.length < 4) {
                    skyColor = new float[]{0.5f, 0.7f, 1.0f, 1.0f};
                }
                
                PropertyRow.field("天空光颜色");
                if (ImGui.colorEdit4("##天空光颜色", skyColor)) {
                    if (PropertyReflection.setFloatArray(env, "skyColor", "setSkyColor", skyColor)) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 天空光颜色已更新");
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("天空的光照颜色");
                }
                
                // 光照方向
                float lightYaw = PropertyReflection.getFloat(env, "lightYaw", "getLightYaw", 45.0f);
                float lightPitch = PropertyReflection.getFloat(env, "lightPitch", "getLightPitch", 60.0f);
                float[] lightDirection = {lightYaw, lightPitch};
                
                PropertyRow.field("光照方向 (偏航/俯仰)");
                if (ImGui.dragFloat2("##光照方向 (偏航/俯仰)", lightDirection, 1.0f, 0.0f, 360.0f)) {
                    PropertyReflection.setFloat(env, "lightYaw", "setLightYaw", lightDirection[0]);
                    PropertyReflection.setFloat(env, "lightPitch", "setLightPitch", lightDirection[1]);
                    modifiedRef[0] = true;
                    LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 光照方向已更新: ({}, {})", 
                        lightDirection[0], lightDirection[1]);
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("主光源的方向角度");
                }
                
                // 曝光度
                float currentExposure = PropertyReflection.getFloat(env, "exposure", "getExposure", 1.0f);
                float[] exposure = {currentExposure};
                PropertyRow.field("曝光度");
                if (ImGui.dragFloat("##曝光度", exposure, 0.05f, 0.1f, 3.0f, "%.2f")) {
                    if (PropertyReflection.setFloat(env, "exposure", "setExposure", exposure[0])) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 曝光度已更新: {}", exposure[0]);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("场景整体亮度（1.0 = 正常，>1.0 = 过曝，<1.0 = 欠曝）");
                }
            }
            Card.end();
            
            // ========== 天气系统 ==========
            if (Card.begin("project.environment.weather", "天气系统")) {
                // 雨雪天气
                boolean currentRain = PropertyReflection.getBoolean(env, "weatherRain", "isWeatherRain", false);
                ImBoolean enableRain = new ImBoolean(currentRain);
                PropertyRow.label("启用雨雪天气");
                if (ImGui.checkbox("##启用雨雪天气", enableRain)) {
                    if (PropertyReflection.setBoolean(env, "weatherRain", "setWeatherRain", enableRain.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 雨雪天气已更新: {}", enableRain.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("显示雨雪粒子效果");
                }
                
                // 雾浓度
                float currentFog = PropertyReflection.getFloat(env, "fogDensity", "getFogDensity", 0.1f);
                float[] fogDensity = {currentFog};
                PropertyRow.field("雾浓度");
                if (ImGui.dragFloat("##雾浓度", fogDensity, 0.01f, 0.0f, 1.0f, "%.2f")) {
                    if (PropertyReflection.setFloat(env, "fogDensity", "setFogDensity", fogDensity[0])) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 雾浓度已更新: {}", fogDensity[0]);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("雾的密度（0.0 = 无雾，1.0 = 浓雾）");
                }
                
                UITheme.spacingSmall();
                
                // 昼夜循环
                boolean currentDayCycle = PropertyReflection.getBoolean(env, "dayCycle", "isDayCycle", false);
                ImBoolean enableDayCycle = new ImBoolean(currentDayCycle);
                PropertyRow.label("启用昼夜循环");
                if (ImGui.checkbox("##启用昼夜循环", enableDayCycle)) {
                    if (PropertyReflection.setBoolean(env, "dayCycle", "setDayCycle", enableDayCycle.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 昼夜循环已更新: {}", enableDayCycle.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("自动模拟时间流逝");
                }
                
                if (currentDayCycle) {
                    com.director.ui.feedback.InlineNotice.drawReason("已启用昼夜循环，时间将随播放自动推进；以下设置仅作初始时间基准");
                }

                // 时间（Minecraft ticks）
                int currentTime = PropertyReflection.getInt(env, "timeOfDay", "getTimeOfDay", 6000);
                int[] timeOfDay = {currentTime};
                PropertyRow.field("时间 (ticks)");
                if (ImGui.dragInt("##时间 (ticks)", timeOfDay, 100.0f, 0, 24000)) {
                    if (PropertyReflection.setInt(env, "timeOfDay", "setTimeOfDay", timeOfDay[0])) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 时间已更新: {}", timeOfDay[0]);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("Minecraft 时间（0-24000，6000=正午，18000=午夜）");
                }
                
                // 时间预设
                UITheme.spacingSmall();
                UITheme.label("快速设置:", UITheme.DarkTheme.TEXT);
                
                float tSpx = ImGui.getStyle().getItemSpacing().x;
                float tBtnW = Math.max(UITheme.scaled(40f), (ImGui.getContentRegionAvailX() - tSpx) * 0.5f);
                float[] activeCol = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                for (int i = 0; i < TIME_PRESETS.length; i++) {
                    ImGui.pushID(i);
                    boolean isCurrentPreset = Math.abs(currentTime - TIME_PRESETS[i]) <= 100;
                    if (isCurrentPreset) {
                        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Button,
                                activeCol[0], activeCol[1], activeCol[2], activeCol[3]);
                    }
                    try {
                        if (ImGui.button(TIME_PRESET_NAMES[i], tBtnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                            if (PropertyReflection.setInt(env, "timeOfDay", "setTimeOfDay", TIME_PRESETS[i])) {
                                modifiedRef[0] = true;
                                LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 时间预设已应用: {}",
                                    TIME_PRESET_NAMES[i]);
                            }
                        }
                    } finally {
                        if (isCurrentPreset) {
                            ImGui.popStyleColor();
                        }
                    }
                    if ((i + 1) % 2 != 0 && i < TIME_PRESETS.length - 1) {
                        ImGui.sameLine();
                    }
                    ImGui.popID();
                }
            }
            Card.end();
            
            // ========== 渲染控制 ==========
            if (Card.begin("project.environment.rendering", "渲染控制", false)) {
                // 启用阴影
                boolean currentShadows = PropertyReflection.getBoolean(env, "shadowsEnabled", "isShadowsEnabled", true);
                ImBoolean enableShadows = new ImBoolean(currentShadows);
                PropertyRow.label("启用阴影");
                if (ImGui.checkbox("##启用阴影", enableShadows)) {
                    if (PropertyReflection.setBoolean(env, "shadowsEnabled", "setShadowsEnabled", enableShadows.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 阴影已更新: {}", enableShadows.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("渲染方块阴影");
                }
                
                // 抗锯齿
                boolean currentAA = PropertyReflection.getBoolean(env, "antiAliasing", "isAntiAliasing", false);
                ImBoolean enableAA = new ImBoolean(currentAA);
                PropertyRow.label("抗锯齿 (FXAA)");
                if (ImGui.checkbox("##抗锯齿 (FXAA)", enableAA)) {
                    if (PropertyReflection.setBoolean(env, "antiAliasing", "setAntiAliasing", enableAA.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 抗锯齿已更新: {}", enableAA.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("平滑锯齿边缘");
                }
                
                // 后处理
                boolean currentPostProcess = PropertyReflection.getBoolean(env, "postProcessing", "isPostProcessing", false);
                ImBoolean enablePostProcess = new ImBoolean(currentPostProcess);
                PropertyRow.label("后处理效果");
                if (ImGui.checkbox("##后处理效果", enablePostProcess)) {
                    if (PropertyReflection.setBoolean(env, "postProcessing", "setPostProcessing", enablePostProcess.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 后处理已更新: {}", enablePostProcess.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("启用屏幕空间效果（泛光、景深等）");
                }
            }
            Card.end();
            
            // ========== 可视层控制 ==========
            if (Card.begin("project.environment.layers", "可视层控制", false)) {
                // 显示透明方块
                boolean currentTransparent = PropertyReflection.getBoolean(env, "showTransparentBlocks", "isShowTransparentBlocks", true);
                ImBoolean showTransparent = new ImBoolean(currentTransparent);
                PropertyRow.label("显示透明方块");
                if (ImGui.checkbox("##显示透明方块", showTransparent)) {
                    if (PropertyReflection.setBoolean(env, "showTransparentBlocks", "setShowTransparentBlocks", showTransparent.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 透明方块显示已更新: {}", showTransparent.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("渲染玻璃、水等透明方块");
                }
                
                // 显示实体
                boolean currentEntities = PropertyReflection.getBoolean(env, "showEntities", "isShowEntities", true);
                ImBoolean showEntities = new ImBoolean(currentEntities);
                PropertyRow.label("显示实体模型");
                if (ImGui.checkbox("##显示实体模型", showEntities)) {
                    if (PropertyReflection.setBoolean(env, "showEntities", "setShowEntities", showEntities.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 实体显示已更新: {}", showEntities.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("渲染场景中的实体");
                }
                
                // 显示粒子
                boolean currentParticles = PropertyReflection.getBoolean(env, "showParticles", "isShowParticles", true);
                ImBoolean showParticles = new ImBoolean(currentParticles);
                PropertyRow.label("显示粒子特效");
                if (ImGui.checkbox("##显示粒子特效", showParticles)) {
                    if (PropertyReflection.setBoolean(env, "showParticles", "setShowParticles", showParticles.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 粒子显示已更新: {}", showParticles.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("渲染粒子效果");
                }
                
                // 显示网格
                boolean currentGrid = PropertyReflection.getBoolean(env, "showGrid", "isShowGrid", false);
                ImBoolean showGrid = new ImBoolean(currentGrid);
                PropertyRow.label("显示网格");
                if (ImGui.checkbox("##显示网格", showGrid)) {
                    if (PropertyReflection.setBoolean(env, "showGrid", "setShowGrid", showGrid.get())) {
                        modifiedRef[0] = true;
                        LOGGER.debug("[ProjectEnvironmentPropertyAdapter] 网格显示已更新: {}", showGrid.get());
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("显示辅助网格线");
                }
            }
            Card.end();
            
            // ========== 环境预设 ==========
            if (Card.begin("project.environment.presets", "环境预设", false)) {
                UITheme.label("快速应用环境预设:", UITheme.DarkTheme.TEXT);
                UITheme.spacingSmall();
                
                float eSpx = ImGui.getStyle().getItemSpacing().x;
                float eBtnW = Math.max(40f, (ImGui.getContentRegionAvailX() - eSpx) * 0.5f);
                for (int i = 0; i < ENV_PRESETS.length; i++) {
                    ImGui.pushID("preset_" + i);
                    if (ImGui.button(ENV_PRESETS[i], eBtnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                        applyEnvironmentPreset(env, i);
                        modifiedRef[0] = true;
                        LOGGER.info("[ProjectEnvironmentPropertyAdapter] 应用环境预设: {}", ENV_PRESETS[i]);
                    }
                    if ((i + 1) % 2 != 0 && i < ENV_PRESETS.length - 1) {
                        ImGui.sameLine();
                    }
                    ImGui.popID();
                }
            }
            Card.end();

            // ========== 快捷操作 ==========
            if (Card.begin("project.environment.quick_actions", "快捷操作")) {
                if (ImGui.button(Icons.REFRESH + " 重置为默认", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                    if (PropertyReflection.invokeVoid(env, "resetToDefault")) {
                        modifiedRef[0] = true;
                        LOGGER.info("[ProjectEnvironmentPropertyAdapter] 环境已重置为默认值");
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("将所有环境参数重置为默认值");
                }
            }
            Card.end();
            
        } catch (Exception e) {
            LOGGER.error("[ProjectEnvironmentPropertyAdapter] 渲染环境属性时出错", e);
            UITheme.label("渲染出错: " + e.getMessage(), UITheme.DarkTheme.TEXT_DISABLED);
        }
        
        return modifiedRef[0];
    }
    
    /**
     * 应用环境预设
     */
    private void applyEnvironmentPreset(Object env, int presetIndex) {
        switch (presetIndex) {
            case 0 -> { // ☀️ 白天
                PropertyReflection.setFloatArray(env, "ambientColor", "setAmbientColor", 
                    new float[]{1.0f, 1.0f, 0.9f, 1.0f});
                PropertyReflection.setFloatArray(env, "skyColor", "setSkyColor", 
                    new float[]{0.5f, 0.7f, 1.0f, 1.0f});
                PropertyReflection.setFloat(env, "exposure", "setExposure", 1.2f);
                PropertyReflection.setInt(env, "timeOfDay", "setTimeOfDay", 6000);
            }
            case 1 -> { // 🌅 黄昏
                PropertyReflection.setFloatArray(env, "ambientColor", "setAmbientColor", 
                    new float[]{1.0f, 0.7f, 0.5f, 1.0f});
                PropertyReflection.setFloatArray(env, "skyColor", "setSkyColor", 
                    new float[]{1.0f, 0.5f, 0.3f, 1.0f});
                PropertyReflection.setFloat(env, "exposure", "setExposure", 0.9f);
                PropertyReflection.setInt(env, "timeOfDay", "setTimeOfDay", 12000);
            }
            case 2 -> { // 🌙 夜晚
                PropertyReflection.setFloatArray(env, "ambientColor", "setAmbientColor", 
                    new float[]{0.2f, 0.2f, 0.3f, 1.0f});
                PropertyReflection.setFloatArray(env, "skyColor", "setSkyColor", 
                    new float[]{0.1f, 0.1f, 0.2f, 1.0f});
                PropertyReflection.setFloat(env, "exposure", "setExposure", 0.5f);
                PropertyReflection.setInt(env, "timeOfDay", "setTimeOfDay", 18000);
            }
            case 3 -> { // ☁️ 阴天
                PropertyReflection.setFloatArray(env, "ambientColor", "setAmbientColor", 
                    new float[]{0.6f, 0.6f, 0.6f, 1.0f});
                PropertyReflection.setFloatArray(env, "skyColor", "setSkyColor", 
                    new float[]{0.5f, 0.5f, 0.5f, 1.0f});
                PropertyReflection.setFloat(env, "exposure", "setExposure", 0.8f);
            }
            case 4 -> { // 🌫️ 雾天
                PropertyReflection.setFloatArray(env, "ambientColor", "setAmbientColor", 
                    new float[]{0.7f, 0.7f, 0.7f, 1.0f});
                PropertyReflection.setFloat(env, "fogDensity", "setFogDensity", 0.5f);
                PropertyReflection.setFloat(env, "exposure", "setExposure", 0.7f);
            }
            case 5 -> { // 🌧️ 雨天
                PropertyReflection.setFloatArray(env, "ambientColor", "setAmbientColor", 
                    new float[]{0.5f, 0.5f, 0.6f, 1.0f});
                PropertyReflection.setFloatArray(env, "skyColor", "setSkyColor", 
                    new float[]{0.4f, 0.4f, 0.5f, 1.0f});
                PropertyReflection.setBoolean(env, "weatherRain", "setWeatherRain", true);
                PropertyReflection.setFloat(env, "fogDensity", "setFogDensity", 0.3f);
            }
        }
    }
    @Override
    public Class<Object> getTargetType() {
        return Object.class;
    }
    
    @Override
    public String getAdapterName() {
        return "项目环境属性编辑器";
    }
    
    @Override
    public boolean supports(Object target) {
        if (target == null) return false;
        
        String className = target.getClass().getSimpleName().toLowerCase();
        return className.contains("environment") || 
               className.contains("projectenv");
    }
}

