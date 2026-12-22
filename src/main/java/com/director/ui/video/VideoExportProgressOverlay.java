package com.director.ui.video;

import com.director.i18n.DirectorI18n;
import com.director.ui.feedback.InlineNotice;
import com.director.ui.theme.UITheme;
import com.director.ui.DirectorUIManager;
import com.director.ui.theme.Icons;
import imgui.ImGui;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;

/**
 * 🎥 VideoExportProgressOverlay - 视频导出进度浮层
 *
 * <p>设计为全局 Overlay：不依赖 DockSpace，随 UIManager 每帧渲染。</p>
 */
public final class VideoExportProgressOverlay {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(VideoExportProgressOverlay.class);

    private volatile boolean visible = false;
    private volatile float progress = 0f; // 0~1
    private volatile String message = DirectorI18n.translate("gui.director.video_export.progress.preparing");
    private enum Status { RUNNING, CANCELING, SUCCEEDED, FAILED, CANCELED }
    private volatile Status status = Status.RUNNING;
    private volatile long startedAt;
    private volatile long elapsedAtFinish;
    private volatile String completedOutput;

    public boolean isVisible() {
        return visible;
    }

    public synchronized void show() {
        visible = true;
        progress = 0f;
        message = DirectorI18n.translate("gui.director.video_export.progress.preparing");
        startedAt = System.nanoTime();
        elapsedAtFinish = 0;
        completedOutput = null;
        status = Status.RUNNING;
    }

    public void hide() {
        visible = false;
    }

    public synchronized void setProgress(float p, String msg) {
        if (status != Status.RUNNING) return;
        progress = Math.clamp(p, 0f, 1f);
        message = (msg != null) ? msg : "";
    }

    public void rememberCompletedOutput(String path) {
        completedOutput = path;
    }

    public synchronized void setFinished(boolean success, String msg) {
        elapsedAtFinish = System.nanoTime() - startedAt;
        if (msg != null) {
            this.message = msg;
        }
        if (success) this.progress = 1f;
        status = success ? Status.SUCCEEDED : Status.FAILED;
    }

    public synchronized void setCanceled(String message) {
        this.message = message == null ? DirectorI18n.translate("gui.director.video_export.progress.canceled") : message;
        elapsedAtFinish = System.nanoTime() - startedAt;
        status = Status.CANCELED;
    }

    private synchronized boolean beginCancel() {
        if (status != Status.RUNNING) return false;
        message = DirectorI18n.translate("gui.director.video_export.progress.cleanup");
        status = Status.CANCELING;
        return true;
    }

