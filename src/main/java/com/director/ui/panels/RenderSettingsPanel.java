package com.director.ui.panels;

import com.director.client.settings.RenderSettings;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RenderSettingsPanel（全局渲染设置面板）
 * <p>
 * 统一管理与渲染相关的可视化设置，包括：
 * - 选区预览（显示开关、颜色样式、预设与剔除性能）
 * - 工具预览 / Gizmo
 * - 容器高亮预览
 * - 全局性能与网格缓存
 * <p>
 * 注意：本面板设置实时生效；交互元素由 SelectionOverlayRenderer 独立负责。
 */
public class RenderSettingsPanel extends AbstractPanel {

    // ==================== 样式数据结构 ====================

    /** 边框样式预设 */
    public record BorderStyle(String name, float[] color, float width) {}

    /** 填充样式预设 */
    public record FillStyle(String name, float[] color, float intensity) {}

    /** 面板名称常量（对外展示为渲染设置） */
    public static final String PANEL_NAME = PanelId.RENDER_SETTINGS;

    private static final Logger LOGGER = LoggerFactory.getLogger(RenderSettingsPanel.class);
    private static final String RESET_CONFIRM_POPUP_ID = "重置渲染设置确认##confirmResetRenderSettings";

    /** 边框样式预设列表（“默认”与 RenderSettings 初始值严格一致） */
    private static final BorderStyle[] BORDER_PRESETS = {
        new BorderStyle("蓝色辉光", new float[]{0.1f, 0.7f, 1.0f, 1.0f}, 2.5f),
        new BorderStyle("危险红", new float[]{1.0f, 0.2f, 0.2f, 1.0f}, 2.0f),
        new BorderStyle("科技绿", new float[]{0.1f, 1.0f, 0.3f, 1.0f}, 1.5f),
        new BorderStyle("默认", new float[]{0.05f, 0.7f, 1.0f, 0.95f}, 1.0f)
    };

    /** 填充样式预设列表（“默认”与 RenderSettings 初始值严格一致） */
    private static final FillStyle[] FILL_PRESETS = {
        new FillStyle("柔光蓝", new float[]{0.3f, 0.7f, 1.0f, 0.25f}, 1.0f),
        new FillStyle("警告黄", new float[]{1.0f, 0.8f, 0.0f, 0.30f}, 1.2f),
        new FillStyle("幽灵绿", new float[]{0.1f, 1.0f, 0.3f, 0.2f}, 0.8f),
        new FillStyle("默认", new float[]{1.0f, 1.0f, 1.0f, 0.392f}, 1.0f)
    };

    // 直接操作 RenderSettings，复用临时数组避免每帧分配
    private final RenderSettings rs = RenderSettings.get();
    private final int[] tmpInt = new int[1];
    private final float[] tmpFloat = new float[1];

    public RenderSettingsPanel() {
        super();
        initDefaultVisible(false);
    }

    @Override
    public String getPanelName() {
        return PANEL_NAME;
    }

    @Override
    public String getWindowName() {
        return PanelWindows.renderSettings();
    }

    @Override
    public int getPriority() {
        return 30;
    }

    @Override
    protected int getWindowFlags() {
        return super.getWindowFlags();
    }

    @Override
    protected void doRender() {
        // ===== 1. 选区预览（核心高频设置，默认展开） =====
        if (Card.begin("renderSettings.selection", Icons.SELECT + " 选区预览", true)) {
            renderSelectionToggles();
            renderSelectionStyles();
            renderSelectionPerformance();
        }
        Card.end();

        // ===== 2. 工具预览 =====
        if (Card.begin("renderSettings.toolPreview", Icons.TOOLS + " 工具预览", false)) {
            renderToolPreviewSettings();
        }
        Card.end();

        // ===== 3. 容器预览 =====
        if (Card.begin("renderSettings.container", Icons.BOX + " 容器预览", false)) {
            renderContainerSettings();
        }
        Card.end();

        // ===== 4. 全局性能与网格 =====
        if (Card.begin("renderSettings.mesh", Icons.SETTINGS + " 全局性能与网格", false)) {
            renderGlobalMeshSettings();
        }
        Card.end();

        renderActionButtons();
    }

