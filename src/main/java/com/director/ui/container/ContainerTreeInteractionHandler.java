package com.director.ui.container;

import com.director.ui.theme.UITheme;
import com.director.core.container.Container;
import com.director.core.container.ContainerType;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import imgui.ImGui;
import imgui.ImDrawList;
import imgui.flag.ImGuiMouseButton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 负责容器树所有与用户交互相关的逻辑，如点击、拖放、上下文菜单等。
 *
 * <p>设计原则（与 Renderer / Command 对齐）：
 * <ul>
 *   <li>可见节点 = 可点 = 可选：每行一个 treeNodeEx，hit 与 ImGui item 一致；组内不画行内图标，避免抢点击。</li>
 *   <li>拖拽与 Selection 对齐：多选用 selection.getSelected() 作为 payload，否则当前节点；drop 统一走
 *       {@code controller.moveContainers(ids, targetParentId, targetIndex)} → MoveContainersCommand。</li>
 *   <li>Group 仅展开/折叠、不可拖拽；仍可作为 drop target。多选时禁用 InlineRename；Group 双击不触发 rename。</li>
 *   <li>Selection 生命周期：仅在「空白区域左键」时 clearSelection；树展开/折叠、刷新不清空。</li>
 * </ul>
 *
 * <p>事件流时序图与三条铁律（Interaction 只解释输入 / Selection 只表达意图 / Command 唯一改模型）：
 * 详见 {@code docs/CONTAINER_PANEL_EVENT_FLOW.md}，作后续 bug 的判官。
 */
class ContainerTreeInteractionHandler {

    static final String DND_PAYLOAD_TYPE = "DIRECTOR_CONTAINER";
    private static final String POPUP_CONTAINER_CONTEXT = "ContainerContextMenu";

    private static final Logger LOGGER = LoggerFactory.getLogger(ContainerTreeInteractionHandler.class);

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String tr(String key, Object... args) {
        return DirectorI18n.translate(key, args);
    }

    /** 拖拽时在 setDragDropPayload 中写入，accept 时若 payload 不可用则用此回退，确保批量拖放可靠 */
    private String lastDragPayloadData;
    private boolean anyNodeHoveredThisFrame;
    private boolean anyNodeClickedThisFrame;
    private Set<UUID> timelineContainerIds = Set.of();
    private final Map<UUID, Boolean> timelineControlledCache = new HashMap<>();
    private final List<NodeRow> nodeRows = new ArrayList<>();
    private boolean marqueeActive;
    private float marqueeStartX;
    private float marqueeStartY;
    private boolean marqueeAdditive;

    private final ContainerPanelController controller;
    private final ContainerPanelState state;
    private final InlineRenamer inlineRenamer;

    ContainerTreeInteractionHandler(ContainerPanelController controller,
                                    ContainerPanelState state,
                                    InlineRenamer inlineRenamer) {
        this.controller = controller;
        this.state = state;
        this.inlineRenamer = inlineRenamer;
    }

    void beginFrame(Set<UUID> timelineContainerIds) {
        anyNodeHoveredThisFrame = false;
        anyNodeClickedThisFrame = false;
        this.timelineContainerIds = timelineContainerIds;
        timelineControlledCache.clear();
        nodeRows.clear();
    }

    void registerNodeRow(Container container, imgui.ImVec2 min, imgui.ImVec2 max) {
        if (container != null && min != null && max != null) {
            nodeRows.add(new NodeRow(container, min.x, min.y, max.x, max.y));
        }
    }

