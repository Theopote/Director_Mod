package com.director.ui.panels;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.i18n.PanelI18n;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiHoveredFlags;
import imgui.type.ImBoolean;
import com.director.ui.input.InputFocusManager;
import com.director.ui.theme.UITheme;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * AbstractPanel - 面板抽象基类
 * <p>
 * 提供面板的通用实现，包括日志记录、状态管理和基础功能。
 * 所有具体面板都应该继承此类以获得一致的行为。
 * 
 * @author Director Team
 * @version 1.0
 */
public abstract class AbstractPanel implements IPanel {
    protected final Logger logger = LoggerFactory.getLogger(getClass());
    
    private boolean visible = true;
    private boolean initialized = false;
    private boolean contentWasRendered;
    protected void onContentUnavailable() {}
    private void notifyContentUnavailable() {
        if(contentWasRendered) { contentWasRendered=false; onContentUnavailable(); }
    }

    // 面板隐藏状态管理
    private boolean hidden = false;

    /**
     * 用于 ImGui.begin(name, open, flags) 的可关闭状态。
     * 仅在“游离窗口”时传入，从而显示标题栏关闭按钮“×”。
     */
    private final ImBoolean closeOpen = new ImBoolean(true);

    /**
     * 上一帧该窗口是否处于停靠状态（用于在 begin() 之前决定是否显示“×”）。
     * 注意：当前帧的停靠状态只有在 begin() 之后才能查询到，因此用上一帧状态即可。
     */
    private boolean wasDockedLastFrame = false;

    @Override
    public final void render() {
        if (!shouldRenderWindow()) {
            notifyContentUnavailable();
            return;
        }

        final boolean renderContent = visible && !hidden;
        final boolean renderPlaceholder = !renderContent && shouldReserveDockSpaceWhenHidden();

        try {
            ensureInitialized();

            if (shouldUseStandardWindow()) {
                renderStandardWindow(renderContent, renderPlaceholder);
            } else {
                renderCustomWindowContent();
            }

        } catch (Exception e) {
            logger.error("[{}] 渲染错误: {}", getPanelName(), e.getMessage(), e);
            // 在渲染异常时，尝试清理可能的ImGui状态
            cleanupImGuiState();
        }
    }

    private boolean shouldRenderWindow() {
        return (visible && !hidden) || shouldReserveDockSpaceWhenHidden();
    }

    private void ensureInitialized() {
        if (!initialized) {
            initialize();
            initialized = true;
        }
    }

    private void renderStandardWindow(boolean renderContent, boolean renderPlaceholder) {
        int windowFlags = computeWindowFlags(renderPlaceholder);
        setDefaultWindowSize();
        beginWindowFrameStyling();

        try {
            boolean windowStarted = beginWindow(windowFlags, renderContent);
            updateDockedStateCache();
            if (windowStarted) {
                renderWindowContent(renderContent, renderPlaceholder);
            } else notifyContentUnavailable();
        } catch (Exception e) {
            // Log BEFORE endWindow() so an ImGui ID/stack assertion inside ImGui.end() never swallows the real Java cause.
            logger.error("[{}] 窗口内容渲染异常: {}", getPanelName(), e.getMessage(), e);
            throw e;
        } finally {
            endWindow();
        }
    }

    private int computeWindowFlags(boolean renderPlaceholder) {
        int windowFlags = getWindowFlags();
        if (hidden || renderPlaceholder) {
            // 只保留最基本的标志，避免阻止窗口创建
            windowFlags = windowFlags | imgui.flag.ImGuiWindowFlags.NoScrollbar;
        }
        return windowFlags;
    }

