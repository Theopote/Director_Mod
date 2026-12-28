package com.director.ui.timeline.ui;

import com.director.export.video.VideoExportManager;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.interaction.TimelineNavigationHandler;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import com.director.ui.timeline.render.TimelineRenderer; // 引入 Renderer 获取常量
import com.director.client.renderer.CameraPathRenderer;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiStyleVar;

import java.util.Locale;

/**
 * 时间线控制栏 (v8.1 修复版)
 * <p>
 * 职责：专门负责渲染顶部工具栏的 UI
 * - 轨道管理按钮（新建、删除）
 * - 撤销/重做按钮
 * - 播放控制
 * - 时间显示和跳转
 * - 吸附控制
 * - 缩放控制
 * 
 * <p>优化点：
 * <ul>
 *   <li>Zero-GC: 移除了每帧分配的 float[] 数组，改为成员变量复用</li>
 *   <li>Layout: 播放控制区使用紧凑 FramePadding；配合全局 ButtonTextAlign 与 AlignTextToFramePadding 对齐</li>
 *   <li>UX: 限制了缩放滑块的最大宽度，防止在高分辨率下过长</li>
 * </ul>
 * 
 * <p>修复记录：
 * <ul>
 *   <li>[BugFix] ensurePlayheadVisible 坐标计算错误：改用 WindowPos 而非 CursorPos</li>
 *   <li>[Layout] 增加了对时间定位滑块的最小宽度检查，防止窗口过窄时布局崩溃</li>
 *   <li>[UX] 增加了总时长的上限（扩大到24小时）</li>
 * </ul>
 * 
 * @author Director Team
 * @version 8.1
 */
public class TimelineControlBar {

    private final TimelineModel model;
    private final TimelineCommandHistory commandHistory;
    private final TimelineViewportState viewportState;
    private final Callbacks callbacks;
    private final TimelineNavigationHandler navigationHandler;

    // ⭐ Facade 架构：命令门面（用于控制命令，如播放/暂停/跳转）
    private com.director.ui.commands.UICommandFacade commands;

    // ========== 性能优化：复用数据容器，避免每帧 GC ==========
    // 这些数组在构造函数中分配一次，在 render() 方法中复用
    // 避免每帧创建新数组导致的 GC 压力（60 FPS 下每秒创建 180 个数组对象）
    private static final String[] SPEED_LABELS = { "0.5x", "1x", "2x", "3x" };
    private static final float[] SPEED_VALUES = { 0.5f, 1.0f, 2.0f, 3.0f };
    private final float[] tempDuration = new float[1];
    private final float[] tempCurrentTime = new float[1];
    private final float[] tempPps = new float[1];
    private final float[] tempSnapFloat = new float[1];
    private final TimelineTimecodeField durationField = new TimelineTimecodeField();
    private final TimelineTimecodeField jumpField = new TimelineTimecodeField();
    private final TimelineTimecodeField scrubField = new TimelineTimecodeField();
    
    // ========== 布局和交互常量 ==========
    /** 总时长限制：最小时长（秒） */
    private static final float MIN_DURATION = 1.0f;
    /** 总时长限制：最大时长（秒），24小时 */
    private static final float MAX_DURATION = 86400.0f; // 24小时
    /** 总时长拖动步长（秒） */
    private static final float DURATION_DRAG_STEP = 0.5f;
    /** 跳转时间拖动步长（秒） */
    private static final float TIME_JUMP_DRAG_STEP = 0.01f;
    
    /** 缩放滑块最小宽度（像素） */
    private static final float ZOOM_SLIDER_MIN_WIDTH = 80f;
    /** 缩放滑块最大宽度（像素） */
    private static final float ZOOM_SLIDER_MAX_WIDTH = 150.0f;
    /** 缩放滑块占剩余空间的比例 */
    private static final float ZOOM_SLIDER_RATIO = 0.4f;
    /** 最小可用宽度检查（像素），小于此值不渲染滑块 */
    private static final float MIN_AVAILABLE_WIDTH = 50f;
    
    /** 时间定位滑块最小剩余空间阈值（像素），小于此值不显示 */
    private static final float SCRUBBER_MIN_REMAINING_WIDTH = 120f;
    /** 时间定位滑块右边距（像素），防止 ImGui 计算误差导致换行 */
    private static final float SCRUBBER_RIGHT_MARGIN = 20f;
    /** 时间定位滑块最大宽度（像素） */
    private static final float SCRUBBER_MAX_WIDTH = 300f;
    
