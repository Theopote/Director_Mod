package com.director.ui.panels;

import com.director.core.DirectorServices;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.export.video.VideoExportManager;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiStyleVar;
import imgui.flag.ImGuiWindowFlags;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.i18n.PanelI18n;
import com.director.ui.aware.ICommandsAware;
import com.director.ui.aware.IPanelRegistryAware;
import imgui.ImGui;

import com.director.ui.commands.UICommandFacade;
import com.director.ui.di.IPanelRegistry;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.ui.PanelId;
import com.director.timeline.model.camera.path.CameraPathType;

import net.minecraft.client.MinecraftClient;

/**
 * Director MenuBar
 * Facade-based, production-safe implementation
 */
public class MenuBarPanel extends AbstractPanel implements IPanelRegistryAware, ICommandsAware {

    private UICommandFacade commands;
    private IPanelRegistry panelRegistry;

    // ==================== Panel Meta ====================

    @Override
    public String getPanelName() {
        return "MenuBar";
    }

    @Override
    public String getWindowName() {
        return "MainMenuBar###MenuBarPanel";
    }

    @Override
    protected boolean shouldUseStandardWindow() {
        return false;
    }

    @Override
    public int getPriority() {
        return 10;
    }

    // ==================== Injection ====================

    @Override
    public void setCommands(UICommandFacade commands) {
        this.commands = commands;
    }

    @Override
    public String getRenderGroup() {
        return "menu_bar";
    }

    @Override
    public boolean isHideableInView() {
        return false;
    }

    @Override
    public void setPanelRegistry(IPanelRegistry registry) {
        this.panelRegistry = registry;
    }

    // ==================== Render ====================

    @Override
    protected void doRender() {
        renderMainMenuBar();
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String menuLabel(String icon, String key) {
        return icon + " " + tr(key);
    }

    private void renderMainMenuBar() {
        boolean startedInsideWindow = ImGui.beginMenuBar();
        boolean startedGlobal;
        if (!startedInsideWindow) {
            startedGlobal = ImGui.beginMainMenuBar();
            if (!startedGlobal) return;
        }

        boolean exporting = VideoExportManager.getInstance().isExporting();
        try {
            // DockSpace 宿主窗口设置了 WindowPadding=(0,0) / Border=0，
            // 这里为所有一级下拉菜单与嵌套子菜单统一恢复高 DPI 内边距、圆角、描边与条目间距
            float[] popupBg = UITheme.toFloatArrayPublic(UITheme.DarkTheme.POPUP_BG);
            float[] borderCol = UITheme.toFloatArrayPublic(UITheme.DarkTheme.BORDER);
            float[] hoverCol = UITheme.toFloatArrayPublic(UITheme.DarkTheme.BUTTON_HOVERED);
            ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, UITheme.scaled(10.0f), UITheme.scaled(7.0f));
            ImGui.pushStyleVar(ImGuiStyleVar.PopupRounding, UITheme.scaled(6.0f));
            ImGui.pushStyleVar(ImGuiStyleVar.PopupBorderSize, 1.0f);
            ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, UITheme.scaled(10.0f), UITheme.scaled(6.0f));
            ImGui.pushStyleColor(ImGuiCol.PopupBg, popupBg[0], popupBg[1], popupBg[2], Math.max(0.96f, popupBg[3]));
            ImGui.pushStyleColor(ImGuiCol.Border, borderCol[0], borderCol[1], borderCol[2], 0.75f);
            ImGui.pushStyleColor(ImGuiCol.HeaderHovered, hoverCol[0], hoverCol[1], hoverCol[2], 0.90f);
            ImGui.pushStyleColor(ImGuiCol.Separator, borderCol[0], borderCol[1], borderCol[2], 0.45f);
            try {
                renderFileMenu(exporting);
                renderEditMenu(exporting);
                renderTimelineMenu(exporting);
                renderPlaybackMenu(exporting);
                renderWindowMenu();
                renderHelpMenu();
            } finally {
                ImGui.popStyleColor(4);
                ImGui.popStyleVar(4);
            }
            renderRightSideControls(exporting);
        } catch (Exception e) {
            logger.error("[MenuBar] Render error", e);
        } finally {
            if (startedInsideWindow) {
                ImGui.endMenuBar();
            } else {
                ImGui.endMainMenuBar();
            }
        }

