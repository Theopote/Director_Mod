package com.director.ui.container;

import com.director.core.container.Container;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiMouseButton;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiTreeNodeFlags;

import java.util.List;
import java.util.Set;

/**
 * 纯渲染层：负责绘制树节点、图标与提示，不处理业务逻辑。
 *
 * <p>与 InteractionHandler 对齐（可见 = 可点 = 可选 = 可拖）：
 * <ul>
 *   <li>可见行：每行一个 {@code treeNodeEx}，父行不叠子行，不存在 parent 吃掉 children 的 hit。</li>
 *   <li>可点：整行 TreeNode 为 hit 区；组内子节点只画可见性图标，锁定仍由组统一管理。</li>
 *   <li>控制图标仅在名称与控制区之间有足够空间时绘制；右键菜单仍可操作锁定/可见性。</li>
 *   <li>不引入独立 VisibleNode 列表：ImGui 每行一 item，hit 与 last item 一致，由 InteractionHandler 直接基于 isItemHovered/Clicked 处理。</li>
 * </ul>
 *
 * <p><b>行内按钮事件铁律</b>：所有行内按钮必须在 selection / drag 之前命中并 consume 事件。
 * 当 ImGui 把 click 判给 TreeNode（行）时，用 isMouseClicked+rect 显式命中按钮，确保 handleIconClicks 能执行并 suppress 行选择。
 */
class ContainerTreeRenderer {

    // 右侧“锁/隐藏”图标区域：按界面缩放动态计算的方形按钮，右侧留白避开滚动条
    private static final float BASE_ICON_BUTTON_SIZE = 18.0f;
    private static final float ICON_RIGHT_MARGIN = 6.0f; // 与滚动条拉开距离，避免抢点击
    private static final int INLINE_COUNT_COLOR = 0xFF8A92A4;

    private static float iconButtonSize() {
        return Math.max(BASE_ICON_BUTTON_SIZE, UITheme.scaled(BASE_ICON_BUTTON_SIZE));
    }
    /** 图标区起始偏移至少保留此宽度才绘制行内控制；深层子节点额外保留缩进空间。 */
    private static final float MIN_LABEL_WIDTH_FOR_ICONS = 80.0f;
    private static final float TREE_NODE_INNER_SPACING = 2.0f; // 树节点内部间距（箭头和文本之间），更紧凑
    /** 行与行之间的垂直间距（ItemSpacing.y），在 renderTree 内覆写。 */
    private static final float ROW_SPACING = 2.0f;
    private static final float COLOR_TAG_BAR_WIDTH = 6.0f; // 颜色标签条宽度（4-6px，推荐6px）
    private static final float NAME_BUTTONS_SEPARATOR_PADDING = 6.0f; // 名称与按钮之间的留白
    private static final float NAME_BUTTONS_SEPARATOR_THICKNESS = 1.0f;
    // 参考 TimelineTrackRenderer 的分割线风格：半透明白色
    private static final int NAME_BUTTONS_SEPARATOR_COLOR = 0x40FFFFFF;
    private static final int LOCKED_COLOR = 0xFFC8B464;
    private static final int LOCKED_DISABLED_COLOR = 0xB4787878;
    private static final int VISIBLE_COLOR = 0xFFB4B4B4;
    private static final int VISIBLE_DISABLED_COLOR = 0xB4969696;

    /** 每行背景：未选中深灰；选中/悬停使用 {@link UITheme.DarkTheme} 列表行色。 */
    private static final int TIMELINE_TEXT_COLOR = 0xFFD8C2A8;
    private static final int TIMELINE_BADGE_BG = 0xCC6B4A24;
    private static final int TIMELINE_BADGE_BORDER = 0xFF9A7445;
    private static final int TIMELINE_BADGE_ICON = 0xFFE8D7BE;