    // ============================================================
    // 选区预览：显示开关 / 样式与预设 / 性能剔除
    // ============================================================

    private void renderSelectionToggles() {
        UITheme.subheading("显示控制");
        PropertyRow.label("显示填充");
        if (ImGui.checkbox("##selectionFill", rs.selection_showFill)) {
            rs.selection_showFill = !rs.selection_showFill;
        }

        PropertyRow.label("显示线框");
        if (ImGui.checkbox("##selectionOutline", rs.selection_showOutline)) {
            rs.selection_showOutline = !rs.selection_showOutline;
        }

        PropertyRow.label("显示包围盒");
        if (ImGui.checkbox("##selectionBBox", rs.selection_showBoundingBox)) {
            rs.selection_showBoundingBox = !rs.selection_showBoundingBox;
        }

        PropertyRow.label("贪婪合并（面+线）");
        if (ImGui.checkbox("##selectionGreedy", rs.selection_enableGreedy)) {
            rs.selection_enableGreedy = !rs.selection_enableGreedy;
        }
    }

    private void renderSelectionStyles() {
        ImGui.spacing();
        UITheme.subheading("选区样式");

        ImGui.beginDisabled(!rs.selection_showFill);
        try {
            PropertyRow.field("填充颜色");
            if (ImGui.colorEdit4("##selectionFillColor", rs.selection_fillColor)) {
                LOGGER.debug("[RenderSettingsPanel] 选区填充颜色更新");
            }

            PropertyRow.field("高亮强度");
            tmpFloat[0] = rs.selection_highlightIntensity;
            if (ImGui.sliderFloat("##selectionIntensity", tmpFloat, 0.1f, 2.0f, "%.1f")) {
                rs.selection_highlightIntensity = tmpFloat[0];
            }
        } finally {
            ImGui.endDisabled();
        }

        ImGui.beginDisabled(!rs.selection_showOutline);
        try {
            PropertyRow.field("线框颜色");
            if (ImGui.colorEdit4("##selectionOutlineColor", rs.selection_outlineColor)) {
                LOGGER.debug("[RenderSettingsPanel] 选区线框颜色更新");
            }
        } finally {
            ImGui.endDisabled();
        }

        ImGui.spacing();
        UITheme.subheading("边框快捷预设");
        ImGui.beginDisabled(!rs.selection_showOutline);
        try {
            int activeBorder = findMatchingBorderPreset();
            renderBorderPresetGrid(activeBorder);
        } finally {
            ImGui.endDisabled();
        }

        ImGui.spacing();
        UITheme.subheading("填充快捷预设");
        ImGui.beginDisabled(!rs.selection_showFill);
        try {
            int activeFill = findMatchingFillPreset();
            renderFillPresetGrid(activeFill);
        } finally {
            ImGui.endDisabled();
        }

        ImGui.spacing();
        UITheme.subheading("包围盒样式");
        ImGui.beginDisabled(!rs.selection_showBoundingBox);
        try {
            PropertyRow.label("显示包围盒面");
            if (ImGui.checkbox("##selectionBBoxFill", rs.selection_bboxShowFill)) {
                rs.selection_bboxShowFill = !rs.selection_bboxShowFill;
            }

            PropertyRow.field("包围盒线颜色");
            ImGui.colorEdit4("##selectionBBoxOutlineColor", rs.selection_bboxOutlineColor);

            ImGui.beginDisabled(!rs.selection_bboxShowFill);
            try {
                PropertyRow.field("包围盒面颜色");
                ImGui.colorEdit4("##selectionBBoxFillColor", rs.selection_bboxFillColor);
            } finally {
                ImGui.endDisabled();
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    private void renderBorderPresetGrid(int activeIndex) {
        float spacing = UITheme.Spacing.SMALL;
        float btnWidth = Math.max(UITheme.scaled(80.0f), (ImGui.getContentRegionAvailX() - spacing) * 0.5f);
        for (int i = 0; i < BORDER_PRESETS.length; i++) {
            if (i % 2 == 1) {
                ImGui.sameLine(0f, spacing);
            }
            BorderStyle preset = BORDER_PRESETS[i];
            if (renderSwatchPresetButton(preset.name(), "##borderPreset" + i, preset.color(), i == activeIndex, btnWidth)) {
                applyBorderPreset(preset);
            }
        }
    }

    private void renderFillPresetGrid(int activeIndex) {
        float spacing = UITheme.Spacing.SMALL;
        float btnWidth = Math.max(UITheme.scaled(80.0f), (ImGui.getContentRegionAvailX() - spacing) * 0.5f);
        for (int i = 0; i < FILL_PRESETS.length; i++) {
            if (i % 2 == 1) {
                ImGui.sameLine(0f, spacing);
            }
            FillStyle preset = FILL_PRESETS[i];
            if (renderSwatchPresetButton(preset.name(), "##fillPreset" + i, preset.color(), i == activeIndex, btnWidth)) {
                applyFillPreset(preset);
            }
        }
    }

    private boolean renderSwatchPresetButton(String label, String idSuffix, float[] rgba, boolean active, float width) {
        if (active) {
            float[] accent = UITheme.toFloatArrayPublic(UITheme.Semantic.INFO);
            ImGui.pushStyleColor(ImGuiCol.Button, accent[0], accent[1], accent[2], 0.80f);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, accent[0], accent[1], accent[2], 0.92f);
            ImGui.pushStyleColor(ImGuiCol.ButtonActive, accent[0], accent[1], accent[2], 1.0f);
        }
        boolean clicked;
        try {
            clicked = ImGui.button("   " + label + idSuffix, width, UITheme.Spacing.BUTTON_HEIGHT);
        } finally {
            if (active) {
                ImGui.popStyleColor(3);
            }
        }

        // 在按钮左侧绘制圆角色块预览
        float minX = ImGui.getItemRectMinX();
        float minY = ImGui.getItemRectMinY();
        float maxY = ImGui.getItemRectMaxY();
        float swatchSize = UITheme.scaled(10.0f);
        float swatchX = minX + UITheme.scaled(8.0f);
        float swatchY = minY + (maxY - minY - swatchSize) * 0.5f;
        float rounding = UITheme.scaled(2.0f);
        float alpha = Math.max(0.35f, rgba[3]);
        int fillCol = ImGui.colorConvertFloat4ToU32(rgba[0], rgba[1], rgba[2], alpha);
        int borderCol = ImGui.colorConvertFloat4ToU32(1.0f, 1.0f, 1.0f, 0.45f);
        var drawList = ImGui.getWindowDrawList();
        drawList.addRectFilled(swatchX, swatchY, swatchX + swatchSize, swatchY + swatchSize, fillCol, rounding);
        drawList.addRect(swatchX, swatchY, swatchX + swatchSize, swatchY + swatchSize, borderCol, rounding);
        return clicked;
    }

    private void renderSelectionPerformance() {
        ImGui.spacing();
        UITheme.subheading("选区性能与剔除");

        PropertyRow.label("视锥剔除");
        if (ImGui.checkbox("##selectionFrustum", rs.selection_enableFrustumCull)) {
            rs.selection_enableFrustumCull = !rs.selection_enableFrustumCull;
        }

        PropertyRow.label("遮挡剔除");
        if (ImGui.checkbox("##selectionOcclusion", rs.selection_enableOcclusionCull)) {
            rs.selection_enableOcclusionCull = !rs.selection_enableOcclusionCull;
        }

        PropertyRow.field("最大渲染距离");
        tmpInt[0] = rs.selection_maxRenderDistance;
        if (ImGui.sliderInt("##selectionMaxDist", tmpInt, 8, 256)) {
            rs.selection_maxRenderDistance = tmpInt[0];
        }

        ImGui.beginDisabled(!rs.selection_enableGreedy);
        try {
            PropertyRow.field("贪婪合并阈值");
            tmpInt[0] = rs.selection_greedyThreshold;
            if (ImGui.sliderInt("##selectionGreedyThreshold", tmpInt, 1, 5000)) {
                rs.selection_greedyThreshold = Math.max(1, tmpInt[0]);
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    // ============================================================
    // 工具预览设置
    // ============================================================

    private void renderToolPreviewSettings() {
        PropertyRow.label("显示填充");
        if (ImGui.checkbox("##toolFill", rs.tool_showFill)) {
            rs.tool_showFill = !rs.tool_showFill;
        }

        PropertyRow.label("显示线框");
        if (ImGui.checkbox("##toolOutline", rs.tool_showOutline)) {
            rs.tool_showOutline = !rs.tool_showOutline;
        }

        // 工具预览不绘制包围盒（按设计）
        PropertyRow.label("贪婪合并（面+线）");
        if (ImGui.checkbox("##toolGreedy", rs.tool_enableGreedy)) {
            rs.tool_enableGreedy = !rs.tool_enableGreedy;
        }

        ImGui.spacing();

        ImGui.beginDisabled(!rs.tool_showOutline);
        try {
            PropertyRow.field("轮廓颜色");
            ImGui.colorEdit4("##toolOutlineColor", rs.tool_outlineColor);
        } finally {
            ImGui.endDisabled();
        }

        ImGui.beginDisabled(!rs.tool_showFill);
        try {
            PropertyRow.field("填充颜色");
            ImGui.colorEdit4("##toolFillColor", rs.tool_fillColor);
        } finally {
            ImGui.endDisabled();
        }
    }

    // ============================================================
    // 容器预览设置
    // ============================================================

    private void renderContainerSettings() {
        PropertyRow.label("显示填充");
        if (ImGui.checkbox("##containerFill", rs.container_showFill)) {
            rs.container_showFill = !rs.container_showFill;
        }

        PropertyRow.label("显示线框");
        if (ImGui.checkbox("##containerOutline", rs.container_showOutline)) {
            rs.container_showOutline = !rs.container_showOutline;
        }

        PropertyRow.label("显示包围盒");
        if (ImGui.checkbox("##containerBBox", rs.container_showBoundingBox)) {
            rs.container_showBoundingBox = !rs.container_showBoundingBox;
        }

        PropertyRow.label("贪婪合并（面+线）");
        if (ImGui.checkbox("##containerGreedy", rs.container_enableGreedy)) {
            rs.container_enableGreedy = !rs.container_enableGreedy;
        }

        ImGui.beginDisabled(!rs.container_enableGreedy);
        try {
            PropertyRow.field("贪婪合并阈值");
            tmpInt[0] = rs.container_greedyThreshold;
            if (ImGui.sliderInt("##containerGreedyThreshold", tmpInt, 1, 5000)) {
                rs.container_greedyThreshold = Math.max(1, tmpInt[0]);
            }
        } finally {
            ImGui.endDisabled();
        }

        ImGui.spacing();

        ImGui.beginDisabled(!rs.container_showOutline);
        try {
            PropertyRow.field("轮廓颜色");
            ImGui.colorEdit4("##containerOutlineColor", rs.container_outlineColor);
        } finally {
            ImGui.endDisabled();
        }

        ImGui.beginDisabled(!rs.container_showFill);
        try {
            PropertyRow.field("填充颜色");
            ImGui.colorEdit4("##containerFillColor", rs.container_fillColor);
        } finally {
            ImGui.endDisabled();
        }
    }

    // ============================================================
    // 全局性能与网格设置
    // ============================================================

    private void renderGlobalMeshSettings() {
        PropertyRow.label("共享网格缓存");
        if (ImGui.checkbox("##globalMeshCache", rs.useSharedMeshCache)) {
            rs.useSharedMeshCache = !rs.useSharedMeshCache;
        }

        PropertyRow.label("超大区域降级渲染");
        if (ImGui.checkbox("##globalFallbackHuge", rs.fallbackHugeArea)) {
            rs.fallbackHugeArea = !rs.fallbackHugeArea;
        }

        ImGui.beginDisabled(!rs.fallbackHugeArea);
        try {
            PropertyRow.field("超大区域阈值");
            tmpInt[0] = rs.hugeAreaThreshold;
            if (ImGui.sliderInt("##globalHugeThreshold", tmpInt, 1000, 100000)) {
                rs.hugeAreaThreshold = Math.max(1000, tmpInt[0]);
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    // ============================================================
    // 预设匹配与操作按钮
    // ============================================================

    private void applyBorderPreset(BorderStyle style) {
        System.arraycopy(style.color(), 0, rs.selection_outlineColor, 0, 4);
        rs.selection_outlineWidth = style.width();
        LOGGER.info("[RenderSettingsPanel] 应用选区边框预设: {}", style.name());
    }

    private void applyFillPreset(FillStyle style) {
        System.arraycopy(style.color(), 0, rs.selection_fillColor, 0, 4);
        rs.selection_highlightIntensity = style.intensity();
        LOGGER.info("[RenderSettingsPanel] 应用选区填充预设: {}", style.name());
    }

    private int findMatchingBorderPreset() {
        for (int i = 0; i < BORDER_PRESETS.length; i++) {
            if (rgbaEquals(rs.selection_outlineColor, BORDER_PRESETS[i].color())) {
                return i;
            }
        }
        return -1;
    }

    private int findMatchingFillPreset() {
        for (int i = 0; i < FILL_PRESETS.length; i++) {
            FillStyle p = FILL_PRESETS[i];
            if (rgbaEquals(rs.selection_fillColor, p.color())
                    && Math.abs(rs.selection_highlightIntensity - p.intensity()) < 0.01f) {
                return i;
            }
        }
        return -1;
    }

    private static boolean rgbaEquals(float[] a, float[] b) {
        if (a == null || b == null || a.length < 4 || b.length < 4) {
            return false;
        }
        return Math.abs(a[0] - b[0]) < 0.005f
                && Math.abs(a[1] - b[1]) < 0.005f
                && Math.abs(a[2] - b[2]) < 0.005f
                && Math.abs(a[3] - b[3]) < 0.005f;
    }

    private void renderActionButtons() {
        ImGui.spacing();
        if (ImGui.button(Icons.REFRESH + " 重置全部渲染设置##resetRenderSettings", -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
            ImGui.openPopup(RESET_CONFIRM_POPUP_ID);
        }
        renderResetConfirmModal();
    }

    private void renderResetConfirmModal() {
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        int flags = ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings;
        if (ImGui.beginPopupModal(RESET_CONFIRM_POPUP_ID, flags)) {
            try {
                ImGui.pushTextWrapPos(ImGui.getCursorPosX() + UITheme.scaled(320.0f));
                try {
                    ImGui.textWrapped("确认将所有选区、工具预览、容器预览与全局网格性能设置恢复为默认值？此操作会立即生效且无法撤销。");
                } finally {
                    ImGui.popTextWrapPos();
                }
                ImGui.spacing();
                float btnW = UITheme.scaled(110.0f);
                if (ImGui.button("确认重置##confirmResetRender", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    resetToDefaults();
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button("取消##cancelResetRender", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endPopup();
            }
        }
    }

    private void resetToDefaults() {
        rs.resetToDefaults();
        LOGGER.info("[RenderSettingsPanel] 已重置渲染设置为默认值");
    }
}
