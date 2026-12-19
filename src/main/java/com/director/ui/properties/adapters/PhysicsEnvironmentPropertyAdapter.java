package com.director.ui.properties.adapters;

import com.director.export.video.VideoExportManager;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyAdapterRegistry;
import com.director.ui.properties.PropertyReflection;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * 物理环境属性适配器 v5.0 - Director Properties System
 * <p>
 * 为 Director 物理环境对象提供专用属性编辑器，按 5 张功能卡片组织：
 * <ul>
 *   <li>物理总控（总开关、调试可视化、暂停提示、一键重置）</li>
 *   <li>重力系统（重力向量、2×2 带高亮与加速度提示的快捷预设）</li>
 *   <li>风场系统（风向量、风速、湍流强度）</li>
 *   <li>碰撞系统（碰撞总开关与弹性/摩擦联动门控）</li>
 *   <li>空气阻力（阻力系数、流体密度）</li>
 * </ul>
 */
public class PhysicsEnvironmentPropertyAdapter implements IPropertyAdapter<Object> {
    private static final Logger LOGGER = LoggerFactory.getLogger(PhysicsEnvironmentPropertyAdapter.class);
    private static final String RESET_CONFIRM_POPUP_ID = "重置物理环境确认##confirmResetPhysicsEnv";

    private static final float[][] GRAVITY_PRESETS = {
        {0.0f, -9.8f, 0.0f},    // 地球
        {0.0f, -1.6f, 0.0f},    // 月球
        {0.0f, -3.7f, 0.0f},    // 火星
        {0.0f, 0.0f, 0.0f}      // 零重力
    };

    private static final String[] GRAVITY_PRESET_NAMES = {
        "地球重力",
        "月球重力",
        "火星重力",
        "零重力"
    };

    private final InlineNotice actionNotice = new InlineNotice();
    private final float[] tmpFloat = new float[1];

