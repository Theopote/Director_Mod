package com.director.ui.commands.impl;

import com.director.ui.DirectorScreen;
import com.director.ui.commands.ProjectCommands;
import com.director.ui.dialogs.DialogManager;
import com.director.timeline.model.TimelineModel;
import net.minecraft.client.MinecraftClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Objects;

public final class ProjectCommandsImpl implements ProjectCommands {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectCommandsImpl.class);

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
    public void openProject() {
        cancelPendingRecoveredSave();
        if (timelineModel != null) {
            try {
                timelineModel.reload();
                LOGGER.info("[Project] 项目已重新加载");
            } catch (Exception e) {
                LOGGER.error("[Project] 打开项目失败: {}", e.getMessage(), e);
            }
        } else {
            LOGGER.warn("[Project] TimelineModel 不可用，无法打开项目");
        }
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
            LOGGER.info("[Project] 项目已保存");
        } else {
            LOGGER.warn("[Project] 项目保存失败");
        }
    }

    @Override
    public void saveProjectAs() {
        saveProject();
        LOGGER.info("[Project] 项目已另存为（当前按世界自动保存）");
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
