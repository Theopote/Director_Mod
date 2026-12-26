package com.director.ui.panels;

import com.director.export.video.VideoExportManager;
import com.director.core.DirectorServices;
import com.director.core.container.visibility.ContainerVisibilityFeedback;
import com.director.core.container.ContainerStatusFeedback;
import com.director.persistence.PersistenceSaveStatus;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang.Status;
import com.director.ui.PanelId;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiStyleVar;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;

import com.director.ui.commands.UICommandFacade;
import com.director.ui.di.IPanelRegistry;
import com.director.ui.aware.ICommandsAware;
import com.director.ui.aware.IPanelRegistryAware;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.core.container.ContainerManager;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * StatusBarPanel
 *
 * Facade read-only status display panel.
 * No commands, no side effects.
 */
public class StatusBarPanel extends AbstractPanel implements IPanelRegistryAware, ICommandsAware {
    private static final DateTimeFormatter SAVE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private UICommandFacade commands;
    private IPanelRegistry panelRegistry;

    // ==================== Meta ====================

    @Override
    public String getPanelName() {
        return "StatusBar";
    }

    @Override
    public String getWindowName() {
        return "##StatusBar";
    }

    @Override
    protected boolean shouldUseStandardWindow() {
        // 状态栏需要自己管理窗口（像 MenuBar 一样），以便在 begin() 之前设置位置和大小
        return false;
    }

    @Override
    public int getPriority() {
        return 101;
    }

    // ==================== Injection ====================

    @Override
    public void setCommands(UICommandFacade commands) {
        this.commands = commands;
    }

    @Override
    public boolean isHideableInView() {
        return true;
    }

    /**
     * 返回当前 DPI 下状态栏的实际高度（供 DockSpace 预留底部独立空间）。
     */
    public float getBarHeight() {
        return Math.max(UITheme.scaled(22.0f), ImGui.getTextLineHeight() + UITheme.scaled(6.0f));
    }

    @Override
    public void setPanelRegistry(IPanelRegistry registry) {
        this.panelRegistry = registry;
    }

    // ==================== Render ====================

    @Override
    protected void doRender() {
        renderStatusBar();
    }

    private void renderStatusBar() {
        float barHeight = getBarHeight();
        var viewport = ImGui.getMainViewport();

        // ⭐ 必须在 begin() 之前设置窗口位置、大小和所属视口（始终贴合主视口最底部）
        ImGui.setNextWindowPos(viewport.getWorkPosX(), viewport.getWorkPosY() + viewport.getWorkSizeY() - barHeight);
        ImGui.setNextWindowSize(viewport.getWorkSizeX(), barHeight);
        ImGui.setNextWindowViewport(viewport.getID());

        int flags =
                ImGuiWindowFlags.NoTitleBar |
                ImGuiWindowFlags.NoResize |
                ImGuiWindowFlags.NoMove |
                ImGuiWindowFlags.NoScrollbar |
                ImGuiWindowFlags.NoScrollWithMouse |
                ImGuiWindowFlags.NoCollapse |
                ImGuiWindowFlags.NoDocking |
                ImGuiWindowFlags.NoSavedSettings |
                ImGuiWindowFlags.NoFocusOnAppearing;

        // 应用扁平样式
        ImGui.pushStyleVar(ImGuiStyleVar.WindowPadding, 0.0f, 0.0f);
        ImGui.pushStyleVar(ImGuiStyleVar.WindowRounding, 0.0f);

        try {
            boolean visible = ImGui.begin(getWindowName(), flags);
            try {
                if (visible) {
                    renderContent(barHeight);
                }
            } finally {
                ImGui.end();
            }
        } finally {
            ImGui.popStyleVar(2);
        }
    }

    // ==================== Content ====================