    /** 播放头自动跟随边距（像素），播放头距离可见区域边缘的最小距离 */
    private static final float PLAYHEAD_AUTO_FOLLOW_MARGIN = 50f;
    /** 滚动条宽度估算（像素），用于计算内容区域宽度 */
    private static final float SCROLLBAR_WIDTH_ESTIMATE = 20f;

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String btnLabel(String icon, String key) {
        return icon + " " + tr(key);
    }

    /**
     * 控制栏动作回调接口
     */
    public interface Callbacks {
        void onAddTrackClicked();
        void onDeleteSelectedClicked();
        void onFitToViewClicked();
        boolean isCameraGraphOpen();
        void onCameraGraphToggled();
        boolean isHistoryOpen();
        void onHistoryToggled();
        boolean isPlayheadFollowEnabled();
        void onPlayheadFollowToggled();
    }

    public TimelineControlBar(TimelineModel model,
                              TimelineViewportState viewportState,
                              TimelineCommandHistory commandHistory,
                              Callbacks callbacks,
                              TimelineNavigationHandler navigationHandler) {
        this.model = model;
        this.viewportState = viewportState;
        this.commandHistory = commandHistory;
        this.callbacks = callbacks;
        this.navigationHandler = navigationHandler;
    }

    /**
     * 渲染控制栏
     */
    public void render() {
        boolean exporting = VideoExportManager.getInstance().isExporting();
        ImGui.beginDisabled(exporting);
        try {
            pushControlBarStyle();
            try {
                // ========== 轨道管理按钮 ==========
                if (ImGui.button(btnLabel(Icons.ADD, DirectorLang.Timeline.NEW_TRACK), 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                    callbacks.onAddTrackClicked();
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr(DirectorLang.Timeline.NEW_TRACK));
                }

                ImGui.sameLine();

                boolean canDelete = canDeleteSelection();
                ImGui.beginDisabled(!canDelete);
                try {
                    if (ImGui.button(btnLabel(Icons.DELETE, DirectorLang.Common.DELETE), 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        callbacks.onDeleteSelectedClicked();
                    }
                } finally {
                    ImGui.endDisabled();
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr(DirectorLang.Common.DELETE) + " (Delete)");
                }

                renderSeparator();

                // ========== 撤销/重做按钮 ==========
                boolean canUndo = commandHistory.canUndo();
                ImGui.beginDisabled(!canUndo);
                try {
                    if (ImGui.button(btnLabel(Icons.UNDO, DirectorLang.Menu.EDIT_UNDO), 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        commandHistory.undo();
                    }
                } finally {
                    ImGui.endDisabled();
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr(DirectorLang.Menu.EDIT_UNDO) + " (Ctrl+Z)");
                }

                ImGui.sameLine();

                boolean canRedo = commandHistory.canRedo();
                ImGui.beginDisabled(!canRedo);
                try {
                    if (ImGui.button(btnLabel(Icons.REDO, DirectorLang.Menu.EDIT_REDO), 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        commandHistory.redo();
                    }
                } finally {
                    ImGui.endDisabled();
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr(DirectorLang.Menu.EDIT_REDO) + " (Ctrl+Y / Ctrl+Shift+Z)");
                }

                ImGui.sameLine();

                // 使用 alignTextToFramePadding 确保纯文本与按钮垂直对齐
                ImGui.alignTextToFramePadding();
                UITheme.label(String.format("(%d/%d)",
                        commandHistory.getUndoSize(),
                        commandHistory.getRedoSize()), UITheme.DarkTheme.TEXT_DISABLED);

                renderSeparator();

                renderToolToggle(btnLabel(Icons.CURVE, DirectorLang.Timeline.CAMERA_GRAPH), callbacks.isCameraGraphOpen(),
                        callbacks::onCameraGraphToggled);
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("打开/关闭" + tr(DirectorLang.Timeline.CAMERA_GRAPH_TITLE));
                }
                ImGui.sameLine();
                renderToolToggle(btnLabel(Icons.CLIPBOARD, DirectorLang.Timeline.COMMAND_HISTORY), callbacks.isHistoryOpen(),
                        callbacks::onHistoryToggled);
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip("打开/关闭" + tr(DirectorLang.Timeline.COMMAND_HISTORY_TITLE));
                }
                ImGui.sameLine();

                ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, UITheme.Spacing.ICON_BUTTON_PADDING_X, UITheme.Spacing.ICON_BUTTON_PADDING_Y);
                try {
                    // ========== 播放控制（Facade 架构）==========
                    if (ImGui.button(Icons.SKIP_BACK, 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        if (commands != null && commands.playback() != null) {
                            commands.playback().goToStart();
                        } else {
                            model.jumpToStart();
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("跳到时间线开头 (Home)");
                    }
                    ImGui.sameLine();
                    String playPauseKey = model.isPlaying()
                            ? DirectorLang.Menu.PLAYBACK_PAUSE
                            : DirectorLang.Menu.PLAYBACK_PLAY;
                    String playPauseIcon = model.isPlaying() ? Icons.PAUSE : Icons.PLAY;
                    if (ImGui.button(btnLabel(playPauseIcon, playPauseKey), 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        if (commands != null && commands.playback() != null) {
                            commands.playback().togglePlayPause();
                        } else {
                            model.togglePlay();
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip(tr(playPauseKey) + " (Space)");
                    }
                    ImGui.sameLine();
                    if (ImGui.button(Icons.SKIP_FORWARD, 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        if (commands != null && commands.playback() != null) {
                            commands.playback().goToEnd();
                        } else {
                            model.jumpToEnd();
                        }
                    }
                    if (ImGui.isItemHovered()) {
                        ImGui.setTooltip("跳到时间线结尾 (End)");
                    }
                } finally {
                    ImGui.popStyleVar();
                }

                ImGui.sameLine();
                // 轨迹显示开关（状态以 CameraPathRenderer 为准，便于摄像机路径工具自动同步）
                boolean pathEnabled = CameraPathRenderer.getInstance().isEnabled();
                if (ImGui.checkbox(btnLabel(Icons.CAMERA, DirectorLang.Timeline.CAMERA_PATH), pathEnabled)) {
                    CameraPathRenderer.getInstance().setEnabled(!pathEnabled);
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr(DirectorLang.Timeline.CAMERA_PATH_TOOLTIP));
                }

                ImGui.sameLine();
                // 成片预览模式切换（A.2.3：与视频导出完全一致的确定性镜头覆盖预览，不产生工程 Dirty）
                var camCtrl = com.director.timeline.playback.camera.TimelineCameraController.getInstance();
                boolean programPreview = camCtrl.isProgramPreviewMode();
                boolean previewUnavailable = programPreview && camCtrl.isProgramPreviewUnavailable();
                if (programPreview) {
                    float[] activeCol = previewUnavailable
                            ? UITheme.toFloatArrayPublic(UITheme.DarkTheme.TEXT_WARNING)
                            : UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                    ImGui.pushStyleColor(ImGuiCol.Button, activeCol[0], activeCol[1], activeCol[2], 0.85f);
                    ImGui.pushStyleColor(ImGuiCol.ButtonHovered, activeCol[0], activeCol[1], activeCol[2], 1.0f);
                }
                try {
                    String modeLabel = Icons.PREVIEW + " " + tr(programPreview
                            ? "gui.director.timeline.camera_mode.program_preview"
                            : "gui.director.timeline.camera_mode.free_edit") + "##cameraWorkModeBtn";
                    if (ImGui.button(modeLabel, 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        camCtrl.toggleProgramPreviewMode();
                    }
                } finally {
                    if (programPreview) {
                        ImGui.popStyleColor(2);
                    }
                }
                if (ImGui.isItemHovered()) {
                    String tip = tr(programPreview
                            ? "gui.director.timeline.camera_mode.program_preview_tooltip"
                            : "gui.director.timeline.camera_mode.free_edit_tooltip");
                    if (previewUnavailable) {
                        tip += "\n" + tr("gui.director.timeline.camera_mode.program_preview_unavailable");
                    }
                    ImGui.setTooltip(tip);
                }

                // Phase 2.9-C.3: 构图辅助线快速切换（编辑器显示偏好，不产生工程 Dirty，绝不进入导出视频）
                ImGui.sameLine();
                var guideMode = com.director.client.renderer.CameraHudOverlayRenderer.getCompositionGuideMode();
                boolean guideActive = guideMode != com.director.client.renderer.CameraHudOverlayRenderer.CompositionGuideMode.OFF;
                if (guideActive) {
                    float[] guideCol = UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                    ImGui.pushStyleColor(ImGuiCol.Button, guideCol[0], guideCol[1], guideCol[2], 0.80f);
                    ImGui.pushStyleColor(ImGuiCol.ButtonHovered, guideCol[0], guideCol[1], guideCol[2], 1.0f);
                }
                try {
                    String guideKey = switch (guideMode) {
                        case OFF -> "gui.director.timeline.composition_guide.off";
                        case RULE_OF_THIRDS -> "gui.director.timeline.composition_guide.thirds";
                        case CENTER_LINES -> "gui.director.timeline.composition_guide.center";
                        case SAFE_FRAME -> "gui.director.timeline.composition_guide.safe";
                    };
                    if (ImGui.button(tr(guideKey) + "##compositionGuideBtn", 0, UITheme.Spacing.BUTTON_HEIGHT)) {
                        com.director.client.renderer.CameraHudOverlayRenderer.cycleCompositionGuideMode();
                    }
                } finally {
                    if (guideActive) {
                        ImGui.popStyleColor(2);
                    }
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr("gui.director.timeline.composition_guide.tooltip"));
                }

                ImGui.sameLine();
                ImGui.alignTextToFramePadding();
                ImGui.text(tr(DirectorLang.Timeline.TIME_LABEL));

                // ========== 当前时间显示 (只读) ==========
                ImGui.sameLine();
                ImGui.alignTextToFramePadding();
                ImGui.textUnformatted(TimelineTimecode.format(model.getCurrentTime()));
                ImGui.sameLine();
                ImGui.text("/");

                // ========== 总时长输入（可编辑）==========
                ImGui.sameLine();
                tempDuration[0] = model.getDuration();

                ImGui.pushItemWidth(timecodeFieldWidth(MAX_DURATION));
                ImGui.pushStyleColor(ImGuiCol.FrameBg, 0.15f, 0.25f, 0.45f, 0.8f);
                ImGui.pushStyleColor(ImGuiCol.FrameBgHovered, 0.2f, 0.35f, 0.6f, 0.9f);
                ImGui.pushStyleColor(ImGuiCol.FrameBgActive, 0.25f, 0.4f, 0.7f, 1.0f);
                try {
                    if (durationField.drag("##duration", tempDuration, DURATION_DRAG_STEP, MIN_DURATION, MAX_DURATION)) {
                        float newDuration = Math.max(MIN_DURATION, Math.min(MAX_DURATION, tempDuration[0]));
                        model.setDuration(newDuration);
                    }
                } finally {
                    ImGui.popStyleColor(3);
                    ImGui.popItemWidth();
                }

                durationField.showTooltip(tr(DirectorLang.Timeline.DURATION_TOOLTIP_TITLE) + "\n"
                        + tr(DirectorLang.Timeline.DURATION_TOOLTIP_HINT), MIN_DURATION, MAX_DURATION);

                // ========== 精确时间输入 (跳转) ==========
                renderSeparator();
                ImGui.alignTextToFramePadding();
                ImGui.text(tr(DirectorLang.Timeline.JUMP_LABEL));

                ImGui.sameLine();
                tempCurrentTime[0] = model.getCurrentTime();

                ImGui.pushItemWidth(timecodeFieldWidth(model.getDuration()));
                try {
                    if (jumpField.drag("##currentTime", tempCurrentTime, TIME_JUMP_DRAG_STEP, 0, model.getDuration())) {
                        seekToTime(tempCurrentTime[0]);
                    }
                } finally {
                    ImGui.popItemWidth();
                }
                jumpField.showTooltip(tr(DirectorLang.Timeline.TIMECODE_EDIT_HINT), 0f, model.getDuration());

        ImGui.sameLine();

        // ========== 吸附控制 ==========
        boolean snapEnabled = model.isSnappingEnabled();
        if (ImGui.checkbox(tr(DirectorLang.Timeline.SNAP), snapEnabled)) {
            model.setSnappingEnabled(!snapEnabled);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(tr(DirectorLang.Timeline.SNAP_TOOLTIP));
        }
        ImGui.sameLine();
        if (ImGui.button(Icons.CHEVRON_DOWN + "##snapTargets", UITheme.Spacing.BUTTON_HEIGHT, UITheme.Spacing.BUTTON_HEIGHT)) {
            ImGui.openPopup("##directorSnapTargets");
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(tr(DirectorLang.SystemDialog.TimelineSettings.SNAP_GROUP));
        }
        renderSnapTargetsPopup();
        ImGui.sameLine();
        boolean follow = callbacks.isPlayheadFollowEnabled();
        if (ImGui.checkbox(tr(DirectorLang.Timeline.FOLLOW_PLAYHEAD), follow)) {
            callbacks.onPlayheadFollowToggled();
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(tr(DirectorLang.Timeline.FOLLOW_PLAYHEAD_TOOLTIP));
        }
        ImGui.sameLine();
        
        ImGui.alignTextToFramePadding();
        ImGui.text(tr(DirectorLang.Timeline.ZOOM_LABEL));

        ImGui.sameLine();
        // ========== 适应视图按钮 ==========
        if (ImGui.button(tr(DirectorLang.Timeline.FIT_VIEW), 0, UITheme.Spacing.BUTTON_HEIGHT)) {
            callbacks.onFitToViewClicked();
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(Icons.FIT_SCREEN + " " + tr(DirectorLang.Timeline.FIT_VIEW_TOOLTIP));
        }

        ImGui.sameLine();

        // ========== 缩放滑块（数值显示在滑条上） ==========
        tempPps[0] = viewportState.getPixelsPerSecond();
        
        // 计算剩余空间
        float availWidth = ImGui.getContentRegionAvailX();
        
                float zoomMinW = UITheme.scaled(ZOOM_SLIDER_MIN_WIDTH);
                float zoomMaxW = UITheme.scaled(ZOOM_SLIDER_MAX_WIDTH);
                float zoomSliderWidth = Math.min(Math.max(zoomMinW, availWidth * ZOOM_SLIDER_RATIO), zoomMaxW);

                if (availWidth > UITheme.scaled(MIN_AVAILABLE_WIDTH)) {
                    ImGui.pushItemWidth(zoomSliderWidth);
                    try {
                        if (ImGui.sliderFloat("##zoom", tempPps, viewportState.getMinPixelsPerSecond(), viewportState.getMaxPixelsPerSecond(), "%.1f")) {
                            viewportState.setPixelsPerSecond(tempPps[0]);
                        }
                    } finally {
                        ImGui.popItemWidth();
                    }
                }

                renderSeparator();

                // ========== 时间定位滑块 (Scrubber) ==========
                float remainingForScrubber = ImGui.getContentRegionAvailX();
                String speedLabelText = tr(DirectorLang.Timeline.SPEED_LABEL);
                float speedComboWidth = UITheme.scaled(72f);
                float speedSectionWidth = ImGui.calcTextSize(speedLabelText).x + speedComboWidth + UITheme.scaled(28f);
                float remainingForScrubberAfterReserve = Math.max(0f, remainingForScrubber - speedSectionWidth);

                if (remainingForScrubberAfterReserve > UITheme.scaled(SCRUBBER_MIN_REMAINING_WIDTH)) {
                    ImGui.alignTextToFramePadding();
                    ImGui.textDisabled(tr(DirectorLang.Timeline.SCRUB_LABEL));
                    ImGui.sameLine();

                    float duration = model.getDuration();
                    tempCurrentTime[0] = Math.max(0f, Math.min(duration, model.getCurrentTime()));

                    float scrubberWidth = Math.min(
                            remainingForScrubberAfterReserve - UITheme.scaled(SCRUBBER_RIGHT_MARGIN),
                            UITheme.scaled(SCRUBBER_MAX_WIDTH)
                    );

                    ImGui.pushItemWidth(scrubberWidth);
                    try {
                        if (scrubField.slider("##timePosition", tempCurrentTime, 0f, duration)) {
                            seekToTime(tempCurrentTime[0]);
                        }
                        scrubField.showTooltip(tr(DirectorLang.Timeline.SCRUB_TOOLTIP) + "\n"
                                + tr(DirectorLang.Timeline.TIMECODE_EDIT_HINT), 0f, duration);
                    } finally {
                        ImGui.popItemWidth();
                    }
                    renderSeparator();
                }

                // ===== 播放速度预设（最右侧，支持非预设自定义倍速准确显示）=====
                ImGui.alignTextToFramePadding();
                ImGui.textDisabled(speedLabelText);
                ImGui.sameLine();

                float currentSpeed = model.getPlaybackSpeed();
                String speedPreview = formatSpeedPreview(currentSpeed);
                ImGui.pushItemWidth(speedComboWidth);
                try {
                    if (ImGui.beginCombo("##playSpeedPreset", speedPreview)) {
                        try {
                            for (int i = 0; i < SPEED_LABELS.length; i++) {
                                boolean selected = Math.abs(currentSpeed - SPEED_VALUES[i]) < 0.001f;
                                if (ImGui.selectable(SPEED_LABELS[i], selected)) {
                                    float newSpeed = SPEED_VALUES[i];
                                    if (commands != null && commands.playback() != null) {
                                        commands.playback().setPlaybackSpeed(newSpeed);
                                    } else {
                                        model.setPlaybackSpeed(newSpeed);
                                    }
                                }
                                if (selected) {
                                    ImGui.setItemDefaultFocus();
                                }
                            }
                        } finally {
                            ImGui.endCombo();
                        }
                    }
                } finally {
                    ImGui.popItemWidth();
                }
                if (ImGui.isItemHovered()) {
                    ImGui.setTooltip(tr(DirectorLang.Timeline.SPEED_TOOLTIP));
                }
            } finally {
                ImGui.popStyleVar(2);
            }
        } finally {
            ImGui.endDisabled();
        }
    }

    private static String formatSpeedPreview(float speed) {
        for (int i = 0; i < SPEED_VALUES.length; i++) {
            if (Math.abs(speed - SPEED_VALUES[i]) < 0.001f) {
                return SPEED_LABELS[i];
            }
        }
        return String.format(Locale.ROOT, "%.2gx", speed);
    }

    private void seekToTime(float time) {
        float clamped = Math.max(0f, Math.min(model.getDuration(), time));
        if (commands != null && commands.playback() != null) {
            commands.playback().seek(clamped);
        } else {
            model.setCurrentTime(clamped);
            com.director.timeline.playback.block.TimelineClipBlockController.getInstance().update();
        }
        ensurePlayheadVisible();
    }
    
    /**
     * 设置命令门面（供依赖注入使用）
     */
    public void setCommands(com.director.ui.commands.UICommandFacade commands) {
        this.commands = commands;
    }

    static void pushControlBarStyle() {
        ImGui.pushStyleVar(ImGuiStyleVar.ItemSpacing, UITheme.Spacing.ELEMENT_SPACING, UITheme.Spacing.ELEMENT_SPACING);
        float paddingY = Math.max(0f, (UITheme.Spacing.BUTTON_HEIGHT - ImGui.getFontSize()) / 2f);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, UITheme.Spacing.BUTTON_PADDING_X, paddingY);
    }