    private void beginWindowFrameStyling() {
        com.director.ui.imgui.ImGuiStateChecker.recordBegin("Panel", getWindowName());

        float[] tb = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TITLE_BG_PANEL);
        float[] tba = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TITLE_BG_PANEL_ACTIVE);
        float[] tbc = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TITLE_BG_PANEL_COLLAPSED);
        ImGui.pushStyleColor(ImGuiCol.TitleBg, tb[0], tb[1], tb[2], tb[3]);
        ImGui.pushStyleColor(ImGuiCol.TitleBgActive, tba[0], tba[1], tba[2], tba[3]);
        ImGui.pushStyleColor(ImGuiCol.TitleBgCollapsed, tbc[0], tbc[1], tbc[2], tbc[3]);
    }

    private boolean beginWindow(int windowFlags, boolean renderContent) {
        final boolean shouldShowCloseButton = shouldShowCloseButtonWhenFloating()
                && renderContent
                && !hidden
                && !wasDockedLastFrame;

        if (shouldShowCloseButton) {
            closeOpen.set(true);
            boolean started = ImGui.begin(getWindowName(), closeOpen, windowFlags);
            if (!closeOpen.get()) {
                setVisible(false);
            }
            return started;
        }

        return ImGui.begin(getWindowName(), windowFlags);
    }

    private void updateDockedStateCache() {
        try {
            wasDockedLastFrame = ImGui.isWindowDocked();
        } catch (RuntimeException e) {
            // ImGui docking API 在部分绑定版本上可能不可用，按“游离窗口”处理
            wasDockedLastFrame = false;
        }
    }

    private void renderWindowContent(boolean renderContent, boolean renderPlaceholder) {
        if (ImGui.isWindowHovered(ImGuiHoveredFlags.RootAndChildWindows)) {
            InputFocusManager.getInstance().recordPanelHover();
        }
        if (ImGui.isWindowHovered(ImGuiHoveredFlags.RootAndChildWindows | ImGuiHoveredFlags.AllowWhenBlockedByActiveItem)) {
            InputFocusManager.getInstance().recordPanelHoverGeometric();
        }

        try {
            if (!renderContent || renderPlaceholder || hidden) {
                notifyContentUnavailable();
                renderHiddenPlaceholder();
            } else {
                contentWasRendered=true;
                doRender();
            }
        } catch (Exception e) {
            logger.error("[{}] 面板内容渲染错误: {}", getPanelName(), e.getMessage(), e);
            com.director.ui.imgui.ImGuiStateChecker.recordError("Panel", getWindowName(), e.getMessage());
        }
    }

    private void endWindow() {
        try {
            ImGui.end();
        } catch (Exception e) {
            logger.error("[{}] 结束窗口时发生错误: {}", getPanelName(), e.getMessage(), e);
            com.director.ui.imgui.ImGuiStateChecker.recordError("Panel", getWindowName(), "结束窗口失败: " + e.getMessage());
        }
        ImGui.popStyleColor(3);
        com.director.ui.imgui.ImGuiStateChecker.recordEnd("Panel", getWindowName());
    }

    private void renderCustomWindowContent() {
        try {
            contentWasRendered=true;
            doRender();
        } catch (Exception e) {
            logger.error("[{}] 特殊面板渲染错误: {}", getPanelName(), e.getMessage(), e);
        }
    }
    
    /**
     * 清理ImGui状态，防止状态泄漏
     */
    private void cleanupImGuiState() {
        try {
            // 记录状态清理信息，帮助调试
            logger.warn("[{}] 检测到渲染异常，请检查ImGui Begin/End调用是否匹配", getPanelName());
            // 注意：这里不能直接调用ImGui.end()，因为不知道具体状态
            // 只能记录警告，让开发者手动检查Begin/End调用
        } catch (Exception e) {
            logger.error("[{}] 清理ImGui状态时发生错误: {}", getPanelName(), e.getMessage());
        }
    }
    
    /**
     * 执行实际的渲染逻辑
     * 子类必须实现此方法
     */
    protected abstract void doRender();
    
    /**
     * Sets the initial default visibility inside a subclass constructor without writing to
     * {@link com.director.ui.layout.LayoutPersistenceManager}, so previously saved layout
     * visibility is never overwritten before {@code applyStoredPanelVisibility()} runs.
     */
    protected final void initDefaultVisible(boolean defaultVisible) {
        this.visible = defaultVisible;
        this.hidden = !defaultVisible && shouldReserveDockSpaceWhenHidden();
    }

    @Override
    public boolean isVisible() {
        return visible;
    }
    
    @Override
    public void setVisible(boolean visible) {
        if(!visible) notifyContentUnavailable();
        boolean newHidden = !visible && shouldReserveDockSpaceWhenHidden();
        if (this.visible != visible || this.hidden != newHidden) {
            this.visible = visible;
            this.hidden = newHidden;
            logger.debug("[{}] 可见性设置为: {}, Dock占位: {}", getPanelName(), visible, newHidden);
            persistVisibilityState(visible);
        }
    }
    
    private void persistVisibilityState(boolean visible) {
        try {
            com.director.ui.layout.LayoutPersistenceManager.getInstance()
                    .updatePanelVisibility(getPanelName(), visible);
        } catch (Exception e) {
            logger.debug("[{}] 无法保存面板可见性状态: {}", getPanelName(), e.getMessage());
        }
    }
    
    /**
     * 检查面板是否被隐藏
     * 隐藏状态与可见性不同：隐藏的面板仍会占据 DockSpace 位置，但不显示内容
     */
    public boolean isHidden() {
        return hidden;
    }

    /**
     * 设置面板的隐藏状态。
     * 当隐藏时，仍会保持DockSpace占位，但不会渲染实际内容。
     * @param hidden 是否隐藏
     */
    public void setHidden(boolean hidden) {
        if(hidden) notifyContentUnavailable();
        this.hidden = hidden;
        if (hidden && visible) {
            visible = false;
        }
    }

    /**
     * 渲染隐藏占位符
     * 当面板被隐藏时，显示透明占位符以保持DockSpace布局
     */
    private void renderHiddenPlaceholder() {
        if (!shouldShowHiddenPlaceholderIndicator()) {
            // 保持最小占位
            ImGui.dummy(0.0f, 0.0f);
            return;
        }

        ImGui.pushStyleColor(imgui.flag.ImGuiCol.WindowBg, 0x00000000);
        try {
            UITheme.colored(UITheme.Semantic.TEXT_MUTED,
                    DirectorI18n.translate(DirectorLang.Panel.HIDDEN, PanelI18n.title(getPanelName())));
        } finally {
            ImGui.popStyleColor();
        }
    }
    
    @Override
    public void initialize() {
        logger.debug("[{}] 初始化面板", getPanelName());
    }
    
    @Override
    public void dispose() {
        logger.debug("[{}] 清理面板资源", getPanelName());
        initialized = false;
    }
    
    @Override
    public boolean needsUpdate() {
        // 默认实现：总是需要更新
        // 子类可以重写此方法以实现更智能的更新策略
        return true;
    }
    
    @Override
    public abstract String getWindowName();

    /**
     * 子类可以重写此方法来决定是否使用标准的 ImGui.begin/end 窗口。
     * @return true 如果使用标准窗口，false 如果使用特殊窗口（如MainMenuBar）
     */
    protected boolean shouldUseStandardWindow() {
        return true;
    }
    
    /**
     * 子类可以重写此方法来设置窗口标志
     * @return 窗口标志，默认为0（使用ImGui默认标志）
     */
    protected int getWindowFlags() {
        // 默认添加关闭按钮，但允许子类重写
        return imgui.flag.ImGuiWindowFlags.None;
    }

    /**
     * 当面板处于“游离（未停靠）”状态时，是否显示标题栏关闭按钮“×”。
     * <p>
     * 默认返回 true；若某些面板不希望用户通过“×”关闭，可在子类中返回 false。
     */
    protected boolean shouldShowCloseButtonWhenFloating() {
        return true;
    }

    /**
     * 当面板被设置为不可见时，是否仍需保留DockSpace占位。
     * 默认情况下返回false。
     * @return true表示即使隐藏也保留占位
     */
    public boolean shouldReserveDockSpaceWhenHidden() {
        return false;
    }

    /**
     * 当面板隐藏时，是否显示占位提示文本。
     * 默认显示提示，子类可重写返回false以保持完全空白。
     * @return true表示显示提示信息
     */
    protected boolean shouldShowHiddenPlaceholderIndicator() {
        return true;
    }

    /**
     * 设置窗口的默认大小
     * 子类可以重写此方法来设置自定义的默认大小
     */
    protected void setDefaultWindowSize() {
        // 获取视口大小
        imgui.ImGuiViewport viewport = imgui.ImGui.getMainViewport();
        float viewportWidth = viewport.getWorkSizeX();
        float viewportHeight = viewport.getWorkSizeY();
        
        // 设置默认窗口大小（宽度保持默认，高度为视口高度的40%，适用于选择历史、选择过滤等活动面板首次打开）
        float defaultWidth = Math.min(400.0f, viewportWidth * 0.3f); // 宽度为视口宽度的30%，最大400px
        float defaultHeight = viewportHeight * 0.4f; // 高度为视口高度的40%（原80%的一半，避免过高）
        
        imgui.ImGui.setNextWindowSize(defaultWidth, defaultHeight, imgui.flag.ImGuiCond.FirstUseEver);
    }

}
