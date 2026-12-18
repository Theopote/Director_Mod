package com.director.ui.container;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.type.ImString;

import java.util.ArrayList;
import java.util.List;

/**
 * ContainerTreeView 负责渲染容器树以及相关交互。
 */
public class ContainerTreeView {

    private final ContainerPanelController controller;
    private final ContainerTreeInteractionHandler interactionHandler;
    private final ContainerTreeRenderer renderer;
    private final ImString search = new ImString(256);
    private boolean timelineOnlyFilter = false;

    public ContainerTreeView(ContainerPanelController controller, ContainerPanelState state) {
        this.controller = controller;
        InlineRenamer inlineRenamer = new InlineRenamer(controller, state);
        this.interactionHandler = new ContainerTreeInteractionHandler(controller, state, inlineRenamer);
        this.renderer = new ContainerTreeRenderer(controller, state, interactionHandler, inlineRenamer);
    }

    public void render() {
        renderSearchAndFilterBar();
        if (!ImGui.beginChild("ContainerTree", 0, 0, true)) {
            ImGui.endChild();
            return;
        }

        try {
            var timelineContainerIds = DirectorServices.get().containerTimeline().getContainersOnTimeline();
            interactionHandler.beginFrame(timelineContainerIds);
            List<Container> roots = new ArrayList<>(controller.getRootContainers());
            renderer.renderTree(roots, search.get(), timelineContainerIds, timelineOnlyFilter);
            interactionHandler.handleMarqueeSelection();
            interactionHandler.handleRootDropArea();
            interactionHandler.handleCanvasContextMenu();
        } finally {
            ImGui.endChild();
        }
    }

    private void renderSearchAndFilterBar() {
        boolean hasQuery = !search.get().isEmpty();
        float btnSize = UITheme.Spacing.BUTTON_HEIGHT;
        float spx = ImGui.getStyle().getItemSpacing().x;
        float rightControlsW = btnSize + spx + (hasQuery ? btnSize + spx : 0f);
        float inputW = Math.max(40f, ImGui.getContentRegionAvailX() - rightControlsW);

        ImGui.setNextItemWidth(inputW);
        ImGui.inputTextWithHint("##containerSearch",
                DirectorI18n.translate(DirectorLang.ContainerPanel.SEARCH), search);

        if (hasQuery) {
            ImGui.sameLine();
            if (ImGui.button(Icons.CLOSE + "##clearContainerSearch", btnSize, btnSize)) {
                search.set("");
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip("清空搜索");
            }
        }

        ImGui.sameLine();
        if (timelineOnlyFilter) {
            ImGui.pushStyleColor(ImGuiCol.Button, 0.25f, 0.48f, 0.80f, 1.0f);
            ImGui.pushStyleColor(ImGuiCol.ButtonHovered, 0.32f, 0.56f, 0.88f, 1.0f);
        }
        try {
            if (ImGui.button(Icons.TIMELINE + "##filterTimelineOnly", btnSize, btnSize)) {
                timelineOnlyFilter = !timelineOnlyFilter;
            }
        } finally {
            if (timelineOnlyFilter) {
                ImGui.popStyleColor(2);
            }
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(timelineOnlyFilter ? "当前：仅显示时间线上的容器（点击显示全部）" : "筛选：仅显示已上时间线的容器");
        }
    }
}