    void handleNodeInteraction(Container container,
                               boolean isHovered,
                               boolean isLeftClicked,
                               boolean isDoubleClicked) {
        if (isHovered) {
            anyNodeHoveredThisFrame = true;
            state.setHoveredContainer(container);
        }

        // ✅ 双击语义：仅当「单选 + 非 Group」时开始重命名
        // - 多选：不触发 rename，避免误操作（需 enforce：selection.size()==1 才 rename）
        // - Group：双击仅用于展开/折叠（由 treeNodeEx 处理），不进入 rename
        if (isDoubleClicked) {
            if (inlineRenamer.isEditing() && !inlineRenamer.isRenaming(container)) {
                inlineRenamer.cancelEditing("startRenamingOther");
            }
            boolean singleSelected = controller.getSelectedContainers().size() == 1;
            boolean isGroup = container.getType() == ContainerType.GROUP;
            if (singleSelected && !isGroup && !isTimelineControlled(container)) {
                inlineRenamer.startRenaming(container);
            }
        }

        if (isLeftClicked) {
            if (ImGui.getIO().getKeyAlt()) {
                return;
            }
            anyNodeClickedThisFrame = true;
            // 诊断「组内点不中」：若点不中时此日志从不出现，说明 isItemClicked 未命中（ImGui/叠层）；若出现则问题在 selectContainer 或 SelectionModel
            if (container.getParent() != null) {
                LOGGER.debug("[ContainerTree] 组内节点收到左键点击: id={} name={}", container.getId(), container.getName());
            }

            // ✅ 点击其他节点：如果正在编辑另一个节点，按"点击别处提交"的习惯处理
            if (inlineRenamer.isEditing() && !inlineRenamer.isRenaming(container)) {
                inlineRenamer.requestCommit();
            }

            boolean multiSelect = ImGui.getIO().getKeyCtrl();
            boolean rangeSelect = ImGui.getIO().getKeyShift();
            if (!multiSelect && !rangeSelect
                    && controller.isContainerSelected(container.getId())
                    && controller.getSelectedContainers().size() > 1) {
                return;
            }
            controller.selectContainer(container.getId(), multiSelect, rangeSelect);
        }
    }

    boolean setupDragAndDrop(Container container, boolean hovered) {
        boolean dragSourceActive = false;
        java.util.Collection<Container> selectedContainers = controller.getActionableSelectedContainers();
        boolean isSelected = controller.isContainerSelected(container.getId());
        boolean hasMultipleSelection = selectedContainers.size() > 1 && isSelected;
        boolean isOnTimeline = timelineContainerIds.contains(container.getId());
        boolean canDrag = !container.isGroup() && !container.isLocked()
            && !isOnTimeline
            && !ImGui.getIO().getKeyAlt();
        if (hasMultipleSelection) {
            canDrag &= selectedContainers.stream()
                    .allMatch(c -> c != null && !c.isGroup() && !c.isLocked()
                            && !timelineContainerIds.contains(c.getId()));
        }

        // 不依赖 hovered：beginDragDropSource() 仅在从本节点发起拖拽时为 true
        if (canDrag && ImGui.beginDragDropSource()) {
            dragSourceActive = true;
            try {
                if (hasMultipleSelection) {
                    StringBuilder payloadBuilder = new StringBuilder();
                    for (Container c : selectedContainers) {
                        if (!payloadBuilder.isEmpty()) {
                            payloadBuilder.append(",");
                        }
                        payloadBuilder.append(c.getId().toString());
                    }
                    lastDragPayloadData = payloadBuilder.toString();
                    ImGui.setDragDropPayload(DND_PAYLOAD_TYPE, lastDragPayloadData);
                    ImGui.text(tr(DirectorLang.ContainerPanel.ContextMenu.DRAG_MULTIPLE, selectedContainers.size()));
                } else {
                    lastDragPayloadData = container.getId().toString();
                    ImGui.setDragDropPayload(DND_PAYLOAD_TYPE, lastDragPayloadData);
                    ImGui.text(tr(DirectorLang.ContainerPanel.ContextMenu.DRAG_SINGLE, container.getName()));
                }
            } finally {
                ImGui.endDragDropSource();
            }
        }

        if (ImGui.beginDragDropTarget()) {
            try {
                ImGui.setTooltip(DirectorI18n.translate(container.getType() == ContainerType.GROUP
                        ? "gui.director.container.drop_into_group" : "gui.director.container.drop_before", container.getName()));
                Object payload = ImGui.acceptDragDropPayload(DND_PAYLOAD_TYPE);
                if (payload != null) {
                    String raw = (payload instanceof String) ? (String) payload : null;
                    if (raw == null || parsePayloadIds(raw).isEmpty()) raw = lastDragPayloadData;
                    if (raw != null && !parsePayloadIds(raw).isEmpty()) {
                        handleDropPayload(container, raw);
                    }
                }
            } finally {
                ImGui.endDragDropTarget();
            }
        }
        return dragSourceActive;
    }

