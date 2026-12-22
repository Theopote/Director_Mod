package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.ContainerStatusFeedback;
import com.director.core.container.persistence.ContainerPersistence;
import com.director.export.video.VideoExportManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.ui.DirectorScreen;
import com.director.ui.commands.ProjectCommands;
import com.director.ui.dialogs.DialogManager;
import com.director.timeline.model.TimelineModel;
import com.director.util.WorldIdentifier;
import net.minecraft.client.MinecraftClient;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ProjectCommandsImpl implements ProjectCommands {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectCommandsImpl.class);
    private static final AtomicBoolean FILE_DIALOG_OPEN = new AtomicBoolean(false);

    private final TimelineModel timelineModel;
    private final DialogManager dialogManager;
    private final Runnable exportVideoAction;

    /** Captured when the recovered-save dialog opens; stale if project identity changes. */
    private PendingRecoveredSave pendingRecoveredSave;

    public ProjectCommandsImpl(TimelineModel timelineModel, DialogManager dialogManager, Runnable exportVideoAction) {
        this.timelineModel = timelineModel;
        this.dialogManager = dialogManager;
        this.exportVideoAction = exportVideoAction;
        if (dialogManager != null) {
            dialogManager.setRecoveredSaveConfirmCallback(this::saveAfterRecoveredOverwriteConfirmed);
            dialogManager.setRecoveredSaveCancelCallback(this::cancelPendingRecoveredSave);
        }
    }

    @Override
    public void newProject() {
        cancelPendingRecoveredSave();
        dialogManager.showNewAnimationConfirm();
    }

    @Override
    public void reloadCurrentWorld() {
        cancelPendingRecoveredSave();
        if (timelineModel != null) {
            try {
                timelineModel.reload();
                ContainerStatusFeedback.show("已重新加载当前世界项目");
                LOGGER.info("[Project] 项目已重新加载");
            } catch (Exception e) {
                ContainerStatusFeedback.show("重新加载失败：" + e.getMessage());
                LOGGER.error("[Project] 重新加载项目失败: {}", e.getMessage(), e);
            }
        } else {
            LOGGER.warn("[Project] TimelineModel 不可用，无法重新加载项目");
        }
    }

    @Override
    public void openProject() {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法打开项目");
            return;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法打开项目");
            return;
        }
        if (!FILE_DIALOG_OPEN.compareAndSet(false, true)) {
            return;
        }
        String defaultDir = resolveDefaultProjectDir(false);
        Thread picker = new Thread(() -> {
            String chosen = null;
            Throwable pickerError = null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = stack.mallocPointer(2);
                filters.put(stack.UTF8("*.director"));
                filters.put(stack.UTF8("*.json"));
                filters.flip();
                chosen = TinyFileDialogs.tinyfd_openFileDialog(
                        "打开项目 (Open Project)",
                        defaultDir,
                        filters,
                        "Director Project (*.director, *.json)",
                        false);
            } catch (Throwable t) {
                pickerError = t;
            } finally {
                FILE_DIALOG_OPEN.set(false);
            }

            final String selectedPath = chosen;
            final Throwable error = pickerError;
            runOnClientThread(() -> {
                if (error != null) {
                    LOGGER.warn("[Project] 打开文件选择框失败: {}", error.getMessage());
                    ContainerStatusFeedback.show("无法打开文件选择框：" + error.getMessage());
                    return;
                }
                if (selectedPath == null || selectedPath.isBlank()) {
                    return;
                }
                if (VideoExportManager.getInstance().isExporting()) {
                    ContainerStatusFeedback.show("视频导出中，已取消加载项目");
                    return;
                }
                cancelPendingRecoveredSave();
                Path source = Paths.get(selectedPath.trim());
                var containerManager = DirectorServices.get().containers();
                var result = DirectorProjectArchive.loadArchive(
                        source, timelineModel, timelineModel.getViewportState(), containerManager);
                if (!result.success()) {
                    ContainerStatusFeedback.show("打开项目失败：" + result.errorMessage());
                    return;
                }
                try {
                    DirectorServices.get().containerTimeline().remapContainerReferences();
                } catch (Exception ignored) {
                }
                timelineModel.save();
                if (result.containerCount() > 0 && containerManager != null) {
                    ContainerPersistence.saveForCurrentWorld(containerManager);
                }
                if (result.crossWorldWarning()) {
                    ContainerStatusFeedback.show("已加载项目「" + source.getFileName()
                            + "」（来自其他世界「" + result.sourceWorldId() + "」，请核对容器坐标）");
                } else {
                    ContainerStatusFeedback.show("已加载项目：" + source.getFileName()
                            + "（" + result.trackCount() + " 轨道 / " + result.containerCount() + " 容器）");
                }
            });
        }, "director-open-project-dialog");
        picker.setDaemon(true);
        picker.start();
    }

    @Override
    public void saveProject() {
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法保存项目");
            return;
        }
        if (timelineModel.isRecoveredPartialLoad()) {
            pendingRecoveredSave = PendingRecoveredSave.capture(timelineModel);
            LOGGER.warn("[Project] Partial recovery active; requesting overwrite confirmation before save");
            dialogManager.showRecoveredSaveConfirm();
            return;
        }
        performSave();
    }

    private void saveAfterRecoveredOverwriteConfirmed() {
        PendingRecoveredSave pending = pendingRecoveredSave;
        pendingRecoveredSave = null;
        if (pending == null || timelineModel == null) {
            LOGGER.warn("[Project] Ignoring recovered-save confirm without a pending request");
            return;
        }
        if (!pending.matches(timelineModel)) {
            LOGGER.warn("[Project] Ignoring stale recovered-save confirm (project identity changed)");
            return;
        }
        if (!timelineModel.isRecoveredPartialLoad()) {
            LOGGER.warn("[Project] Ignoring recovered-save confirm; project is no longer in recovery");
            return;
        }
        timelineModel.authorizeRecoveredOverwrite();
        performSave();
    }

    private void cancelPendingRecoveredSave() {
        if (pendingRecoveredSave != null) {
            LOGGER.info("[Project] Recovered-save confirmation cancelled or invalidated");
        }
        pendingRecoveredSave = null;
    }

    /** Package-visible for production-path tests. */
    PendingRecoveredSave pendingRecoveredSaveForTests() {
        return pendingRecoveredSave;
    }

    void confirmRecoveredSaveForTests() {
        saveAfterRecoveredOverwriteConfirmed();
    }

    void cancelRecoveredSaveForTests() {
        cancelPendingRecoveredSave();
    }

    private void performSave() {
        if (timelineModel.save()) {
            ContainerStatusFeedback.show("项目已保存");
            LOGGER.info("[Project] 项目已保存");
        } else {
            ContainerStatusFeedback.show("项目保存失败，请查看状态栏提示");
            LOGGER.warn("[Project] 项目保存失败");
        }
    }

    @Override
    public void saveProjectAs() {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法另存为项目");
            return;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法另存为项目");
            return;
        }
        if (!FILE_DIALOG_OPEN.compareAndSet(false, true)) {
            return;
        }
        String defaultPath = resolveDefaultProjectDir(true);
        Thread picker = new Thread(() -> {
            String chosen = null;
            Throwable pickerError = null;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer filters = stack.mallocPointer(1);
                filters.put(stack.UTF8("*.director"));
                filters.flip();
                chosen = TinyFileDialogs.tinyfd_saveFileDialog(
                        "项目另存为 (Save Project As)",
                        defaultPath,
                        filters,
                        "Director Project (*.director)");
            } catch (Throwable t) {
                pickerError = t;
            } finally {
                FILE_DIALOG_OPEN.set(false);
            }

            final String selectedPath = chosen;
            final Throwable error = pickerError;
            runOnClientThread(() -> {
                if (error != null) {
                    LOGGER.warn("[Project] 打开保存对话框失败: {}", error.getMessage());
                    ContainerStatusFeedback.show("无法打开保存对话框：" + error.getMessage());
                    return;
                }
                if (selectedPath == null || selectedPath.isBlank()) {
                    return;
                }
                if (VideoExportManager.getInstance().isExporting()) {
                    ContainerStatusFeedback.show("视频导出中，已取消另存为");
                    return;
                }
                Path target = Paths.get(selectedPath.trim());
                var result = DirectorProjectArchive.saveArchive(
                        target, timelineModel, timelineModel.getViewportState(), DirectorServices.get().containers());
                if (result.success()) {
                    ContainerStatusFeedback.show("项目已另存为：" + result.savedPath().getFileName()
                            + "（" + result.trackCount() + " 轨道 / " + result.containerCount() + " 容器）");
                } else {
                    ContainerStatusFeedback.show("另存为失败：" + result.errorMessage());
                }
            });
        }, "director-save-project-as-dialog");
        picker.setDaemon(true);
        picker.start();
    }

    private static void runOnClientThread(Runnable action) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client != null) {
            client.execute(action);
        } else {
            action.run();
        }
    }

    private static String resolveDefaultProjectDir(boolean includeFileName) {
        try {
            Path baseDir;
            Path worldSave = WorldIdentifier.getWorldSavePath();
            if (worldSave != null) {
                baseDir = worldSave.resolve("director").resolve("projects");
            } else {
                baseDir = Paths.get("director_projects").toAbsolutePath().normalize();
            }
            if (!Files.exists(baseDir)) {
                Files.createDirectories(baseDir);
            }
            if (includeFileName) {
                String worldId = WorldIdentifier.getCurrentWorldId();
                String safeName = (worldId == null || worldId.isBlank() || "default".equals(worldId))
                        ? "director_project"
                        : worldId.replaceAll("[^a-zA-Z0-9._-]", "_");
                return baseDir.resolve(safeName + DirectorProjectArchive.EXTENSION).toAbsolutePath().toString();
            }
            return baseDir.toAbsolutePath().toString() + java.io.File.separator;
        } catch (Exception ignored) {
            return includeFileName ? "director_project" + DirectorProjectArchive.EXTENSION : "";
        }
    }

    @Override
    public void exportVideo() {
        exportVideoAction.run();
    }

    @Override
    public void exitApplication() {
        try {
            cancelPendingRecoveredSave();
            // Closing must not implicitly confirm a recovered overwrite.
            if (timelineModel != null && timelineModel.isRecoveredPartialLoad()) {
                LOGGER.warn("[Project] Exit with unrecovered partial load; skipping overwrite save");
            } else if (timelineModel != null && !timelineModel.save()) {
                LOGGER.warn("[Project] 退出前保存项目失败");
            } else if (timelineModel != null) {
                LOGGER.info("[Project] 退出前已保存项目");
            }

            MinecraftClient client = MinecraftClient.getInstance();
            if (client != null && client.currentScreen instanceof DirectorScreen screen) {
                screen.close();
                LOGGER.info("[Project] 已请求关闭 Director 窗口");
            } else if (client != null) {
                client.execute(() -> client.setScreen(null));
            }
        } catch (Exception e) {
            LOGGER.error("[Project] 退出应用失败: {}", e.getMessage(), e);
        }
    }

    record PendingRecoveredSave(long projectRevision, Path recoveredFile) {
        static PendingRecoveredSave capture(TimelineModel model) {
            Path file = model.getRecoveredTimelineFile();
            return new PendingRecoveredSave(
                    model.getProjectRevision(),
                    file == null ? null : file.toAbsolutePath().normalize());
        }

        boolean matches(TimelineModel model) {
            if (model == null || model.getProjectRevision() != projectRevision) {
                return false;
            }
            Path current = model.getRecoveredTimelineFile();
            Path normalized = current == null ? null : current.toAbsolutePath().normalize();
            return Objects.equals(recoveredFile, normalized);
        }
    }
}