    @Override
    public boolean renderProperties(Object physics) {
        if (physics == null) {
            UITheme.spacingLarge();
            UITheme.label("物理环境为 null", UITheme.DarkTheme.TEXT_DISABLED);
            return false;
        }

        final boolean[] modifiedRef = {false};
        boolean exporting = VideoExportManager.getInstance().isExporting();
        if (exporting) {
            InlineNotice.drawReason("视频导出中，物理环境参数已锁定");
            ImGui.spacing();
        }
        actionNotice.render(physics);

        boolean physicsEnabled = PropertyReflection.getBoolean(physics, "enabled", "isEnabled", true);

        ImGui.beginDisabled(exporting);
        try {
            // ========== 1. 物理总控（置顶，收拢原「物理开关」与「快捷操作」） ==========
            boolean controlOpen = Card.begin("project.physics.options", Icons.SETTINGS + " 物理总控", true);
            try {
                if (controlOpen) {
                    PropertyRow.label("启用物理系统");
                    if (ImGui.checkbox("##启用物理系统", physicsEnabled)) {
                        boolean next = !physicsEnabled;
                        if (PropertyReflection.setBoolean(physics, "enabled", "setEnabled", next)) {
                            physicsEnabled = next;
                            modifiedRef[0] = true;
                            LOGGER.debug("[PhysicsEnvironmentPropertyAdapter] 物理系统已更新: {}", next);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("启用后物体将受重力、风场与碰撞等物理模拟影响");
                    }

                    boolean currentDebug = PropertyReflection.getBoolean(physics, "debugVisualization", "isDebugVisualization", false);
                    PropertyRow.label("调试可视化");
                    if (ImGui.checkbox("##调试可视化", currentDebug)) {
                        if (PropertyReflection.setBoolean(physics, "debugVisualization", "setDebugVisualization", !currentDebug)) {
                            modifiedRef[0] = true;
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("显示碰撞体、力场等调试信息");
                    }

                    if (!physicsEnabled) {
                        ImGui.spacing();
                        InlineNotice.draw(InlineNotice.Level.INFO, "物理模拟当前已暂停，下方参数修改将在重新启用后生效");
                    }

                    ImGui.spacing();
                    float spacing = UITheme.Spacing.SMALL;
                    float btnW = Math.max(UITheme.scaled(64.0f), (ImGui.getContentRegionAvailX() - spacing) * 0.5f);

                    String toggleText = physicsEnabled ? Icons.PAUSE + " 暂停物理" : Icons.PLAY + " 启用物理";
                    if (ImGui.button(toggleText + "##togglePhysics", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                        boolean next = !physicsEnabled;
                        if (PropertyReflection.setBoolean(physics, "enabled", "setEnabled", next)) {
                            physicsEnabled = next;
                            modifiedRef[0] = true;
                            LOGGER.info("[PhysicsEnvironmentPropertyAdapter] 物理系统切换: {}", next);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("快速启用或暂停整个物理系统");
                    }

                    ImGui.sameLine(0f, spacing);
                    if (ImGui.button(Icons.REFRESH + " 重置为默认##resetPhysics", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                        ImGui.openPopup(RESET_CONFIRM_POPUP_ID);
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("将所有物理参数恢复为默认值");
                    }
                    renderResetConfirmModal(physics, modifiedRef);
                }
            } finally {
                Card.end();
            }

            // ========== 2. 重力系统 ==========
            boolean gravityOpen = Card.begin("project.physics.gravity", Icons.ARROW_DOWN + " 重力系统", true);
            try {
                if (gravityOpen) {
                    Object gravity = PropertyReflection.readProperty(physics, "gravity", "getGravity");
                    if (gravity != null) {
                        var gravityAdapter = PropertyAdapterRegistry.getAdapterFor(gravity);
                        if (gravityAdapter != null) {
                            UITheme.subheading("重力向量");
                            if (gravityAdapter.renderProperties(gravity)) {
                                modifiedRef[0] = true;
                            }
                        }
                    }

                    ImGui.spacing();
                    UITheme.subheading("快速预设");
                    int activePreset = findMatchingGravityPreset(gravity);
                    float spacing = UITheme.Spacing.SMALL;
                    float gBtnW = Math.max(UITheme.scaled(64.0f), (ImGui.getContentRegionAvailX() - spacing) * 0.5f);

                    for (int i = 0; i < GRAVITY_PRESETS.length; i++) {
                        if (i % 2 == 1) {
                            ImGui.sameLine(0f, spacing);
                        }
                        boolean active = (i == activePreset);
                        if (renderPresetButton(GRAVITY_PRESET_NAMES[i], "##gravity_" + i, active, gBtnW)) {
                            if (applyGravityPreset(physics, i)) {
                                modifiedRef[0] = true;
                                actionNotice.clear();
                                LOGGER.debug("[PhysicsEnvironmentPropertyAdapter] 应用重力预设: {}", GRAVITY_PRESET_NAMES[i]);
                            } else {
                                actionNotice.show(physics, InlineNotice.Level.WARNING, "无法应用重力预设：目标对象不支持修改重力向量");
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            float[] p = GRAVITY_PRESETS[i];
                            ImGui.setTooltip(String.format(Locale.ROOT, "%s (%.1f, %.1f, %.1f) m/s²",
                                    GRAVITY_PRESET_NAMES[i], p[0], p[1], p[2]));
                        }
                    }
                }
            } finally {
                Card.end();
            }

            // ========== 3. 风场系统 ==========
            boolean windOpen = Card.begin("project.physics.wind", Icons.LIGHTNING + " 风场系统", false);
            try {
                if (windOpen) {
                    Object wind = PropertyReflection.readProperty(physics, "wind", "getWind");
                    if (wind != null) {
                        var windAdapter = PropertyAdapterRegistry.getAdapterFor(wind);
                        if (windAdapter != null) {
                            UITheme.subheading("风向量");
                            if (windAdapter.renderProperties(wind)) {
                                modifiedRef[0] = true;
                            }
                        }
                    }

                    ImGui.spacing();
                    tmpFloat[0] = PropertyReflection.getFloat(physics, "windSpeed", "getWindSpeed", 0.0f);
                    PropertyRow.field("风速");
                    if (ImGui.dragFloat("##风速", tmpFloat, 0.1f, 0.0f, 50.0f, "%.1f")) {
                        if (PropertyReflection.setFloat(physics, "windSpeed", "setWindSpeed", tmpFloat[0])) {
                            modifiedRef[0] = true;
                            LOGGER.debug("[PhysicsEnvironmentPropertyAdapter] 风速已更新: {}", tmpFloat[0]);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("风的强度");
                    }

                    tmpFloat[0] = PropertyReflection.getFloat(physics, "turbulence", "getTurbulence", 0.0f);
                    PropertyRow.field("湍流强度");
                    if (ImGui.dragFloat("##湍流强度", tmpFloat, 0.05f, 0.0f, 1.0f, "%.2f")) {
                        if (PropertyReflection.setFloat(physics, "turbulence", "setTurbulence", tmpFloat[0])) {
                            modifiedRef[0] = true;
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("风的不规则程度");
                    }
                }
            } finally {
                Card.end();
            }

            // ========== 4. 碰撞系统 ==========
            boolean collisionOpen = Card.begin("project.physics.collision", Icons.SHIELD + " 碰撞系统", false);
            try {
                if (collisionOpen) {
                    boolean currentCollision = PropertyReflection.getBoolean(physics, "collisionEnabled", "isCollisionEnabled", true);
                    PropertyRow.label("启用碰撞检测");
                    if (ImGui.checkbox("##启用碰撞检测", currentCollision)) {
                        boolean next = !currentCollision;
                        if (PropertyReflection.setBoolean(physics, "collisionEnabled", "setCollisionEnabled", next)) {
                            currentCollision = next;
                            modifiedRef[0] = true;
                            LOGGER.debug("[PhysicsEnvironmentPropertyAdapter] 碰撞检测已更新: {}", next);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("启用物体间的碰撞检测");
                    }

                    ImGui.beginDisabled(!currentCollision);
                    try {
                        tmpFloat[0] = PropertyReflection.getFloat(physics, "restitution", "getRestitution", 0.5f);
                        PropertyRow.field("弹性系数");
                        if (ImGui.dragFloat("##弹性系数", tmpFloat, 0.05f, 0.0f, 1.0f, "%.2f")) {
                            if (PropertyReflection.setFloat(physics, "restitution", "setRestitution", tmpFloat[0])) {
                                modifiedRef[0] = true;
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            ImGui.setTooltip("碰撞后的反弹能量（0 = 完全吸收，1 = 完全反弹）");
                        }

                        tmpFloat[0] = PropertyReflection.getFloat(physics, "friction", "getFriction", 0.5f);
                        PropertyRow.field("摩擦系数");
                        if (ImGui.dragFloat("##摩擦系数", tmpFloat, 0.05f, 0.0f, 1.0f, "%.2f")) {
                            if (PropertyReflection.setFloat(physics, "friction", "setFriction", tmpFloat[0])) {
                                modifiedRef[0] = true;
                            }
                        }
                        if (ImGui.isItemHovered()) {
                            ImGui.setTooltip("表面摩擦力（0 = 光滑，1 = 粗糙）");
                        }
                    } finally {
                        ImGui.endDisabled();
                    }
                }
            } finally {
                Card.end();
            }

            // ========== 5. 空气阻力 ==========
            boolean dragOpen = Card.begin("project.physics.drag", Icons.BOX + " 空气阻力", false);
            try {
                if (dragOpen) {
                    tmpFloat[0] = PropertyReflection.getFloat(physics, "airResistance", "getAirResistance", 0.01f);
                    PropertyRow.field("阻力系数");
                    if (ImGui.dragFloat("##阻力系数", tmpFloat, 0.01f, 0.0f, 1.0f, "%.3f")) {
                        if (PropertyReflection.setFloat(physics, "airResistance", "setAirResistance", tmpFloat[0])) {
                            modifiedRef[0] = true;
                            LOGGER.debug("[PhysicsEnvironmentPropertyAdapter] 空气阻力已更新: {}", tmpFloat[0]);
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("空气对运动物体的阻力");
                    }

                    tmpFloat[0] = PropertyReflection.getFloat(physics, "fluidDensity", "getFluidDensity", 1.0f);
                    PropertyRow.field("流体密度");
                    if (ImGui.dragFloat("##流体密度", tmpFloat, 0.1f, 0.0f, 10.0f, "%.1f")) {
                        if (PropertyReflection.setFloat(physics, "fluidDensity", "setFluidDensity", tmpFloat[0])) {
                            modifiedRef[0] = true;
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("环境流体的密度（1.0 = 空气，更高 = 水、油等）");
                    }
                }
            } finally {
                Card.end();
            }

        } catch (Exception e) {
            LOGGER.error("[PhysicsEnvironmentPropertyAdapter] 渲染物理环境属性时出错", e);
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

    private int findMatchingGravityPreset(Object gravity) {
        if (gravity == null) {
            return -1;
        }
        float gx = PropertyReflection.getFloat(gravity, "x", "getX", Float.NaN);
        float gy = PropertyReflection.getFloat(gravity, "y", "getY", Float.NaN);
        float gz = PropertyReflection.getFloat(gravity, "z", "getZ", Float.NaN);
        if (Float.isNaN(gx) || Float.isNaN(gy) || Float.isNaN(gz)) {
            return -1;
        }
        for (int i = 0; i < GRAVITY_PRESETS.length; i++) {
            float[] p = GRAVITY_PRESETS[i];
            if (Math.abs(gx - p[0]) < 0.05f && Math.abs(gy - p[1]) < 0.05f && Math.abs(gz - p[2]) < 0.05f) {
                return i;
            }
        }
        return -1;
    }

    private void renderResetConfirmModal(Object physics, boolean[] modifiedRef) {
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        int flags = ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings;
        if (ImGui.beginPopupModal(RESET_CONFIRM_POPUP_ID, flags)) {
            try {
                ImGui.pushTextWrapPos(ImGui.getCursorPosX() + UITheme.scaled(300.0f));
                try {
                    ImGui.textWrapped("确认将所有物理环境参数恢复为默认值？");
                } finally {
                    ImGui.popTextWrapPos();
                }
                ImGui.spacing();
                float btnW = UITheme.scaled(100.0f);
                if (ImGui.button("确认重置##confirmResetPhysics", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    if (PropertyReflection.invokeVoid(physics, "resetToDefault")) {
                        modifiedRef[0] = true;
                        actionNotice.clear();
                        LOGGER.info("[PhysicsEnvironmentPropertyAdapter] 物理环境已重置");
                    } else {
                        actionNotice.show(physics, InlineNotice.Level.WARNING, "当前物理环境对象不支持一键重置");
                    }
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button("取消##cancelResetPhysics", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endPopup();
            }
        }
    }

    /**
     * 应用重力预设（优先调用 set(float, float, float)，失败后回退写入 x/y/z 属性）
     */
    private boolean applyGravityPreset(Object physics, int presetIndex) {
        if (presetIndex < 0 || presetIndex >= GRAVITY_PRESETS.length) return false;

        float[] preset = GRAVITY_PRESETS[presetIndex];
        Object gravity = PropertyReflection.readProperty(physics, "gravity", "getGravity");
        if (gravity == null) return false;
        try {
            var setMethod = gravity.getClass().getMethod("set", float.class, float.class, float.class);
            setMethod.invoke(gravity, preset[0], preset[1], preset[2]);
            return true;
        } catch (Exception e) {
            boolean okX = PropertyReflection.setFloat(gravity, "x", "setX", preset[0]);
            boolean okY = PropertyReflection.setFloat(gravity, "y", "setY", preset[1]);
            boolean okZ = PropertyReflection.setFloat(gravity, "z", "setZ", preset[2]);
            if (okX && okY && okZ) {
                return true;
            }
            LOGGER.debug("[PhysicsEnvironmentPropertyAdapter] 设置重力向量失败", e);
            return false;
        }
    }

    @Override
    public Class<Object> getTargetType() {
        return Object.class;
    }

    @Override
    public String getAdapterName() {
        return "物理环境属性编辑器";
    }

    @Override
    public boolean supports(Object target) {
        if (target == null) return false;

        String className = target.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        return className.contains("physics") &&
               (className.contains("environment") || className.contains("env"));
    }
}