    void handleRootDropArea() {
        if (!ImGui.isWindowHovered() || marqueeActive) {
            return;
        }

        // 处理空白区域的左键点击：取消选中容器
        if (ImGui.isMouseClicked(ImGuiMouseButton.Left)
                && !ImGui.isAnyItemHovered()
                && !anyNodeHoveredThisFrame
                && !anyNodeClickedThisFrame) {
            // ✅ 空白点击：取消重命名（避免误提交半成品）
            inlineRenamer.cancelEditing("clearSelection");
            controller.clearSelection();
            LOGGER.debug("[ContainerTreeInteractionHandler] 空白区域点击：已取消选中容器");
        }
        
        if (ImGui.beginDragDropTarget()) {
            try {
                Object payload = ImGui.acceptDragDropPayload(DND_PAYLOAD_TYPE);
                if (payload != null) {
                    String raw = (payload instanceof String) ? (String) payload : null;
                    if (raw == null || parsePayloadIds(raw).isEmpty()) raw = lastDragPayloadData;
                    if (raw != null) {
                        List<UUID> ids = parsePayloadIds(raw);
                        if (!ids.isEmpty()) {
                            if (inlineRenamer.isEditing()) {
                                inlineRenamer.cancelEditing("dragToRoot");
                            }
                            controller.moveContainers(ids, null, -1);
                            LOGGER.info("[ContainerTreeInteractionHandler] 将 {} 个容器移动到根", ids.size());
                        }
                    }

                }
            } finally {
                ImGui.endDragDropTarget();
            }
        }

    }

    void handleMarqueeSelection() {
        if (!ImGui.isWindowHovered() || inlineRenamer.isEditing()) {
            return;
        }
        var io = ImGui.getIO();
        if (io.getKeyAlt() && ImGui.isMouseClicked(ImGuiMouseButton.Left)) {
            marqueeActive = true;
            marqueeStartX = io.getMousePosX();
            marqueeStartY = io.getMousePosY();
            marqueeAdditive = io.getKeyCtrl();
        }
        if (!marqueeActive) {
            return;
        }
        float x1 = Math.min(marqueeStartX, io.getMousePosX());
        float y1 = Math.min(marqueeStartY, io.getMousePosY());
        float x2 = Math.max(marqueeStartX, io.getMousePosX());
        float y2 = Math.max(marqueeStartY, io.getMousePosY());

        ImDrawList drawList = ImGui.getWindowDrawList();
        drawList.addRectFilled(x1, y1, x2, y2, 0x3F7AC7FF);
        drawList.addRect(x1, y1, x2, y2, 0xFF7AC7FF, 0f, 0, 1f);

        if (ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            List<Container> selected = new ArrayList<>();
            for (NodeRow row : nodeRows) {
                if (row.maxX > x1 && row.minX < x2 && row.maxY > y1 && row.minY < y2) {
                    selected.add(row.container);
                }
            }
            controller.selectContainers(selected, marqueeAdditive);
            marqueeActive = false;
        }
    }

    private static List<UUID> parsePayloadIds(String payload) {
        List<UUID> out = new ArrayList<>();
        if (payload == null || payload.isBlank()) return out;
        for (String s : payload.split(",")) {
            try {
                out.add(UUID.fromString(s.trim()));
            } catch (IllegalArgumentException ignored) { }
        }

        return out;
    }

    private record NodeRow(Container container, float minX, float minY, float maxX, float maxY) {
    }