    public void render(DirectorUIManager uiManager) {
        if (!visible) {
            return;
        }

        var viewport = ImGui.getMainViewport();
        // 左上角轻量提示窗（高 DPI 自适应缩放）
        ImGui.setNextWindowPos(
                viewport.getWorkPosX() + UITheme.scaled(16f),
                viewport.getWorkPosY() + UITheme.scaled(48f),
                ImGuiCond.Always);
        ImGui.setNextWindowSize(UITheme.scaled(420f), 0, ImGuiCond.Always);

        int flags = ImGuiWindowFlags.NoDecoration
                | ImGuiWindowFlags.NoSavedSettings
                | ImGuiWindowFlags.AlwaysAutoResize
                | ImGuiWindowFlags.NoFocusOnAppearing;

        Status current = status;
        boolean finished = current == Status.SUCCEEDED || current == Status.FAILED || current == Status.CANCELED;
        if (ImGui.begin(Icons.VIDEO + " " + DirectorI18n.translate("gui.director.video_export.progress.title") + "###VideoExportProgressOverlay", flags)) {
            if (!finished) {
                ImGui.textWrapped(DirectorI18n.translate("gui.director.video_export.editing_paused"));
                ImGui.text(DirectorI18n.translate("gui.director.video_export.progress.rendering"));
                ImGui.progressBar(progress, -1, 0, String.format("%.0f%%", progress * 100f));
            } else {
                if (current == Status.SUCCEEDED) {
                    UITheme.colored(UITheme.Semantic.SUCCESS, Icons.CHECK + " " + DirectorI18n.translate("gui.director.video_export.progress.status_done"));
                } else if (current == Status.CANCELED) {
                    InlineNotice.draw(InlineNotice.Level.WARNING, DirectorI18n.translate("gui.director.video_export.progress.status_canceled"));
                } else {
                    UITheme.colored(UITheme.Semantic.DANGER, Icons.ERROR + " " + DirectorI18n.translate("gui.director.video_export.progress.status_failed"));
                }
            }
            if (message != null && !message.isBlank()) {
                ImGui.textWrapped(message);
            }
            long elapsed = finished ? elapsedAtFinish : System.nanoTime() - startedAt;
            ImGui.textDisabled(DirectorI18n.translate("gui.director.video_export.progress.elapsed",
                    java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(Math.max(0, elapsed))));
            if (!finished) {
                ImGui.textDisabled(DirectorI18n.translate("gui.director.video_export.progress.input_locked"));
            }

            float btnH = UITheme.Spacing.BUTTON_HEIGHT;
            if (!finished) {
                ImGui.beginDisabled(current == Status.CANCELING);
                if (ImGui.button(current == Status.CANCELING
                        ? DirectorI18n.translate("gui.director.video_export.progress.canceling")
                        : Icons.CLOSE + " " + DirectorI18n.translate("gui.director.video_export.progress.cancel"),
                        0f, btnH)) {
                    if (uiManager != null && beginCancel()) uiManager.requestCancelVideoExport();
                }
                ImGui.endDisabled();
            } else {
                if (current == Status.SUCCEEDED && completedOutput != null && !completedOutput.isBlank()) {
                    if (ImGui.button(DirectorI18n.translate("gui.director.video_export.open_folder"), 0f, btnH)) {
                        openContainingFolder(completedOutput);
                    }
                    ImGui.sameLine();
                }
                if (ImGui.button(Icons.CLOSE + " " + DirectorI18n.translate("gui.director.video_export.progress.close"), 0f, btnH)) {
                    hide();
                }
            }
        }
        ImGui.end();
    }

    private static void openContainingFolder(String output) {
        String trimmed = output != null ? output.trim() : "";
        if (trimmed.isBlank()) {
            return;
        }
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                java.nio.file.Path raw = java.nio.file.Path.of(trimmed).toAbsolutePath().normalize();
                java.nio.file.Path targetFile = null;
                java.nio.file.Path targetDir = null;

                if (java.nio.file.Files.isDirectory(raw)) {
                    targetDir = raw;
                } else if (java.nio.file.Files.exists(raw)) {
                    targetFile = raw;
                    targetDir = raw.getParent();
                } else {
                    // PNG 序列导出时 outputPath 可能是带 .png 后缀的基名，实际输出为去后缀后的同名目录
                    String fileName = raw.getFileName() != null ? raw.getFileName().toString() : "";
                    if (fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".png") && raw.getParent() != null) {
                        java.nio.file.Path seqDir = raw.getParent().resolve(fileName.substring(0, fileName.length() - 4));
                        if (java.nio.file.Files.isDirectory(seqDir)) {
                            targetDir = seqDir;
                        }
                    }
                    if (targetDir == null) {
                        targetDir = raw.getParent();
                    }
                }

                if (targetDir == null && targetFile == null) {
                    LOGGER.warn("[VideoExport] 无法解析输出目录: {}", trimmed);
                    return;
                }

                String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
                if (os.contains("win")) {
                    if (targetFile != null) {
                        new ProcessBuilder("explorer.exe", "/select," + targetFile.toString()).start();
                    } else if (java.nio.file.Files.isDirectory(targetDir)) {
                        new ProcessBuilder("explorer.exe", targetDir.toString()).start();
                    } else {
                        LOGGER.warn("[VideoExport] 输出目录不存在: {}", targetDir);
                    }
                } else if (os.contains("mac")) {
                    if (targetFile != null) {
                        new ProcessBuilder("open", "-R", targetFile.toString()).start();
                    } else if (java.nio.file.Files.isDirectory(targetDir)) {
                        new ProcessBuilder("open", targetDir.toString()).start();
                    }
                } else {
                    java.nio.file.Path dir = targetDir != null ? targetDir : targetFile.getParent();
                    if (dir != null && java.nio.file.Files.isDirectory(dir)) {
                        new ProcessBuilder("xdg-open", dir.toString()).start();
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("[VideoExport] 打开输出文件夹失败: {}", trimmed, e);
            }
        });
    }
}


