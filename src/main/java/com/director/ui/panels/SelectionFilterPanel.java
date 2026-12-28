package com.director.ui.panels;

import com.director.core.selection.block_filters.BlockFilter;
import com.director.core.selection.block_filters.FilterIds;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.aware.ICommandsAware;
import com.director.ui.commands.SelectionFilterCommands;
import com.director.ui.commands.UICommandFacade;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyRow;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImString;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * SelectionFilterPanel v3.0
 * <p>
 * UI-only 重构版本：
 * - 面向普通用户的“人话过滤”
 * - 保留完整高级过滤能力
 * - 不直接接触 Pipeline / Manager
 * <p>
 * 三层语义（底层共用 BlockFilterPipeline）：
 * - 层 1「选择内容」：基础 Checkbox，人话（忽略空气/水/岩浆，仅固体/植物/可替换）
 * - 层 2「选择模式」：Preset 的 UI 语义（切换、保存、删除自定义模式）
 * - 层 3「高级过滤器」：规则选择、当前规则列表、清空
 */
public class SelectionFilterPanel extends AbstractPanel implements ICommandsAware {
    private static final Comparator<String> PRESET_ID_COMPARATOR = Comparator
            .comparingInt(SelectionFilterPanel::presetSortOrder)
            .thenComparing(FilterIds::getPresetDisplayName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Comparator.naturalOrder());
    private static final Comparator<String> FILTER_ID_COMPARATOR = Comparator
            .comparingInt(SelectionFilterPanel::filterSortOrder)
            .thenComparing(FilterIds::getFilterDisplayName, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Comparator.naturalOrder());

    public static final String PANEL_NAME = PanelId.SELECTION_FILTER;
    private static final Logger LOGGER = LoggerFactory.getLogger(SelectionFilterPanel.class);
    private static final String DELETE_PRESET_POPUP_ID = "删除自定义模式确认##confirmDeleteFilterPreset";

    private UICommandFacade commands;

    /** 当前选择的过滤器 ID（高级区） */
    private String selectedFilterId = "";

    /** 当前选择的模式 / 预设 */
    private String selectedPresetId = "";

    /** 新建模式名称 */
    private final ImString presetNameInput = new ImString("", 64);

    /** 保存模式被拒绝时的提示（如使用内置名），成功保存后清空 */
    private String saveBlockedReason = null;

    /** 待确认删除的自定义模式 ID */
    private String pendingDeletePresetId = null;

    public SelectionFilterPanel() {
        super();
        initDefaultVisible(false);  // 默认布局不打开，需从菜单「选择过滤」打开
    }

    @Override
    public void setCommands(UICommandFacade commands) {
        this.commands = commands;
    }

    private SelectionFilterCommands sf() {
        return commands != null ? commands.selectionFilter() : null;
    }

    @Override
    public String getPanelName() {
        return PANEL_NAME;
    }

    @Override
    public String getWindowName() {
        return PanelWindows.selectionFilter();
    }

    @Override
    public int getPriority() {
        return 25;
    }

    @Override
    protected int getWindowFlags() {
        return super.getWindowFlags();
    }

    @Override
    protected void doRender() {
        SelectionFilterCommands sf = sf();
        if (sf == null) {
            ImGui.textDisabled(t(DirectorLang.SelectionFilterPanel.WAITING_COMMANDS));
            return;
        }

        int activeCount = sf.size();

        // ===== 层 1：基础内容过滤（普通用户） =====
        if (Card.begin("selFilter1", Icons.TARGET + " " + t(DirectorLang.SelectionFilterPanel.SECTION_BASIC))) {
            renderBasicFilters(sf);
        }
        Card.end();

        // ===== 层 2：选择模式（预设） =====
        if (Card.begin("selFilter2", Icons.BOOKMARK + " " + t(DirectorLang.SelectionFilterPanel.SECTION_MODES), false)) {
            renderModes(sf);
        }
        Card.end();

        // ===== 层 3：高级过滤（实时展示生效规则数） =====
        String advTitle = Icons.TOOLS + " " + t(DirectorLang.SelectionFilterPanel.SECTION_ADVANCED)
                + " (" + activeCount + ")";
        if (Card.begin("selFilter3", advTitle, false)) {
            renderAdvancedFilters(sf);
        }
        Card.end();
    }