    private void renderContent(float barHeight) {
        float y = Math.max(0f, (barHeight - ImGui.getTextLineHeight()) * 0.5f);
        float padding = ImGui.getStyle().getFramePadding().x;
        float gap = UITheme.Spacing.LARGE;
        float fps = ImGui.getIO().getFramerate();
        int displayedFps = Math.round(fps);
        String fpsText = formatFps(fps);
        int fpsColor = displayedFps >= 60 ? UITheme.Semantic.SUCCESS
                : displayedFps >= 30 ? UITheme.Semantic.WARNING : UITheme.Semantic.DANGER;
        float available = ImGui.getWindowWidth() - 2f * padding;
        float fpsWidth = ImGui.calcTextSize(fpsText).x;
        boolean compactLamps = lampRowWidth(false) + gap + fpsWidth > available;
        float lampWidth = lampRowWidth(compactLamps);
        boolean showFps = lampWidth + gap + fpsWidth <= available;
        float rightWidth = lampWidth + (showFps ? gap + fpsWidth : 0f);
        float rightX = Math.max(padding, ImGui.getWindowWidth() - padding - rightWidth);
        float leftLimit = rightX - gap;

        ImGui.setCursorPos(padding, y);
        renderLeftStatus(leftLimit);

        ImGui.setCursorPos(rightX, y);
        renderSaveLamps(compactLamps);
        if (showFps) {
            separator();
            UITheme.label(fpsText, fpsColor);
        }
    }

    private void renderLeftStatus(float limit) {
        var export = VideoExportManager.getInstance();
        if (export.isExporting()) {
            String message = export.getExportMessage();
            String label = DirectorI18n.translate(Status.EXPORTING, Math.round(export.getExportProgress() * 100f));
            if (message != null && !message.isBlank()) label = label + " · " + message;
            segment(limit, label, UITheme.Semantic.WARNING);
        }
        if (commands != null && commands.playback() != null) {
            var playback = commands.playback();
            boolean playing = playback.isPlaying();
            String icon = playing ? Icons.PLAY : Icons.PAUSE;
            segment(limit, icon + " " + DirectorI18n.translate(playing ? Status.PLAYING : Status.PAUSED),
                    playing ? UITheme.Semantic.SUCCESS : UITheme.DarkTheme.TEXT);

            segment(limit, formatTime(playback.getCurrentTime(), playback.getTotalDuration()), UITheme.DarkTheme.TEXT);

            if (playback.hasInPoint() || playback.hasOutPoint()) {
                segment(limit, formatRange(playback.getInPoint(), playback.getOutPoint()),
                        UITheme.Semantic.INFO);
            }
            float speed = playback.getPlaybackSpeed();
            if (Math.abs(speed - 1f) > 0.01f) {
                segment(limit, formatSpeed(speed), UITheme.DarkTheme.TEXT);
            }
            if (playback.isLooping()) {
                segment(limit, Icons.LOOP + " " + DirectorI18n.translate(Status.LOOP), UITheme.Semantic.INFO);
            }
        }

        // 5.5. F-UX-04 / F-UX-07: Active actor world tool & cancel hint (read-only)
        boolean isPlayingNow = commands != null && commands.playback() != null && commands.playback().isPlaying();
        var actorTool = com.director.ui.properties.actor.ActorWorldToolStatus
                .current(isPlayingNow, export.isExporting());
        if (actorTool.isActive()) {
            segment(limit, "[" + actorTool.label() + "] " + actorTool.hint(), UITheme.Semantic.INFO);
        }

        // 6. Container visibility batch operations
        if (ContainerVisibilityFeedback.hasMessage()) {
            String visibilityMessage = ContainerVisibilityFeedback.getStatusMessage();
            if (visibilityMessage != null && !visibilityMessage.isBlank()) {
                segment(limit, Icons.REFRESH + " " + visibilityMessage, UITheme.Semantic.WARNING);
            }
        }

        // 6.5. Container operational advisories
        if (ContainerStatusFeedback.hasMessage()) {
            String advisory = ContainerStatusFeedback.getMessage();
            if (advisory != null && !advisory.isBlank()) {
                segment(limit, Icons.WARNING + " " + advisory, UITheme.Semantic.WARNING);
            }
        }

        // 6.6. C.2-H: 轻量级工程交接恢复进度与降级重试入口（不新增复杂面板）
        var handoffSnap = com.director.persistence.ProjectWorldHandoffCoordinator.currentStatusSnapshot();
        if (handoffSnap.state() != com.director.persistence.ProjectWorldHandoffCoordinator.State.ACTIVE) {
            int color = UITheme.Semantic.WARNING;
            String label = switch (handoffSnap.state()) {
                case WORLD_RESTORE_DEGRADED -> Icons.WARNING + " 世界恢复失败: "
                        + (handoffSnap.failureReason() != null ? handoffSnap.failureReason() : "未知原因");
                case RECOVERY_PENDING -> Icons.WARNING + " 待恢复旧工程方块 (" + handoffSnap.remainingBlocks() + ")";
                case HANDOFF_DRAINING -> handoffSnap.awaitingChunkPersistence()
                        ? Icons.REFRESH + " 等待区块保存确认..."
                        : (handoffSnap.isWaitingForChunks()
                                ? Icons.REFRESH + " 等待区块加载 (" + handoffSnap.waitingForChunksBlocks() + ")"
                                : Icons.REFRESH + " 恢复旧工程方块 " + handoffSnap.completedBlocks() + "/" + handoffSnap.totalBlocks());
                default -> Icons.REFRESH + " 正在交接旧工程...";
            };
            segment(limit, label, color);
            if ((handoffSnap.state() == com.director.persistence.ProjectWorldHandoffCoordinator.State.WORLD_RESTORE_DEGRADED
                    || handoffSnap.state() == com.director.persistence.ProjectWorldHandoffCoordinator.State.RECOVERY_PENDING)
                    && ImGui.getCursorPosX() + 72.0f < limit) {
                ImGui.sameLine(0.0f, 6.0f);
                if (ImGui.smallButton("重试恢复##worldRestoreRetry")) {
                    com.director.persistence.ProjectWorldHandoffCoordinator.retryPendingOrDegradedRestore();
                }
            }
        }

        // 7. Panels（仅统计视图菜单中可显隐的工作面板，排除 MenuBar / StatusBar 等常驻系统栏）
        if (panelRegistry != null) {
            int total = 0;
            int visible = 0;
            for (IPanel p : panelRegistry.getAllPanels()) {
                if (!p.isHideableInView()) continue;
                total++;
                if (p.isVisible()) visible++;
            }
            segment(limit,
                    DirectorI18n.translate(Status.PANELS, visible, total),
                    UITheme.DarkTheme.TEXT_DISABLED
            );
        }

        // 8. Containers
        try {
            ContainerManager cm = DirectorServices.get().containers();
            if (cm.getContainerCount() > 0) {
                segment(limit,
                        DirectorI18n.translate(Status.CONTAINERS, cm.getContainerCount()),
                        UITheme.DarkTheme.TEXT_DISABLED
                );
            }
        } catch (Exception ignored) {}
    }