    /**
     * 行高与行距（与 TreeNode 一致，用于行背景等布局）：
     * <ul>
     *   <li><b>行高</b>：{@code getTextLineHeight() + getStyle().getFramePadding().y * 2}，
     *       约 22–24px（视字体）；FramePadding.y = Spacing.BUTTON_PADDING_Y = 3。</li>
     *   <li><b>行间距</b>：相邻 TreeNode 之间为 {@code ItemSpacing.y}；本树在 {@code renderTree} 内
     *       覆写为 {@link #ROW_SPACING} = 2px（水平间距保留主题值）。</li>
     * </ul>
     * 更精确的实时行高可在 {@code treeNodeEx} 之后用 {@code getItemRectMax().y - getItemRectMin().y} 得到。
     */
    // (行高/行距为 ImGui 主题与 TreeNode 行为，此处仅作文档；行背景的 rh 与本公式一致)

    private final ContainerPanelController controller;
    private final ContainerPanelState state;
    private final ContainerTreeInteractionHandler interactionHandler;
    private final InlineRenamer inlineRenamer;
    private final java.util.List<VisibleRow> visibleRows = new java.util.ArrayList<>();

    ContainerTreeRenderer(ContainerPanelController controller,
                          ContainerPanelState state,
                          ContainerTreeInteractionHandler interactionHandler,
                          InlineRenamer inlineRenamer) {
        this.controller = controller;
        this.state = state;
        this.interactionHandler = interactionHandler;
        this.inlineRenamer = inlineRenamer;
    }

    private final java.util.Set<java.util.UUID> searchMatches = new java.util.HashSet<>();
    private Set<java.util.UUID> timelineContainerIds = Set.of();
    private boolean searching;

    private boolean collectMatches(Container container, String query, boolean timelineOnly) {
        boolean nameOk = query.isEmpty() || container.getName().toLowerCase(java.util.Locale.ROOT).contains(query);
        boolean timelineOk = !timelineOnly || timelineContainerIds.contains(container.getId());
        boolean matches = nameOk && timelineOk;
        for (Container child : container.getChildren()) {
            matches |= collectMatches(child, query, timelineOnly);
        }
        if (matches) searchMatches.add(container.getId());
        return matches;
    }

    void renderTree(List<Container> roots, String search, Set<java.util.UUID> timelineContainerIds) {
        renderTree(roots, search, timelineContainerIds, false);
    }