    // -------------------------------------------------
    // 层 1：基础内容过滤（Checkbox，人话）
    // -------------------------------------------------
    private void renderBasicFilters(SelectionFilterCommands sf) {
        UITheme.subheading("排除项");
        checkboxFilter(sf, t(DirectorLang.SelectionFilterPanel.BASIC_EXCLUDE_AIR), FilterIds.EXCLUDE_AIR);
        checkboxFilter(sf, t(DirectorLang.SelectionFilterPanel.BASIC_EXCLUDE_WATER), FilterIds.EXCLUDE_WATER);
        checkboxFilter(sf, t(DirectorLang.SelectionFilterPanel.BASIC_EXCLUDE_LAVA), FilterIds.EXCLUDE_LAVA);

        ImGui.spacing();
        UITheme.subheading("仅保留项");
        checkboxFilter(sf, t(DirectorLang.SelectionFilterPanel.BASIC_SOLID_ONLY), FilterIds.SOLID_ONLY);
        checkboxFilter(sf, t(DirectorLang.SelectionFilterPanel.BASIC_PLANT_ONLY), FilterIds.PLANT_ONLY);
        checkboxFilter(sf, t(DirectorLang.SelectionFilterPanel.BASIC_REPLACEABLE_ONLY), FilterIds.REPLACEABLE_ONLY);
        checkboxFilter(sf, t(DirectorLang.SelectionFilterPanel.BASIC_TRANSPARENT_ONLY), FilterIds.TRANSPARENT_ONLY);

        String conflict = getBasicConflictHint(sf);
        if (conflict != null) {
            ImGui.spacing();
            InlineNotice.draw(InlineNotice.Level.WARNING, conflict);
        }
    }

    /** 检测基础层互斥组合：solid_only 与 plant/replaceable/transparent 同时开易导致选不到。仅提示，不自动取消。 */
    private String getBasicConflictHint(SelectionFilterCommands sf) {
        if (!sf.isFilterEnabled(FilterIds.SOLID_ONLY)) return null;
        List<String> with = new ArrayList<>();
        if (sf.isFilterEnabled(FilterIds.PLANT_ONLY)) with.add(t(DirectorLang.SelectionFilterPanel.BASIC_PLANT_ONLY));
        if (sf.isFilterEnabled(FilterIds.REPLACEABLE_ONLY)) with.add(t(DirectorLang.SelectionFilterPanel.CONFLICT_REPLACEABLE_SHORT));
        if (sf.isFilterEnabled(FilterIds.TRANSPARENT_ONLY)) with.add(t(DirectorLang.SelectionFilterPanel.BASIC_TRANSPARENT_ONLY));
        if (with.isEmpty()) return null;
        return t(DirectorLang.SelectionFilterPanel.CONFLICT_HINT, String.join(t(DirectorLang.SelectionFilterPanel.CONFLICT_DELIMITER), with));
    }

    private void checkboxFilter(SelectionFilterCommands sf, String label, String filterId) {
        boolean enabled = sf.isFilterEnabled(filterId);
        PropertyRow.label(label);
        if (ImGui.checkbox("##" + filterId, enabled)) {
            sf.setFilterEnabled(filterId, !enabled);
            selectedPresetId = "";
            LOGGER.info("[SelectionFilter] {} -> {}", filterId, !enabled);
        }
    }

