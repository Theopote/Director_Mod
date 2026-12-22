package com.director.ui.commands.impl;

import com.director.core.DirectorServices;
import com.director.core.container.ContainerManager;
import com.director.core.container.ContainerStatusFeedback;
import com.director.export.video.VideoExportManager;
import com.director.persistence.DirectorProjectArchive;
import com.director.persistence.ProjectLoadTransaction;
import com.director.persistence.ProjectWorldBinding;
import com.director.timeline.model.TimelineModel;
import com.director.ui.DirectorScreen;
import com.director.ui.commands.ProjectCommands;
import com.director.ui.dialogs.DialogManager;
import com.director.ui.panels.TimelinePanel;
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
import java.util.concurrent.atomic.AtomicLong;

public final class ProjectCommandsImpl implements ProjectCommands {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectCommandsImpl.class);
    private static final AtomicBoolean FILE_DIALOG_OPEN = new AtomicBoolean(false);
    private static final AtomicLong INSTANCE_SESSION_SEQ = new AtomicLong(0);
    /** 当前会话中已打开或另存为的 .director 工程包绑定（按世界/维度/会话严格隔离，防止跨世界误写）。 */
    private static volatile ActiveProjectArchive activeProjectArchive = null;

    /** 当前激活的 .director 工程包绑定信息。 */
    public record ActiveProjectArchive(
            Path archivePath,
            String worldIdentity,
            String dimensionKey,
            String sessionToken
    ) {
        public boolean matches(ProjectWorldBinding.Binding currentBinding) {
            return archivePath != null
                    && currentBinding != null
                    && currentBinding.reliable()
                    && Objects.equals(worldIdentity, currentBinding.worldIdentity())
                    && Objects.equals(dimensionKey, currentBinding.dimensionKey())
                    && Objects.equals(sessionToken, currentBinding.sessionToken());
        }
    }

    /** 清除当前绑定的 .director 工程包（在新建工程、断连、切档或加载独立 JSON 时调用）。 */
    public static void clearActiveProjectArchive() {
        activeProjectArchive = null;
    }

    /** 查询当前在当前世界/维度/会话下仍然有效的 .director 工程包路径。 */
    public static Path getActiveProjectArchivePath() {
        ActiveProjectArchive current = activeProjectArchive;
        if (current == null) {
            return null;
        }
        ProjectWorldBinding.Binding binding = ProjectWorldBinding.captureCurrent();
        return current.matches(binding) ? current.archivePath() : null;
    }

    private static void bindActiveProjectArchive(Path path, ProjectWorldBinding.Binding binding) {
        if (path == null || binding == null || !binding.reliable()) {
            activeProjectArchive = null;
            return;
        }
        activeProjectArchive = new ActiveProjectArchive(
                path.toAbsolutePath().normalize(),
                binding.worldIdentity(),
                binding.dimensionKey(),
                binding.sessionToken());
    }

    private final long commandSessionId = INSTANCE_SESSION_SEQ.incrementAndGet();
    private final TimelineModel timelineModel;
    private final DialogManager dialogManager;
    private final Runnable exportVideoAction;
    private final TimelinePanel timelinePanel;

    /** Captured when the recovered-save dialog opens; stale if project identity changes. */
    private PendingRecoveredSave pendingRecoveredSave;

    public ProjectCommandsImpl(TimelineModel timelineModel, DialogManager dialogManager, Runnable exportVideoAction) {
        this(timelineModel, dialogManager, exportVideoAction, null);
    }

    public ProjectCommandsImpl(TimelineModel timelineModel,
                               DialogManager dialogManager,
                               Runnable exportVideoAction,
                               TimelinePanel timelinePanel) {
        this.timelineModel = timelineModel;
        this.dialogManager = dialogManager;
        this.exportVideoAction = exportVideoAction;
        this.timelinePanel = timelinePanel;
        if (dialogManager != null) {
            dialogManager.setRecoveredSaveConfirmCallback(this::saveAfterRecoveredOverwriteConfirmed);
            dialogManager.setRecoveredSaveCancelCallback(this::cancelPendingRecoveredSave);
        }
    }

    /** 文件对话框启动时捕获的完整会话快照（ARC-08：防止切档/新建/关界面/重连后旧回调污染新工作区）。 */
    public record DialogSessionSnapshot(
            String worldIdentity,
            String dimensionKey,
            String sessionToken,
            long projectRevision,
            long commandSessionId,
            boolean screenWasDirector
    ) {
        public static DialogSessionSnapshot capture(TimelineModel model,
                                                    ProjectWorldBinding.Binding binding,
                                                    long commandSessionId) {
            boolean isDirectorScreen = false;
            try {
                MinecraftClient client = MinecraftClient.getInstance();
                isDirectorScreen = client != null && client.currentScreen instanceof DirectorScreen;
            } catch (Throwable ignored) {
            }
            return new DialogSessionSnapshot(
                    binding != null ? binding.worldIdentity() : null,
                    binding != null ? binding.dimensionKey() : null,
                    binding != null ? binding.sessionToken() : null,
                    model != null ? model.getProjectRevision() : -1L,
                    commandSessionId,
                    isDirectorScreen
            );
        }

        public boolean isStillValid(TimelineModel model,
                                    ProjectWorldBinding.Binding currentBinding,
                                    long activeCommandSessionId) {
            if (model == null || currentBinding == null || !currentBinding.reliable()) {
                return false;
            }
            if (activeCommandSessionId != commandSessionId) {
                return false;
            }
            if (model.getProjectRevision() != projectRevision) {
                return false;
            }
            if (!Objects.equals(worldIdentity, currentBinding.worldIdentity())
                    || !Objects.equals(dimensionKey, currentBinding.dimensionKey())
                    || !Objects.equals(sessionToken, currentBinding.sessionToken())) {
                return false;
            }
            if (screenWasDirector) {
                try {
                    MinecraftClient client = MinecraftClient.getInstance();
                    if (client == null || !(client.currentScreen instanceof DirectorScreen)) {
                        return false;
                    }
                } catch (Throwable ignored) {
                    return false;
                }
            }
            return true;
        }
    }

    @Override
    public void newProject() {
        cancelPendingRecoveredSave();
        if (dialogManager == null) {
            return;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        boolean unarchived = hasUnsavedArchiveWorkspace(currentBinding);
        if (unarchived) {
            dialogManager.showNewAnimationConfirm(true, () -> saveProjectAsWithContinuation(() -> {
                dialogManager.invokeNewAnimationConfirmCallback();
            }));
        } else {
            dialogManager.showNewAnimationConfirm();
        }
    }

    /** 判断当前工作区是否存在尚未另存为 .director 工程文件的创作内容。 */
    boolean hasUnsavedArchiveWorkspace(ProjectWorldBinding.Binding currentBinding) {
        if (timelineModel == null || resolveActiveArchivePath(currentBinding) != null) {
            return false;
        }
        if (timelineModel.getTrackCount() > 0
                || !timelineModel.getMarkers().isEmpty()
                || !timelineModel.getPointLights().isEmpty()) {
            return true;
        }
        if (DirectorServices.isInitialized()) {
            ContainerManager containers = DirectorServices.get().containers();
            return containers != null && containers.getContainerCount() > 0;
        }
        return false;
    }

    @Override
    public void reloadCurrentWorld() {
        requestReloadCurrentWorld();
    }

    /**
     * 受保护的当前世界重新加载入口（LC-F04，包级可见供行为回归测试直接驱动）。
     */
    boolean requestReloadCurrentWorld() {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法重新加载项目");
            return false;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，无法重新加载项目");
            return false;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法重新加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (!currentBinding.reliable()) {
            ContainerStatusFeedback.show("无法重新加载项目：" + currentBinding.unreliableReason());
            return false;
        }
        Path worldSavePath = WorldIdentifier.getWorldSavePath();
        Path worldDirectorDir = worldSavePath != null ? worldSavePath.resolve("director") : null;
        if (worldDirectorDir != null && ProjectLoadTransaction.hasUnresolvedTransaction(worldDirectorDir)) {
            ContainerStatusFeedback.show("存在未解决的工程事务恢复点，禁止直接重新加载");
            return false;
        }
        if (com.director.core.container.persistence.ContainerPersistence.hasFailedLoadForCurrentWorld()) {
            ContainerStatusFeedback.show("当前容器存档处于恢复保护锁定状态，无法直接重新加载");
            return false;
        }
        if (hasUnsafeReloadRuntimeState()) {
            ContainerStatusFeedback.show("当前存在播放中或未恢复的容器真实方块状态，请先停止并恢复后再重新加载");
            return false;
        }

        DialogSessionSnapshot capturedSession = DialogSessionSnapshot.capture(
                timelineModel, currentBinding, commandSessionId);

        boolean timelineDirty = timelinePanel != null && timelinePanel.isDirty();
        boolean containerDirty = com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave();
        boolean partialRecovery = timelineModel.isRecoveredPartialLoad();

        if ((timelineDirty || containerDirty || partialRecovery) && dialogManager != null) {
            dialogManager.showOpenProjectConfirm(
                    currentBinding.displayName(),
                    "当前世界存档 (Reload)",
                    partialRecovery,
                    () -> {
                        // B-R1-04: 确认回调入口即校验会话/工程代次，防止旧弹窗修改或覆盖已切换的新工程
                        if (!capturedSession.isStillValid(timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId)) {
                            LOGGER.warn("[Project] 忽略过期的重新加载保存确认回调（世界或工程代次已变化）");
                            ContainerStatusFeedback.show("工作区状态已变化，已忽略过期的重新加载操作");
                            return;
                        }
                        if (timelineModel.isRecoveredPartialLoad()) {
                            timelineModel.authorizeRecoveredOverwrite();
                        }
                        if (!saveWorkspaceBeforeSwitch()) {
                            ContainerStatusFeedback.show("保存当前修改失败（时间线或容器域未能落盘），已取消重新加载");
                            return;
                        }
                        if (timelinePanel != null) {
                            timelinePanel.clearDirty();
                        }
                        executeReloadCurrentWorld(capturedSession);
                    },
                    () -> {
                        if (!capturedSession.isStillValid(timelineModel, ProjectWorldBinding.captureCurrent(), commandSessionId)) {
                            LOGGER.warn("[Project] 忽略过期的重新加载放弃确认回调（世界或工程代次已变化）");
                            ContainerStatusFeedback.show("工作区状态已变化，已忽略过期的重新加载操作");
                            return;
                        }
                        executeReloadCurrentWorld(capturedSession);
                    },
                    () -> ContainerStatusFeedback.show("已取消重新加载项目")
            );
            return true;
        }

        return executeReloadCurrentWorld(capturedSession);
    }

    /** B-R1-04: 在 Phase 2.7.4.2-C 真实方块交接屏障就绪前，拒绝播放中或存在活动真实方块快照时的危险重载。 */
    private boolean hasUnsafeReloadRuntimeState() {
        if (timelineModel != null && timelineModel.isPlaying()) {
            return true;
        }
        if (DirectorServices.isInitialized()) {
            var visibility = DirectorServices.get().visibilityOrNull();
            var containers = DirectorServices.get().containers();
            if (visibility != null && containers != null) {
                for (var container : containers.getAllContainers()) {
                    if (container != null && !container.isGroup() && visibility.hasSnapshot(container)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean executeReloadCurrentWorld(DialogSessionSnapshot capturedSession) {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消重新加载项目");
            return false;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，已取消重新加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (capturedSession != null && !capturedSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 重新加载确认后会话已过期，取消重新加载");
            ContainerStatusFeedback.show("工作区状态已变化，已取消重新加载");
            return false;
        }
        Path worldSavePath = WorldIdentifier.getWorldSavePath();
        Path worldDirectorDir = worldSavePath != null ? worldSavePath.resolve("director") : null;
        if (worldDirectorDir != null && ProjectLoadTransaction.hasUnresolvedTransaction(worldDirectorDir)) {
            ContainerStatusFeedback.show("存在未解决的工程事务恢复点，已取消重新加载");
            return false;
        }
        if (com.director.core.container.persistence.ContainerPersistence.hasFailedLoadForCurrentWorld()) {
            ContainerStatusFeedback.show("当前容器存档处于恢复保护锁定状态，已取消重新加载");
            return false;
        }
        if (hasUnsafeReloadRuntimeState()) {
            ContainerStatusFeedback.show("当前存在播放中或未恢复的容器真实方块状态，已取消重新加载");
            return false;
        }

        cancelPendingRecoveredSave();
        ContainerManager containerManager = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
        Path timelineFile = worldDirectorDir != null ? worldDirectorDir.resolve("timeline_model.json") : null;
        boolean oldTimelineGuardBlocked = timelineFile != null
                && com.director.timeline.persistence.TimelineModelPersistence.isSaveGuardBlocked(timelineFile);
        com.director.timeline.persistence.TimelineModelPersistence.TimelineDTO oldTimelineDto =
                com.director.timeline.persistence.TimelineModelPersistence.toDTO(timelineModel, timelineModel.getViewportState());
        byte[] oldContainerBytes = null;
        try {
            if (containerManager != null && containerManager.getContainerCount() > 0) {
                oldContainerBytes = com.director.core.container.persistence.ContainerPersistence.exportToBytes(containerManager);
            }
        } catch (Exception backupErr) {
            ContainerStatusFeedback.show("重新加载失败：无法备份当前容器状态：" + backupErr.getMessage());
            LOGGER.error("[Project] 重新加载前备份容器状态失败: {}", backupErr.getMessage(), backupErr);
            return false;
        }

        boolean containersReplaced = false;
        try {
            timelineModel.setPlaying(false);
            timelineModel.setScrubbing(false);

            // Step 1: 先加载容器域；若容器加载失败，绝不继续激活新时间线（B-R1-04）
            if (containerManager != null) {
                com.director.core.container.persistence.ContainerPersistence.loadForCurrentWorld(containerManager);
                if (com.director.core.container.persistence.ContainerPersistence.hasFailedLoadForCurrentWorld()) {
                    restoreContainersRollbackBestEffort(oldContainerBytes, containerManager);
                    ContainerStatusFeedback.show("重新加载失败：容器存档损坏或无法读取，已保持双域一致");
                    LOGGER.error("[Project] 容器加载失败，已中止时间线重载以保持双域一致");
                    return false;
                }
                containersReplaced = true;
            }

            // Step 2: 再加载时间线域；若时间线加载失败（抛出异常或对损坏存档新触发 SAVE_GUARD），回滚双域（B-R1-04）
            timelineModel.reload();
            boolean timelineLoadFailed = timelineFile != null
                    && Files.isRegularFile(timelineFile)
                    && !oldTimelineGuardBlocked
                    && com.director.timeline.persistence.TimelineModelPersistence.isSaveGuardBlocked(timelineFile);
            if (timelineLoadFailed) {
                rollbackReloadDualDomains(containersReplaced, oldContainerBytes, containerManager, oldTimelineDto);
                ContainerStatusFeedback.show("重新加载失败：时间线存档损坏或无法读取，已回滚双域状态");
                LOGGER.error("[Project] 时间线加载失败（触发 SAVE_GUARD），已回滚容器与时间线保持双域一致");
                return false;
            }

            if (DirectorServices.isInitialized()) {
                try {
                    DirectorServices.get().containerTimeline().remapContainerReferences();
                } catch (Exception ignored) {
                }
            }
            try {
                com.director.timeline.playback.block.TimelineClipBlockController.getInstance().invalidateState();
            } catch (Throwable ignored) {
            }
            try {
                com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
            } catch (Throwable ignored) {
            }
            if (timelinePanel != null) {
                timelinePanel.onProjectSwitchedCleanup();
            }
            ContainerStatusFeedback.show("已重新加载当前世界项目");
            LOGGER.info("[Project] 项目已重新加载（时间线 + 容器同步完成）");
            return true;
        } catch (Exception e) {
            rollbackReloadDualDomains(containersReplaced, oldContainerBytes, containerManager, oldTimelineDto);
            ContainerStatusFeedback.show("重新加载失败（已回滚原工作区）：" + e.getMessage());
            LOGGER.error("[Project] 重新加载项目失败，已回滚双域状态: {}", e.getMessage(), e);
            return false;
        }
    }

    private void rollbackReloadDualDomains(boolean containersReplaced,
                                           byte[] oldContainerBytes,
                                           ContainerManager containerManager,
                                           com.director.timeline.persistence.TimelineModelPersistence.TimelineDTO oldTimelineDto) {
        if (containersReplaced && containerManager != null) {
            restoreContainersRollbackBestEffort(oldContainerBytes, containerManager);
        }
        try {
            TimelineModel oldStaging = com.director.timeline.persistence.TimelineModelPersistence.decodeToStagingStrict(oldTimelineDto);
            timelineModel.commitRestoredState(oldStaging, timelineModel.getViewportState());
        } catch (Exception rollbackErr) {
            LOGGER.error("[Project] 回滚内存时间线失败: {}", rollbackErr.getMessage(), rollbackErr);
        }
    }

    private static void restoreContainersRollbackBestEffort(byte[] oldContainerBytes, ContainerManager containerManager) {
        if (containerManager == null) {
            return;
        }
        try {
            com.director.core.container.persistence.ContainerPersistence.importFromBytesOrClear(
                    oldContainerBytes, containerManager);
        } catch (Exception rollbackErr) {
            LOGGER.error("[Project] 回滚内存容器失败: {}", rollbackErr.getMessage(), rollbackErr);
        }
    }

    @Override
    public void openProject() {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法打开项目");
            return;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，请稍候");
            return;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法打开项目");
            return;
        }
        ProjectWorldBinding.Binding initialBinding = ProjectWorldBinding.captureCurrent();
        if (!initialBinding.reliable()) {
            ContainerStatusFeedback.show("无法打开工程包：" + initialBinding.unreliableReason());
            return;
        }
        if (!FILE_DIALOG_OPEN.compareAndSet(false, true)) {
            return;
        }

        DialogSessionSnapshot capturedSession = DialogSessionSnapshot.capture(
                timelineModel, initialBinding, commandSessionId);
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
            runOnClientThread(() -> handleOpenProjectSelection(selectedPath, error, capturedSession));
        }, "director-open-project-dialog");
        picker.setDaemon(true);
        picker.start();
    }

    /**
     * 生产路径回调处理（包级可见供异步回调过期、未保存确认等行为测试直接驱动）。
     */
    boolean handleOpenProjectSelection(String selectedPath, Throwable pickerError, DialogSessionSnapshot capturedSession) {
        if (pickerError != null) {
            LOGGER.warn("[Project] 打开文件选择框失败: {}", pickerError.getMessage());
            ContainerStatusFeedback.show("无法打开文件选择框：" + pickerError.getMessage());
            return false;
        }
        if (selectedPath == null || selectedPath.isBlank()) {
            return false;
        }
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (capturedSession == null || !capturedSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 忽略过期的打开项目对话框回调（世界、会话、工程代次或界面状态已变化）");
            ContainerStatusFeedback.show("已忽略过期的文件选择操作（工作区状态已变化）");
            return false;
        }

        Path source = Paths.get(selectedPath.trim());
        boolean timelineDirty = timelinePanel != null && timelinePanel.isDirty();
        boolean containerDirty = com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave();
        boolean dirty = timelineDirty || containerDirty;
        boolean partialRecovery = timelineModel.isRecoveredPartialLoad();
        boolean needsSaveAsArchive = !partialRecovery && hasUnsavedArchiveWorkspace(currentBinding);

        if ((dirty || partialRecovery || needsSaveAsArchive) && dialogManager != null) {
            dialogManager.showOpenProjectConfirm(
                    currentBinding.displayName(),
                    source.getFileName() != null ? source.getFileName().toString() : source.toString(),
                    partialRecovery,
                    needsSaveAsArchive,
                    () -> {
                        if (needsSaveAsArchive) {
                            // 方式 A：未另存为 .director 时，先弹出另存为对话框，保存成功后再自动切换目标项目
                            saveProjectAsWithContinuation(() -> executeProjectSwitch(source, capturedSession));
                            return;
                        }
                        // 保存并继续：同时保存时间线、容器与当前绑定的 .director；任一失败必须中止工程切换（ARC-R1-07）
                        if (timelineModel.isRecoveredPartialLoad()) {
                            timelineModel.authorizeRecoveredOverwrite();
                        }
                        if (!saveWorkspaceBeforeSwitch()) {
                            ContainerStatusFeedback.show("保存当前修改失败（时间线、容器或工程包未能落盘），已取消打开新工程");
                            return;
                        }
                        if (timelinePanel != null) {
                            timelinePanel.clearDirty();
                        }
                        executeProjectSwitch(source, capturedSession);
                    },
                    () -> {
                        // 不保存 / 保留备份并继续：事务提交阶段会在 .tx 备份原主文件，不会破坏损坏备份
                        executeProjectSwitch(source, capturedSession);
                    },
                    () -> {
                        // 取消：不修改当前工作区、dirty 与 SAVE_GUARD
                        ContainerStatusFeedback.show("已取消打开项目");
                    }
            );
            return true;
        }

        return executeProjectSwitch(source, capturedSession);
    }

    /** 保存当前工作区的必要持久化域（时间线 + 容器 + 当前绑定的 .director 工程包）；任一失败返回 false（ARC-R1-07）。 */
    private boolean saveWorkspaceBeforeSwitch() {
        boolean timelineOk = timelineModel.save();
        if (!timelineOk) {
            return false;
        }
        if (com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave()) {
            ContainerManager containers = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
            if (containers != null && !com.director.core.container.persistence.ContainerPersistence.saveForCurrentWorld(containers)) {
                return false;
            }
        }
        return syncActiveProjectArchiveIfBound(ProjectWorldBinding.captureCurrent());
    }

    private boolean executeProjectSwitch(Path source, DialogSessionSnapshot capturedSession) {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消加载项目");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (capturedSession != null && !capturedSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 确认后会话已过期，取消工程切换");
            ContainerStatusFeedback.show("工作区状态已变化，已取消工程切换");
            return false;
        }

        cancelPendingRecoveredSave();
        ContainerManager containerManager = DirectorServices.get().containers();
        Path worldSavePath = WorldIdentifier.getWorldSavePath();
        Path worldDirectorDir = worldSavePath != null ? worldSavePath.resolve("director") : null;

        Runnable workspaceCleanup = () -> {
            try {
                DirectorServices.get().containerTimeline().remapContainerReferences();
            } catch (Exception ignored) {
            }
            if (timelinePanel != null) {
                timelinePanel.onProjectSwitchedCleanup();
            }
        };

        var result = DirectorProjectArchive.loadArchive(
                source,
                timelineModel,
                timelineModel.getViewportState(),
                containerManager,
                currentBinding,
                worldDirectorDir,
                workspaceCleanup,
                DirectorProjectArchive.ArchiveLimits.DEFAULT,
                ProjectLoadTransaction.CommitHooks.NOOP);

        if (!result.success()) {
            ContainerStatusFeedback.show("打开项目失败：" + result.errorMessage());
            return false;
        }

        if (result.standaloneJson()) {
            // 独立 JSON 导入不绑定 .director 工程包，并清除旧绑定防止后续 Ctrl+S 覆盖不相关的工程包
            clearActiveProjectArchive();
            ContainerStatusFeedback.show("已导入独立时间线：" + source.getFileName()
                    + "（" + result.trackCount() + " 轨道；仅导入时间线，当前世界容器保持不变）");
        } else {
            bindActiveProjectArchive(source, currentBinding);
            ContainerStatusFeedback.show("已加载世界关联工程快照：" + source.getFileName()
                    + "（" + result.trackCount() + " 轨道 / " + result.containerCount() + " 容器）");
        }
        return true;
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
        // 方式 A：若尚未绑定 .director 工程文件，首次 Ctrl+S 直接弹出「另存为」选择文件夹与文件名
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (shouldPromptSaveAsOnCtrlS(currentBinding)) {
            saveProjectAsWithContinuation(null);
            return;
        }
        performSave();
    }

    /** 方式 A 判定：客户端运行中、世界可信且尚未绑定 .director 工程文件时，首次 Ctrl+S 引导另存为。 */
    boolean shouldPromptSaveAsOnCtrlS(ProjectWorldBinding.Binding currentBinding) {
        if (resolveActiveArchivePath(currentBinding) != null) {
            return false;
        }
        if (currentBinding == null || !currentBinding.reliable()) {
            return false;
        }
        try {
            return MinecraftClient.getInstance() != null;
        } catch (Throwable ignored) {
            return false;
        }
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

    long commandSessionIdForTests() {
        return commandSessionId;
    }

    private void performSave() {
        boolean timelineOk = timelineModel.save();
        boolean containerOk = true;
        if (com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave()
                && DirectorServices.isInitialized()) {
            containerOk = com.director.core.container.persistence.ContainerPersistence.saveForCurrentWorld(
                    DirectorServices.get().containers());
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        Path activeArchivePath = resolveActiveArchivePath(currentBinding);
        boolean archiveOk = true;
        if (timelineOk && containerOk && activeArchivePath != null) {
            archiveOk = syncActiveProjectArchiveIfBound(currentBinding);
        }
        if (timelineOk && containerOk && archiveOk) {
            if (timelinePanel != null) {
                timelinePanel.clearDirty();
            }
            if (activeArchivePath != null) {
                ContainerStatusFeedback.show("项目已保存（已同步更新 " + activeArchivePath.getFileName() + "）");
                LOGGER.info("[Project] 项目已保存并同步更新工程包: {}", activeArchivePath);
            } else {
                ContainerStatusFeedback.show("项目已保存");
                LOGGER.info("[Project] 项目已保存");
            }
        } else {
            ContainerStatusFeedback.show("项目保存失败，请查看状态栏提示");
            LOGGER.warn("[Project] 项目保存失败 (timelineOk={}, containerOk={}, archiveOk={})",
                    timelineOk, containerOk, archiveOk);
        }
    }

    private Path resolveActiveArchivePath(ProjectWorldBinding.Binding currentBinding) {
        ActiveProjectArchive current = activeProjectArchive;
        if (current == null || !current.matches(currentBinding)) {
            return null;
        }
        return current.archivePath();
    }

    private boolean syncActiveProjectArchiveIfBound(ProjectWorldBinding.Binding currentBinding) {
        Path activePath = resolveActiveArchivePath(currentBinding);
        if (activePath == null) {
            return true;
        }
        if (VideoExportManager.getInstance().isExporting() || ProjectLoadTransaction.isTransactionActive()) {
            LOGGER.warn("[Project] 导出或工程事务进行中，暂缓同步更新 .director 工程包: {}", activePath);
            return false;
        }
        ContainerManager containers = DirectorServices.isInitialized() ? DirectorServices.get().containers() : null;
        var res = DirectorProjectArchive.saveArchive(
                activePath,
                timelineModel,
                timelineModel.getViewportState(),
                containers,
                currentBinding,
                DirectorProjectArchive.ArchiveLimits.DEFAULT);
        if (!res.success()) {
            LOGGER.error("[Project] 同步更新 .director 工程包失败 ({}): {}", activePath, res.errorMessage());
            ContainerStatusFeedback.show("同步保存工程包失败：" + res.errorMessage());
            return false;
        }
        return true;
    }

    @Override
    public void saveProjectAs() {
        saveProjectAsWithContinuation(null);
    }

    private void saveProjectAsWithContinuation(Runnable onSaveSuccessContinuation) {
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，无法另存为项目");
            return;
        }
        if (ProjectLoadTransaction.isTransactionActive()) {
            ContainerStatusFeedback.show("工程切换事务正在进行中，无法另存为");
            return;
        }
        if (timelineModel == null) {
            LOGGER.warn("[Project] TimelineModel 不可用，无法另存为项目");
            return;
        }
        ProjectWorldBinding.Binding initialBinding = ProjectWorldBinding.captureCurrent();
        if (!initialBinding.reliable()) {
            ContainerStatusFeedback.show("无法导出工程快照：" + initialBinding.unreliableReason());
            return;
        }
        if (!FILE_DIALOG_OPEN.compareAndSet(false, true)) {
            return;
        }

        DialogSessionSnapshot capturedSession = DialogSessionSnapshot.capture(
                timelineModel, initialBinding, commandSessionId);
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
            runOnClientThread(() -> handleSaveProjectAsSelection(
                    selectedPath, error, capturedSession, onSaveSuccessContinuation));
        }, "director-save-project-as-dialog");
        picker.setDaemon(true);
        picker.start();
    }

    boolean handleSaveProjectAsSelection(String selectedPath, Throwable pickerError, DialogSessionSnapshot capturedSession) {
        return handleSaveProjectAsSelection(selectedPath, pickerError, capturedSession, null);
    }

    boolean handleSaveProjectAsSelection(String selectedPath,
                                         Throwable pickerError,
                                         DialogSessionSnapshot capturedSession,
                                         Runnable onSaveSuccessContinuation) {
        if (pickerError != null) {
            LOGGER.warn("[Project] 打开保存对话框失败: {}", pickerError.getMessage());
            ContainerStatusFeedback.show("无法打开保存对话框：" + pickerError.getMessage());
            return false;
        }
        if (selectedPath == null || selectedPath.isBlank()) {
            return false;
        }
        if (VideoExportManager.getInstance().isExporting()) {
            ContainerStatusFeedback.show("视频导出中，已取消另存为");
            return false;
        }
        ProjectWorldBinding.Binding currentBinding = ProjectWorldBinding.captureCurrent();
        if (capturedSession == null || !capturedSession.isStillValid(timelineModel, currentBinding, commandSessionId)) {
            LOGGER.warn("[Project] 忽略过期的另存为对话框回调（世界、会话、工程代次或界面状态已变化）");
            ContainerStatusFeedback.show("已忽略过期的另存为操作（工作区状态已变化）");
            return false;
        }

        Path target = Paths.get(selectedPath.trim());
        var result = DirectorProjectArchive.saveArchive(
                target,
                timelineModel,
                timelineModel.getViewportState(),
                DirectorServices.get().containers(),
                currentBinding,
                DirectorProjectArchive.ArchiveLimits.DEFAULT);
        if (result.success()) {
            bindActiveProjectArchive(result.savedPath(), currentBinding);
            // 同步保存世界工作区并清理 dirty，使工作区与刚导出的 .director 保持一致
            timelineModel.save();
            if (com.director.core.container.persistence.ContainerPersistence.isPendingAutoSave()
                    && DirectorServices.isInitialized()) {
                com.director.core.container.persistence.ContainerPersistence.saveForCurrentWorld(
                        DirectorServices.get().containers());
            }
            if (timelinePanel != null) {
                timelinePanel.clearDirty();
            }
            ContainerStatusFeedback.show("已保存工程文件：" + result.savedPath().getFileName()
                    + "（" + result.trackCount() + " 轨道 / " + result.containerCount()
                    + " 容器；后续 Ctrl+S 将自动同步更新）");
            if (onSaveSuccessContinuation != null) {
                onSaveSuccessContinuation.run();
            }
            return true;
        } else {
            ContainerStatusFeedback.show("另存为失败：" + result.errorMessage());
            return false;
        }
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
