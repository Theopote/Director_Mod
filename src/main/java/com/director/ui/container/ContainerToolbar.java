package com.director.ui.container;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiHoveredFlags;
import imgui.flag.ImGuiStyleVar;

/**
 * 容器面板顶部纯图标工具栏：按功能语义分组（创建/生成 | 选区吸入 | 撤销/重做与布局），
 * 所有按钮统一为正方形图标钮并配备规范两层 Tooltip（标题/快捷键 + 说明或禁用原因）。
 */
public class ContainerToolbar {

    private static final int DIVIDER_COLOR = 0x40FFFFFF;
    private static final float DIVIDER_GAP = 8.0f;

    private final ContainerPanelController controller;

    public ContainerToolbar(ContainerPanelController controller) {
        this.controller = controller;
    }

    public void render() {
        float btnSize = UITheme.Spacing.BUTTON_HEIGHT;
        float padX = UITheme.Spacing.ICON_BUTTON_PADDING_X;
        float padY = UITheme.Spacing.ICON_BUTTON_PADDING_Y;

        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, padX, padY);
        try {
            renderCreationGroup(btnSize);
            drawVerticalDivider(btnSize);
            renderIntakeGroup(btnSize);
            renderHistoryAndLayoutGroup(btnSize);
        } finally {
            ImGui.popStyleVar();
        }
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private void sameLineOrWrap(float btnSize) {
        ImGui.sameLine();
        float spx = ImGui.getStyle().getItemSpacing().x;
        if (btnSize + spx > ImGui.getContentRegionAvailX()) {
            ImGui.newLine();
        }
    }

    private void drawVerticalDivider(float btnSize) {
        ImGui.sameLine(0f, 4f);
        float avail = ImGui.getContentRegionAvailX();
        if (avail < DIVIDER_GAP + btnSize) {
            ImGui.newLine();
            return;
        }
        float x = ImGui.getCursorScreenPosX() + DIVIDER_GAP * 0.5f;
        float y = ImGui.getCursorScreenPosY();
        ImDrawList dl = ImGui.getWindowDrawList();
        dl.addLine(x, y + 3f, x, y + btnSize - 3f, DIVIDER_COLOR, 1.0f);
        ImGui.dummy(DIVIDER_GAP, btnSize);
        ImGui.sameLine(0f, 4f);
    }