    void renderTree(List<Container> roots, String search, Set<java.util.UUID> timelineContainerIds, boolean timelineOnly) {
        this.timelineContainerIds = timelineContainerIds;
        String query = search.strip().toLowerCase(java.util.Locale.ROOT);
        searching = !query.isEmpty() || timelineOnly;
        searchMatches.clear();
        if (searching && roots != null) {
            for (Container root : roots) collectMatches(root, query, timelineOnly);
        }
        float spacingX = ImGui.getStyle().getItemSpacing().x;
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, spacingX, ROW_SPACING);
        try {
            if (roots == null || roots.isEmpty()) {
                controller.setFilteredVisibleOrder(null);
                ImGui.textDisabled(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.EMPTY));
                return;
            }
            if (searching && searchMatches.isEmpty()) {
                controller.setFilteredVisibleOrder(List.of());
                ImGui.textDisabled(DirectorI18n.translate(DirectorLang.ContainerPanel.SEARCH_EMPTY));
                return;
            }
            visibleRows.clear();
            for (Container container : roots) {
                collectVisibleRows(container, 0);
            }
            controller.setFilteredVisibleOrder(searching
                    ? visibleRows.stream().map(VisibleRow::container).toList()
                    : null);
            imgui.ImGuiListClipper.forEach(visibleRows.size(), new imgui.callback.ImListClipperCallback() {
                @Override
                public void accept(int index) {
                    VisibleRow row = visibleRows.get(index);
                    renderContainerNode(row.container(), row.depth());
                }
            });
        } finally {
            ImGui.popStyleVar();
        }
    }

    private void collectVisibleRows(Container container, int depth) {
        if (searching && !searchMatches.contains(container.getId())) {
            return;
        }
        visibleRows.add(new VisibleRow(container, depth));
        if (searching || state.isNodeExpanded(container.getId())) {
            for (Container child : container.getChildrenView()) {
                collectVisibleRows(child, depth + 1);
            }
        }
    }

    private void renderContainerNode(Container container, int depth) {
        // 内联重命名优先，直接占位这一行
        if (inlineRenamer.isRenaming(container)) {
            inlineRenamer.render(container);
            return;
        }

        boolean isOnTimeline = timelineContainerIds.contains(container.getId());

        // 使用 pushID 隔离节点，避免拖拽、上下文菜单、内联重命名、图标按钮的 ID 冲突
        ImGui.pushID(container.getId().toString());
        boolean innerSpacingPushed = false;
        boolean nodeOpen = false;
        float indent = depth * 12.0f;
        try {
            if (indent > 0.0f) {
                ImGui.indent(indent);
            }
            // 减小树节点内部间距（箭头和文本之间），让布局更紧凑
            ImGui.pushStyleVar(ImGuiStyleVar.ItemInnerSpacing, TREE_NODE_INNER_SPACING, TREE_NODE_INNER_SPACING);
            innerSpacingPushed = true;
            
            int flags = buildNodeFlags(container);
            // 保留 SpanAvailWidth：整行可点击，Ctrl/Shift 多选在组内子节点才可靠；
            // 图标用 sameLine 置于右侧且后渲染，会叠在 TreeNode 上并优先接收点击，不会丢图标点击

            // 获取容器标签颜色（从metadata或默认值）
            Integer tagColor = (Integer) container.getMetadata("tagColor", null);
            
            // 使用稳定的 ID 与可读 Label 分离的模式
            String iconText = container.getType().getIcon();
            String nameText = container.getName();
            String label = iconText + " " + nameText;
            
            // 强制根据 state 控制展开/折叠（DefaultOpen 只影响首次出现，需 setNextItemOpen 每帧生效）
            boolean shouldBeOpen = searching || state.isNodeExpanded(container.getId());
            ImGui.setNextItemOpen(shouldBeOpen, imgui.flag.ImGuiCond.Always);

            // 记录展开前的状态，用于检测状态变化
            boolean wasExpanded = state.isNodeExpanded(container.getId());
            
            // 使用树节点渲染（包含图标和文本的完整 label）
            // ✅ 让文字在“行背景/按钮”中看起来更垂直居中
            ImGui.alignTextToFramePadding();

            // 行背景：选中蓝色高亮；悬停略提亮；在 TreeNode 之前绘制以保证在文字/图标下层
            boolean isSelected = controller.isContainerSelected(container.getId());
            float rx = ImGui.getCursorScreenPosX();
            float ry = ImGui.getCursorScreenPosY();
            float rw = ImGui.getContentRegionAvailX();
            float rh = ImGui.getTextLineHeight() + ImGui.getStyle().getFramePadding().y * 2.0f; // 行高，见类注释
            float mouseX = ImGui.getMousePosX();
            float mouseY = ImGui.getMousePosY();
            boolean rowHovered = mouseX >= rx && mouseX < rx + rw && mouseY >= ry && mouseY < ry + rh;
            int rowBg = resolveRowBackground(isSelected, rowHovered, isOnTimeline);
            int headerStylePushes = 0;
            boolean timelineTextPushed = false;
            try {
                if (isSelected) {
                    // TreeNode 选中态会自行绘制 Header 背景，会盖住 addRectFilled；须把 Header 设为蓝色才能持久高亮
                    int selectedColor = rowHovered
                            ? UITheme.DarkTheme.LIST_ROW_BG_SELECTED_HOVERED
                            : UITheme.DarkTheme.LIST_ROW_BG_SELECTED;
                    pushImColStyleColor(ImGuiCol.Header, selectedColor);
                    headerStylePushes++;
                    pushImColStyleColor(ImGuiCol.HeaderHovered, UITheme.DarkTheme.LIST_ROW_BG_SELECTED_HOVERED);
                    headerStylePushes++;
                    pushImColStyleColor(ImGuiCol.HeaderActive, UITheme.DarkTheme.LIST_ROW_BG_SELECTED_HOVERED);
                    headerStylePushes++;
                } else {
                    ImGui.getWindowDrawList().addRectFilled(rx, ry, rx + rw, ry + rh, rowBg);
                }

                if (isOnTimeline && !isSelected) {
                    pushTextColor(TIMELINE_TEXT_COLOR);
                    timelineTextPushed = true;
                }
                nodeOpen = ImGui.treeNodeEx(label, flags);
            } finally {
                if (timelineTextPushed) {
                    ImGui.popStyleColor();
                }
                if (headerStylePushes > 0) {
                    ImGui.popStyleColor(headerStylePushes);
                }
            }

            // 记录这一行的矩形（用于让右侧按钮/分割线与背景垂直居中对齐）
            imgui.ImVec2 rowMin = ImGui.getItemRectMin();
            imgui.ImVec2 rowMax = ImGui.getItemRectMax();
            interactionHandler.registerNodeRow(container, rowMin, rowMax);
            
            // 恢复树节点内部间距
            ImGui.popStyleVar();
            innerSpacingPushed = false;

            // 同步展开状态到 state（用户点击箭头或双击时）
            if (!searching && nodeOpen != wasExpanded) {
                // ✅ 新增：如果节点被折叠，且正在编辑的对象在这个子树里，安全取消会话
                if (!nodeOpen) {
                    inlineRenamer.cancelIfEditingInSubtree(container);
                }
                
                if (state.isExpandAll()) {
                    state.disableExpandAllByCollapsing(container.getId());
                } else {
                    state.toggleNode(container.getId());
                }
            }

            // 使用行矩形做显式命中，避免 TreeNode/拖拽目标/缩进状态导致组内某些行点不中。
            boolean isHovered = rectContainsScreen(rowMin, rowMax, mouseX, mouseY);
            boolean isLeftClicked = isHovered && ImGui.isMouseClicked(ImGuiMouseButton.Left);
            boolean isDoubleClicked = isHovered && ImGui.isMouseDoubleClicked(ImGuiMouseButton.Left);
            boolean isRowVisible = ImGui.isItemVisible();

            interactionHandler.handleContextMenu(container);
            boolean dragSourceActive = interactionHandler.setupDragAndDrop(container, isHovered);

            if (tagColor != null && isRowVisible) {
                drawColorTagBar(tagColor, rowMin, rowMax);
            }

            // 在同一行右侧绘制图标（右对齐，宽度随当前界面缩放同步调整）
            // 组内子节点只显示独立可见性开关；锁定状态继续由组级联。
            float iconBtnSize = iconButtonSize();
            float iconsRegionWidth = iconBtnSize * 2.0f + ImGui.getStyle().getItemSpacing().x;
            float contentMaxX = ImGui.getContentRegionMaxX();
            float cursorStartX = ImGui.getCursorStartPosX();
            float iconRegionStart = contentMaxX - cursorStartX - iconsRegionWidth - ICON_RIGHT_MARGIN;
            iconRegionStart = Math.max(0, iconRegionStart);

            boolean isInGroup = container.getParent() != null;
            boolean showLockIcon = !isInGroup;
            boolean allowIcons = iconRegionStart >= MIN_LABEL_WIDTH_FOR_ICONS + container.getDepth() * 12.0f;

            if (isRowVisible) {
                drawInlineCountAndTimelineBadge(container, label, isOnTimeline, rowMin, rowMax, iconRegionStart, allowIcons);
            }

            IconClickState iconClickState;
            boolean iconHovered;
            if (allowIcons) {
                if (isRowVisible) {
                    drawNameButtonsSeparator(iconRegionStart, rowMin, rowMax);
                }
                ImGui.sameLine(iconRegionStart);
                iconClickState = renderContainerControlIcons(container, isOnTimeline, showLockIcon, iconRegionStart, iconBtnSize);
                iconHovered = iconClickState.hovered;
            } else {
                iconClickState = new IconClickState(false, false, false);
                iconHovered = false;
            }

            // 检测图标是否被点击（在节点点击检测之前）
            boolean iconClicked = iconClickState.lockClicked || iconClickState.visibilityClicked;

            // 优先响应图标点击，立即处理
            if (iconClicked) {
                interactionHandler.handleIconClicks(container,
                        iconClickState.lockClicked,
                        iconClickState.visibilityClicked);
            }

            // 如果图标被点击或悬停，不处理节点点击与整行 Tooltip（避免冲掉锁/眼睛按钮的提示）
            boolean suppressNodeClick = iconClicked || iconHovered || dragSourceActive;
            interactionHandler.handleNodeInteraction(
                    container,
                    isHovered && !iconHovered,
                    !suppressNodeClick && isLeftClicked,
                    isDoubleClicked
            );

            if (isHovered && !iconHovered) {
                renderTooltip(container, isOnTimeline);
            }

            if (nodeOpen) {
                ImGui.treePop();
                nodeOpen = false;
            }
        } finally {
            if (nodeOpen) {
                nodeOpen = false;
                ImGui.treePop();
            }
            if (innerSpacingPushed) {
                ImGui.popStyleVar();
            }
            ImGui.popID();
            if (indent > 0.0f) {
                ImGui.unindent(indent);
            }
        }
    }


    /**
     * 绘制颜色标签条（Color Tag Bar）
     * @param tagColor 标签颜色（ARGB格式）
     * @param rowMin  行矩形最小点（不依赖 getItemRect，避免被拖拽预览等破坏 last item）
     * @param rowMax  行矩形最大点
     */
    private void drawColorTagBar(Integer tagColor, imgui.ImVec2 rowMin, imgui.ImVec2 rowMax) {
        if (tagColor == null) {
            return;
        }
        float windowPosX = ImGui.getWindowPosX();
        float barX2 = windowPosX + COLOR_TAG_BAR_WIDTH;
        float barY1 = rowMin.y;
        float barY2 = rowMax.y;
        
        // 使用 DrawList 绘制颜色标签条
        ImDrawList drawList = ImGui.getWindowDrawList();
        
        // 转换为 ImGui 的 ABGR 格式 (A << 24 | B << 16 | G << 8 | R)
        // tagColor 是 ARGB 格式：(A << 24) | (R << 16) | (G << 8) | B
        int r = (tagColor >> 16) & 0xFF;
        int g = (tagColor >> 8) & 0xFF;
        int b = tagColor & 0xFF;
        int a = (tagColor >> 24) & 0xFF;
        // 如果 alpha 为 0 或未设置，使用完全不透明（255）
        if (a == 0) {
            a = 255;
        }
        // ImGui 使用 ABGR 格式：A << 24 | B << 16 | G << 8 | R
        int colorInt = (a << 24) | (b << 16) | (g << 8) | r;
        
        // 绘制填充的矩形颜色条（竖直，贯穿整行）
        drawList.addRectFilled(windowPosX, barY1, barX2, barY2, colorInt);
    }

    /**
     * 在“名称”和“右侧控制按钮（锁定/可见性）”之间绘制竖向分割线。
     * 视觉目标：类似时间线轨道左侧名称与按钮区的分割线。
     */
    private void drawNameButtonsSeparator(float iconRegionStartLocalX, imgui.ImVec2 itemMin, imgui.ImVec2 itemMax) {
        // iconRegionStartLocalX 是窗口局部坐标，转换为屏幕坐标
        float windowX = ImGui.getWindowPosX();
        float separatorX = windowX + iconRegionStartLocalX - NAME_BUTTONS_SEPARATOR_PADDING;

        // 防止极端窄窗口导致分割线跑到左边去
        float minX = itemMin.x + 8.0f;
        if (separatorX < minX) {
            return;
        }

        ImDrawList dl = ImGui.getWindowDrawList();
        dl.addLine(separatorX, itemMin.y, separatorX, itemMax.y, NAME_BUTTONS_SEPARATOR_COLOR, NAME_BUTTONS_SEPARATOR_THICKNESS);
    }

    /**
     * 在名称右侧绘制轻量计数（组显示子项数，容器显示方块数）及可选的时间线徽章，均受右侧控制区边界约束。
     */
    private void drawInlineCountAndTimelineBadge(Container container,
                                                 String rowLabel,
                                                 boolean isOnTimeline,
                                                 imgui.ImVec2 rowMin,
                                                 imgui.ImVec2 rowMax,
                                                 float iconRegionStartLocalX,
                                                 boolean reserveIconRegion) {
        ImDrawList drawList = ImGui.getWindowDrawList();
        imgui.ImVec2 labelSize = ImGui.calcTextSize(rowLabel);
        float rightLimit = reserveIconRegion
            ? ImGui.getWindowPosX() + iconRegionStartLocalX - NAME_BUTTONS_SEPARATOR_PADDING - 4.0f
            : rowMax.x - 6.0f;

        float badgeLeft = rightLimit;
        if (isOnTimeline) {
            final String badgeIcon = Icons.TIMELINE;
            imgui.ImVec2 badgeIconSize = ImGui.calcTextSize(badgeIcon);
            float badgePaddingX = 4.0f;
            float badgeHeight = Math.max(14.0f, rowMax.y - rowMin.y - 4.0f);
            float badgeWidth = Math.max(badgeHeight, badgeIconSize.x + badgePaddingX * 2.0f);
            float badgeX = rightLimit - badgeWidth;
            float badgeY = rowMin.y + (rowMax.y - rowMin.y - badgeHeight) * 0.5f;
            if (badgeX >= rowMin.x + 12.0f) {
                drawList.addRectFilled(badgeX, badgeY, badgeX + badgeWidth, badgeY + badgeHeight, TIMELINE_BADGE_BG, 3.0f);
                drawList.addRect(badgeX, badgeY, badgeX + badgeWidth, badgeY + badgeHeight, TIMELINE_BADGE_BORDER, 3.0f, 0, 1.0f);
                drawList.addText(badgeX + (badgeWidth - badgeIconSize.x) * 0.5f,
                    badgeY + (badgeHeight - badgeIconSize.y) * 0.5f,
                    TIMELINE_BADGE_ICON, badgeIcon);
                badgeLeft = badgeX - 5.0f;
            }
        }

        String countText = container.getType() == com.director.core.container.ContainerType.GROUP
            ? "(" + container.getChildren().size() + ")"
            : "(" + container.getBlockCount() + ")";
        imgui.ImVec2 countSize = ImGui.calcTextSize(countText);
        float countX = rowMin.x + labelSize.x + 28.0f;
        if (countX + countSize.x <= badgeLeft) {
            float countY = rowMin.y + (rowMax.y - rowMin.y - countSize.y) * 0.5f;
            drawList.addText(countX, countY, INLINE_COUNT_COLOR, countText);
        }
    }

    private void pushTextColor(int abgr) {
        int a = (abgr >> 24) & 0xFF;
        int b = (abgr >> 16) & 0xFF;
        int g = (abgr >> 8) & 0xFF;
        int r = abgr & 0xFF;
        ImGui.pushStyleColor(ImGuiCol.Text, r / 255.0f, g / 255.0f, b / 255.0f, a / 255.0f);
    }

    /** 将 {@link UITheme#imCol32} 色推入 ImGui 样式（R 在低位）。 */
    private static void pushImColStyleColor(int styleCol, int imCol32) {
        float r = (imCol32 & 0xFF) / 255.0f;
        float g = ((imCol32 >> 8) & 0xFF) / 255.0f;
        float b = ((imCol32 >> 16) & 0xFF) / 255.0f;
        float a = ((imCol32 >> 24) & 0xFF) / 255.0f;
        ImGui.pushStyleColor(styleCol, r, g, b, a);
    }

    private int buildNodeFlags(Container container) {
        int flags = ImGuiTreeNodeFlags.SpanAvailWidth | ImGuiTreeNodeFlags.OpenOnArrow;
        if (!container.hasChildren()) {
            flags |= ImGuiTreeNodeFlags.Leaf;
        }
        if (controller.isContainerSelected(container.getId())) {
            flags |= ImGuiTreeNodeFlags.Selected;
        }
        if (state.isNodeExpanded(container.getId())) {
            flags |= ImGuiTreeNodeFlags.DefaultOpen;
        }
        return flags;
    }

    /**
     * 锁定/可见性图标：InvisibleButton 作命中区 + DrawList 绘制图标。
     * 用 isItemClicked 检测点击；当 ImGui 把 click 判给行时，用 isMouseClicked+rect 显式命中，确保事件能路由到按钮并 consume，不触发行选择。
     */
    private IconClickState renderContainerControlIcons(Container container, boolean isOnTimeline,
            boolean showLock, float iconRegionStart, float iconBtnSize) {
        ImGui.pushID("Icons");
        boolean lockClicked = false;
        boolean visibilityClicked = false;
        boolean lockHovered = false;
        boolean visibilityHovered = false;
        ImDrawList drawList = ImGui.getWindowDrawList();
        float mx = ImGui.getMousePosX();
        float my = ImGui.getMousePosY();
        imgui.ImVec2 lockMin = null;
        imgui.ImVec2 lockMax = null;
        imgui.ImVec2 visMin = null;
        imgui.ImVec2 visMax = null;
        try {
            if (showLock) {
                String lockIcon = container.isLocked() ? Icons.LOCK : Icons.UNLOCK;
                int lockColor = container.isLocked() ? LOCKED_COLOR : LOCKED_DISABLED_COLOR;
                if (isOnTimeline) ImGui.beginDisabled();
                try {
                    ImGui.invisibleButton("lock_btn", iconBtnSize, iconBtnSize);
                    lockMin = ImGui.getItemRectMin();
                    lockMax = ImGui.getItemRectMax();
                    lockClicked = ImGui.isItemClicked(ImGuiMouseButton.Left)
                        || (!isOnTimeline && ImGui.isMouseClicked(ImGuiMouseButton.Left) && rectContainsScreen(lockMin, lockMax, mx, my));
                    lockHovered = ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled);
                } finally {
                    if (isOnTimeline) {
                        ImGui.endDisabled();
                        lockClicked = false;
                    }
                }
                if (lockHovered) {
                    ImGui.setTooltip(DirectorI18n.translate(isOnTimeline
                            ? DirectorLang.ContainerPanel.Tree.LOCK_TIMELINE_TOOLTIP
                            : container.isLocked() ? DirectorLang.ContainerPanel.Tree.UNLOCK_CONTAINER
                                    : DirectorLang.ContainerPanel.Tree.LOCK_CONTAINER));
                }
                drawIconInRect(drawList, lockMin, lockMax, lockIcon, lockColor);
            }

            if (showLock) ImGui.sameLine();
            else ImGui.sameLine(iconRegionStart + iconBtnSize + ImGui.getStyle().getItemSpacing().x);
            boolean isLocallyHidden = container.getState() == com.director.core.container.ContainerState.HIDDEN;
            String visIcon = isLocallyHidden ? Icons.INVISIBLE : Icons.VISIBLE;
            boolean visibilityTimelineControlled = interactionHandler.isTimelineControlled(container);
            boolean visibilityDisabled = visibilityTimelineControlled || container.isLocked();
            int visColor = visibilityDisabled || !container.isEffectivelyVisible()
                    ? VISIBLE_DISABLED_COLOR : VISIBLE_COLOR;

            if (visibilityDisabled) {
                ImGui.beginDisabled();
            }
            try {
                ImGui.invisibleButton("vis_btn", iconBtnSize, iconBtnSize);
                visMin = ImGui.getItemRectMin();
                visMax = ImGui.getItemRectMax();
                visibilityClicked = !visibilityDisabled && (ImGui.isItemClicked(ImGuiMouseButton.Left)
                    || (ImGui.isMouseClicked(ImGuiMouseButton.Left) && rectContainsScreen(visMin, visMax, mx, my)));
                visibilityHovered = ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled);
            } finally {
                if (visibilityDisabled) {
                    ImGui.endDisabled();
                }
            }
            if (visibilityHovered) {
                if (visibilityTimelineControlled) {
                    ImGui.setTooltip(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.VISIBILITY_TIMELINE_TOOLTIP));
                } else if (container.isLocked()) {
                    ImGui.setTooltip(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.VISIBILITY_LOCKED_TOOLTIP));
                } else {
                    ImGui.setTooltip(DirectorI18n.translate(
                        isLocallyHidden
                            ? DirectorLang.ContainerPanel.Tree.SHOW_CONTAINER_TOOLTIP
                            : DirectorLang.ContainerPanel.Tree.HIDE_CONTAINER_TOOLTIP));
                }
            }
            drawIconInRect(drawList, visMin, visMax, visIcon, visColor);
        } finally {
            ImGui.popID();
        }

        return new IconClickState(lockClicked, visibilityClicked, lockHovered || visibilityHovered);
    }

    /** 屏幕坐标 rect 包含点 (mx,my)：与 getItemRectMin/Max 同系，用于显式命中以绕过 ImGui 把 click 判给行的情况。 */
    private static boolean rectContainsScreen(imgui.ImVec2 min, imgui.ImVec2 max, float mx, float my) {
        return mx >= min.x && mx < max.x && my >= min.y && my < max.y;
    }

    /** 在矩形内居中绘制图标；argb 为 ARGB，内部转 DrawList 所需格式。 */
    private void drawIconInRect(ImDrawList drawList, imgui.ImVec2 min, imgui.ImVec2 max, String icon, int argb) {
        imgui.ImVec2 size = ImGui.calcTextSize(icon);
        float x = min.x + (max.x - min.x - size.x) * 0.5f;
        float y = min.y + (max.y - min.y - size.y) * 0.5f;
        int a = (argb >> 24) & 0xFF;
        if (a == 0) a = 255;
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        int abgr = (a << 24) | (b << 16) | (g << 8) | r;
        drawList.addText(x, y, abgr, icon);
    }

    private void renderTooltip(Container container, boolean isOnTimeline) {
        ImGui.beginTooltip();
        try {
            ImGui.text(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_NAME, container.getName()));
            ImGui.separator();
            ImGui.text(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_TYPE, container.getType().getDisplayName()));
            ImGui.text(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_BLOCK_COUNT, container.getBlockCount()));
            ImGui.text(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_CHILD_COUNT, container.getChildren().size()));
            ImGui.text(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_TOTAL_BLOCKS, container.getTotalBlockCount()));

            if (container.getCenter() != null) {
                ImGui.text(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_CENTER, container.getCenter()));
            }

            Container.BoundingBox bbox = container.getBoundingBox();
            ImGui.text(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_SIZE,
                bbox.getWidth(), bbox.getHeight(), bbox.getDepth()));
            ImGui.separator();
            if (isOnTimeline) {
                UITheme.colored(UITheme.Semantic.INFO,
                    DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_ON_TIMELINE));
                ImGui.textDisabled("已上时间线：不可重复拖入，右键可「定位时间线片段」");
                ImGui.textDisabled(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_READONLY));
                ImGui.separator();
            }
            ImGui.textDisabled(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_RIGHT_CLICK));
            if (!isOnTimeline) {
                ImGui.textDisabled(DirectorI18n.translate(DirectorLang.ContainerPanel.Tree.TOOLTIP_DRAG_TO_TIMELINE));
            }
        } finally {
            ImGui.endTooltip();
        }
    }

    private static int resolveRowBackground(boolean selected, boolean hovered, boolean onTimeline) {
        if (selected) {
            return hovered
                    ? UITheme.DarkTheme.LIST_ROW_BG_SELECTED_HOVERED
                    : UITheme.DarkTheme.LIST_ROW_BG_SELECTED;
        }
        if (hovered) {
            return UITheme.DarkTheme.LIST_ROW_BG_HOVERED;
        }
        return onTimeline ? UITheme.DarkTheme.LIST_ROW_BG_TIMELINE : UITheme.DarkTheme.LIST_ROW_BG;
    }

    private record IconClickState(boolean lockClicked, boolean visibilityClicked, boolean hovered) {
    }

    private record VisibleRow(Container container, int depth) {
    }
}