    private static float timecodeFieldWidth(float maxTime) {
        return Math.max(UITheme.Spacing.INPUT_WIDTH_MEDIUM,
                ImGui.calcTextSize(TimelineTimecode.format(maxTime)).x
                        + ImGui.getStyle().getFramePadding().x * 2f);
    }

    private boolean canDeleteSelection() {
        // 工具栏删除应支持：片段、关键帧、自动化关键帧等
        if (model == null) return false;
        if (model.getSelectedCount() <= 0) return false;

        for (Object it : model.getSelectedItems()) {
            switch (it) {
                case com.director.timeline.model.TimelineClip ignored -> {
                    return true;
                }
                case com.director.timeline.model.clip.ClipKeyframe ignored -> {
                    return true;
                }
                case com.director.timeline.model.TimelineSelectable selectable -> {
                    // 与 TimelinePanel.deleteSelectedClip 行为保持一致：AudioEvent 默认不走工具栏批量删除
                    if (!(selectable instanceof com.director.timeline.model.audio.AudioEvent)) {
                        return true;
                    }
                }
                case null, default -> {
                }
            }
        }
        return false;
    }
    
    /**
     * 辅助方法：统一的分隔符样式
     * 
     * <p>封装了分隔符的渲染逻辑，使主逻辑更易读。
     */
    private void renderSnapTargetsPopup() {
        if (!ImGui.beginPopup("##directorSnapTargets")) return;
        try {
            if (!model.isSnappingEnabled()) {
                InlineNotice.draw(InlineNotice.Level.INFO, "当前吸附总开关已关闭，开启后以下规则生效");
                ImGui.spacing();
            }
            var settings = model.getSnapSettings();
            boolean gridEnabled = settings.isSnapToGrid();
            if (ImGui.checkbox(tr(DirectorLang.SystemDialog.TimelineSettings.SNAP_TO_GRID), gridEnabled)) {
                gridEnabled = !gridEnabled;
                settings.setSnapToGrid(gridEnabled);
            }
            ImGui.beginDisabled(!gridEnabled);
            try {
                tempSnapFloat[0] = settings.getGridInterval();
                if (ImGui.dragFloat(tr(DirectorLang.SystemDialog.TimelineSettings.GRID_INTERVAL), tempSnapFloat, 0.01f, 0.001f, 10f, "%.3f")) {
                    settings.setGridInterval(tempSnapFloat[0]);
                }
            } finally {
                ImGui.endDisabled();
            }
            boolean edgesEnabled = settings.isSnapToClipEdges();
            if (ImGui.checkbox(tr(DirectorLang.SystemDialog.TimelineSettings.SNAP_TO_CLIP_EDGES), edgesEnabled)) {
                settings.setSnapToClipEdges(!edgesEnabled);
            }
            boolean keysEnabled = settings.isSnapToKeyframes();
            if (ImGui.checkbox(tr(DirectorLang.SystemDialog.TimelineSettings.SNAP_TO_KEYFRAMES), keysEnabled)) {
                settings.setSnapToKeyframes(!keysEnabled);
            }
            tempSnapFloat[0] = settings.getPixelThreshold();
            if (ImGui.dragFloat(tr(DirectorLang.SystemDialog.TimelineSettings.PIXEL_THRESHOLD), tempSnapFloat, 1f, 1f, 50f, "%.0f")) {
                settings.setPixelThreshold(tempSnapFloat[0]);
            }
        } finally {
            ImGui.endPopup();
        }
    }