        // 模态确认弹窗必须在菜单栏结束后渲染，避免与菜单栏 ID/Popup 栈冲突
        renderContainerRetryConfirmation();
    }

    // ==================== Right Side ====================

    private void renderRightSideControls(boolean exporting) {
        int queued = com.director.export.video.VideoExportQueue.get().size();
        String statusText = exporting
                ? (Icons.VIDEO + " 导出中")
                : (queued > 0 ? (Icons.VIDEO + " 队列 " + queued) : null);

        // C3-10: 轻量级当前工程名与未保存指示（不新增复杂面板，仅空间充足时展示）
        String projectBadge = buildCompactProjectTitleBadge();
        boolean projectDirty = projectBadge != null && projectBadge.endsWith(" *");

        float itemSpacingX = ImGui.getStyle().getItemSpacing().x;
        float closeButtonWidth = ImGui.calcTextSize(Icons.CLOSE).x
                + ImGui.getStyle().getFramePadding().x * 2.0f;
        float statusWidth = statusText != null ? ImGui.calcTextSize(statusText).x + itemSpacingX : 0f;
        float projectWidth = projectBadge != null ? ImGui.calcTextSize(projectBadge).x + itemSpacingX : 0f;
        float minCursorX = ImGui.getCursorPosX() + itemSpacingX;
        float rightWithoutProject = ImGui.getWindowWidth()
                - closeButtonWidth
                - statusWidth
                - ImGui.getStyle().getWindowPadding().x;
        boolean showProjectBadge = projectBadge != null && (rightWithoutProject - projectWidth >= minCursorX);
        float rightX = showProjectBadge ? (rightWithoutProject - projectWidth) : rightWithoutProject;

        ImGui.sameLine(Math.max(ImGui.getCursorPosX(), rightX));

        if (showProjectBadge) {
            if (projectDirty) {
                UITheme.colored(UITheme.Semantic.WARNING, projectBadge);
            } else {
                ImGui.textDisabled(projectBadge);
            }
            ImGui.sameLine();
        }

        if (statusText != null) {
            if (exporting) {
                UITheme.colored(UITheme.Semantic.WARNING, statusText);
            } else {
                ImGui.textDisabled(statusText);
            }
            ImGui.sameLine();
        }

        if (ImGui.button(Icons.CLOSE + "##closeDirector")) {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.currentScreen != null) {
                client.currentScreen.close();
            }
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(exporting
                    ? "关闭 Director 界面（视频导出将在后台继续）"
                    : "关闭 Director 界面 (Esc)");
        }
    }

    /** C3-10: 返回紧凑的当前工程标题（已绑定工程包或含未归档内容的工作区），默认空白工作区返回 null。 */
    private static String buildCompactProjectTitleBadge() {
        var model = DirectorServices.isInitialized()
                ? DirectorServices.get().containerTimeline().getTimelineModel()
                : null;
        java.nio.file.Path boundArchive = com.director.ui.commands.impl.ProjectCommandsImpl.getActiveProjectArchivePath();
        if (boundArchive != null && boundArchive.getFileName() != null) {
            boolean dirty = com.director.ui.commands.impl.ProjectCommandsImpl.isCurrentProjectArchiveDirty(model)
                    || ContainerPersistence.isPendingAutoSave();
            String name = boundArchive.getFileName().toString();
            return dirty ? (name + " *") : name;
        }
        if (model != null && com.director.ui.commands.impl.ProjectCommandsImpl.hasMeaningfulProjectContent(model)) {
            return tr("gui.director.project.unarchived_workspace") + " *";
        }
        return null;
    }

    // ==================== File ====================

    private boolean requestContainerRetry;

    private void renderContainerRetryConfirmation() {
        String popup = tr("gui.director.menu.file.retry_containers") + "###RetryContainerLoad";
        if (requestContainerRetry) {
            ImGui.openPopup(popup);
            requestContainerRetry = false;
        }
        var center = ImGui.getMainViewport().getCenter();
        ImGui.setNextWindowPos(center.x, center.y, ImGuiCond.Appearing, 0.5f, 0.5f);
        if (!ImGui.beginPopupModal(popup, ImGuiWindowFlags.AlwaysAutoResize)) return;
        try {
            ImGui.textWrapped(tr("gui.director.menu.file.retry_containers_warning"));
            UITheme.spacingSmall();
            float btnH = UITheme.Spacing.BUTTON_HEIGHT;
            if (ImGui.button(tr("gui.director.menu.file.retry_containers"), 0f, btnH)) {
                ImGui.closeCurrentPopup();
                if (ContainerPersistence.hasFailedLoadForCurrentWorld()) {
                    ContainerPersistence.loadForCurrentWorld(DirectorServices.get().containers());
                }
            }
            ImGui.sameLine();
            if (ImGui.button(tr("gui.director.menu.file.retry_cancel"), 0f, btnH)) {
                ImGui.closeCurrentPopup();
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void renderFileMenu(boolean exporting) {
        if (commands == null) return;

        if (ImGui.beginMenu(menuLabel(Icons.FOLDER, DirectorLang.Menu.FILE))) {
            if (ImGui.menuItem(tr(DirectorLang.Menu.FILE_NEW_PROJECT), "Ctrl+N", false, !exporting)) {
                commands.project().newProject();
            }
            if (ImGui.menuItem(tr("gui.director.menu.file.open_project"), "Ctrl+O", false, !exporting)) {
                commands.project().openProject();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.FILE_RELOAD_PROJECT), "", false, !exporting)) {
                commands.project().reloadCurrentWorld();
            }

            if (ContainerPersistence.hasFailedLoadForCurrentWorld()
                    && ImGui.menuItem(tr("gui.director.menu.file.retry_containers"), "", false, !exporting)) {
                requestContainerRetry = true;
            }
            ImGui.separator();

            if (ImGui.menuItem(tr(DirectorLang.Menu.FILE_SAVE), "Ctrl+S", false, !exporting)) {
                commands.project().saveProject();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.FILE_SAVE_AS), "Ctrl+Shift+S", false, !exporting)) {
                commands.project().saveProjectAs();
            }

            ImGui.separator();

            if (ImGui.menuItem(Icons.EXPORT + " 导出当前帧 PNG", "", false, !exporting)) {
                com.director.ui.video.StillExportDialog.open();
            }
            if (ImGui.menuItem(menuLabel(Icons.VIDEO, DirectorLang.Menu.FILE_EXPORT_VIDEO))) {
                commands.project().exportVideo();
            }

            ImGui.separator();

            if (ImGui.menuItem(tr(DirectorLang.Menu.FILE_EXIT))) {
                commands.project().exitApplication();
            }

            ImGui.endMenu();
        }
    }

    // ==================== Edit ====================

    private void renderEditMenu(boolean exporting) {
        if (commands == null) return;

        if (ImGui.beginMenu(menuLabel(Icons.EDIT, DirectorLang.Menu.EDIT))) {
            boolean canUndo = !exporting && com.director.ui.timeline.commands.TimelineCommandBridge.canUndo();
            boolean canRedo = !exporting && com.director.ui.timeline.commands.TimelineCommandBridge.canRedo();
            var model = DirectorServices.get().containerTimeline().getTimelineModel();
            boolean hasSelection = !exporting && model != null
                    && model.getSelectedItems() != null && !model.getSelectedItems().isEmpty();

            if (ImGui.menuItem(menuLabel(Icons.UNDO, DirectorLang.Menu.EDIT_UNDO), "Ctrl+Z", false, canUndo)) {
                commands.timeline().undo();
            }
            if (ImGui.menuItem(menuLabel(Icons.REDO, DirectorLang.Menu.EDIT_REDO), "Ctrl+Y", false, canRedo)) {
                commands.timeline().redo();
            }

            ImGui.separator();

            if (ImGui.menuItem("剪切", "Ctrl+X", false, hasSelection)) {
                commands.timeline().cutSelected();
            }
            if (ImGui.menuItem("复制", "Ctrl+C", false, hasSelection)) {
                commands.timeline().copySelected();
            }
            if (ImGui.menuItem("粘贴", "Ctrl+V", false, !exporting)) {
                commands.timeline().paste();
            }

            ImGui.separator();

            if (ImGui.menuItem(menuLabel(Icons.DELETE, DirectorLang.Menu.EDIT_DELETE_SELECTED), "Del", false, hasSelection)) {
                commands.timeline().deleteSelected();
            }

            ImGui.endMenu();
        }
    }

    // ==================== Timeline ====================

    private void renderTimelineMenu(boolean exporting) {
        if (commands == null) return;

        if (ImGui.beginMenu(menuLabel(Icons.TIMELINE, DirectorLang.Menu.TIMELINE))) {
            if (ImGui.menuItem(tr(DirectorLang.Menu.TIMELINE_SETTINGS), "", false, !exporting)) {
                commands.timeline().openTimelineSettings();
            }

            ImGui.separator();

            if (ImGui.beginMenu(menuLabel(Icons.ADD, DirectorLang.Menu.TIMELINE_ADD_TRACK), !exporting)) {
                if (ImGui.menuItem(menuLabel(Icons.CAMERA, DirectorLang.Menu.TIMELINE_TRACK_CAMERA))) {
                    commands.timeline().addCameraTrack(CameraPathType.CUSTOM);
                }
                if (ImGui.menuItem(menuLabel(Icons.TARGET, DirectorLang.Menu.TIMELINE_TRACK_ACTOR))) {
                    commands.timeline().addActorTrack();
                }
                if (ImGui.menuItem(menuLabel(Icons.LIGHTNING, DirectorLang.Menu.TIMELINE_TRACK_WEATHER))) {
                    commands.timeline().addWeatherTrack();
                }
                if (ImGui.menuItem(menuLabel(Icons.MUSIC, DirectorLang.Menu.TIMELINE_TRACK_AUDIO))) {
                    commands.timeline().addAudioTrack();
                }
                ImGui.endMenu();
            }

            ImGui.separator();

            var model = DirectorServices.get().containerTimeline().getTimelineModel();
            boolean hasSelection = !exporting && model != null
                    && model.getSelectedItems() != null && !model.getSelectedItems().isEmpty();
            if (ImGui.menuItem("在播放头分割片段", "S", false, hasSelection)) {
                commands.timeline().splitSelectedClip();
            }
            if (ImGui.menuItem("在播放头添加标记", "M", false, !exporting)) {
                commands.timeline().addMarkerAtPlayhead();
            }

            ImGui.separator();

            if (ImGui.menuItem(tr(DirectorLang.Menu.TIMELINE_SCROLL_TO_PLAYHEAD), "", false, !exporting)) {
                commands.timeline().scrollToPlayhead();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.TIMELINE_ZOOM_TO_FIT), "", false, !exporting)) {
                commands.timeline().zoomToFit();
            }

            ImGui.endMenu();
        }
    }

    // ==================== Playback ====================

    private void renderPlaybackMenu(boolean exporting) {
        if (commands == null) return;

        if (ImGui.beginMenu(menuLabel(Icons.PLAY, DirectorLang.Menu.PLAYBACK))) {
            boolean isPlaying = commands.playback().isPlaying();
            String playPauseLabel = isPlaying
                    ? menuLabel(Icons.PAUSE, DirectorLang.Menu.PLAYBACK_PAUSE)
                    : menuLabel(Icons.PLAY, DirectorLang.Menu.PLAYBACK_PLAY);
            if (ImGui.menuItem(playPauseLabel, "Enter", false, !exporting)) {
                commands.playback().togglePlayPause();
            }

            if (ImGui.menuItem(tr(DirectorLang.Menu.PLAYBACK_STOP), "", false, !exporting)) {
                commands.playback().stop();
            }

            ImGui.separator();

            float currentSpeed = commands.playback().getPlaybackSpeed();
            if (ImGui.beginMenu(tr(DirectorLang.Menu.PLAYBACK_SPEED), !exporting)) {
                if (ImGui.menuItem("0.25x", "", Math.abs(currentSpeed - 0.25f) < 0.01f)) {
                    commands.playback().setPlaybackSpeed(0.25f);
                }
                if (ImGui.menuItem("0.5x", "", Math.abs(currentSpeed - 0.5f) < 0.01f)) {
                    commands.playback().setPlaybackSpeed(0.5f);
                }
                if (ImGui.menuItem("1x", "", Math.abs(currentSpeed - 1.0f) < 0.01f)) {
                    commands.playback().setPlaybackSpeed(1.0f);
                }
                if (ImGui.menuItem("2x", "", Math.abs(currentSpeed - 2.0f) < 0.01f)) {
                    commands.playback().setPlaybackSpeed(2.0f);
                }
                ImGui.endMenu();
            }

            boolean isLooping = commands.playback().isLooping();
            if (ImGui.menuItem(tr(DirectorLang.Menu.PLAYBACK_TOGGLE_LOOP), "", isLooping, !exporting)) {
                commands.playback().toggleLoop();
            }

            ImGui.separator();

            if (ImGui.menuItem(tr(DirectorLang.Menu.PLAYBACK_SET_IN), "I", false, !exporting)) {
                commands.playback().setInPoint();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.PLAYBACK_SET_OUT), "O", false, !exporting)) {
                commands.playback().setOutPoint();
            }

            boolean hasIn = commands.playback().hasInPoint();
            boolean hasOut = commands.playback().hasOutPoint();
            float inPoint = commands.playback().getInPoint();
            float outPoint = commands.playback().getOutPoint();
            String rangeLabel = (hasIn || hasOut)
                    ? DirectorI18n.translate(DirectorLang.Menu.PLAYBACK_RANGE, inPoint, outPoint)
                    : tr(DirectorLang.Menu.PLAYBACK_RANGE_FULL);
            ImGui.menuItem(rangeLabel, "", false, false);

            if (ImGui.menuItem(tr(DirectorLang.Menu.PLAYBACK_CLEAR_IN_OUT), "", false, !exporting && (hasIn || hasOut))) {
                commands.playback().clearInOut();
            }

            ImGui.separator();

            if (ImGui.menuItem(tr(DirectorLang.Menu.PLAYBACK_GO_TO_START), "Home", false, !exporting)) {
                commands.playback().goToStart();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.PLAYBACK_GO_TO_END), "End", false, !exporting)) {
                commands.playback().goToEnd();
            }

            ImGui.endMenu();
        }
    }

    // ==================== Window ====================

    private void renderWindowMenu() {
        if (commands == null) return;

        if (ImGui.beginMenu(menuLabel(Icons.WINDOW, DirectorLang.Menu.WINDOW))) {
            if (ImGui.menuItem(tr(DirectorLang.Menu.WINDOW_SHOW_ALL))) {
                commands.view().showAllPanels();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.WINDOW_HIDE_ALL))) {
                commands.view().hideAllPanels();
            }

            ImGui.separator();

            if (panelRegistry != null && ImGui.beginMenu(tr(DirectorLang.Menu.WINDOW_TOGGLE_PANELS))) {
                for (IPanel panel : panelRegistry.getAllPanels()) {
                    if (panel == this || !panel.isHideableInView()) continue;

                    String id = PanelId.fromPanel(panel);
                    if (id == null) continue;

                    if (ImGui.menuItem(PanelI18n.title(id), "", panel.isVisible())) {
                        commands.view().togglePanel(id);
                    }
                }
                ImGui.endMenu();
            }

            ImGui.separator();

            MinecraftClient client = MinecraftClient.getInstance();
            com.director.ui.DirectorScreen directorScreen = (client != null
                    && client.currentScreen instanceof com.director.ui.DirectorScreen ds) ? ds : null;
            boolean detachedWindow = directorScreen != null
                    && DirectorServices.get().imgui().isDetachedDirectorOpen(directorScreen);
            if (ImGui.menuItem(menuLabel(Icons.WINDOW, DirectorLang.Menu.WINDOW_EXTERNAL), "", detachedWindow, directorScreen != null)) {
                if (detachedWindow) {
                    DirectorServices.get().imgui().closeDetachedDirectorWindow(directorScreen);
                } else {
                    DirectorServices.get().imgui().openDetachedDirectorWindow(directorScreen);
                }
            }

            ImGui.separator();

            if (ImGui.menuItem(tr(DirectorLang.Menu.WINDOW_SAVE_LAYOUT))) {
                commands.layout().showSaveLayoutDialog();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.WINDOW_LOAD_LAYOUT))) {
                commands.layout().showLoadLayoutDialog();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.WINDOW_RESTORE_LAYOUT))) {
                commands.layout().restoreDefaultLayout();
            }

            ImGui.separator();

            if (ImGui.beginMenu(tr(DirectorLang.Menu.WINDOW_THEME))) {
                if (ImGui.menuItem(tr(DirectorLang.Menu.WINDOW_THEME_DARK), "", true)) {
                    commands.layout().setTheme("Dark");
                }
                if (ImGui.menuItem(tr(DirectorLang.Menu.WINDOW_THEME_LIGHT), "", false, false)) {
                    commands.layout().setTheme("Light");
                }
                ImGui.endMenu();
            }

            ImGui.endMenu();
        }
    }

    // ==================== Help ====================

    private void renderHelpMenu() {
        if (commands == null) return;

        if (ImGui.beginMenu(menuLabel(Icons.HELP, DirectorLang.Menu.HELP))) {
            if (ImGui.menuItem(tr(DirectorLang.Menu.HELP_SHORTCUTS), "F1")) {
                commands.help().showShortcutHelp();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.HELP_MANUAL))) {
                commands.help().openUserManual();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.HELP_VIDEO))) {
                commands.help().openVideoTutorial();
            }

            renderSupportedPropertiesMenu();

            if (ImGui.menuItem(com.director.i18n.DirectorI18n.translate("gui.director.perf.menu_toggle"),
                    "", commands.help().isPerformanceDiagnosticsOpen())) {
                commands.help().togglePerformanceDiagnostics();
            }

            ImGui.separator();

            if (ImGui.menuItem(tr(DirectorLang.Menu.HELP_REPORT_BUG))) {
                commands.help().reportBug();
            }
            if (ImGui.menuItem(tr(DirectorLang.Menu.HELP_ABOUT))) {
                commands.help().showAboutDialog();
            }

            ImGui.endMenu();
        }
    }
    private static void renderSupportedPropertiesMenu() {
        if (ImGui.beginMenu(tr(DirectorLang.Properties.SUPPORTED_TYPES_TITLE))) {
            propertyTypes(DirectorLang.Properties.GROUP_TIMELINE, DirectorLang.Properties.TYPE_TIMELINE_PROJECT,
                    DirectorLang.Properties.TYPE_TIMELINE_SEQUENCE, DirectorLang.Properties.TYPE_TIMELINE_TRACK);
            propertyTypes(DirectorLang.Properties.GROUP_CORE, DirectorLang.Properties.TYPE_KEYFRAME,
                    DirectorLang.Properties.TYPE_CONTAINER);
            propertyTypes(DirectorLang.Properties.GROUP_EXTENDED, DirectorLang.Properties.TYPE_EFFECT,
                    DirectorLang.Properties.TYPE_PROJECT_ENV, DirectorLang.Properties.TYPE_MATERIAL_LIBRARY,
                    DirectorLang.Properties.TYPE_CAMERA,
                    DirectorLang.Properties.TYPE_PHYSICS_ENV);
            propertyTypes(DirectorLang.Properties.GROUP_TYPES, DirectorLang.Properties.TYPE_VECTOR3F,
                    DirectorLang.Properties.TYPE_COLOR, DirectorLang.Properties.TYPE_LIST);
            propertyTypes(DirectorLang.Properties.GROUP_FALLBACK, DirectorLang.Properties.TYPE_GENERIC);
            ImGui.endMenu();
        }
    }

    private static void propertyTypes(String group, String... types) {
        if (ImGui.beginMenu(tr(group))) {
            for (String type : types) {
                ImGui.textUnformatted(tr(type));
            }
            ImGui.endMenu();
        }
    }

}