    private boolean iconButton(String id, String icon, float btnSize, boolean activeHighlight) {
        if (activeHighlight) {
            ImGui.pushStyleColor(ImGuiCol.Button, 0.25f, 0.48f, 0.80f, 1.0f);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, 0.32f, 0.56f, 0.88f, 1.0f);
        }
        try {
            return ImGui.button(icon + "##" + id, btnSize, btnSize);
        } finally {
            if (activeHighlight) {
                ImGui.popStyleColor(2);
            }
        }
    }

    private static void renderTooltip(String title, String detail) {
        ImGui.beginTooltip();
        ImGui.text(title);
        if (detail != null && !detail.isBlank()) {
            ImGui.textDisabled(detail);
        }
        ImGui.endTooltip();
    }

    private void renderCreationGroup(float btnSize) {
        if (iconButton("container_create", Icons.ADD, btnSize, false)) {
            controller.createNewContainer();
        }
        if (ImGui.isItemHovered()) {
            renderTooltip(
                tr(DirectorLang.ContainerPanel.Toolbar.CREATE_CONTAINER),
                tr(DirectorLang.ContainerPanel.Toolbar.CREATE_CONTAINER_TOOLTIP)
            );
        }

        sameLineOrWrap(btnSize);
        if (iconButton("group_create", Icons.FOLDER, btnSize, false)) {
            controller.createNewGroupContainer();
        }
        if (ImGui.isItemHovered()) {
            renderTooltip(
                tr(DirectorLang.ContainerPanel.Toolbar.CREATE_GROUP),
                tr(DirectorLang.ContainerPanel.Toolbar.CREATE_GROUP_TOOLTIP)
            );
        }

        boolean hasMcSelection = ContainerSelectionUtil.hasMinecraftSelection();
        sameLineOrWrap(btnSize);
        ImGui.beginDisabled(!hasMcSelection);
        if (iconButton("container_generate", Icons.CONTAINER, btnSize, false) && hasMcSelection) {
            controller.generateContainerFromSelection();
        }
        ImGui.endDisabled();
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            renderTooltip(
                tr(DirectorLang.ContainerPanel.Toolbar.GENERATE_CONTAINER),
                hasMcSelection
                    ? tr(DirectorLang.ContainerPanel.Toolbar.GENERATE_CONTAINER_TOOLTIP)
                    : tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_SELECT_BLOCKS_MC)
            );
        }

        sameLineOrWrap(btnSize);
        ImGui.beginDisabled(!hasMcSelection);
        if (iconButton("container_generate_demolition", Icons.ERASER, btnSize, false) && hasMcSelection) {
            controller.generateDemolitionContainerFromSelection();
        }
        ImGui.endDisabled();
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            renderTooltip(
                tr(DirectorLang.ContainerPanel.Toolbar.GENERATE_DEMOLITION),
                hasMcSelection
                    ? tr(DirectorLang.ContainerPanel.Toolbar.GENERATE_DEMOLITION_TOOLTIP)
                    : tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_SELECT_BLOCKS_MC)
            );
        }
    }

    private void renderIntakeGroup(float btnSize) {
        Container selectedContainer = controller.getSelectedContainer();
        boolean hasSelection = selectedContainer != null;
        boolean isGroup = hasSelection && selectedContainer.getType() == ContainerType.GROUP;
        boolean timelineControlled = hasSelection && isTimelineControlled(selectedContainer);
        boolean locked = hasSelection && selectedContainer.isLocked();
        boolean hasMinecraftSelection = ContainerSelectionUtil.hasMinecraftSelection();

        boolean canIntake = hasSelection && !isGroup && !timelineControlled && !locked && hasMinecraftSelection;
        if (!canIntake) ImGui.beginDisabled();
        if (iconButton("intake_selection", Icons.DOWNLOAD, btnSize, false) && canIntake) {
            controller.intakeCurrentSelection();
        }
        if (!canIntake) ImGui.endDisabled();
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            String detail;
            if (!hasSelection) {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_SELECT_CONTAINER_FIRST);
            } else if (isGroup) {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_GROUP_NO_INTAKE);
            } else if (timelineControlled) {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_TIMELINE_NO_INTAKE);
            } else if (locked) {
                detail = tr(DirectorLang.ContainerPanel.Tree.VISIBILITY_LOCKED_TOOLTIP);
            } else if (!hasMinecraftSelection) {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_SELECT_BLOCKS_MC);
            } else {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.INTAKE_SELECTION_TOOLTIP);
            }
            renderTooltip(tr(DirectorLang.ContainerPanel.Toolbar.INTAKE_SELECTION), detail);
        }

        boolean intakeEnabled = hasSelection && !isGroup && selectedContainer.isIntakeEnabled() && !locked;
        boolean canToggleIntake = hasSelection && !isGroup && !timelineControlled && !locked;
        String intakeIcon = intakeEnabled ? Icons.PAUSE : Icons.PLAY;
        String intakeTitle = intakeEnabled
            ? tr(DirectorLang.ContainerPanel.Toolbar.STOP_INTAKE)
            : tr(DirectorLang.ContainerPanel.Toolbar.LIVE_INTAKE);

        sameLineOrWrap(btnSize);
        if (!canToggleIntake) ImGui.beginDisabled();
        if (iconButton("toggle_intake", intakeIcon, btnSize, intakeEnabled) && canToggleIntake) {
            controller.toggleIntake(selectedContainer.getId());
        }
        if (!canToggleIntake) ImGui.endDisabled();
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            String detail;
            if (!hasSelection) {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_SELECT_CONTAINER_FIRST);
            } else if (isGroup) {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_GROUP_NO_LIVE_INTAKE);
            } else if (timelineControlled) {
                detail = tr(DirectorLang.ContainerPanel.Toolbar.TOOLTIP_TIMELINE_NO_LIVE_INTAKE);
            } else if (locked) {
                detail = tr(DirectorLang.ContainerPanel.Tree.VISIBILITY_LOCKED_TOOLTIP);
            } else {
                detail = intakeEnabled
                    ? tr(DirectorLang.ContainerPanel.Toolbar.STOP_INTAKE_TOOLTIP)
                    : tr(DirectorLang.ContainerPanel.Toolbar.LIVE_INTAKE_TOOLTIP);
            }
            renderTooltip(intakeTitle, detail);
        }
    }

    private void renderHistoryAndLayoutGroup(float btnSize) {
        float spx = ImGui.getStyle().getItemSpacing().x;
        float rightGroupW = btnSize * 3f + spx * 2f;

        ImGui.sameLine();
        float avail = ImGui.getContentRegionAvailX();
        if (avail >= rightGroupW + 8f) {
            // 空间充足时右对齐，与左侧创建/吸入工具拉开清晰视觉间距
            float targetX = ImGui.getCursorPosX() + (avail - rightGroupW);
            ImGui.setCursorPosX(targetX);
        } else if (avail >= rightGroupW + DIVIDER_GAP) {
            drawVerticalDivider(btnSize);
        } else {
            ImGui.newLine();
        }

        boolean canUndo = controller.canUndo();
        if (!canUndo) ImGui.beginDisabled();
        if (iconButton("container_undo", Icons.UNDO, btnSize, false) && canUndo) {
            controller.undo();
        }
        if (!canUndo) ImGui.endDisabled();
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            renderTooltip("撤销 (Ctrl+Z)", canUndo ? "撤销上一步容器操作" : "当前无可撤销的操作");
        }

        ImGui.sameLine();
        boolean canRedo = controller.canRedo();
        if (!canRedo) ImGui.beginDisabled();
        if (iconButton("container_redo", Icons.REDO, btnSize, false) && canRedo) {
            controller.redo();
        }
        if (!canRedo) ImGui.endDisabled();
        if (ImGui.isItemHovered(ImGuiHoveredFlags.AllowWhenDisabled)) {
            renderTooltip("重做 (Ctrl+Y)", canRedo ? "重做已撤销的容器操作" : "当前无可重做的操作");
        }

        ImGui.sameLine();
        if (iconButton("container_layout_menu", Icons.MORE_VERTICAL, btnSize, false)) {
            ImGui.openPopup("ContainerLayoutPopup##layout");
        }
        if (ImGui.isItemHovered()) {
            renderTooltip("布局与树视图", "展开/折叠全部节点、重置左右分割比例");
        }
        if (ImGui.beginPopup("ContainerLayoutPopup##layout")) {
            ContainerPanelState state = controller.getState();
            String expandLabel = state != null && state.isExpandAll() ? "折叠全部" : "展开全部";
            if (ImGui.menuItem(expandLabel)) {
                controller.toggleExpandAll();
            }
            if (ImGui.menuItem("重置分割") && state != null) {
                state.setLeftPanelWidthRatio(0.5f);
                state.setLeftRatioBeforeCollapse(0.5f);
            }
            ImGui.endPopup();
        }
    }

    private boolean isTimelineControlled(Container container) {
        return container != null
            && DirectorServices.get().containerTimeline().isContainerOnTimeline(container.getId());
    }
}