    private void segment(float limit, String text, int color) {
        if (text == null || text.isEmpty()) {
            return;
        }
        float remaining = limit - ImGui.getCursorPosX();
        if (remaining <= 0f) {
            return;
        }
        if (ImGui.calcTextSize(text).x <= remaining) {
            UITheme.label(text, color);
            separator();
            return;
        }
        float minTruncatedWidth = ImGui.calcTextSize("...").x + UITheme.scaled(24.0f);
        if (remaining >= minTruncatedWidth) {
            String truncated = truncateToWidth(text, remaining);
            if (!truncated.isEmpty()) {
                UITheme.label(truncated, color);
                if (ImGui.isItemHovered()) {
                    ImGui.beginTooltip();
                    ImGui.pushTextWrapPos(UITheme.scaled(360.0f));
                    ImGui.textUnformatted(text);
                    ImGui.popTextWrapPos();
                    ImGui.endTooltip();
                }
                separator();
            }
        }
    }

    private static String truncateToWidth(String text, float maxWidth) {
        String ellipsis = "...";
        float ellipsisWidth = ImGui.calcTextSize(ellipsis).x;
        if (maxWidth <= ellipsisWidth) {
            return "";
        }
        int len = text.length();
        int low = 0;
        int high = len;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            int safeMid = mid;
            if (safeMid < len && Character.isLowSurrogate(text.charAt(safeMid))) {
                safeMid--;
            }
            String candidate = text.substring(0, safeMid) + ellipsis;
            if (ImGui.calcTextSize(candidate).x <= maxWidth) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        int end = low;
        if (end < len && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        if (end <= 0) {
            return "";
        }
        return text.substring(0, end).stripTrailing() + ellipsis;
    }

    // ==================== Helpers ====================

    static String formatFps(float value) {
        return DirectorI18n.translate(Status.FPS, Math.round(value));
    }

    static String formatTime(float current, float total) {
        return DirectorI18n.translate(Status.TIME_PRECISE, formatDecimal(current), formatDecimal(total));
    }

    static String formatRange(float start, float end) {
        return DirectorI18n.translate(Status.RANGE, formatDecimal(start), formatDecimal(end));
    }

    static String formatSpeed(float speed) {
        return DirectorI18n.translate(Status.SPEED, formatDecimal(speed));
    }

    private static String formatDecimal(float value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    private float lampRowWidth(boolean compact) {
        float padX = UITheme.scaled(2.0f);
        float width = 0f;
        PersistenceSaveStatus.Domain[] domains = PersistenceSaveStatus.Domain.values();
        for (int index = 0; index < domains.length; index++) {
            if (index > 0) width += UITheme.Spacing.SMALL;
            boolean failed = PersistenceSaveStatus.hasFailure(domains[index]);
            width += ImGui.calcTextSize(lampLabel(domains[index], compact, failed)).x + 2f * padX;
        }
        return width;
    }

    private void renderSaveLamps(boolean compact) {
        PersistenceSaveStatus.Domain[] domains = PersistenceSaveStatus.Domain.values();
        for (int index = 0; index < domains.length; index++) {
            if (index > 0) ImGui.sameLine(0, UITheme.Spacing.SMALL);
            renderSaveLamp(domains[index], compact);
        }
    }

    private void renderSaveLamp(PersistenceSaveStatus.Domain domain, boolean compact) {
        boolean failed = PersistenceSaveStatus.hasFailure(domain);
        String label = lampLabel(domain, compact, failed);
        String popup = "##saveLamp" + domain.name();
        float padX = UITheme.scaled(2.0f);
        int semantic = failed ? UITheme.Semantic.DANGER : UITheme.Semantic.SUCCESS;
        float[] color = UITheme.toFloatArrayPublic(semantic);
        ImGui.pushStyleColor(ImGuiCol.Text, color[0], color[1], color[2], color[3]);
        ImGui.pushStyleColor(ImGuiCol.Button, 0);
        ImGui.pushStyleVar(ImGuiStyleVar.FramePadding, padX, 0f);
        boolean clicked;
        try {
            clicked = ImGui.smallButton(label + "###saveLamp" + domain.name());
        } finally {
            ImGui.popStyleVar();
            ImGui.popStyleColor(2);
        }
        if (ImGui.isItemHovered()) {
            ImGui.setTooltip(DirectorI18n.translate(failed ? Status.SAVE_FAILED : Status.SAVE_OK)
                    + " · " + DirectorI18n.translate(domainKey(domain)));
        }
        if (clicked) ImGui.openPopup(popup);
        if (ImGui.beginPopup(popup)) {
            try {
                renderSavePopup(domain);
            } finally {
                ImGui.endPopup();
            }
        }
    }

    private void renderSavePopup(PersistenceSaveStatus.Domain domain) {
        float wrapWidth = UITheme.scaled(360.0f);
        ImGui.pushTextWrapPos(ImGui.getCursorPosX() + wrapWidth);
        try {
            ImGui.textUnformatted(DirectorI18n.translate(domainKey(domain)));
            var failures = PersistenceSaveStatus.failures(domain);
            boolean hasFailures = !failures.isEmpty();
            if (!hasFailures) {
                ImGui.textDisabled(DirectorI18n.translate(Status.SAVE_OK));
            } else if (failures.size() == 1) {
                var failure = failures.get(0);
                ImGui.separator();
                ImGui.textUnformatted(DirectorI18n.translate(sourceKey(failure.source())));
                String detail = shownDetail(failure.detail());
                if (!detail.isBlank()) ImGui.textWrapped(detail);
                if (failure.path() != null) {
                    ImGui.textWrapped(DirectorI18n.translate(Status.SAVE_PATH, failure.path()));
                }
            } else {
                float listHeight = Math.min(UITheme.scaled(200.0f), failures.size() * UITheme.scaled(72.0f));
                if (ImGui.beginChild("##saveFailures_" + domain.name(), wrapWidth, listHeight, true)) {
                    for (int i = 0; i < failures.size(); i++) {
                        var failure = failures.get(i);
                        if (i > 0) ImGui.separator();
                        ImGui.textUnformatted(DirectorI18n.translate(sourceKey(failure.source())));
                        String detail = shownDetail(failure.detail());
                        if (!detail.isBlank()) ImGui.textWrapped(detail);
                        if (failure.path() != null) {
                            ImGui.textWrapped(DirectorI18n.translate(Status.SAVE_PATH, failure.path()));
                        }
                    }
                }
                ImGui.endChild();
            }
            ImGui.spacing();
            var lastSuccess = PersistenceSaveStatus.lastSuccess(domain);
            ImGui.textDisabled(lastSuccess == null
                    ? DirectorI18n.translate(Status.SAVE_NEVER)
                    : DirectorI18n.translate(Status.SAVE_LAST_SUCCESS,
                            SAVE_TIME.format(lastSuccess.atZone(ZoneId.systemDefault()))));
            ImGui.spacing();
            boolean canOpenPanel = commands != null && commands.view() != null;
            if (hasFailures && ImGui.button(DirectorI18n.translate(Status.SAVE_DISMISS), 0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                PersistenceSaveStatus.dismiss(domain);
            }
            if (hasFailures && canOpenPanel) {
                ImGui.sameLine();
            }
            if (canOpenPanel && ImGui.button(DirectorI18n.translate(Status.SAVE_OPEN_PANEL), 0f, UITheme.Spacing.BUTTON_HEIGHT)) {
                commands.view().showPanel(panelFor(domain));
                ImGui.closeCurrentPopup();
            }
            if (hasFailures) {
                ImGui.textDisabled(DirectorI18n.translate(Status.SAVE_FAILED_HINT));
            }
        } finally {
            ImGui.popTextWrapPos();
        }
    }

    private static String lampLabel(PersistenceSaveStatus.Domain domain, boolean compact, boolean failed) {
        String icon = failed ? Icons.ERROR : Icons.CHECK_CIRCLE;
        return compact ? icon : icon + " " + DirectorI18n.translate(domainKey(domain));
    }

    private static String domainKey(PersistenceSaveStatus.Domain domain) {
        return switch (domain) {
            case TIMELINE -> Status.SAVE_LAMP_TIMELINE;
            case ACTOR -> Status.SAVE_LAMP_ACTOR;
            case CONTAINER -> Status.SAVE_LAMP_CONTAINER;
            case ANIMATION -> Status.SAVE_LAMP_ANIMATION;
        };
    }

    private static String sourceKey(String source) {
        return switch (source) {
            case PersistenceSaveStatus.SOURCE_TIMELINE -> Status.SAVE_SOURCE_TIMELINE;
            case PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY -> Status.SAVE_SOURCE_ACTOR_REGISTRY;
            case PersistenceSaveStatus.SOURCE_ACTOR_PATHS -> Status.SAVE_SOURCE_ACTOR_PATHS;
            case PersistenceSaveStatus.SOURCE_CONTAINER -> Status.SAVE_SOURCE_CONTAINER;
            case PersistenceSaveStatus.SOURCE_ANIMATION -> Status.SAVE_SOURCE_ANIMATION;
            case PersistenceSaveStatus.SOURCE_RIG -> Status.SAVE_SOURCE_RIG;
            case PersistenceSaveStatus.SOURCE_MODEL -> Status.SAVE_SOURCE_MODEL;
            default -> Status.SAVE_FAILED;
        };
    }

    private static String shownDetail(String detail) {
        if (detail == null || detail.isBlank()) return "";
        return detail.startsWith("gui.") ? DirectorI18n.translate(detail) : detail;
    }

    private static String panelFor(PersistenceSaveStatus.Domain domain) {
        return switch (domain) {
            case TIMELINE -> PanelId.TIMELINE;
            case CONTAINER -> PanelId.CONTAINER;
            case ACTOR, ANIMATION -> PanelId.ACTORS;
        };
    }

    private void separator() {
        ImGui.sameLine(0, UITheme.Spacing.LARGE);
    }
}