    // -------------------------------------------------
    // 层 2：选择模式（Preset 切换、保存、删除）
    // -------------------------------------------------
    private void renderModes(SelectionFilterCommands sf) {
        List<String> presetIds = new ArrayList<>(sf.getPresetIds());
        presetIds.sort(PRESET_ID_COMPARATOR);
        if (!selectedPresetId.isEmpty() && !presetIds.contains(selectedPresetId)) {
            selectedPresetId = "";
        }
        String current = selectedPresetId.isEmpty()
                ? t(DirectorLang.SelectionFilterPanel.MODE_CUSTOM)
                : FilterIds.getPresetDisplayName(selectedPresetId);
        boolean canDeletePreset = !selectedPresetId.isEmpty() && !FilterIds.isBuiltinPresetId(selectedPresetId);

        float spacing = UITheme.Spacing.SMALL;
        float rowHeight = ImGui.getFrameHeight();

        PropertyRow.label(t(DirectorLang.SelectionFilterPanel.MODE_CURRENT_LABEL));
        float comboAvail = ImGui.getContentRegionAvailX();
        float comboWidth = canDeletePreset
                ? Math.max(UITheme.scaled(64.0f), comboAvail - rowHeight - spacing)
                : -1f;
        ImGui.setNextItemWidth(comboWidth);
        if (ImGui.beginCombo("##modeSelect", current)) {
            for (String id : presetIds) {
                boolean selected = id.equals(selectedPresetId);
                String label = FilterIds.getPresetDisplayName(id);
                if (ImGui.selectable(label + "##" + id, selected)) {
                    selectedPresetId = id;
                    sf.loadPreset(id);
                    LOGGER.info("[SelectionFilter] 切换模式: {}", id);
                }
                if (selected) ImGui.setItemDefaultFocus();
            }
            ImGui.endCombo();
        }
        if (canDeletePreset) {
            ImGui.sameLine(0f, spacing);
            if (ImGui.button(Icons.DELETE + "##deletePreset", rowHeight, rowHeight)) {
                pendingDeletePresetId = selectedPresetId;
                ImGui.openPopup(DELETE_PRESET_POPUP_ID);
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip("删除自定义模式");
            }
        }
        renderDeletePresetConfirmModal(sf);

        ImGui.spacing();

        PropertyRow.label(t(DirectorLang.SelectionFilterPanel.MODE_SAVE_LABEL));
        String saveBtnLabel = t(DirectorLang.SelectionFilterPanel.MODE_SAVE_BUTTON);
        float saveBtnW = ImGui.calcTextSize(saveBtnLabel).x + ImGui.getStyle().getFramePaddingX() * 2f + UITheme.scaled(8.0f);
        float inputW = Math.max(UITheme.scaled(64.0f), ImGui.getContentRegionAvailX() - saveBtnW - spacing);
        ImGui.setNextItemWidth(inputW);
        ImGui.inputText("##newModeName", presetNameInput);
        ImGui.sameLine(0f, spacing);

        String trimmedName = presetNameInput.get().trim();
        boolean canSave = !trimmedName.isEmpty() && !sf.isEmpty();
        ImGui.beginDisabled(!canSave);
        try {
            if (ImGui.button(saveBtnLabel + "##savePresetBtn", saveBtnW, rowHeight)) {
                saveBlockedReason = null;
                if (FilterIds.isBuiltinPresetId(trimmedName)) {
                    saveBlockedReason = t(DirectorLang.SelectionFilterPanel.MODE_SAVE_BUILTIN_BLOCKED);
                } else {
                    sf.savePreset(trimmedName);
                    selectedPresetId = trimmedName;
                    presetNameInput.set("");
                    LOGGER.info("[SelectionFilter] 保存新模式: {}", trimmedName);
                }
            }
        } finally {
            ImGui.endDisabled();
        }
        if (!canSave && ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            ImGui.setTooltip(sf.isEmpty() ? "当前过滤规则为空，无法保存为模式" : "请先输入模式名称");
        }
        if (saveBlockedReason != null) {
            ImGui.spacing();
            InlineNotice.draw(InlineNotice.Level.WARNING, saveBlockedReason);
        }
    }