    void handleCanvasContextMenu() {
        if (ImGui.isMouseClicked(ImGuiMouseButton.Right)
            && ImGui.isWindowHovered()
            && !ImGui.isAnyItemHovered()) {
            state.setContextMenuContainerId(null);
            ImGui.openPopup(POPUP_CONTAINER_CONTEXT);
        }

        if (ImGui.beginPopup(POPUP_CONTAINER_CONTEXT)) {
            try {
                ImGui.textDisabled(tr(DirectorLang.ContainerPanel.ContextMenu.PANEL_TITLE));
                ImGui.separator();

                renderMenu(tr(DirectorLang.ContainerPanel.ContextMenu.NEW_CONTAINER), false, () -> {
                    for (ContainerType type : ContainerType.values()) {
                        if (ImGui.menuItem(type.getDisplayName())) {
                            controller.createNewContainer(type.getDisplayName(), type);
                        }
                    }
                });

                boolean hasSelection = controller.hasActionableSelection();
                boolean timelineSelection = hasTimelineControlledSelection();
                renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.GROUP_SELECTED), "", !hasSelection || timelineSelection, controller::groupSelectedContainers);
                renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.UNGROUP_SELECTED), "", !controller.canUngroupSelection() || timelineSelection, controller::ungroupSelectedContainers);
                renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.MERGE_SELECTED), "", !controller.canMergeSelection() || timelineSelection, () -> controller.mergeSelection(null));
                renderContextMenu_MoveToFromGroup();

                boolean clipboardEmpty = controller.isClipboardEmpty();
                renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.PASTE_AS_ROOT), "", clipboardEmpty, () -> controller.pasteClipboard(null, -1));

                ImGui.separator();

                if (ImGui.menuItem(state.isExpandAll()
                        ? tr(DirectorLang.ContainerPanel.ContextMenu.COLLAPSE_ALL)
                        : tr(DirectorLang.ContainerPanel.ContextMenu.EXPAND_ALL))) {
                    controller.toggleExpandAll();
                }

                if (ImGui.menuItem(tr(DirectorLang.ContainerPanel.ContextMenu.CLEAR_ALL))) {
                    state.setPendingClearAllRequested(true);
                    ImGui.closeCurrentPopup();
                }
            } finally {
                ImGui.endPopup();
            }
        }
    }

    void handleContextMenu(Container container) {
        if (ImGui.beginPopupContextItem(("ContainerContextMenu##" + container.getId()))) {
            try {
                if (!controller.isContainerSelected(container.getId())) {
                    controller.selectContainer(container.getId(), false);
                }
                state.setContextMenuContainerId(container.getId());
                renderItemContextMenu(container);
            } finally {
                ImGui.endPopup();
            }
        }
    }

    private void renderItemContextMenu(Container container) {
        int selCount = controller.getActionableSelectedContainers().size();
        if (selCount > 1) {
            UITheme.colored(UITheme.Semantic.INFO,
                tr(DirectorLang.ContainerPanel.ContextMenu.SELECTED_COUNT, selCount));
            ImGui.sameLine();
            ImGui.textDisabled("(" + container.getName() + ")");
        } else {
            UITheme.colored(UITheme.Semantic.INFO, container.getName());
        }
        int hiddenCount = controller.getHiddenSelectedCount();
        if (hiddenCount > 0) {
            ImGui.textDisabled(tr("gui.director.container.search_hidden_excluded", hiddenCount));
        }
        if (isTimelineControlled(container)) {
            ImGui.sameLine();
            ImGui.textDisabled(tr(DirectorLang.ContainerPanel.ContextMenu.TIMELINE_CONTROLLED));
        }
        ImGui.separator();

        if (container.getType() == ContainerType.GROUP) {
            renderGroupContextMenu(container);
        } else {
            renderContainerContextMenu(container);
        }
        
        ImGui.separator();
        renderMenuItem(tr("gui.director.voxel.toTrack"), "", selCount>1 || container.getType()==ContainerType.DEMOLITION,
                () -> VoxelImport.copy(container,null));
        renderContextMenu_ColorActions(container);
    }

    private void renderGroupContextMenu(Container container) {
        renderContextMenu_CommonEditActions(container);

        // 组特有：粘贴为子容器
        boolean clipboardEmpty = controller.isClipboardEmpty();
        boolean timelineControlled = isTimelineControlled(container);
        if (ImGui.menuItem(tr(DirectorLang.ContainerPanel.ContextMenu.PASTE_AS_CHILD), "", false, !clipboardEmpty && !timelineControlled)) {
            controller.pasteClipboard(container.getId(), -1);
        }

        ImGui.separator();
        renderContextMenu_CommonOrganizationActions();
        renderContextMenu_MoveToFromGroup();

        ImGui.separator();
        renderMenu(tr(DirectorLang.ContainerPanel.ContextMenu.NEW_CHILD_CONTAINER), timelineControlled, () -> {
            for (ContainerType type : ContainerType.values()) {
                if (ImGui.menuItem(type.getDisplayName())) {
                    controller.createChildContainer(type, container.getId());
                }
            }
        });

        ImGui.separator();
        renderContextMenu_CommonMovementActions(container);

        ImGui.separator();
        renderContextMenu_CommonStateActions(container, true);
    }

    private void renderContainerContextMenu(Container container) {
        boolean isOnTimeline = timelineContainerIds.contains(container.getId());
        var timelineModel = com.director.core.DirectorServices.get().containerTimeline().getTimelineModel();
        boolean canFocusWorld = container.getTotalBlockCount() > 0
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                && (timelineModel == null || !timelineModel.isPlaying());
        if (ImGui.menuItem(tr("gui.director.timeline.context.focus_in_world"), "", false, canFocusWorld)) {
            com.director.client.focus.WorldFocusService.getInstance().focusContainer(timelineModel, container);
        }
        if (isOnTimeline) {
            if (ImGui.menuItem("定位时间线片段 (Locate Clip)")) {
                com.director.core.DirectorServices.get().containerTimeline()
                        .locateClipForContainer(container.getId());
            }
        }
        ImGui.separator();
        renderContextMenu_CommonEditActions(container);
        renderContextMenu_CommonOrganizationActions();
        renderContextMenu_MoveToFromGroup();

        ImGui.separator();
        renderContextMenu_CommonMovementActions(container);

        ImGui.separator();
        boolean timelineControlled = isTimelineControlled(container);
        if (ImGui.menuItem(container.isIntakeEnabled()
                ? tr(DirectorLang.ContainerPanel.ContextMenu.STOP_LIVE_INTAKE)
                : tr(DirectorLang.ContainerPanel.ContextMenu.START_LIVE_INTAKE),
                "", false, !timelineControlled)) {
            controller.toggleIntake(container.getId());
        }
        ImGui.separator();
        renderContextMenu_CommonStateActions(container, false);
    }

    /**
     * 处理拖拽到某个目标 Container 上的行为：
     * - 目标是组：作为其子容器追加
     * - 否则：移动到目标节点之前（同级排序）
     * <p>
     * 支持批量拖拽：payloadId 为单个 UUID 或多个逗号分隔的 UUID；
     * 一次 drop = 一条 {@code moveContainers}，一次 undo。
     */
    private void handleDropPayload(Container container, String payloadId) {
        if (inlineRenamer.isEditing()) {
            inlineRenamer.cancelEditing("dragMove");
        }

        List<UUID> ids = parsePayloadIds(payloadId);
        if (ids.isEmpty()) return;

        UUID targetParentId;
        int targetIndex;
        if (container.getType() == ContainerType.GROUP) {
            targetParentId = container.getId();
            targetIndex = -1;
        } else {
            Container parent = container.getParent();
            List<Container> rootView = controller.getRootContainers();
            targetParentId = parent != null ? parent.getId() : null;
            targetIndex = parent != null
                ? parent.indexOfChild(container)
                : rootView.indexOf(container);
        }
        controller.moveContainers(ids, targetParentId, targetIndex);
        LOGGER.info("[ContainerTreeInteractionHandler] 批量移动 {} 个容器到目标", ids.size());
    }

    /**
     * 图标点击的业务处理：锁定/可见性切换。
     */
    void handleIconClicks(Container container, boolean lockClicked, boolean visibilityClicked) {
        if (lockClicked) {
            controller.setContainerLocked(container.getId(), !container.isLocked());
        }
        if (visibilityClicked) {
            // ★ 功能：已拖动到时间线的容器，不能切换可见性
            boolean isOnTimeline = isTimelineControlled(container);
            
            if (isOnTimeline) {
                LOGGER.info("[ContainerTreeInteractionHandler] 容器 {} 在时间线上，无法切换可见性", container.getName());
                return;
            }
            
            // 切换容器状态（HIDDEN/VISIBLE），这会控制 Minecraft 中方块的显示/隐藏
            controller.toggleContainerState(container.getId());
        }
    }

    // ---------------------- 公共菜单渲染辅助 ----------------------

    private void renderMenuItem(String label, String shortcut, boolean disabled, Runnable action) {
        if (disabled) ImGui.beginDisabled();
        try {
            if (ImGui.menuItem(label, shortcut)) {
                action.run();
            }
        } finally {
            if (disabled) ImGui.endDisabled();
        }
    }

    private void renderMenu(String label, boolean disabled, Runnable content) {
        if (disabled) ImGui.beginDisabled();
        try {
            if (ImGui.beginMenu(label)) {
                try {
                    content.run();
                } finally {
                    ImGui.endMenu();
                }
            }
        } finally {
            if (disabled) ImGui.endDisabled();
        }
    }

    private void renderContextMenu_CommonEditActions(Container container) {
        if (container.isGroup()) renderMenuItem(tr("gui.director.container.context.copy"), "", false,
                () -> controller.copyContainerToClipboard(container.getId()));
        renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.RENAME), "", isTimelineControlled(container), () -> {
            inlineRenamer.startRenaming(container);
        });
    }

    private void renderContextMenu_CommonOrganizationActions() {
        boolean hasSelection = controller.hasActionableSelection();
        boolean timelineSelection = hasTimelineControlledSelection();
        renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.GROUP_SELECTED), "", !hasSelection || timelineSelection, controller::groupSelectedContainers);
        renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.UNGROUP_SELECTED), "", !controller.canUngroupSelection() || timelineSelection, controller::ungroupSelectedContainers);
        renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.MERGE_SELECTED), "", !controller.canMergeSelection() || timelineSelection, () -> controller.mergeSelection(null));
        ImGui.separator();
        renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.RELEASE_CONTAINER), "Del", !hasSelection || timelineSelection,
                () -> controller.getState().setPendingDeletionRequested(true));
        ImGui.pushStyleColor(imgui.flag.ImGuiCol.Text, 1f, .37f, .32f, 1f);
        try {
            renderMenuItem(tr("gui.director.container.erase.action"), "", !hasSelection || timelineSelection,
                    () -> controller.getState().setEraseRequested(true));
        } finally {
            ImGui.popStyleColor();
        }
    }

    /**
     * 「移动到组」：有选中且存在可目标组时，子菜单列出组，选后 moveContainers(ids, groupId, -1)。
     * 「从组中移出」：有选中且至少一个在组内时，移到上一级（按目标父级分批 moveContainers）。
     * 仅在 hasSelection 且（存在可移动到的组 或 存在在组内的选中）时显示本区块。
     */
    private void renderContextMenu_MoveToFromGroup() {
        if (!controller.hasActionableSelection()) return;
        if (hasTimelineControlledSelection()) return;
        java.util.Collection<Container> selected = controller.getActionableSelectedContainers();
        List<Container> validGroups = collectValidTargetGroups(selected);
        boolean anyInGroup = selected.stream().anyMatch(c -> c.getParent() != null);
        if (validGroups.isEmpty() && !anyInGroup) return;

        ImGui.separator();
        if (!validGroups.isEmpty()) {
            renderMenu(tr(DirectorLang.ContainerPanel.ContextMenu.MOVE_TO_GROUP), false, () -> {
                for (Container g : validGroups) {
                    ImGui.pushID(g.getId().toString());
                    try {
                        if (ImGui.menuItem(g.getName())) {
                            List<UUID> ids = selected.stream().map(Container::getId).toList();
                            controller.moveContainers(ids, g.getId(), -1);
                            LOGGER.debug("[ContainerTreeInteractionHandler] 将 {} 个容器移动到组: {}", ids.size(), g.getName());
                        }
                    } finally {
                        ImGui.popID();
                    }
                }
            });
        }
        if (anyInGroup) {
            renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.MOVE_OUT_OF_GROUP), "", false, this::executeMoveOutOfGroup);
        }
    }

    /** 从根递归收集 GROUP，并排除：自身在选中中、或为任一选中容器的后代（不可移入）。 */
    private List<Container> collectValidTargetGroups(java.util.Collection<Container> selected) {
        List<Container> out = new ArrayList<>();
        for (Container root : controller.getRootContainers()) {
            collectValidGroupsRec(root, selected, out);
        }
        return out;
    }

    private void collectValidGroupsRec(Container c, java.util.Collection<Container> selected, List<Container> out) {
        if (c.getType() == ContainerType.GROUP) {
            boolean invalid = selected.contains(c);
            if (!invalid) {
                for (Container s : selected) {
                    if (c.isDescendantOf(s)) { invalid = true; break; }
                }
            }
            if (!invalid && !isTimelineControlled(c)) out.add(c);
        }
        for (Container child : c.getChildren()) {
            collectValidGroupsRec(child, selected, out);
        }
    }

    private void executeMoveOutOfGroup() {
        java.util.Collection<Container> selected = controller.getActionableSelectedContainers();
        Map<UUID, List<UUID>> byTarget = new HashMap<>(); // key: 目标父级 id，null 表示根
        for (Container c : selected) {
            Container p = c.getParent();
            if (p == null) continue;
            UUID grandparent = (p.getParent() != null) ? p.getParent().getId() : null;
            byTarget.computeIfAbsent(grandparent, k -> new ArrayList<>()).add(c.getId());
        }
        for (Map.Entry<UUID, List<UUID>> e : byTarget.entrySet()) {
            controller.moveContainers(e.getValue(), e.getKey(), -1);
        }
        if (!byTarget.isEmpty()) {
            LOGGER.debug("[ContainerTreeInteractionHandler] 从组中移出: {} 个目标父级", byTarget.size());
        }
    }

    private void renderContextMenu_CommonMovementActions(Container container) {
        // 「移到顶层」已由「从组中移出」+ 拖到空白区 覆盖，故移除
        boolean disabled = isTimelineControlled(container);
        renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.MOVE_UP), "", disabled,
            () -> controller.moveContainerByOffset(container.getId(), -1));
        renderMenuItem(tr(DirectorLang.ContainerPanel.ContextMenu.MOVE_DOWN), "", disabled,
            () -> controller.moveContainerByOffset(container.getId(), 1));
    }

    private void renderContextMenu_CommonStateActions(Container container, boolean isGroup) {
        int selCount = controller.getActionableSelectedContainers().size();
        boolean timelineSelection = hasTimelineControlledSelection();
        String hideLabel = isGroup
            ? tr(DirectorLang.ContainerPanel.ContextMenu.HIDE)
            : tr(DirectorLang.ContainerPanel.ContextMenu.HIDE_BLOCKS);

        if (selCount > 1) {
            renderMenu(tr(DirectorLang.ContainerPanel.ContextMenu.BATCH_VISIBILITY), timelineSelection, () -> {
                ImGui.textDisabled(tr(DirectorLang.ContainerPanel.ContextMenu.BATCH_VISIBILITY_TARGET, selCount));
                ImGui.separator();
                if (ImGui.menuItem(tr(DirectorLang.ContainerPanel.ContextMenu.SHOW_ALL))) {
                    controller.batchSetContainerState(
                        com.director.core.container.ContainerState.VISIBLE);
                }
                if (ImGui.menuItem(tr(DirectorLang.ContainerPanel.ContextMenu.HIDE_ALL))) {
                    controller.batchSetContainerState(
                        com.director.core.container.ContainerState.HIDDEN);
                }
            });

            renderMenu(tr(DirectorLang.ContainerPanel.ContextMenu.BATCH_LOCK), timelineSelection, () -> {
                ImGui.textDisabled(tr(DirectorLang.ContainerPanel.ContextMenu.BATCH_LOCK_TARGET, selCount));
                ImGui.separator();
                if (ImGui.menuItem(tr(DirectorLang.ContainerPanel.ContextMenu.LOCK_ALL))) {
                    controller.batchSetContainerLocked(true);
                }
                if (ImGui.menuItem(tr(DirectorLang.ContainerPanel.ContextMenu.UNLOCK_ALL))) {
                    controller.batchSetContainerLocked(false);
                }
            });
        } else {
            boolean disabled = isTimelineControlled(container);
            boolean hidden = container.getState() == com.director.core.container.ContainerState.HIDDEN;
            renderMenuItem(hidden ? tr(DirectorLang.ContainerPanel.ContextMenu.SHOW) : hideLabel, "",
                disabled || container.isLocked(),
                () -> controller.toggleContainerState(container.getId()));

            boolean locked = container.isLocked();
            renderMenuItem(locked
                    ? tr(DirectorLang.ContainerPanel.ContextMenu.UNLOCK)
                    : tr(DirectorLang.ContainerPanel.ContextMenu.LOCK),
                "", disabled,
                () -> controller.setContainerLocked(container.getId(), !locked));
        }
    }
    
    private void renderContextMenu_ColorActions(Container container) {
        // 获取当前标签颜色（从metadata或默认值）
        Integer tagColor = (Integer) container.getMetadata("tagColor", null);
        
        // 转换为 float 数组用于颜色选择器（如果没有标签色，使用白色作为默认值）
        int defaultColor = tagColor != null ? tagColor : 0xFFFFFFFF;
        float[] tagColorBuffer = ContainerColorPicker.colorIntToFloat(defaultColor);
        
        boolean timelineSelection = hasTimelineControlledSelection();
        renderMenu(tr(DirectorLang.ContainerPanel.ContextMenu.SET_TAG_COLOR), timelineSelection, () -> {
            boolean hasSelection = controller.hasActionableSelection();
            int selectedCount = hasSelection ? controller.getActionableSelectedContainers().size() : 1;

            ImGui.textDisabled(tr(DirectorLang.ContainerPanel.ContextMenu.TAG_COLOR_SELECTED, selectedCount));
            ImGui.separator();

            String tagColorLabel = tr(DirectorLang.ContainerPanel.ContextMenu.TAG_COLOR_LABEL);
            ImGui.text(tagColorLabel);
            ImGui.sameLine();
            if (ContainerColorPicker.renderColorPicker(tagColorLabel, tagColorBuffer)) {
                int newTagColor = ContainerColorPicker.colorFloatToInt(tagColorBuffer);
                if (hasSelection && selectedCount > 1) {
                    controller.batchSetContainerTagColors(newTagColor);
                } else {
                    controller.setMetadata(container.getId(), "tagColor", newTagColor);
                }
            }

            ImGui.separator();

            boolean hasTagColor = container.getMetadata("tagColor") != null;
            if (ImGui.menuItem(tr(DirectorLang.ContainerPanel.ContextMenu.RESET_TAG_COLOR), null, false, hasTagColor)) {
                if (hasSelection && selectedCount > 1) {
                    controller.batchSetContainerTagColors(null);
                } else {
                    controller.setMetadata(container.getId(), "tagColor", null);
                }
            }
        });
    }

    private boolean hasTimelineControlledSelection() {
        for (Container container : controller.getActionableSelectedContainers()) {
            if (isTimelineControlled(container)) {
                return true;
            }
        }
        return false;
    }

    boolean isTimelineControlled(Container container) {
        if (container == null) {
            return false;
        }
        Boolean cached = timelineControlledCache.get(container.getId());
        if (cached != null) {
            return cached;
        }
        boolean controlled = timelineContainerIds.contains(container.getId());
        if (!controlled) {
            for (Container child : container.getChildren()) {
                if (isTimelineControlled(child)) {
                    controlled = true;
                    break;
                }
            }
        }
        timelineControlledCache.put(container.getId(), controlled);
        return controlled;
    }
}