    private void renderToolToggle(String label, boolean open, Runnable action) {
        if (open) {
            float[] color = UITheme.toFloatArrayPublic(UITheme.DarkTheme.BUTTON_ACTIVE);
            ImGui.pushStyleColor(ImGuiCol.Button, color[0], color[1], color[2], color[3]);
        }
        try {
            if (ImGui.button(label, 0, UITheme.Spacing.BUTTON_HEIGHT)) action.run();
        } finally {
            if (open) ImGui.popStyleColor();
        }
    }

    private void renderSeparator() {
        ImGui.sameLine();
        UITheme.spacingSmall();
        ImGui.sameLine();
    }
    
    /**
     * 确保播放头始终在可见区域内（修复版）
     * 
     * <p>修复说明：
     * 原代码使用了 getCursorScreenPosX，这是控制栏光标的位置（上方）。
     * 真正的时间线内容区域是基于 WindowPos + LeftLabelWidth 计算的。
     * 
     * <p>当用户在时间定位滑块上拖动时，自动调整视图使播放头可见。
     * 这与播放时的自动跟随行为一致，确保用户始终能看到播放头位置。
     */
    private void ensurePlayheadVisible() {
        if (navigationHandler == null) {
            return; // 如果没有导航处理器，无法执行自动跟随
        }
        
        // 1. 获取窗口在屏幕上的绝对位置
        float winScreenX = ImGui.getWindowPos().x;
        
        // 2. 获取左侧轨道头部的宽度 (这是固定的布局偏移)
        float leftLabelWidth = TimelineRenderer.getLeftLabelWidth();
        
        // 3. 计算时间线内容区域的屏幕 X 起点
        float contentX = winScreenX + leftLabelWidth;
        
        // 4. 计算内容区域的可用宽度
        // 注意：在 ControlBar 渲染结束时调用此方法，getContentRegionAvailX 可能不准确，
        // 因为我们在同一行。更稳健的方法是使用 WindowWidth - LabelWidth。
        float winW = ImGui.getWindowWidth();
        float contentW = winW - leftLabelWidth - UITheme.scaled(SCROLLBAR_WIDTH_ESTIMATE);
        
        if (contentW <= 0) {
            return;
        }
        
        // 5. 调用导航处理器进行滚动
        navigationHandler.ensurePlayheadVisible(contentX, contentW, UITheme.scaled(PLAYHEAD_AUTO_FOLLOW_MARGIN));
    }
}