    private void renderDeletePresetConfirmModal(SelectionFilterCommands sf) {
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        int flags = ImGuiWindowFlags.AlwaysAutoResize | ImGuiWindowFlags.NoSavedSettings;
        if (ImGui.beginPopupModal(DELETE_PRESET_POPUP_ID, flags)) {
            try {
                String targetName = pendingDeletePresetId != null
                        ? FilterIds.getPresetDisplayName(pendingDeletePresetId)
                        : "";
                ImGui.pushTextWrapPos(ImGui.getCursorPosX() + UITheme.scaled(300.0f));
                try {
                    ImGui.textWrapped("确认删除自定义模式「" + targetName + "」？删除后无法恢复。");
                } finally {
                    ImGui.popTextWrapPos();
                }
                ImGui.spacing();
                float btnW = UITheme.scaled(100.0f);
                if (ImGui.button("确认删除##confirmDelPreset", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    if (pendingDeletePresetId != null && !pendingDeletePresetId.isEmpty()) {
                        sf.deletePreset(pendingDeletePresetId);
                        if (pendingDeletePresetId.equals(selectedPresetId)) {
                            selectedPresetId = "";
                        }
                        LOGGER.info("[SelectionFilter] 删除自定义模式: {}", pendingDeletePresetId);
                    }
                    pendingDeletePresetId = null;
                    ImGui.closeCurrentPopup();
                }
                ImGui.sameLine();
                if (ImGui.button("取消##cancelDelPreset", btnW, UITheme.Spacing.BUTTON_HEIGHT)) {
                    pendingDeletePresetId = null;
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endPopup();
            }
        }
    }

    // -------------------------------------------------
    // 层 3：高级过滤（规则选择、紧凑单行规则列表、清空）
    // -------------------------------------------------
    private void renderAdvancedFilters(SelectionFilterCommands sf) {
        List<String> ids = new ArrayList<>(sf.getFilterIds());
        ids.sort(FILTER_ID_COMPARATOR);
        String currentName = selectedFilterId.isEmpty()
                ? t(DirectorLang.SelectionFilterPanel.ADV_RULE_PLACEHOLDER)
                : FilterIds.getFilterDisplayName(selectedFilterId);

        float spacing = UITheme.Spacing.SMALL;
        float rowHeight = ImGui.getFrameHeight();
        String addBtnLabel = t(DirectorLang.SelectionFilterPanel.ADV_ADD_RULE_BUTTON);
        float addBtnW = ImGui.calcTextSize(addBtnLabel).x + ImGui.getStyle().getFramePaddingX() * 2f + UITheme.scaled(8.0f);

        PropertyRow.label(t(DirectorLang.SelectionFilterPanel.ADV_ADD_RULE_LABEL));
        float comboW = Math.max(UITheme.scaled(64.0f), ImGui.getContentRegionAvailX() - addBtnW - spacing);
        ImGui.setNextItemWidth(comboW);
        if (ImGui.beginCombo("##filterType", currentName)) {
            for (String id : ids) {
                boolean selected = id.equals(selectedFilterId);
                boolean active = sf.isFilterEnabled(id);
                String label = FilterIds.getFilterDisplayName(id);
                String itemLabel = active ? Icons.CHECK + " " + label : label;
                if (ImGui.selectable(itemLabel + "##" + id, selected)) {
                    selectedFilterId = id;
                }
                if (selected) ImGui.setItemDefaultFocus();
            }
            ImGui.endCombo();
        }

        BlockFilter pendingFilter = selectedFilterId.isEmpty() ? null : sf.getFilter(selectedFilterId);
        ImGui.sameLine(0f, spacing);
        ImGui.beginDisabled(pendingFilter == null);
        try {
            if (ImGui.button(addBtnLabel + "##addRuleBtn", addBtnW, rowHeight) && pendingFilter != null) {
                sf.appendFilter(pendingFilter);
                selectedPresetId = "";
                LOGGER.info("[SelectionFilter] 添加高级规则: {}", selectedFilterId);
            }
        } finally {
            ImGui.endDisabled();
        }

        ImGui.spacing();
        UITheme.subheading("当前生效规则");

        List<BlockFilter> filters = new ArrayList<>(sf.getFilters());
        if (filters.isEmpty()) {
            UITheme.label(t(DirectorLang.SelectionFilterPanel.ADV_EMPTY), UITheme.DarkTheme.TEXT_DISABLED);
        } else if (filters.size() > 6) {
            if (ImGui.beginChild("##activeFilterList", -1f, UITheme.scaled(180.0f), true)) {
                renderRuleRows(sf, filters);
            }
            ImGui.endChild();
        } else {
            renderRuleRows(sf, filters);
        }

        ImGui.spacing();
        ImGui.beginDisabled(filters.isEmpty());
        try {
            if (ImGui.button(Icons.DELETE + " " + t(DirectorLang.SelectionFilterPanel.ADV_CLEAR_ALL) + "##clearRules",
                    -1f, UITheme.Spacing.BUTTON_HEIGHT)) {
                sf.clear();
                selectedPresetId = "";
                LOGGER.info("[SelectionFilter] 清空所有规则");
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    private void renderRuleRows(SelectionFilterCommands sf, List<BlockFilter> filters) {
        float spacing = UITheme.Spacing.SMALL;
        float rmBtnSize = ImGui.getFrameHeight();
        for (int i = 0; i < filters.size(); i++) {
            BlockFilter filter = filters.get(i);
            String filterId = sf.getFilterId(filter);
            String name = filterId != null
                    ? FilterIds.getFilterDisplayName(filterId)
                    : t(DirectorLang.SelectionFilterPanel.ADV_UNREGISTERED_FILTER);
            String rowText = (i + 1) + ". " + name;

            float textWidth = Math.max(UITheme.scaled(60.0f), ImGui.getContentRegionAvailX() - rmBtnSize - spacing);
            ImGui.alignTextToFramePadding();
            ImGui.selectable(rowText + "##ruleRow" + i, false, 0, textWidth, rmBtnSize);
            if (ImGui.isItemHovered()) {
                String tooltip = (filterId != null && !filterId.isBlank())
                        ? name + " (" + filterId + ")"
                        : name + " (" + t(DirectorLang.SelectionFilterPanel.ADV_UNREGISTERED_FILTER) + ")";
                ImGui.setTooltip(tooltip);
            }

            ImGui.sameLine(0f, spacing);
            if (ImGui.button(Icons.DELETE + "##rm" + i, rmBtnSize, rmBtnSize)) {
                sf.removeFilterAt(i);
                selectedPresetId = "";
                LOGGER.info("[SelectionFilter] 移除规则: {}", name);
                break;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip("移除此规则");
            }
        }
    }

    private static String t(String key, Object... args) {
        return DirectorI18n.translate(key, args);
    }

    private static int presetSortOrder(String presetId) {
        if (presetId == null) return Integer.MAX_VALUE;
        return switch (presetId) {
            case FilterIds.PRESET_DEFAULT -> 0;
            case FilterIds.PRESET_TERRAIN_EDIT -> 1;
            case FilterIds.PRESET_PLANT_EDIT -> 2;
            case FilterIds.PRESET_FLUID_EDIT -> 3;
            case FilterIds.PRESET_REPLACEABLE_EDIT -> 4;
            default -> 1000;
        };
    }

    private static int filterSortOrder(String filterId) {
        if (filterId == null) return Integer.MAX_VALUE;
        return switch (filterId) {
            case FilterIds.EXCLUDE_AIR -> 0;
            case FilterIds.EXCLUDE_WATER -> 1;
            case FilterIds.EXCLUDE_LAVA -> 2;
            case FilterIds.SOLID_ONLY -> 3;
            case FilterIds.PLANT_ONLY -> 4;
            case FilterIds.REPLACEABLE_ONLY -> 5;
            case FilterIds.TRANSPARENT_ONLY -> 6;

            case FilterIds.SAME_BLOCK_TYPE -> 100;
            case FilterIds.SURFACE_ONLY -> 101;
            case FilterIds.VISIBLE_ONLY -> 102;
            case FilterIds.CONNECTED_ONLY -> 103;
            case FilterIds.MAX_DEPTH_LIMIT -> 104;

            case FilterIds.WITHIN_BBOX -> 200;
            case FilterIds.WITHIN_CHUNK -> 201;
            case FilterIds.WITHIN_RADIUS -> 202;
            case FilterIds.MAX_BLOCK_COUNT -> 203;

            case FilterIds.LUMINOUS -> 300;
            case FilterIds.LUMINOUS_5 -> 301;
            case FilterIds.LUMINOUS_10 -> 302;
            default -> 1000;
        };
    }
}
